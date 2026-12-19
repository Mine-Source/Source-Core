package dev.sourcecore.performance.cleanup;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.util.Platform;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.EntityCategory;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Limpieza segura: el modo manual exige vista previa y confirmación; el modo automático es opt-in,
 * usa el mismo escaneo acotado y protecciones, y anuncia un countdown antes de ejecutar. La eliminación
 * se reparte en lotes por tick para no bloquear el servidor.
 */
public final class CleanupModule extends AbstractModule {

    /** Categorías de mobs que se pueden limpiar. */
    public static final List<EntityCategory> MOB_CATEGORIES = List.of(
            EntityCategory.HOSTILE, EntityCategory.ANIMAL, EntityCategory.WATER, EntityCategory.AMBIENT);

    /** Qué se va a limpiar y dónde (world == null: todos los mundos). */
    public static final class Selection {
        public UUID world;
        public boolean items = true;
        public final Set<EntityCategory> mobs = EnumSet.noneOf(EntityCategory.class);

        public Selection copy() {
            Selection copy = new Selection();
            copy.world = world;
            copy.items = items;
            copy.mobs.addAll(mobs);
            return copy;
        }
    }

    /** Resultado de la vista previa. */
    public record Preview(int items, int itemsProtected, Map<EntityCategory, Integer> mobs,
                          Map<EntityCategory, Integer> mobsProtected, List<UUID> candidateIds,
                          boolean exceedsSafeCandidateLimit) {
        public int totalToRemove() {
            int total = items;
            for (int n : mobs.values()) {
                total += n;
            }
            return total;
        }
    }

    private record Pending(Selection selection, long expiresAtNanos, List<UUID> candidateIds) {
    }

    private static final String CONSOLE = "console";
    private static final int MAX_PENDING_CONFIRMATIONS = 32;
    /** Límite poka-yoke para que una vista previa no retenga cientos de miles de UUID en memoria. */
    private static final int MAX_PREVIEW_CANDIDATES = 20_000;
    private static final int MAX_PREVIEW_SCANNED_ENTITIES = 100_000;
    /** Recursos valiosos protegidos también en instalaciones que conservan un performance.yml antiguo. */
    private static final Set<Material> SAFE_VALUABLE_ITEMS = Set.of(
            Material.DIAMOND, Material.EMERALD, Material.LAPIS_LAZULI, Material.REDSTONE, Material.COAL,
            Material.RAW_IRON, Material.RAW_GOLD, Material.RAW_COPPER, Material.IRON_INGOT, Material.GOLD_INGOT,
            Material.COPPER_INGOT, Material.ANCIENT_DEBRIS, Material.NETHERITE_INGOT, Material.NETHERITE_SCRAP,
            Material.QUARTZ, Material.AMETHYST_SHARD, Material.PRISMARINE_SHARD, Material.PRISMARINE_CRYSTALS,
            Material.ECHO_SHARD, Material.HEART_OF_THE_SEA, Material.NAUTILUS_SHELL, Material.SHULKER_SHELL,
            Material.NETHERITE_BLOCK, Material.DIAMOND_BLOCK, Material.EMERALD_BLOCK, Material.GOLD_BLOCK,
            Material.IRON_BLOCK, Material.COPPER_BLOCK, Material.COAL_BLOCK, Material.LAPIS_BLOCK,
            Material.REDSTONE_BLOCK, Material.QUARTZ_BLOCK, Material.RAW_IRON_BLOCK, Material.RAW_GOLD_BLOCK,
            Material.RAW_COPPER_BLOCK, Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE,
            Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE, Material.GOLD_ORE, Material.DEEPSLATE_GOLD_ORE,
            Material.IRON_ORE, Material.DEEPSLATE_IRON_ORE, Material.COPPER_ORE, Material.DEEPSLATE_COPPER_ORE,
            Material.LAPIS_ORE, Material.DEEPSLATE_LAPIS_ORE, Material.REDSTONE_ORE,
            Material.DEEPSLATE_REDSTONE_ORE, Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE,
            Material.NETHER_GOLD_ORE, Material.NETHER_QUARTZ_ORE, Material.GOLD_NUGGET, Material.IRON_NUGGET,
            Material.ELYTRA, Material.TOTEM_OF_UNDYING, Material.NETHER_STAR, Material.ENCHANTED_GOLDEN_APPLE,
            Material.GOLDEN_APPLE, Material.SHULKER_BOX, Material.BEACON, Material.CONDUIT,
            Material.DRAGON_EGG, Material.DRAGON_HEAD, Material.WITHER_SKELETON_SKULL,
            Material.TRIAL_KEY, Material.OMINOUS_TRIAL_KEY, Material.DISC_FRAGMENT_5);

    private final Map<String, Pending> pending = new HashMap<>();
    private BukkitTask running;
    private BukkitTask autoTask;
    private BukkitTask countdownTask;

    public CleanupModule(SourceCorePlugin plugin) {
        super(plugin, "cleanup");
    }

    @Override
    protected void start() {
        scheduleAutomaticCleanup();
    }

    @Override
    public void reload() {
        scheduleAutomaticCleanup();
    }

    @Override
    protected void stop() {
        pending.clear();
        cancelAutomaticTasks();
        if (running != null) {
            running.cancel();
            running = null;
        }
    }

    private void cancelAutomaticTasks() {
        if (autoTask != null) {
            cancelTask(autoTask);
            autoTask = null;
        }
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
    }

    /** Automatic cleanup is opt-in and always uses the same bounded preview and protection rules. */
    private void scheduleAutomaticCleanup() {
        cancelAutomaticTasks();
        if (!cfg().getBoolean("cleanup.auto.enabled", false)) return;
        long intervalMinutes = Math.max(1, Math.min(1440, cfg().getLong("cleanup.auto.interval-minutes", 30)));
        long intervalTicks = intervalMinutes * 60L * 20L;
        autoTask = repeat(this::beginAutomaticCleanupSafely, intervalTicks, intervalTicks);
    }

    private void beginAutomaticCleanupSafely() {
        try {
            beginAutomaticCleanup();
        } catch (RuntimeException failure) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "La limpieza automática no pudo preparar su vista previa; se reintentará en el siguiente intervalo.", failure);
        }
    }

    private void beginAutomaticCleanup() {
        if (!isActive() || running != null || countdownTask != null
                || !cfg().getBoolean("cleanup.auto.enabled", false)) return;
        Selection selection = new Selection();
        selection.items = cfg().getBoolean("cleanup.auto.items", true);
        for (String raw : cfg().getStringList("cleanup.auto.mobs")) {
            try {
                EntityCategory category = EntityCategory.valueOf(raw.toUpperCase(Locale.ROOT));
                if (category.limitable() && MOB_CATEGORIES.contains(category)) selection.mobs.add(category);
            } catch (IllegalArgumentException invalid) {
                plugin.getLogger().warning("performance.yml cleanup.auto.mobs contiene una categoría desconocida: " + raw);
            }
        }
        String worldName = java.util.Objects.toString(cfg().getString("cleanup.auto.world", ""), "").trim();
        if (!worldName.isEmpty()) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) {
                plugin.getLogger().warning("Limpieza automática omitida: el mundo configurado no está cargado: " + worldName);
                return;
            }
            selection.world = world.getUID();
        }
        if (!selection.items && selection.mobs.isEmpty()) return;
        Preview preview = preview(selection);
        if (preview.exceedsSafeCandidateLimit()) {
            plugin.getLogger().warning("Limpieza automática omitida: la vista previa alcanzó el límite poka-yoke.");
            return;
        }
        if (preview.totalToRemove() <= 0) return;
        int countdown = Math.max(0, Math.min(300, cfg().getInt("cleanup.auto.countdown-seconds", 30)));
        if (countdown == 0) {
            execute(Bukkit.getConsoleSender(), selection, preview.candidateIds());
            return;
        }
        int[] remaining = {countdown};
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            try {
                if (!isActive() || !cfg().getBoolean("cleanup.auto.enabled", false) || running != null) {
                    if (countdownTask != null) countdownTask.cancel();
                    countdownTask = null;
                    return;
                }
                int seconds = remaining[0];
                if (seconds == countdown || seconds == 10 || seconds == 5 || seconds == 3 || seconds == 2 || seconds == 1) {
                    broadcastAutomaticWarning(seconds, preview.totalToRemove());
                }
                if (seconds <= 0) {
                    BukkitTask task = countdownTask;
                    countdownTask = null;
                    if (task != null) task.cancel();
                    execute(Bukkit.getConsoleSender(), selection, preview.candidateIds());
                    return;
                }
                remaining[0]--;
            } catch (RuntimeException failure) {
                BukkitTask task = countdownTask;
                countdownTask = null;
                if (task != null) task.cancel();
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "La cuenta atrás de limpieza automática se interrumpió; no se ejecutará la limpieza.", failure);
            }
        }, 0L, 20L);
    }

    private void broadcastAutomaticWarning(int seconds, int candidates) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            var data = plugin.players().get(player.getUniqueId());
            if (data == null || data.notifications()) {
                plugin.messenger().sendRaw(player, "cleanup.auto-warning",
                        Messenger.p("seconds", seconds), Messenger.p("count", candidates));
            }
        }
        plugin.messenger().sendRaw(Bukkit.getConsoleSender(), "cleanup.auto-warning",
                Messenger.p("seconds", seconds), Messenger.p("count", candidates));
    }

    public boolean isRunning() {
        return running != null;
    }

    public Selection defaultSelection(boolean items, boolean mobs) {
        Selection selection = new Selection();
        selection.items = items;
        if (mobs) {
            selection.mobs.add(EntityCategory.HOSTILE);
        }
        return selection;
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get("performance.yml");
    }

    // ---- Protección ----

    /** Captura posiciones una vez por vista previa/lote; no crea una lista de jugadores por entidad. */
    private Map<UUID, List<Location>> playerLocations(List<World> worlds, double radius) {
        if (radius <= 0) {
            return Map.of();
        }
        Map<UUID, List<Location>> positions = new HashMap<>();
        for (World world : worlds) {
            List<Player> players = world.getPlayers();
            List<Location> worldPositions = new ArrayList<>(players.size());
            for (Player player : players) {
                worldPositions.add(player.getLocation());
            }
            positions.put(world.getUID(), List.copyOf(worldPositions));
        }
        return positions;
    }

    private boolean nearPlayer(Entity entity, double radius, Map<UUID, List<Location>> playerLocations) {
        if (radius <= 0) {
            return false;
        }
        List<Location> positions = playerLocations.get(entity.getWorld().getUID());
        if (positions == null || positions.isEmpty()) {
            return false;
        }
        double r2 = radius * radius;
        double x = Platform.x(entity);
        double y = Platform.y(entity);
        double z = Platform.z(entity);
        for (Location position : positions) {
            double dx = position.getX() - x;
            double dy = position.getY() - y;
            double dz = position.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= r2) {
                return true;
            }
        }
        return false;
    }

    private boolean protectedItem(Item item, Set<Material> excluded, int minAgeTicks) {
        ItemStack stack = item.getItemStack();
        return item.getTicksLived() < minAgeTicks
                || Platform.hasCustomName(item)
                || stack.hasItemMeta()
                // Una pila fuera del máximo puede contener unidades valiosas; jamás debe borrarse automáticamente.
                || stack.getAmount() > stack.getMaxStackSize()
                // Los objetos no apilables (armas, herramientas, armaduras, pociones, libros, etc.) se conservan.
                || stack.getMaxStackSize() == 1
                || !item.getPersistentDataContainer().getKeys().isEmpty()
                || !item.getScoreboardTags().isEmpty()
                || item.isPersistent()
                || item.isUnlimitedLifetime()
                || !Platform.itemWillAge(item)
                || !Platform.itemCanPlayerPickup(item)
                || !Platform.itemCanMobPickup(item)
                // Owner y cualquier pickup delay indican un estado especial gestionado por el juego/plugin.
                || item.getOwner() != null
                || item.getPickupDelay() > 0
                || excluded.contains(stack.getType());
    }

    private boolean protectedMob(LivingEntity mob, double nearRadius, Map<UUID, List<Location>> playerLocations) {
        if (mob instanceof Player || mob instanceof Boss || Platform.hasCustomName(mob)
                || (mob instanceof Ageable ageable && !ageable.isAdult())
                || mob.isLeashed() || !mob.getPassengers().isEmpty() || mob.isInsideVehicle()
                || !mob.getPersistentDataContainer().getKeys().isEmpty()
                || !mob.getScoreboardTags().isEmpty()
                || mob.isPersistent() || !mob.getRemoveWhenFarAway()) {
            return true;
        }
        if (mob instanceof Tameable tameable && tameable.isTamed()) {
            return true;
        }
        // Los zorros tienen dos jugadores de confianza, pero no implementan Tameable.
        if (mob instanceof Fox fox && (fox.getFirstTrustedPlayer() != null || fox.getSecondTrustedPlayer() != null)) {
            return true;
        }
        if (mob instanceof Animals animals && animals.isLoveMode()) {
            return true;
        }
        if (mob instanceof Mob) {
            EntityEquipment equipment = mob.getEquipment();
            if (equipment != null) {
                for (ItemStack stack : equipment.getArmorContents()) {
                    if (stack != null && !stack.getType().isAir()) {
                        return true;
                    }
                }
                if (!equipment.getItemInMainHand().getType().isAir() || !equipment.getItemInOffHand().getType().isAir()) {
                    return true;
                }
            }
        }
        return nearPlayer(mob, nearRadius, playerLocations);
    }

    private Set<Material> excludedItems() {
        Set<Material> excluded = new HashSet<>();
        if (cfg().getBoolean("cleanup.protect-valuable-items", true)) {
            excluded.addAll(SAFE_VALUABLE_ITEMS);
        }
        for (String name : cfg().getStringList("cleanup.exclude-items")) {
            Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
            if (material != null) {
                excluded.add(material);
            }
        }
        return excluded;
    }

    private List<World> worlds(Selection selection) {
        if (selection.world == null) {
            return new ArrayList<>(Bukkit.getWorlds());
        }
        World world = Bukkit.getWorld(selection.world);
        return world == null ? List.of() : List.of(world);
    }

    // ---- Vista previa y ejecución ----

    /** Recorre las entidades cargadas una sola vez; llamar solo bajo petición de un administrador. */
    public Preview preview(Selection selection) {
        Set<Material> excluded = excludedItems();
        int minAge = (int) Math.min(365L * 24 * 60 * 60 * 20,
                Math.max(0L, (long) cfg().getInt("cleanup.item-min-age-seconds", 60)) * 20L);
        double configuredNear = cfg().getDouble("cleanup.protect-near-players-radius", 32.0);
        double near = Double.isFinite(configuredNear) ? Math.max(0.0, Math.min(256.0, configuredNear)) : 32.0;
        int items = 0;
        int itemsProtected = 0;
        Map<EntityCategory, Integer> mobs = new EnumMap<>(EntityCategory.class);
        Map<EntityCategory, Integer> mobsProtected = new EnumMap<>(EntityCategory.class);
        List<UUID> candidateIds = new ArrayList<>();
        boolean exceedsSafeLimit = false;
        int scannedEntities = 0;
        List<World> selectedWorlds = worlds(selection);
        Map<UUID, List<Location>> playerPositions = playerLocations(selectedWorlds, near);
        // Una sola pasada por mundo: evita construir y recorrer dos colecciones filtradas
        // (Items y LivingEntities) sobre la misma población de entidades.
        if (selection.items || !selection.mobs.isEmpty()) {
            worldLoop:
            for (World world : selectedWorlds) {
                for (Entity entity : world.getEntities()) {
                    if (++scannedEntities > MAX_PREVIEW_SCANNED_ENTITIES) {
                        exceedsSafeLimit = true;
                        break worldLoop;
                    }
                    if (selection.items && entity instanceof Item item) {
                        if (protectedItem(item, excluded, minAge) || nearPlayer(item, near, playerPositions)) {
                            itemsProtected++;
                        } else {
                            items++;
                            if (candidateIds.size() < MAX_PREVIEW_CANDIDATES) {
                                candidateIds.add(item.getUniqueId());
                            } else {
                                exceedsSafeLimit = true;
                                break worldLoop;
                            }
                        }
                    } else if (!selection.mobs.isEmpty() && entity instanceof LivingEntity mob) {
                        EntityCategory category = EntityCategory.of(mob);
                        if (!selection.mobs.contains(category)) {
                            continue;
                        }
                        if (protectedMob(mob, near, playerPositions)) {
                            mobsProtected.merge(category, 1, Integer::sum);
                        } else {
                            mobs.merge(category, 1, Integer::sum);
                            if (candidateIds.size() < MAX_PREVIEW_CANDIDATES) {
                                candidateIds.add(mob.getUniqueId());
                            } else {
                                exceedsSafeLimit = true;
                                break worldLoop;
                            }
                        }
                    }
                }
            }
        }
        return new Preview(items, itemsProtected, mobs, mobsProtected, List.copyOf(candidateIds), exceedsSafeLimit);
    }

    /** Muestra la vista previa en el chat. */
    public void sendPreview(CommandSender sender, Selection selection) {
        sendPreview(sender, selection, preview(selection));
    }

    private void sendPreview(CommandSender sender, Selection selection, Preview preview) {
        Messenger m = plugin.messenger();
        m.sendRaw(sender, "cleanup.preview-header");
        if (selection.items) {
            m.sendRaw(sender, "cleanup.preview-items", Messenger.p("count", preview.items()),
                    Messenger.p("protected", preview.itemsProtected()));
        }
        for (EntityCategory category : selection.mobs) {
            m.sendRaw(sender, "cleanup.preview-mobs", Messenger.p("category", category.name().toLowerCase(Locale.ROOT)),
                    Messenger.p("count", preview.mobs().getOrDefault(category, 0)),
                    Messenger.p("protected", preview.mobsProtected().getOrDefault(category, 0)));
        }
        m.sendRaw(sender, "cleanup.preview-total", Messenger.p("count", preview.totalToRemove()));
        if (preview.exceedsSafeCandidateLimit()) {
            m.error(sender, "cleanup.preview-limit", Messenger.p("limit", MAX_PREVIEW_CANDIDATES),
                    Messenger.p("scanned", MAX_PREVIEW_SCANNED_ENTITIES));
        }
    }

    private static String keyOf(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId().toString() : CONSOLE;
    }

    /** Guarda la selección pendiente de confirmación explícita. */
    public void request(CommandSender sender, Selection selection) {
        String key = keyOf(sender);
        // Cualquier solicitud nueva invalida la confirmación anterior, incluso si esta vista previa
        // se rechaza por superar el límite seguro. Nunca se debe confirmar accidentalmente una selección vieja.
        pending.remove(key);
        long now = System.nanoTime();
        pending.entrySet().removeIf(entry -> entry.getValue().expiresAtNanos() - now <= 0L);
        Preview preview = preview(selection);
        sendPreview(sender, selection, preview);
        if (preview.exceedsSafeCandidateLimit()) {
            return;
        }
        if (!pending.containsKey(key) && pending.size() >= MAX_PENDING_CONFIRMATIONS) {
            var iterator = pending.keySet().iterator();
            if (iterator.hasNext()) {
                pending.remove(iterator.next());
            }
        }
        long timeoutSeconds = Math.max(10, Math.min(600, cfg().getInt("cleanup.confirm-timeout-seconds", 60)));
        long timeoutNanos = java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds);
        // El tiempo de confirmación empieza después de terminar el escaneo, no antes.
        pending.put(key, new Pending(selection.copy(), System.nanoTime() + timeoutNanos, preview.candidateIds()));
        plugin.messenger().sendRaw(sender, "cleanup.pending", Messenger.p("seconds", timeoutSeconds));
    }

    public Selection pendingSelection(CommandSender sender) {
        String key = keyOf(sender);
        Pending p = pending.get(key);
        if (p != null && p.expiresAtNanos() - System.nanoTime() <= 0L) {
            pending.remove(key);
            return null;
        }
        return p == null ? null : p.selection().copy();
    }

    /** Confirma y ejecuta la limpieza pendiente del remitente. */
    public void confirm(CommandSender sender) {
        Pending p = pending.remove(keyOf(sender));
        if (p == null) {
            plugin.messenger().error(sender, "cleanup.none-pending");
            return;
        }
        if (p.expiresAtNanos() - System.nanoTime() <= 0L) {
            plugin.messenger().error(sender, "cleanup.expired");
            return;
        }
        execute(sender, p.selection(), p.candidateIds());
    }

    static boolean matchesWorld(UUID selectedWorld, UUID entityWorldId) {
        return selectedWorld == null || selectedWorld.equals(entityWorldId);
    }

    private boolean selectedNow(Entity entity, Selection selection) {
        if (!matchesWorld(selection.world, entity.getWorld().getUID())) {
            return false;
        }
        if (entity instanceof Item) {
            return selection.items;
        }
        return entity instanceof LivingEntity living
                && selection.mobs.contains(EntityCategory.of(living));
    }

    /** Ejecuta exclusivamente los UUID incluidos en la vista previa confirmada. */
    /** Ejecuta únicamente la lista de candidatos que una interfaz ya mostró y confirmó explícitamente. */
    public void execute(CommandSender sender, Selection selection, List<UUID> candidateIds) {
        if (running != null) {
            plugin.messenger().error(sender, "cleanup.busy");
            return;
        }
        if (candidateIds.size() > MAX_PREVIEW_CANDIDATES) {
            plugin.messenger().error(sender, "cleanup.too-many", Messenger.p("limit", MAX_PREVIEW_CANDIDATES));
            return;
        }
        Set<Material> excluded = excludedItems();
        int minAge = (int) Math.min(365L * 24 * 60 * 60 * 20,
                Math.max(0L, (long) cfg().getInt("cleanup.item-min-age-seconds", 60)) * 20L);
        double configuredNear = cfg().getDouble("cleanup.protect-near-players-radius", 32.0);
        double near = Double.isFinite(configuredNear) ? Math.max(0.0, Math.min(256.0, configuredNear)) : 32.0;
        int configuredBatch = Math.max(10, Math.min(2_000, cfg().getInt("cleanup.batch-size", 200)));
        int batch = plugin.performanceBudget().scaleWork(configuredBatch, 10);

        List<Entity> candidates = new ArrayList<>(candidateIds.size());
        for (UUID id : candidateIds) {
            Entity entity = Bukkit.getEntity(id);
            if (entity == null || !selectedNow(entity, selection)) {
                continue;
            }
            candidates.add(entity);
        }
        if (candidates.isEmpty()) {
            plugin.messenger().send(sender, "cleanup.nothing");
            return;
        }
        plugin.messenger().send(sender, "cleanup.running", Messenger.p("count", candidates.size()));
        final String senderName = sender.getName();
        final UUID senderId = sender instanceof Player player ? player.getUniqueId() : null;
        final int[] removed = {0, 0};
        final int[] index = {0};
        running = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            try {
                int processed = 0;
                // La tarea corre en el hilo principal: esta instantánea es válida para todo el lote.
                Map<UUID, List<Location>> playerPositions = playerLocations(worlds(selection), near);
                while (index[0] < candidates.size() && processed < batch) {
                    Entity entity = candidates.get(index[0]++);
                    processed++;
                    if (!entity.isValid()) {
                        continue;
                    }
                    // Se revalida justo antes de eliminar: el estado pudo cambiar desde la vista previa.
                    boolean safe = selectedNow(entity, selection) && (entity instanceof Item item
                            ? !protectedItem(item, excluded, minAge) && !nearPlayer(item, near, playerPositions)
                            : entity instanceof LivingEntity mob && !protectedMob(mob, near, playerPositions));
                    if (safe) {
                        entity.remove();
                        removed[entity instanceof Item ? 0 : 1]++;
                    }
                }
                if (index[0] >= candidates.size()) {
                    finish(senderId, senderName, removed[0], removed[1]);
                }
            } catch (RuntimeException ex) {
                BukkitTask failedTask = running;
                running = null;
                if (failedTask != null) {
                    failedTask.cancel();
                }
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "La limpieza segura se interrumpió; no se continuará eliminando entidades.", ex);
                CommandSender target = senderId == null ? Bukkit.getConsoleSender() : Bukkit.getPlayer(senderId);
                if (target != null) {
                    plugin.messenger().error(target, "errors.internal");
                }
            }
        }, 1L, 1L);
    }

    private void finish(UUID senderId, String senderName, int items, int mobs) {
        if (running != null) {
            running.cancel();
            running = null;
        }
        CommandSender target = senderId == null ? Bukkit.getConsoleSender() : Bukkit.getPlayer(senderId);
        if (target != null) {
            plugin.messenger().ok(target, "cleanup.done", Messenger.p("items", items), Messenger.p("mobs", mobs));
        }
        String text = senderName + ": items=" + items + ", mobs=" + mobs;
        if (plugin.audit() != null) {
            plugin.audit().record(senderId, senderName, "cleanup.execute", "world-entities", "SUCCESS", text);
        }
        plugin.getLogger().info("Limpieza segura ejecutada por " + text);
        if (!plugin.database().isClosed()) {
            plugin.alertRepository().insert(System.currentTimeMillis(), "cleanup", "INFO", "cleanup " + text)
                    .exceptionally(ex -> null);
        }
    }
}
