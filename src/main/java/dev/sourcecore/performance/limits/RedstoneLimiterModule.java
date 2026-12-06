package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import dev.sourcecore.util.Chunks;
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

    private record Key(UUID world, long pos) {
    }

    private static final class Counter {
        long windowStart;
        int count;
    }

    private record Limit(int perBlock, int perChunk) {
    }

    private final Map<Key, Counter> blocks = new HashMap<>();
    private final Map<Key, Counter> chunks = new HashMap<>();
    private final Map<Material, Limit> limits = new HashMap<>();
    private final Set<Material> redstoneEventMaterials = new HashSet<>();
    private final Set<String> exemptWorlds = new HashSet<>();
    private final Set<Key> exemptBlocks = new HashSet<>();
    private final Set<Key> exemptChunks = new HashSet<>();
    private final Map<String, LongAdder> blocked = new ConcurrentHashMap<>();
    private boolean limitMode;
    private long windowTicks = 20;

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
        blocked.clear();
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

    private void loadConfig() {
        limits.clear();
        redstoneEventMaterials.clear();
        exemptWorlds.clear();
        exemptBlocks.clear();
        exemptChunks.clear();
        ConfigurationSection root = plugin.configs().get("limits.yml").getConfigurationSection("redstone-limiter");
        if (root == null) {
            return;
        }
        limitMode = "LIMIT".equalsIgnoreCase(root.getString("mode", "ALERT"));
        windowTicks = Math.max(5, root.getInt("window-ticks", 20));
        ConfigurationSection mechanisms = root.getConfigurationSection("mechanisms");
        if (mechanisms != null) {
            for (String name : mechanisms.getKeys(false)) {
                Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
                if (material == null) {
                    plugin.getLogger().warning("limits.yml redstone-limiter: material desconocido '" + name + "'");
                    continue;
                }
                limits.put(material, new Limit(Math.max(0, mechanisms.getInt(name + ".per-block", 0)),
                        Math.max(0, mechanisms.getInt(name + ".per-chunk", 0))));
                if (material != Material.PISTON && material != Material.STICKY_PISTON
                        && material != Material.DISPENSER && material != Material.DROPPER) {
                    redstoneEventMaterials.add(material);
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

    private static long nowTicks() {
        return System.currentTimeMillis() / 50L;
    }

    /** Registra una activación; devuelve true si debe cancelarse (solo en modo LIMIT). */
    private boolean record(Block block) {
        Limit limit = limits.get(block.getType());
        if (limit == null || exemptWorlds.contains(block.getWorld().getName())) {
            return false;
        }
        UUID world = block.getWorld().getUID();
        long chunkKey = Chunks.keyOfBlock(block.getX(), block.getZ());
        Key blockKey = new Key(world, Chunks.blockKey(block.getX(), block.getY(), block.getZ()));
        Key chunk = new Key(world, chunkKey);
        if (exemptBlocks.contains(blockKey) || exemptChunks.contains(chunk)) {
            return false;
        }
        long now = nowTicks();
        int blockCount = bump(blocks, blockKey, now);
        int chunkCount = bump(chunks, chunk, now);
        boolean over = (limit.perBlock() > 0 && blockCount > limit.perBlock())
                || (limit.perChunk() > 0 && chunkCount > limit.perChunk());
        if (!over) {
            return false;
        }
        String mechanism = block.getType().name();
        // Solo se cuenta/avisa en la primera superación de cada ventana para no inundar al staff.
        boolean first = (limit.perBlock() > 0 && blockCount == limit.perBlock() + 1)
                || (limit.perChunk() > 0 && chunkCount == limit.perChunk() + 1);
        if (limitMode) {
            blocked.computeIfAbsent(mechanism, key -> new LongAdder()).increment();
        }
        if (first) {
            int cx = block.getX() >> 4;
            int cz = block.getZ() >> 4;
            plugin.alerts().raise("redstone:" + mechanism + ":" + world + ":" + cx + ":" + cz, "redstone", Severity.WARNING,
                    "/sourcecore chunks info " + block.getWorld().getName() + " " + cx + " " + cz, "alerts.redstone-limit",
                    Messenger.p("mechanism", mechanism.toLowerCase(Locale.ROOT)), Messenger.p("world", block.getWorld().getName()),
                    Messenger.p("x", block.getX()), Messenger.p("y", block.getY()), Messenger.p("z", block.getZ()),
                    Messenger.p("mode", limitMode ? "LIMIT" : "ALERT"));
        }
        return limitMode;
    }

    private int bump(Map<Key, Counter> map, Key key, long now) {
        Counter counter = map.computeIfAbsent(key, k -> new Counter());
        if (now - counter.windowStart >= windowTicks) {
            counter.windowStart = now;
            counter.count = 0;
        }
        return ++counter.count;
    }

    private void cleanup() {
        long now = nowTicks();
        for (Map<Key, Counter> map : java.util.List.of(blocks, chunks)) {
            Iterator<Counter> it = map.values().iterator();
            while (it.hasNext()) {
                if (now - it.next().windowStart > windowTicks * 2) {
                    it.remove();
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent event) {
        if (record(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent event) {
        if (record(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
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
