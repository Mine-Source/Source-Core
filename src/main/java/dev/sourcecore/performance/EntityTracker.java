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
import org.bukkit.event.entity.EntityTeleportEvent;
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
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Seguimiento incremental de entidades basado en eventos de Paper (añadir/quitar del mundo y teletransporte).
 * <p>
 * El cambio de chunk de las entidades que se mueven se reconcilia en lotes por tick (cola circular, sin escanear
 * todo el servidor ni cargar chunks). El objetivo es completar una vuelta en {@code analyzer.tracker-cycle-ticks},
 * pero el trabajo de cada tick tiene un presupuesto de tiempo ({@code analyzer.tracker-budget-micros}): si el
 * servidor tiene tantas entidades que no cabe, la vuelta real se alarga en lugar de saturar el tick
 * ({@link #effectiveCycleTicks()} lo indica).
 * <p>
 * Al activarse hay una <b>población inicial</b> de las entidades ya cargadas, repartida en ticks con presupuesto de
 * tiempo que cuenta también las entidades dentro de cada chunk. Hasta que termina, los datos están incompletos:
 * {@link #isPopulated()} y {@link #populationProgress()} lo indican, y {@link #ensureChunk} permite obtener datos
 * exactos de un chunk concreto sin esperar al resto.
 */
public final class EntityTracker implements Listener {

    public record Hotspot(UUID worldId, String worldName, int chunkX, int chunkZ, int total,
                          EntityCategory dominant, int dominantCount) {
    }

    private static final class Tracked {
        final UUID id;
        final UUID world;
        final long chunk;
        final EntityCategory category;
        final EntityType type;
        final boolean item;
        boolean dead;

        Tracked(UUID id, UUID world, long chunk, EntityCategory category, EntityType type, boolean item) {
            this.id = id;
            this.world = world;
            this.chunk = chunk;
            this.category = category;
            this.type = type;
            this.item = item;
        }
    }

    private static final class ChunkStats {
        final int[] categories = new int[EntityCategory.values().length];
        final Map<EntityType, Integer> types = new HashMap<>();
        int total;
    }

    private static final int MIN_SYNC_BATCH = 50;
    /** Tope absoluto de entidades revisadas por tick aunque el presupuesto de tiempo lo permitiera. */
    private static final int SYNC_HARD_CAP = 20_000;
    /** Presupuesto máximo de candidatos por búsqueda de objetos; evita costes cuadráticos en chunks densos. */
    private static final int ITEM_SEARCH_CANDIDATE_CAP = 128;

    private final SourceCorePlugin plugin;
    private final Map<UUID, Tracked> tracked = new HashMap<>();
    private final Map<UUID, Map<Long, ChunkStats>> stats = new HashMap<>();
    private final Map<UUID, Map<Long, Set<UUID>>> itemIndex = new HashMap<>();
    private final Map<UUID, int[]> worldCats = new HashMap<>();
    private final Map<UUID, Map<EntityType, Integer>> worldTypes = new HashMap<>();
    private final Deque<Tracked> ring = new ArrayDeque<>();
    private int users;
    private BukkitTask populateTask;
    private BukkitTask syncTask;
    /** Población inicial terminada: los contadores de todos los chunks ya cargados al activarse están completos. */
    private boolean populated;
    private volatile double progress;
    private long populationStartedNanos;
    /** Chunks cuya población se ha resuelto bajo demanda mientras la inicial seguía en curso (por mundo). */
    private final Map<UUID, Set<Long>> ensured = new HashMap<>();
    private double averagePerTick;
    /** Evita repetir el aviso de ciclo excedido mientras siga excedido. */
    private boolean lagWarned;
    private boolean populationFailureLogged;
    private boolean syncFailureLogged;
    /** Rota el chunk inicial de las búsquedas limitadas para que un chunk denso no monopolice los 128 candidatos. */
    private int itemSearchChunkCursor;

    public EntityTracker(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    /** Un módulo solicita el seguimiento. El primero lo activa. */
    public synchronized void acquire() {
        users++;
        if (users == 1) {
            populated = false;
            progress = 0.0;
            averagePerTick = 0.0;
            ensured.clear();
            lagWarned = false;
            populationFailureLogged = false;
            syncFailureLogged = false;
            Bukkit.getPluginManager().registerEvents(this, plugin);
            startPopulation();
            syncTask = Bukkit.getScheduler().runTaskTimer(plugin, this::syncBatchSafely, 2L, 1L);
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
            if (syncTask != null) {
                syncTask.cancel();
                syncTask = null;
            }
            populated = false;
            progress = 0.0;
            ensured.clear();
            ring.clear();
            tracked.clear();
            stats.clear();
            itemIndex.clear();
            worldCats.clear();
            worldTypes.clear();
            itemSearchChunkCursor = 0;
        }
    }

    public synchronized boolean isRunning() {
        return users > 0;
    }

    /** ¿Ha terminado la población inicial? Mientras sea false, los contadores pueden estar incompletos. */
    public synchronized boolean isPopulated() {
        return users > 0 && populated;
    }

    /** Progreso aproximado de la población inicial, de 0.0 a 1.0 (1.0 cuando ha terminado). */
    public double populationProgress() {
        return populated ? 1.0 : progress;
    }

    /** Progreso de la población inicial en porcentaje entero (0-100). */
    public int populationPercent() {
        return (int) Math.round(populationProgress() * 100.0);
    }

    /**
     * Vuelta completa real de la cola de reconciliación en ticks, según el trabajo que cabe en el presupuesto de
     * cada tick. 0 si no hay datos. Si supera {@code analyzer.tracker-cycle-ticks}, el servidor tiene más entidades
     * de las que se pueden revisar en ese tiempo y el retraso del seguimiento es mayor que el configurado.
     */
    public synchronized int effectiveCycleTicks() {
        return averagePerTick <= 0.0 ? 0 : (int) Math.ceil(ring.size() / averagePerTick);
    }

    /**
     * Garantiza que los contadores del chunk son exactos. Durante la población inicial analiza ese chunk ahora
     * (solo si ya está cargado, sin cargar nada) y lo recuerda; después no hace nada. Devuelve false si el
     * seguimiento no está activo.
     */
    public synchronized boolean ensureChunk(World world, int chunkX, int chunkZ) {
        if (users == 0 || world == null) {
            return false;
        }
        if (populated) {
            return true;
        }
        // No marcar como resuelto un chunk descargado o cuyas entidades aún no están disponibles:
        // la población inicial debe poder incorporarlo cuando realmente esté listo.
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return false;
        }
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        if (!chunk.isEntitiesLoaded()) {
            return false;
        }
        Set<Long> done = ensured.computeIfAbsent(world.getUID(), k -> new HashSet<>());
        long key = Chunks.key(chunkX, chunkZ);
        if (done.contains(key)) {
            return true;
        }
        try {
            for (Entity entity : chunk.getEntities()) {
                track(entity);
            }
            done.add(key);
            return true;
        } catch (RuntimeException ex) {
            if (!populationFailureLogged) {
                populationFailureLogged = true;
                plugin.getLogger().log(Level.WARNING,
                        "No se pudo completar la indexación bajo demanda de un chunk; se podrá reintentar.", ex);
            }
            return false;
        }
    }

    private synchronized boolean isEnsured(World world, Chunk chunk) {
        Set<Long> done = ensured.get(world.getUID());
        return done != null && done.contains(Chunks.key(chunk.getX(), chunk.getZ()));
    }

    private long populateBudgetNanos() {
        long micros = plugin.configs().get("performance.yml").getLong("analyzer.tracker-populate-budget-micros", 1000L);
        return Math.max(100L, Math.min(10_000L, micros)) * 1000L;
    }

    private synchronized void finishPopulation() {
        if (populateTask != null) {
            populateTask.cancel();
            populateTask = null;
        }
        populated = true;
        progress = 1.0;
        ensured.clear();
        plugin.getLogger().info("Seguimiento de entidades inicializado: " + tracked.size() + " entidades en "
                + (System.nanoTime() - populationStartedNanos) / 1_000_000L + " ms.");
    }

    /**
     * Población inicial: un mundo cada vez, con presupuesto de tiempo por tick que cuenta también cada entidad
     * dentro de los chunks (un chunk muy denso se reparte en varios ticks). Solo lee chunks ya cargados y con sus
     * entidades cargadas; nunca fuerza una carga.
     */
    private void startPopulation() {
        populationStartedNanos = System.nanoTime();
        Deque<World> worlds = new ArrayDeque<>(Bukkit.getWorlds());
        int worldCount = Math.max(1, worlds.size());
        World[] world = new World[1];
        Chunk[][] chunks = new Chunk[1][];
        Entity[][] entities = new Entity[1][];
        int[] indexes = new int[3]; // 0 = chunk actual, 1 = entidad actual, 2 = mundos terminados
        populateTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            long deadline = System.nanoTime() + populateBudgetNanos();
            int work = 0;
            try {
                while (true) {
                if (entities[0] != null) {
                    while (indexes[1] < entities[0].length) {
                        Entity entity = entities[0][indexes[1]++];
                        // El chunk puede descargarse entre dos ticks y el array conserva referencias antiguas.
                        // El evento de descarga ya pudo ejecutarse antes de que esas referencias se indexaran.
                        if (entity.isValid() && entity.isInWorld()) {
                            track(entity);
                        }
                        if ((++work & 15) == 0 && System.nanoTime() >= deadline) {
                            return;
                        }
                    }
                    entities[0] = null;
                }
                if (world[0] == null) {
                    world[0] = worlds.poll();
                    if (world[0] == null) {
                        finishPopulation();
                        return;
                    }
                    chunks[0] = null;
                }
                if (chunks[0] == null) {
                    if (work > 0 && System.nanoTime() >= deadline) {
                        return; // la lista de chunks cargados de un mundo se toma al inicio del siguiente tick
                    }
                    chunks[0] = world[0].getLoadedChunks();
                    indexes[0] = 0;
                    work += 16;
                    continue;
                }
                if (indexes[0] >= chunks[0].length) {
                    world[0] = null;
                    chunks[0] = null;
                    indexes[2]++;
                    progress = Math.min(0.999, indexes[2] / (double) worldCount);
                    continue;
                }
                Chunk chunk = chunks[0][indexes[0]++];
                if (chunk.isLoaded() && chunk.isEntitiesLoaded() && !isEnsured(world[0], chunk)) {
                    entities[0] = chunk.getEntities();
                    indexes[1] = 0;
                }
                progress = Math.min(0.999, (indexes[2] + indexes[0] / (double) Math.max(1, chunks[0].length)) / worldCount);
                if ((++work & 15) == 0 && System.nanoTime() >= deadline) {
                    return;
                }
            }
            } catch (RuntimeException ex) {
                if (!populationFailureLogged) {
                    populationFailureLogged = true;
                    plugin.getLogger().log(Level.WARNING,
                            "La población inicial del tracker encontró una entidad/chunk no disponible; continuará con el resto.",
                            ex);
                }
                // Si falló al obtener los chunks de un mundo, lo omite para evitar bloquear el progreso para siempre.
                if (world[0] != null && chunks[0] == null && entities[0] == null) {
                    world[0] = null;
                    indexes[2]++;
                    progress = Math.min(0.999, indexes[2] / (double) worldCount);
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

    /** Los teletransportes (no de jugadores) actualizan el índice al instante. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(EntityTeleportEvent event) {
        Location to = event.getTo();
        if (to == null || to.getWorld() == null) {
            return;
        }
        relocate(event.getEntity(), to.getWorld().getUID(), Chunks.keyOfBlock(to.getBlockX(), to.getBlockZ()));
    }

    private static long chunkOf(Entity entity) {
        return Chunks.keyOfBlock((int) Math.floor(entity.getX()), (int) Math.floor(entity.getZ()));
    }

    private synchronized void track(Entity entity) {
        if (entity instanceof Player || tracked.containsKey(entity.getUniqueId())) {
            return;
        }
        register(entity.getUniqueId(), entity.getWorld().getUID(), chunkOf(entity), EntityCategory.of(entity), entity.getType(),
                entity instanceof Item);
    }

    private void register(UUID id, UUID world, long chunk, EntityCategory category, EntityType type, boolean item) {
        Tracked t = new Tracked(id, world, chunk, category, type, item);
        tracked.put(id, t);
        ring.addLast(t);
        ChunkStats cs = stats.computeIfAbsent(world, k -> new HashMap<>()).computeIfAbsent(chunk, k -> new ChunkStats());
        cs.categories[category.ordinal()]++;
        cs.types.merge(type, 1, Integer::sum);
        cs.total++;
        worldCats.computeIfAbsent(world, k -> new int[EntityCategory.values().length])[category.ordinal()]++;
        worldTypes.computeIfAbsent(world, k -> new HashMap<>()).merge(type, 1, Integer::sum);
        if (item) {
            itemIndex.computeIfAbsent(world, k -> new HashMap<>())
                    .computeIfAbsent(chunk, k -> new java.util.LinkedHashSet<>()).add(id);
        }
    }

    private synchronized void untrack(UUID id) {
        Tracked t = tracked.get(id);
        if (t != null) {
            unregister(t);
        }
    }

    /** Elimina la entidad de todos los índices y la marca como muerta para que la cola circular la descarte. */
    private void unregister(Tracked t) {
        t.dead = true;
        tracked.remove(t.id, t);
        int[] cats = worldCats.get(t.world);
        if (cats != null && cats[t.category.ordinal()] > 0) {
            cats[t.category.ordinal()]--;
        }
        Map<Long, ChunkStats> worldStats = stats.get(t.world);
        if (worldStats != null) {
            ChunkStats cs = worldStats.get(t.chunk);
            if (cs != null) {
                cs.categories[t.category.ordinal()]--;
                cs.types.computeIfPresent(t.type, (k, v) -> v <= 1 ? null : v - 1);
                cs.total--;
                if (cs.total <= 0) {
                    worldStats.remove(t.chunk);
                }
            }
            if (worldStats.isEmpty()) {
                stats.remove(t.world);
            }
        }
        if (t.item) {
            Map<Long, Set<UUID>> worldItems = itemIndex.get(t.world);
            if (worldItems != null) {
                Set<UUID> set = worldItems.get(t.chunk);
                if (set != null) {
                    set.remove(t.id);
                    if (set.isEmpty()) {
                        worldItems.remove(t.chunk);
                    }
                }
                if (worldItems.isEmpty()) {
                    itemIndex.remove(t.world);
                }
            }
        }
        Map<EntityType, Integer> typeCounts = worldTypes.get(t.world);
        if (typeCounts != null) {
            typeCounts.computeIfPresent(t.type, (key, value) -> value <= 1 ? null : value - 1);
            if (typeCounts.isEmpty()) {
                worldTypes.remove(t.world);
            }
        }
        if (cats != null) {
            boolean empty = true;
            for (int n : cats) {
                if (n > 0) {
                    empty = false;
                    break;
                }
            }
            if (empty) {
                worldCats.remove(t.world);
            }
        }
    }

    /** Mueve una entidad ya seguida a su nuevo chunk si cambió. */
    private synchronized void relocate(Entity entity, UUID world, long chunk) {
        Tracked t = tracked.get(entity.getUniqueId());
        if (t == null || (t.chunk == chunk && t.world.equals(world))) {
            return;
        }
        unregister(t);
        register(t.id, world, chunk, t.category, t.type, t.item);
    }

    /**
     * Reconciliación incremental: revisa un lote de entidades por tick (cola circular) y mueve en los índices las
     * que cambiaron de chunk. El lote objetivo completa una vuelta en {@code tracker-cycle-ticks}, pero se corta al
     * agotar el presupuesto de tiempo del tick. Solo consulta entidades ya cargadas; nunca carga chunks.
     */
    private synchronized void syncBatchSafely() {
        try {
            syncBatch();
        } catch (RuntimeException ex) {
            if (!syncFailureLogged) {
                syncFailureLogged = true;
                plugin.getLogger().log(Level.WARNING,
                        "El tracker encontró un error inesperado durante la reconciliación; continuará en el siguiente tick.", ex);
            }
        }
    }

    private synchronized void syncBatch() {
        int size = ring.size();
        if (size == 0) {
            averagePerTick = 0.0;
            return;
        }
        var config = plugin.configs().get("performance.yml");
        int cycle = Math.max(5, config.getInt("analyzer.tracker-cycle-ticks", 40));
        long budget = Math.max(100L, Math.min(5000L, config.getLong("analyzer.tracker-budget-micros", 750L))) * 1000L;
        int target = Math.min(Math.min(size, SYNC_HARD_CAP), Math.max(MIN_SYNC_BATCH, (size + cycle - 1) / cycle));
        long deadline = System.nanoTime() + budget;
        int processed = 0;
        while (processed < target) {
            if ((processed & 15) == 15 && System.nanoTime() >= deadline) {
                break;
            }
            Tracked t = ring.pollFirst();
            if (t == null) {
                break;
            }
            processed++;
            if (t.dead) {
                continue;
            }
            try {
                Entity entity = Bukkit.getEntity(t.id);
                if (entity == null || !entity.isValid()) {
                    unregister(t);
                    continue;
                }
                UUID world = entity.getWorld().getUID();
                long chunk = chunkOf(entity);
                if (chunk != t.chunk || !world.equals(t.world)) {
                    unregister(t);
                    register(t.id, world, chunk, t.category, t.type, t.item);
                } else {
                    ring.addLast(t);
                }
            } catch (RuntimeException ex) {
                if (!t.dead) {
                    ring.addLast(t);
                }
                if (!syncFailureLogged) {
                    syncFailureLogged = true;
                    plugin.getLogger().log(Level.WARNING,
                            "No se pudo reconciliar una entidad del tracker; se reintentará en otra vuelta.", ex);
                }
            }
        }
        averagePerTick = averagePerTick <= 0.0 ? processed : averagePerTick * 0.9 + processed * 0.1;
        int effective = effectiveCycleTicks();
        if (!lagWarned && effective > cycle * 4) {
            lagWarned = true;
            plugin.getLogger().warning("El seguimiento de entidades necesita ~" + effective + " ticks por vuelta (objetivo "
                    + cycle + "): hay muchas entidades para el presupuesto de tiempo por tick. Los recuentos por chunk"
                    + " tardarán más en actualizarse; sube analyzer.tracker-budget-micros o analyzer.tracker-cycle-ticks.");
        } else if (lagWarned && effective <= cycle * 2) {
            lagWarned = false;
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

    /** Entidades de una categoría en un radio horizontal, usando el índice de chunks bajo un único lock. */
    public synchronized int chunkCategoryCountWithinRadius(UUID world, int centerX, int centerZ,
                                                             double x, double z, int radiusBlocks,
                                                             EntityCategory category) {
        return countWithinRadius(world, centerX, centerZ, x, z, radiusBlocks, category, null);
    }

    /** Entidades de un tipo exacto en un radio horizontal, usando el índice de chunks bajo un único lock. */
    public synchronized int chunkTypeCountWithinRadius(UUID world, int centerX, int centerZ,
                                                        double x, double z, int radiusBlocks,
                                                        EntityType type) {
        return countWithinRadius(world, centerX, centerZ, x, z, radiusBlocks, null, type);
    }

    private int countWithinRadius(UUID world, int centerX, int centerZ, double x, double z,
                                  int radiusBlocks, EntityCategory category, EntityType type) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        if (worldStats == null || worldStats.isEmpty()) {
            return 0;
        }
        int span = (radiusBlocks >> 4) + 1;
        double radiusSquared = (double) radiusBlocks * radiusBlocks;
        long gridCells = (2L * span + 1L) * (2L * span + 1L);
        int total = 0;

        // Para radios pequeños, las consultas directas al índice son más baratas. Para radios grandes,
        // recorrer solo los chunks que contienen entidades evita miles de búsquedas vacías.
        if (gridCells <= worldStats.size()) {
            for (int chunkX = centerX - span; chunkX <= centerX + span; chunkX++) {
                for (int chunkZ = centerZ - span; chunkZ <= centerZ + span; chunkZ++) {
                    if ((chunkX != centerX || chunkZ != centerZ)
                            && farthestSquared(x, z, chunkX, chunkZ) > radiusSquared) {
                        continue;
                    }
                    ChunkStats chunk = worldStats.get(Chunks.key(chunkX, chunkZ));
                    if (chunk != null) {
                        total += category != null ? chunk.categories[category.ordinal()]
                                : chunk.types.getOrDefault(type, 0);
                    }
                }
            }
        } else {
            for (Map.Entry<Long, ChunkStats> entry : worldStats.entrySet()) {
                long key = entry.getKey();
                int chunkX = Chunks.x(key);
                int chunkZ = Chunks.z(key);
                if (chunkX < centerX - span || chunkX > centerX + span
                        || chunkZ < centerZ - span || chunkZ > centerZ + span) {
                    continue;
                }
                if ((chunkX != centerX || chunkZ != centerZ)
                        && farthestSquared(x, z, chunkX, chunkZ) > radiusSquared) {
                    continue;
                }
                ChunkStats chunk = entry.getValue();
                total += category != null ? chunk.categories[category.ordinal()]
                        : chunk.types.getOrDefault(type, 0);
            }
        }
        return total;
    }

    private static double farthestSquared(double x, double z, int chunkX, int chunkZ) {
        double minX = chunkX * 16.0;
        double minZ = chunkZ * 16.0;
        double dx = Math.max(Math.abs(x - minX), Math.abs(x - (minX + 16.0)));
        double dz = Math.max(Math.abs(z - minZ), Math.abs(z - (minZ + 16.0)));
        return dx * dx + dz * dz;
    }

    /** Tipos y cantidades de entidades de un chunk (copia independiente). */
    public synchronized Map<EntityType, Integer> chunkTypeTotals(UUID world, long chunkKey) {
        Map<Long, ChunkStats> worldStats = stats.get(world);
        ChunkStats chunk = worldStats == null ? null : worldStats.get(chunkKey);
        return chunk == null ? Map.of() : new HashMap<>(chunk.types);
    }

    public synchronized Map<EntityType, Integer> typeTotals(UUID world) {
        if (world != null) {
            Map<EntityType, Integer> counts = worldTypes.get(world);
            return counts == null ? Map.of() : new HashMap<>(counts);
        }
        Map<EntityType, Integer> out = new HashMap<>();
        for (Map<EntityType, Integer> counts : worldTypes.values()) {
            counts.forEach((type, amount) -> out.merge(type, amount, Integer::sum));
        }
        return out;
    }

    /** Entidades de un tipo exacto en un mundo (contador incremental, O(1)). */
    public synchronized int worldTypeCount(UUID world, EntityType type) {
        Map<EntityType, Integer> counts = worldTypes.get(world);
        return counts == null ? 0 : counts.getOrDefault(type, 0);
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
        if (limit <= 0) {
            return List.of();
        }
        // Mantiene solo los mejores K resultados: el análisis se ejecuta periódicamente y no debe
        // ordenar una lista completa de miles de chunks para mostrar uno o unos pocos hotspots.
        PriorityQueue<Hotspot> top = new PriorityQueue<>(limit, Comparator.comparingInt(Hotspot::total));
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
                Hotspot candidate = new Hotspot(w.getKey(), world.getName(), Chunks.x(c.getKey()), Chunks.z(c.getKey()),
                        cs.total, dominant, best);
                if (top.size() < limit) {
                    top.add(candidate);
                } else if (candidate.total() > top.peek().total()) {
                    top.poll();
                    top.add(candidate);
                }
            }
        }
        List<Hotspot> result = new ArrayList<>(top);
        result.sort(Comparator.comparingInt(Hotspot::total).reversed());
        return result;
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
        int examined = 0;
        int width = maxX - minX + 1;
        int depth = maxZ - minZ + 1;
        int chunkCount = width * depth;
        int start = Math.floorMod(itemSearchChunkCursor++, chunkCount);
        search:
        for (int offset = 0; offset < chunkCount; offset++) {
            int index = (start + offset) % chunkCount;
            int cx = minX + index / depth;
            int cz = minZ + index % depth;
            {
                Set<UUID> ids = worldItems.get(Chunks.key(cx, cz));
                if (ids == null || ids.isEmpty()) {
                    continue;
                }
                // Examina cada ID como máximo una vez por consulta. Sin este límite local,
                // un chunk con pocos objetos se recorría repetidamente hasta consumir el presupuesto global.
                int chunkBudget = Math.min(ids.size(), ITEM_SEARCH_CANDIDATE_CAP - examined);
                for (int visited = 0; visited < chunkBudget; visited++) {
                    UUID id = ids.iterator().next();
                    ids.remove(id);
                    ids.add(id);
                    examined++;
                    Entity entity = Bukkit.getEntity(id);
                    if (!(entity instanceof Item item) || !item.isValid() || !item.getWorld().equals(world)) {
                        continue;
                    }
                    double dx = item.getX() - location.getX();
                    double dy = item.getY() - location.getY();
                    double dz = item.getZ() - location.getZ();
                    if (dx * dx + dy * dy + dz * dz <= r2) {
                        out.add(item);
                    }
                }
                if (examined >= ITEM_SEARCH_CANDIDATE_CAP) break search;
            }
        }
        return out;
    }
}
