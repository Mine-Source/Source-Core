package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import dev.sourcecore.performance.EntityTracker;
import dev.sourcecore.util.WorldKeys;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.EntityCategory;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityTeleportEvent;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Limita la APARICIÓN de nuevas criaturas vivas por chunk, radio y mundo usando el rastreador incremental.
 * Nunca elimina entidades existentes: solo cancela spawns que superarían el límite configurado y solo para los
 * motivos de aparición listados en {@code limited-spawn-reasons} (por defecto, únicamente NATURAL). Spawners,
 * crianza, huevos, comandos, golems, raids, etc. no se tocan salvo configuración explícita.
 */
public final class EntityLimiterModule extends AbstractModule implements Listener {

    private final Map<EntityCategory, Integer> chunkCategory = new EnumMap<>(EntityCategory.class);
    private final Map<EntityType, Integer> chunkType = new HashMap<>();
    private final Map<EntityCategory, Integer> radiusCategory = new EnumMap<>(EntityCategory.class);
    private final Map<EntityType, Integer> radiusType = new HashMap<>();
    private final Map<EntityCategory, Integer> worldDefault = new EnumMap<>(EntityCategory.class);
    private final Map<String, Map<EntityCategory, Integer>> worldOverrides = new HashMap<>();
    private final Map<String, Map<EntityType, Integer>> worldTypeOverrides = new HashMap<>();
    private final Set<String> disabledWorlds = new HashSet<>();
    private final Set<String> limitedReasons = new HashSet<>();
    private final Set<EntityType> exemptTypes = new HashSet<>();
    private int radiusBlocks;

    private final Map<String, LongAdder> blockedByCategory = new ConcurrentHashMap<>();
    private final LongAdder blockedTotal = new LongAdder();

    public EntityLimiterModule(SourceCorePlugin plugin) {
        super(plugin, "entity-limiter");
    }

    @Override
    protected void start() {
        plugin.tracker().acquire();
        loadConfig();
        listen(this);
    }

    @Override
    protected void stop() {
        plugin.tracker().release();
        blockedByCategory.clear();
        blockedTotal.reset();
    }

    @Override
    public void reload() {
        loadConfig();
    }

    private void loadConfig() {
        ConfigurationSection root = plugin.configs().get("limits.yml").getConfigurationSection("entity-limiter");
        chunkCategory.clear();
        chunkType.clear();
        radiusCategory.clear();
        radiusType.clear();
        worldDefault.clear();
        worldOverrides.clear();
        worldTypeOverrides.clear();
        disabledWorlds.clear();
        limitedReasons.clear();
        exemptTypes.clear();
        if (root == null) {
            return;
        }
        readCategories(root.getConfigurationSection("per-chunk.categories"), chunkCategory);
        readTypes(root.getConfigurationSection("per-chunk.types"), chunkType);
        readCategories(root.getConfigurationSection("per-radius.categories"), radiusCategory);
        readTypes(root.getConfigurationSection("per-radius.types"), radiusType);
        radiusBlocks = Math.max(0, Math.min(512, root.getInt("per-radius.radius", 32)));
        readCategories(root.getConfigurationSection("per-world.default"), worldDefault);
        ConfigurationSection worlds = root.getConfigurationSection("per-world.worlds");
        ConfigurationSection worldTypes = root.getConfigurationSection("per-world.types");
        if (worlds != null) {
            for (String name : worlds.getKeys(false)) {
                Map<EntityCategory, Integer> map = new EnumMap<>(EntityCategory.class);
                readWorldCategories(worlds.getConfigurationSection(name), map);
                worldOverrides.put(WorldKeys.decode(name), map);
            }
        }
        if (worldTypes != null) {
            for (String name : worldTypes.getKeys(false)) {
                Map<EntityType, Integer> types = new HashMap<>();
                readWorldTypes(worldTypes.getConfigurationSection(name), types);
                worldTypeOverrides.put(WorldKeys.decode(name), types);
            }
        }
        disabledWorlds.addAll(root.getStringList("disabled-worlds"));
        for (String reason : root.getStringList("limited-spawn-reasons")) {
            try {
                limitedReasons.add(CreatureSpawnEvent.SpawnReason.valueOf(reason.toUpperCase(Locale.ROOT)).name());
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("limits.yml: razón de aparición desconocida '" + reason + "'");
            }
        }
        for (String name : root.getStringList("exempt-types")) {
            EntityType type = type(name);
            if (type != null) {
                exemptTypes.add(type);
            } else {
                plugin.getLogger().warning("limits.yml: tipo exento desconocido '" + name + "'");
            }
        }
    }

    private void readCategories(ConfigurationSection section, Map<EntityCategory, Integer> out) {
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            try {
                EntityCategory category = EntityCategory.valueOf(key.toUpperCase(Locale.ROOT));
                Integer value = readLimit(section, key);
                if (!category.limitable()) {
                    plugin.getLogger().warning("limits.yml: la categoría " + category + " no se puede limitar (se ignora)");
                } else if (value != null) {
                    out.put(category, value);
                }
            } catch (IllegalArgumentException ignored) {
                plugin.getLogger().warning("limits.yml: categoría de entidad desconocida '" + key + "'");
            }
        }
    }

    private void readTypes(ConfigurationSection section, Map<EntityType, Integer> out) {
        readTypes(section, out, false);
    }

    /** Los overrides por mundo conservan el cero para distinguir "desactivar" de "no declarado". */
    private void readWorldTypes(ConfigurationSection section, Map<EntityType, Integer> out) {
        readTypes(section, out, true);
    }

    private void readTypes(ConfigurationSection section, Map<EntityType, Integer> out, boolean allowZero) {
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            EntityType type = type(key);
            Integer value = readLimit(section, key, allowZero);
            if (type != null && value != null) {
                out.put(type, value);
            } else if (type == null) {
                plugin.getLogger().warning("limits.yml: tipo de entidad desconocido '" + key + "'");
            }
        }
    }

    private void readWorldCategories(ConfigurationSection section, Map<EntityCategory, Integer> out) {
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            try {
                EntityCategory category = EntityCategory.valueOf(key.toUpperCase(Locale.ROOT));
                Integer value = readLimit(section, key, true);
                if (!category.limitable()) {
                    plugin.getLogger().warning("limits.yml: la categoría " + category + " no se puede limitar (se ignora)");
                } else if (value != null) {
                    out.put(category, value);
                }
            } catch (IllegalArgumentException ignored) {
                plugin.getLogger().warning("limits.yml: categoría de entidad desconocida '" + key + "'");
            }
        }
    }

    private Integer readLimit(ConfigurationSection section, String key) {
        return readLimit(section, key, false);
    }

    private Integer readLimit(ConfigurationSection section, String key, boolean allowZero) {
        Object raw = section.get(key);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Number number)) {
            plugin.getLogger().warning("limits.yml: el límite '" + key + "' debe ser un número entero; se ignora.");
            return null;
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric < 0 || numeric > Integer.MAX_VALUE
                || numeric != Math.rint(numeric)) {
            plugin.getLogger().warning("limits.yml: el límite '" + key + "' está fuera de rango o no es entero; se ignora.");
            return null;
        }
        int value = (int) numeric;
        return value > 0 || (allowZero && value == 0) ? value : null;
    }

    private static EntityType type(String name) {
        try {
            return EntityType.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // ---- Estadísticas ----

    public long blockedTotal() {
        return blockedTotal.sum();
    }

    public Map<String, Long> blockedByCategory() {
        Map<String, Long> out = new HashMap<>();
        blockedByCategory.forEach((key, value) -> out.put(key, value.sum()));
        return out;
    }

    // ---- Control ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        Entity entity = event.getEntity();
        Location location = event.getLocation();
        World world = location.getWorld();
        if (world == null || disabledWorlds.contains(world.getName())
                || !limitedReasons.contains(event.getSpawnReason().name())
                || exemptTypes.contains(event.getEntityType()) || entity instanceof Boss) {
            return;
        }
        EntityCategory category = EntityCategory.of(entity);
        if (!category.limitable()) {
            return;
        }
        String scope = exceeded(world, location, category, event.getEntityType());
        if (scope == null) {
            return;
        }
        event.setCancelled(true);
        recordBlocked(world, location, category, scope);
    }

    /** Evita que criaturas entren en otro mundo saltándose los límites de destino mediante portales o plugins. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrossWorldTeleport(EntityTeleportEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof org.bukkit.entity.LivingEntity) || entity instanceof Player || entity instanceof Boss) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null) {
            return;
        }
        World destination = to.getWorld();
        if (destination == null || from.getWorld() == destination
                || disabledWorlds.contains(destination.getName())
                || exemptTypes.contains(entity.getType())) {
            return;
        }
        EntityCategory category = EntityCategory.of(entity);
        if (!category.limitable()) {
            return;
        }
        boolean destinationChunkLoaded = destination.isChunkLoaded(to.getBlockX() >> 4, to.getBlockZ() >> 4);
        String scope = exceeded(destination, to, category, entity.getType(), destinationChunkLoaded);
        if (scope == null) {
            return;
        }
        event.setCancelled(true);
        recordBlocked(destination, to, category, scope);
    }

    private void recordBlocked(World world, Location location, EntityCategory category, String scope) {
        blockedTotal.increment();
        blockedByCategory.computeIfAbsent(category.name(), key -> new LongAdder()).increment();
        int cx = location.getBlockX() >> 4;
        int cz = location.getBlockZ() >> 4;
        plugin.alerts().raise("entity-limit:" + world.getUID() + ":" + cx + ":" + cz + ":" + category.name(), "entities",
                Severity.INFO, "/sourcecore chunks info " + world.getName() + " " + cx + " " + cz, "alerts.entity-limit",
                Messenger.p("category", category.name().toLowerCase(Locale.ROOT)), Messenger.p("scope", scope),
                Messenger.p("world", world.getName()), Messenger.p("x", cx), Messenger.p("z", cz));
    }

    /**
     * Ámbito superado ("chunk", "radius" o "world") o null si se puede crear la entidad.
     * <p>
     * Durante la población inicial no se aplica ningún límite. Así el evento de aparición nunca inicia escaneos
     * síncronos de chunks ni utiliza contadores incompletos. Una vez poblado, las consultas usan únicamente los
     * índices incrementales del rastreador.
     */
    private String exceeded(World world, Location location, EntityCategory category, EntityType type) {
        return exceeded(world, location, category, type, true);
    }

    private String exceeded(World world, Location location, EntityCategory category, EntityType type,
                            boolean checkLocalScopes) {
        EntityTracker tracker = plugin.tracker();
        if (!tracker.isRunning()) {
            return null;
        }
        // Fail-open durante la población inicial: no escanear chunks desde CreatureSpawnEvent.
        if (!tracker.isPopulated()) {
            return null;
        }
        UUID id = world.getUID();
        int cx = location.getBlockX() >> 4;
        int cz = location.getBlockZ() >> 4;
        long chunk = Chunks.key(cx, cz);

        if (checkLocalScopes) {
            Integer typeLimit = chunkType.get(type);
            Integer limit = typeLimit == null ? chunkCategory.get(category) : null;
            if (limit != null && tracker.chunkCategoryCount(id, chunk, category) >= limit) {
                return "chunk";
            }
            if (typeLimit != null && tracker.chunkTypeCount(id, chunk, type) >= typeLimit) {
                return "chunk";
            }
            Integer radiusTypeLimit = radiusType.get(type);
            Integer radiusLimit = radiusTypeLimit == null ? radiusCategory.get(category) : null;
            if ((radiusLimit != null || radiusTypeLimit != null) && radiusBlocks > 0) {
                double x = location.getX();
                double z = location.getZ();
                int count = radiusLimit != null
                        ? tracker.chunkCategoryCountWithinRadius(id, cx, cz, x, z, radiusBlocks, category)
                        : tracker.chunkTypeCountWithinRadius(id, cx, cz, x, z, radiusBlocks, type);
                if (count >= (radiusLimit != null ? radiusLimit : radiusTypeLimit)) {
                    return "radius";
                }
            }
        }
        WorldEntityLimitResolver.Resolved worldLimit = WorldEntityLimitResolver.resolve(
                worldOverrides.get(world.getName()), worldTypeOverrides.get(world.getName()), worldDefault,
                category, type);
        if (worldLimit != null) {
            int count = worldLimit.exactType()
                    ? tracker.worldTypeCount(id, type)
                    : tracker.worldCategoryCount(id, category);
            if (WorldEntityLimitResolver.exceeded(worldLimit, count)) {
                return "world";
            }
        }
        return null;
    }

    private boolean hasRadius(EntityCategory category, EntityType type) {
        return radiusBlocks > 0 && (radiusCategory.containsKey(category) || radiusType.containsKey(type));
    }

}
