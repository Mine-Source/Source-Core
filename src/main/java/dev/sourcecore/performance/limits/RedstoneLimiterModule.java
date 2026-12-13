package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.Platform;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockRedstoneEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Limita la frecuencia de activación de mecanismos de redstone con ventanas de observación por bloque y por
 * chunk. Solo reacciona a eventos (sin sondeo): pistones, dispensadores y mecanismos configurados.
 * En modo ALERT solo avisa; en modo LIMIT cancela las activaciones que exceden el umbral en la ventana.
 */
public final class RedstoneLimiterModule extends AbstractModule implements Listener {

    private record Key(UUID world, long pos) { }
    /** Cada mecanismo mantiene su propia ventana: materiales distintos no deben compartir umbrales. */
    private record CounterKey(Key location, Material material) { }
    private record RegionKey(String region, UUID world, long pos, Material material) { }

    private record Region(String id, String world, int minX, int minY, int minZ,
                          int maxX, int maxY, int maxZ, Map<Material, Limit> limits) {
        boolean contains(Block block) {
            return world.equals(block.getWorld().getName())
                    && block.getX() >= minX && block.getX() <= maxX
                    && block.getY() >= minY && block.getY() <= maxY
                    && block.getZ() >= minZ && block.getZ() <= maxZ;
        }
    }

    private static final class Counter {
        int windowStartTick;
        long count;
    }

    private static final int MAX_COUNTERS_PER_SCOPE = 65_536;

    private record Limit(int perBlock, int perChunk) {
    }

    private final Map<CounterKey, Counter> blocks = new HashMap<>();
    private final Map<CounterKey, Counter> chunks = new HashMap<>();
    private final Map<RegionKey, Counter> regionBlocks = new HashMap<>();
    private final Map<RegionKey, Counter> regionChunks = new HashMap<>();
    private final Map<Material, Limit> limits = new HashMap<>();
    private final Map<String, List<Region>> regionsByWorld = new HashMap<>();
    private final Set<Material> redstoneEventMaterials = new HashSet<>();
    private final Set<String> exemptWorlds = new HashSet<>();
    private final Set<Key> exemptBlocks = new HashSet<>();
    private final Set<Key> exemptChunks = new HashSet<>();
    private final Map<String, LongAdder> blocked = new ConcurrentHashMap<>();
    private final Map<String, LongAdder> blockedByRegion = new ConcurrentHashMap<>();
    private boolean limitMode;
    private long windowTicks = 20;
    private int pistonMaxMovedBlocks;
    private boolean counterCapacityWarned;

    public RedstoneLimiterModule(SourceCorePlugin plugin) {
        super(plugin, "redstone-limiter");
    }

    @Override
    protected void start() {
        loadConfig();
        listen(this);
        repeat(this::cleanup, 200L, 200L);
    }

    @Override
    protected void stop() {
        blocks.clear();
        chunks.clear();
        regionBlocks.clear();
        regionChunks.clear();
        blocked.clear();
        blockedByRegion.clear();
    }

    @Override
    public void reload() {
        loadConfig();
    }

    public Map<String, Long> blockedByMechanism() {
        Map<String, Long> out = new HashMap<>();
        blocked.forEach((key, value) -> out.put(key, value.sum()));
        return out;
    }

    public Map<String, Long> blockedByRegion() {
        Map<String, Long> out = new HashMap<>();
        blockedByRegion.forEach((key, value) -> out.put(key, value.sum()));
        return out;
    }

    private void loadConfig() {
        limits.clear();
        regionsByWorld.clear();
        blockedByRegion.clear();
        blocks.clear();
        chunks.clear();
        regionBlocks.clear();
        regionChunks.clear();
        redstoneEventMaterials.clear();
        exemptWorlds.clear();
        exemptBlocks.clear();
        exemptChunks.clear();
        // Restablece también los escalares: si se elimina la sección completa en YAML no debe
        // sobrevivir un modo LIMIT ni un límite de pistones de la configuración anterior.
        limitMode = false;
        windowTicks = 20L;
        pistonMaxMovedBlocks = 0;
        counterCapacityWarned = false;
        ConfigurationSection root = plugin.configs().get("limits.yml").getConfigurationSection("redstone-limiter");
        if (root == null) {
            return;
        }
        String configuredMode = root.getString("mode", "ALERT");
        if (!"ALERT".equalsIgnoreCase(configuredMode) && !"LIMIT".equalsIgnoreCase(configuredMode)) {
            plugin.getLogger().warning("limits.yml redstone-limiter: modo inválido '" + configuredMode + "'; se usa ALERT.");
        }
        limitMode = "LIMIT".equalsIgnoreCase(configuredMode);
        windowTicks = boundedInt(root, "window-ticks", 20, 5, 72_000);
        pistonMaxMovedBlocks = boundedInt(root, "piston-max-moved-blocks", 0, 0, 12);
        ConfigurationSection mechanisms = root.getConfigurationSection("mechanisms");
        if (mechanisms != null) {
            for (String name : mechanisms.getKeys(false)) {
                Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
                if (material == null || !material.isBlock() || material.isAir()) {
                    plugin.getLogger().warning("limits.yml redstone-limiter: material inválido o no limitable '" + name + "'");
                    continue;
                }
                int perBlock = boundedInt(mechanisms, name + ".per-block", 0, 0, 100_000);
                int perChunk = boundedInt(mechanisms, name + ".per-chunk", 0, 0, 1_000_000);
                if (perBlock == 0 && perChunk == 0) continue;
                limits.put(material, new Limit(perBlock, perChunk));
                if (material != Material.PISTON && material != Material.STICKY_PISTON
                        && material != Material.DISPENSER && material != Material.DROPPER) {
                    redstoneEventMaterials.add(material);
                }
            }
        }

        ConfigurationSection regionSection = root.getConfigurationSection("regions");
        if (regionSection != null) {
            int inspected = 0;
            for (String id : regionSection.getKeys(false)) {
                if (inspected++ >= 128) {
                    plugin.getLogger().warning("limits.yml redstone-limiter: se ignoran regiones después de 128.");
                    break;
                }
                ConfigurationSection section = regionSection.getConfigurationSection(id);
                if (section == null) continue;
                String world = section.getString("world", "").trim();
                ConfigurationSection bounds = section.getConfigurationSection("bounds");
                ConfigurationSection regionMechanisms = section.getConfigurationSection("mechanisms");
                if (id.isBlank() || id.length() > 64 || world.isEmpty() || world.length() > 128
                        || bounds == null || regionMechanisms == null
                        || !bounds.contains("min-x") || !bounds.contains("min-y") || !bounds.contains("min-z")
                        || !bounds.contains("max-x") || !bounds.contains("max-y") || !bounds.contains("max-z")) {
                    plugin.getLogger().warning("limits.yml redstone-limiter: región '" + id + "' incompleta o inválida (id/world/bounds/mechanisms).");
                    continue;
                }
                if (!validRegionBounds(bounds, id)) {
                    continue;
                }
                int minX = bounds.getInt("min-x");
                int minY = bounds.getInt("min-y");
                int minZ = bounds.getInt("min-z");
                int maxX = bounds.getInt("max-x");
                int maxY = bounds.getInt("max-y");
                int maxZ = bounds.getInt("max-z");
                Map<Material, Limit> regionLimits = new HashMap<>();
                for (String name : regionMechanisms.getKeys(false)) {
                    Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
                    if (material == null) {
                        plugin.getLogger().warning("limits.yml redstone-limiter: mecanismo inválido '" + name + "' en región " + id);
                        continue;
                    }
                    int perBlock = boundedInt(regionMechanisms, name + ".per-block", 0, 0, 100_000);
                    int perChunk = boundedInt(regionMechanisms, name + ".per-chunk", 0, 0, 1_000_000);
                    if (perBlock > 0 || perChunk > 0) regionLimits.put(material, new Limit(perBlock, perChunk));
                }
                // Una región recién creada puede no tener mecanismos aún; se conserva en YAML
                // y se omite del runtime hasta que el administrador añada el primer límite.
                if (regionLimits.isEmpty()) continue;
                regionsByWorld.computeIfAbsent(world, key -> new java.util.ArrayList<>()).add(new Region(id, world,
                        Math.min(minX, maxX), Math.min(minY, maxY), Math.min(minZ, maxZ),
                        Math.max(minX, maxX), Math.max(minY, maxY), Math.max(minZ, maxZ), regionLimits));
                for (Material material : regionLimits.keySet()) {
                    if (material != Material.PISTON && material != Material.STICKY_PISTON
                            && material != Material.DISPENSER && material != Material.DROPPER) {
                        redstoneEventMaterials.add(material);
                    }
                }
            }
        }
        exemptWorlds.addAll(root.getStringList("exempt-worlds"));
        for (String entry : root.getStringList("exempt-blocks")) {
            String[] parts = entry.split(",");
            if (parts.length == 4) {
                var world = org.bukkit.Bukkit.getWorld(parts[0].trim());
                if (world != null) {
                    try {
                        exemptBlocks.add(new Key(world.getUID(), Chunks.blockKey(Integer.parseInt(parts[1].trim()),
                                Integer.parseInt(parts[2].trim()), Integer.parseInt(parts[3].trim()))));
                    } catch (NumberFormatException ex) {
                        plugin.getLogger().warning("limits.yml exempt-blocks inválido: " + entry);
                    }
                }
            }
        }
        for (String entry : root.getStringList("exempt-chunks")) {
            String[] parts = entry.split(",");
            if (parts.length == 3) {
                var world = org.bukkit.Bukkit.getWorld(parts[0].trim());
                if (world != null) {
                    try {
                        exemptChunks.add(new Key(world.getUID(), Chunks.key(Integer.parseInt(parts[1].trim()),
                                Integer.parseInt(parts[2].trim()))));
                    } catch (NumberFormatException ex) {
                        plugin.getLogger().warning("limits.yml exempt-chunks inválido: " + entry);
                    }
                }
            }
        }
    }

    private boolean validRegionBounds(ConfigurationSection bounds, String id) {
        String[] keys = {"min-x", "min-y", "min-z", "max-x", "max-y", "max-z"};
        for (String key : keys) {
            Object raw = bounds.get(key);
            if (!(raw instanceof Number number)) {
                plugin.getLogger().warning("limits.yml redstone-limiter: región '" + id
                        + "' tiene bounds." + key + " no numérico; se ignora la región.");
                return false;
            }
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)
                    || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                plugin.getLogger().warning("limits.yml redstone-limiter: región '" + id
                        + "' tiene bounds." + key + " fuera del rango entero; se ignora la región.");
                return false;
            }
        }
        if (bounds.getInt("min-x") > bounds.getInt("max-x")
                || bounds.getInt("min-y") > bounds.getInt("max-y")
                || bounds.getInt("min-z") > bounds.getInt("max-z")) {
            plugin.getLogger().warning("limits.yml redstone-limiter: región '" + id
                    + "' tiene bounds invertidos (min debe ser <= max); se ignora la región.");
            return false;
        }
        return true;
    }

    private static int nowTicks() {
        return (int) Platform.currentTick();
    }

    /** Registra una activación global y en cada región 3D coincidente. */
    private boolean record(Block block) {
        Material material = block.getType();
        if (isExempt(block)) return false;
        UUID world = block.getWorld().getUID();
        long chunkKey = Chunks.keyOfBlock(block.getX(), block.getZ());
        Key blockKey = new Key(world, Chunks.blockKey(block.getX(), block.getY(), block.getZ()));
        Key chunk = new Key(world, chunkKey);
        CounterKey blockCounter = new CounterKey(blockKey, material);
        CounterKey chunkCounter = new CounterKey(chunk, material);

        int now = nowTicks();
        Limit global = limits.get(material);
        boolean over = false;
        String alertScope = null;
        if (global != null) {
            long blockCount = bump(blocks, blockCounter, now);
            long chunkCount = bump(chunks, chunkCounter, now);
            boolean globalOver = (global.perBlock() > 0 && blockCount > global.perBlock())
                    || (global.perChunk() > 0 && chunkCount > global.perChunk());
            if (globalOver) {
                over = true;
                boolean first = blockCount == Long.MAX_VALUE || chunkCount == Long.MAX_VALUE
                        || (global.perBlock() > 0 && blockCount == (long) global.perBlock() + 1L)
                        || (global.perChunk() > 0 && chunkCount == (long) global.perChunk() + 1L);
                if (first && alertScope == null) alertScope = "global";
            }
        }
        for (Region region : regionsByWorld.getOrDefault(block.getWorld().getName(), List.of())) {
            if (!region.contains(block)) continue;
            Limit regional = region.limits().get(material);
            if (regional == null) continue;
            RegionKey regionBlock = new RegionKey(region.id(), world, blockKey.pos(), material);
            RegionKey regionChunk = new RegionKey(region.id(), world, chunkKey, material);
            long blockCount = bump(regionBlocks, regionBlock, now);
            long chunkCount = bump(regionChunks, regionChunk, now);
            boolean regionalOver = (regional.perBlock() > 0 && blockCount > regional.perBlock())
                    || (regional.perChunk() > 0 && chunkCount > regional.perChunk());
            if (regionalOver) {
                over = true;
                if (limitMode) blockedByRegion.computeIfAbsent(region.id(), key -> new LongAdder()).increment();
                boolean first = blockCount == Long.MAX_VALUE || chunkCount == Long.MAX_VALUE
                        || (regional.perBlock() > 0 && blockCount == (long) regional.perBlock() + 1L)
                        || (regional.perChunk() > 0 && chunkCount == (long) regional.perChunk() + 1L);
                if (first && alertScope == null) alertScope = region.id();
            }
        }
        if (!over) return false;
        if (alertScope != null) raiseAlert(block, material, alertScope);
        if (limitMode) blocked.computeIfAbsent(material.name(), key -> new LongAdder()).increment();
        return limitMode;
    }

    private boolean isExempt(Block block) {
        if (exemptWorlds.contains(block.getWorld().getName())) return true;
        UUID world = block.getWorld().getUID();
        return exemptBlocks.contains(new Key(world, Chunks.blockKey(block.getX(), block.getY(), block.getZ())))
                || exemptChunks.contains(new Key(world, Chunks.keyOfBlock(block.getX(), block.getZ())));
    }

    private boolean tooManyPistonBlocks(Block piston, int movedBlocks) {
        if (isExempt(piston) || pistonMaxMovedBlocks <= 0 || movedBlocks <= pistonMaxMovedBlocks) return false;
        raiseAlert(piston, piston.getType(), "piston-moved-blocks");
        if (limitMode) {
            blocked.computeIfAbsent(piston.getType().name(), key -> new LongAdder()).increment();
        }
        return limitMode;
    }

    private void raiseAlert(Block block, Material material, String scope) {
        int cx = block.getX() >> 4;
        int cz = block.getZ() >> 4;
        String mechanism = material.name();
        plugin.alerts().raise("redstone:" + scope + ":" + mechanism + ":" + block.getWorld().getUID() + ":" + cx + ":" + cz,
                "redstone", Severity.WARNING,
                "/sourcecore chunks info " + block.getWorld().getName() + " " + cx + " " + cz, "alerts.redstone-limit",
                Messenger.p("mechanism", mechanism.toLowerCase(Locale.ROOT)), Messenger.p("world", block.getWorld().getName()),
                Messenger.p("x", block.getX()), Messenger.p("y", block.getY()), Messenger.p("z", block.getZ()),
                Messenger.p("mode", limitMode ? "LIMIT" : "ALERT"));
    }

    private <K> long bump(Map<K, Counter> map, K key, int now) {
        Counter counter = map.get(key);
        if (counter == null) {
            if (map.size() >= MAX_COUNTERS_PER_SCOPE) {
                if (!counterCapacityWarned) {
                    counterCapacityWarned = true;
                    plugin.getLogger().warning("RedstoneLimiter alcanzó " + MAX_COUNTERS_PER_SCOPE
                            + " contadores en un ámbito; las nuevas activaciones se tratarán como excedidas hasta liberar contadores antiguos.");
                }
                // Fallo seguro: en modo LIMIT bloquea nuevos mecanismos; en ALERT genera la alerta habitual.
                return Long.MAX_VALUE;
            }
            counter = new Counter();
            map.put(key, counter);
        }
        // La resta int es intencional: conserva el tiempo transcurrido aunque el contador de ticks
        // de Paper desborde de Integer.MAX_VALUE y vuelva a Integer.MIN_VALUE.
        int elapsed = now - counter.windowStartTick;
        if (elapsed < 0 || (long) elapsed >= windowTicks) {
            counter.windowStartTick = now;
            counter.count = 0;
        }
        return ++counter.count;
    }

    private int boundedInt(ConfigurationSection section, String path, int fallback, int min, int max) {
        Object raw = section.get(path);
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof Number number)) {
            plugin.getLogger().warning("limits.yml redstone-limiter: '" + path + "' debe ser numérico; se usa " + fallback + ".");
            return fallback;
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) {
            plugin.getLogger().warning("limits.yml redstone-limiter: '" + path + "' debe ser un entero; se usa " + fallback + ".");
            return fallback;
        }
        if (numeric < min || numeric > max) {
            plugin.getLogger().warning("limits.yml redstone-limiter: '" + path + "' fuera de rango; se limita a [" + min + ", " + max + "].");
            numeric = Math.max(min, Math.min(max, numeric));
        }
        return (int) numeric;
    }

    private void cleanup() {
        int now = nowTicks();
        for (Map<?, Counter> map : java.util.List.of(blocks, chunks, regionBlocks, regionChunks)) {
            Iterator<Counter> it = map.values().iterator();
            while (it.hasNext()) {
                int elapsed = now - it.next().windowStartTick;
                if (elapsed < 0 || (long) elapsed > windowTicks * 2) it.remove();
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent event) {
        if (tooManyPistonBlocks(event.getBlock(), event.getBlocks().size()) || record(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent event) {
        if (tooManyPistonBlocks(event.getBlock(), event.getBlocks().size()) || record(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (record(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRedstone(BlockRedstoneEvent event) {
        if (redstoneEventMaterials.isEmpty() || event.getNewCurrent() <= event.getOldCurrent()
                || !redstoneEventMaterials.contains(event.getBlock().getType())) {
            return;
        }
        if (record(event.getBlock())) {
            event.setNewCurrent(event.getOldCurrent());
        }
    }
}
