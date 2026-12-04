package dev.sourcecore.performance;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.EntityCategory;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Seguimiento incremental de entidades basado en eventos de Paper (añadir/quitar del mundo).
 * No escanea el servidor de forma repetida: al activarse solo reparte el recuento inicial
 * en lotes pequeños por tick. La atribución a chunks de entidades móviles es aproximada
 * (se atribuyen al chunk donde entraron al mundo); los totales son exactos.
 */
public final class EntityTracker implements Listener {

    public record Hotspot(UUID worldId, String worldName, int chunkX, int chunkZ, int total,
                          EntityCategory dominant, int dominantCount) {
    }

    private record Tracked(UUID world, long chunk, EntityCategory category, EntityType type) {
    }

    private static final class ChunkStats {
        final int[] categories = new int[EntityCategory.values().length];
        final Map<EntityType, Integer> types = new HashMap<>();
        int total;
    }

    private static final int BATCH_CHUNKS_PER_TICK = 8;

    private final SourceCorePlugin plugin;
    private final Map<UUID, Tracked> tracked = new HashMap<>();
    private final Map<UUID, Map<Long, ChunkStats>> stats = new HashMap<>();
    private final Map<UUID, Map<Long, Set<UUID>>> itemIndex = new HashMap<>();
    private final Map<UUID, int[]> worldCats = new HashMap<>();
    private int users;
    private BukkitTask populateTask;

    public EntityTracker(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    /** Un módulo solicita el seguimiento. El primero lo activa. */
    public synchronized void acquire() {
        users++;
        if (users == 1) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
            startPopulation();
        }
    }

    /** El último módulo en liberarlo detiene el seguimiento y libera toda la memoria. */
    public synchronized void release() {
        users = Math.max(0, users - 1);
        if (users == 0) {
            HandlerList.unregisterAll(this);
            if (populateTask != null) {
                populateTask.cancel();
                populateTask = null;
            }
            tracked.clear();
            stats.clear();
            itemIndex.clear();
            worldCats.clear();
        }
    }

    public synchronized boolean isRunning() {
        return users > 0;
    }

    private void startPopulation() {
        Deque<Chunk> queue = new ArrayDeque<>();
        for (World world : Bukkit.getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                queue.add(chunk);
            }
        }
        populateTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (int i = 0; i < BATCH_CHUNKS_PER_TICK && !queue.isEmpty(); i++) {
                Chunk chunk = queue.poll();
                if (chunk != null && chunk.isLoaded()) {
                    for (Entity entity : chunk.getEntities()) {
                        track(entity);
                    }
                }
            }
            if (queue.isEmpty()) {
                synchronized (EntityTracker.this) {
                    if (populateTask != null) {
                        populateTask.cancel();
                        populateTask = null;
                    }
                }
            }
        }, 1L, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdd(EntityAddToWorldEvent event) {
        track(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveFromWorldEvent event) {
        untrack(event.getEntity().getUniqueId());
    }

    private synchronized void track(Entity entity) {
        if (entity instanceof Player || tracked.containsKey(entity.getUniqueId())) {
            return;
        }
        Location loc = entity.getLocation();
        UUID world = entity.getWorld().getUID();
        long chunk = Chunks.key(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
        EntityCategory category = EntityCategory.of(entity);
        EntityType type = entity.getType();
        tracked.put(entity.getUniqueId(), new Tracked(world, chunk, category, type));
        ChunkStats cs = stats.computeIfAbsent(world, k -> new HashMap<>()).computeIfAbsent(chunk, k -> new ChunkStats());
        cs.categories[category.ordinal()]++;
        cs.types.merge(type, 1, Integer::sum);
        cs.total++;
        worldCats.computeIfAbsent(world, k -> new int[EntityCategory.values().length])[category.ordinal()]++;
        if (entity instanceof Item) {
            itemIndex.computeIfAbsent(world, k -> new HashMap<>())
                    .computeIfAbsent(chunk, k -> new HashSet<>()).add(entity.getUniqueId());
        }
    }

    private synchronized void untrack(UUID id) {
        Tracked t = tracked.remove(id);
        if (t == null) {
            return;
        }
        int[] cats = worldCats.get(t.world());
        if (cats != null && cats[t.category().ordinal()] > 0) {
            cats[t.category().ordinal()]--;
        }
        Map<Long, ChunkStats> worldStats = stats.get(t.world());
        if (worldStats != null) {
            ChunkStats cs = worldStats.get(t.chunk());
            if (cs != null) {
                cs.categories[t.category().ordinal()]--;
                cs.types.computeIfPresent(t.type(), (k, v) -> v <= 1 ? null : v - 1);
                cs.total--;
                if (cs.total <= 0) {
                    worldStats.remove(t.chunk());
                }
            }
            if (worldStats.isEmpty()) {
                stats.remove(t.world());
            }
        }
        if (t.category() == EntityCategory.ITEM) {
            Map<Long, Set<UUID>> worldItems = itemIndex.get(t.world());
            if (worldItems != null) {
                Set<UUID> set = worldItems.get(t.chunk());
                if (set != null) {
                    set.remove(id);
                    if (set.isEmpty()) {
                        worldItems.remove(t.chunk());
                    }
                }
                if (worldItems.isEmpty()) {
                    itemIndex.remove(t.world());
                }
            }
        }
    }

    // ---- Consultas (devuelven copias) ----

    public synchronized int totalTracked() {
        return tracked.size();
    }

    public synchronized Map<EntityCategory, Integer> categoryTotals(UUID world) {
        Map<EntityCategory, Integer> out = new EnumMap<>(EntityCategory.class);
        for (Map.Entry<UUID, int[]> entry : worldCats.entrySet()) {
            if (world != null && !entry.getKey().equals(world)) {
                continue;
            }
            for (EntityCategory category : EntityCategory.values()) {
                int n = entry.getValue()[category.ordinal()];
                if (n > 0) {
                    out.merge(category, n, Integer::sum);
                }
            }
        }
        return out;
    }

    /** Entidades de una categoría en un mundo (contador incremental, O(1)). */
    public synchronized int worldCategoryCount(UUID world, EntityCategory category) {
        int[] cats = worldCats.get(world);
        return cats == null ? 0 : cats[category.ordinal()];
    }

    /** Entidades de un tipo en un chunk. */
    public synchronized int chunkTypeCount(UUID world, long chunkKey, EntityType type) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        ChunkStats cs = worldStats == null ? null : worldStats.get(chunkKey);
        return cs == null ? 0 : cs.types.getOrDefault(type, 0);
    }

    /** Entidades de una categoría en un chunk. */
    public synchronized int chunkCategoryCount(UUID world, long chunkKey, EntityCategory category) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        ChunkStats cs = worldStats == null ? null : worldStats.get(chunkKey);
        return cs == null ? 0 : cs.categories[category.ordinal()];
    }

    public synchronized Map<EntityType, Integer> typeTotals(UUID world) {
        Map<EntityType, Integer> out = new HashMap<>();
        for (Map.Entry<UUID, Map<Long, ChunkStats>> w : stats.entrySet()) {
            if (world != null && !w.getKey().equals(world)) {
                continue;
            }
            for (ChunkStats cs : w.getValue().values()) {
                cs.types.forEach((type, n) -> out.merge(type, n, Integer::sum));
            }
        }
        return out;
    }

    public synchronized int worldTotal(UUID world) {
        int total = 0;
        Map<Long, ChunkStats> worldStats = stats.get(world);
        if (worldStats != null) {
            for (ChunkStats cs : worldStats.values()) {
                total += cs.total;
            }
        }
        return total;
    }

    public synchronized int chunkTotal(UUID world, long chunkKey) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        ChunkStats cs = worldStats == null ? null : worldStats.get(chunkKey);
        return cs == null ? 0 : cs.total;
    }

    public synchronized Map<EntityCategory, Integer> chunkCategories(UUID world, long chunkKey) {
        Map<EntityCategory, Integer> out = new EnumMap<>(EntityCategory.class);
        Map<Long, ChunkStats> worldStats = stats.get(world);
        ChunkStats cs = worldStats == null ? null : worldStats.get(chunkKey);
        if (cs != null) {
            for (EntityCategory category : EntityCategory.values()) {
                int n = cs.categories[category.ordinal()];
                if (n > 0) {
                    out.put(category, n);
                }
            }
        }
        return out;
    }

    public synchronized int trackedChunks(UUID world) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        return worldStats == null ? 0 : worldStats.size();
    }

    /** Chunks con más entidades que {@code minEntities}, ordenados de mayor a menor. */
    public synchronized List<Hotspot> hotspots(int minEntities, int limit) {
        List<Hotspot> list = new ArrayList<>();
        for (Map.Entry<UUID, Map<Long, ChunkStats>> w : stats.entrySet()) {
            World world = Bukkit.getWorld(w.getKey());
            if (world == null) {
                continue;
            }
            for (Map.Entry<Long, ChunkStats> c : w.getValue().entrySet()) {
                ChunkStats cs = c.getValue();
                if (cs.total < minEntities) {
                    continue;
                }
                EntityCategory dominant = EntityCategory.OTHER;
                int best = -1;
                for (EntityCategory category : EntityCategory.values()) {
                    int n = cs.categories[category.ordinal()];
                    if (n > best) {
                        best = n;
                        dominant = category;
                    }
                }
                list.add(new Hotspot(w.getKey(), world.getName(), Chunks.x(c.getKey()), Chunks.z(c.getKey()),
                        cs.total, dominant, best));
            }
        }
        list.sort(Comparator.comparingInt(Hotspot::total).reversed());
        return list.size() > limit ? new ArrayList<>(list.subList(0, limit)) : list;
    }

    /** Entidades Item vivas dentro de {@code radius} bloques, buscadas solo en los chunks cercanos. */
    public synchronized List<Item> itemsNear(Location location, double radius) {
        List<Item> out = new ArrayList<>();
        World world = location.getWorld();
        if (world == null) {
            return out;
        }
        Map<Long, Set<UUID>> worldItems = itemIndex.get(world.getUID());
        if (worldItems == null) {
            return out;
        }
        int minX = (int) Math.floor((location.getX() - radius)) >> 4;
        int maxX = (int) Math.floor((location.getX() + radius)) >> 4;
        int minZ = (int) Math.floor((location.getZ() - radius)) >> 4;
        int maxZ = (int) Math.floor((location.getZ() + radius)) >> 4;
        double r2 = radius * radius;
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                Set<UUID> ids = worldItems.get(Chunks.key(cx, cz));
                if (ids == null) {
                    continue;
                }
                for (UUID id : ids) {
                    Entity entity = Bukkit.getEntity(id);
                    if (entity instanceof Item item && item.isValid()
                            && item.getWorld().equals(world)
                            && item.getLocation().distanceSquared(location) <= r2) {
                        out.add(item);
                    }
                }
            }
        }
        return out;
    }
}
