package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import dev.sourcecore.util.WorldKeys;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.Platform;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Límites de bloques por material, chunk, mundo (límites distintos por mundo) y zona (chunks cercanos).
 * El conteo se mantiene con eventos de colocar, romper, explotar, quemar, crecer y reemplazar. Cada chunk se
 * cuenta una vez bajo demanda con una instantánea (nunca se cargan chunks) y se revalida pasado un intervalo.
 */
public final class BlockLimiterModule extends AbstractModule implements Listener {

    public static final String BYPASS = "sourcecore.limits.bypass";

    private record Key(UUID world, long chunk) {
    }

    private static final class Counts {
        final Map<Material, Integer> map = new EnumMap<>(Material.class);
        final long scannedAtNanos = System.nanoTime();
    }

    private final Map<Material, Integer> chunkLimits = new EnumMap<>(Material.class);
    private final Map<String, Map<Material, Integer>> worldLimits = new HashMap<>();
    private final Map<Material, Integer> areaLimits = new EnumMap<>(Material.class);
    private final Set<Material> tracked = new HashSet<>();
    private final Set<String> disabledWorlds = new HashSet<>();
    private final Map<Material, LongAdder> denied = new ConcurrentHashMap<>();
    private final Map<Material, LongAdder> placed = new ConcurrentHashMap<>();
    private final Map<Material, LongAdder> removed = new ConcurrentHashMap<>();
    private static final int HISTORY_LIMIT = 512;
    private final java.util.ArrayDeque<BlockChange> history = new java.util.ArrayDeque<>();

    public record BlockChange(String action, String world, int x, int y, int z,
                              Material material, String player, long tick) { }
    public record BlockActivity(long placed, long removed) { }
    private LinkedHashMap<Key, Counts> cache;
    /** Resultado del escaneo previo asociado al evento hasta que MONITOR confirme su resultado final. */
    private final Map<BlockPlaceEvent, Boolean> placementScans = new IdentityHashMap<>();
    private int cacheMax = 2048;
    private long rescanNanos = 600_000_000_000L;
    private int areaRadius;
    /** Evita repetir la advertencia de coste al recargar una configuración de radio amplio. */
    private int lastWarnedAreaRadius = -1;

    public BlockLimiterModule(SourceCorePlugin plugin) {
        super(plugin, "block-limiter");
    }

    @Override
    protected void start() {
        loadConfig();
        listen(this);
    }

    @Override
    protected void stop() {
        cache = null;
        denied.clear();
        placed.clear();
        removed.clear();
        history.clear();
        placementScans.clear();
    }

    @Override
    public void reload() {
        loadConfig();
        // Los materiales vigilados pueden cambiar en limits.yml; ningún conteo anterior es fiable
        // hasta volver a escanear los chunks bajo la nueva selección.
        if (cache != null) {
            cache.clear();
        }
    }

    public Map<Material, Long> deniedByMaterial() {
        Map<Material, Long> out = new EnumMap<>(Material.class);
        denied.forEach((key, value) -> out.put(key, value.sum()));
        return out;
    }

    /** Historial reciente en memoria, del más nuevo al más antiguo. */
    public synchronized List<BlockChange> recentChanges() {
        List<BlockChange> out = new java.util.ArrayList<>(history);
        java.util.Collections.reverse(out);
        return out;
    }

    /** Actividad agregada por material desde que se activó el módulo. */
    public Map<Material, BlockActivity> activityByMaterial() {
        Map<Material, BlockActivity> out = new EnumMap<>(Material.class);
        Set<Material> materials = new HashSet<>(placed.keySet());
        materials.addAll(removed.keySet());
        for (Material material : materials) {
            out.put(material, new BlockActivity(
                    placed.getOrDefault(material, new LongAdder()).sum(),
                    removed.getOrDefault(material, new LongAdder()).sum()));
        }
        return out;
    }

    private synchronized void recordChange(String action, Block block, Material material, Player player) {
        if (!tracked.contains(material)) return;
        history.addLast(new BlockChange(action, block.getWorld().getName(), block.getX(), block.getY(), block.getZ(),
                material, player == null ? "" : player.getName(), Platform.currentTick()));
        while (history.size() > HISTORY_LIMIT) history.removeFirst();
        (action.equals("place") ? placed : removed).computeIfAbsent(material, key -> new LongAdder()).increment();
    }

    private void loadConfig() {
        chunkLimits.clear();
        worldLimits.clear();
        areaLimits.clear();
        tracked.clear();
        disabledWorlds.clear();
        ConfigurationSection root = plugin.configs().get("limits.yml").getConfigurationSection("block-limiter");
        cacheMax = 2048;
        rescanNanos = 600_000_000_000L;
        areaRadius = 0;
        if (root != null) {
            cacheMax = Math.max(16, Math.min(16_384, root.getInt("cache-max-chunks", 2048)));
            rescanNanos = Math.max(30L, Math.min(86_400L, root.getLong("rescan-interval-seconds", 600L))) * 1_000_000_000L;
            areaRadius = Math.max(0, Math.min(3, root.getInt("per-area.radius-chunks", 0)));
            readMaterials(root.getConfigurationSection("per-chunk"), chunkLimits);
            readMaterials(root.getConfigurationSection("per-area.limits"), areaLimits);
            if (areaRadius > 0 && !areaLimits.isEmpty() && lastWarnedAreaRadius != areaRadius) {
                long chunksOnCacheMiss = (2L * areaRadius + 1L) * (2L * areaRadius + 1L);
                plugin.getLogger().warning("BlockLimiter: per-area.radius-chunks=" + areaRadius
                        + " puede requerir snapshots y conteos síncronos de hasta " + chunksOnCacheMiss
                        + " chunks ya cargados durante un cache miss. Es un límite costoso; usa 0 si priorizas"
                        + " el rendimiento y prueba el impacto antes de habilitarlo en producción.");
                lastWarnedAreaRadius = areaRadius;
            }
            ConfigurationSection worlds = root.getConfigurationSection("worlds");
            if (worlds != null) {
                for (String world : worlds.getKeys(false)) {
                    Map<Material, Integer> map = new EnumMap<>(Material.class);
                    readMaterials(worlds.getConfigurationSection(world), map, true);
                    worldLimits.put(WorldKeys.decode(world), map);
                    // An explicit zero disables this material in the world; do not scan it solely for that override.
                    map.forEach((material, limit) -> {
                        if (limit > 0) tracked.add(material);
                    });
                }
            }
            disabledWorlds.addAll(root.getStringList("disabled-worlds"));
        }
        tracked.addAll(chunkLimits.keySet());
        tracked.addAll(areaLimits.keySet());
        final int max = cacheMax;
        cache = new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, Counts> eldest) {
                return size() > max;
            }
        };
    }

    private void readMaterials(ConfigurationSection section, Map<Material, Integer> out) {
        readMaterials(section, out, false);
    }

    /** World overrides preserve explicit zero so administrators can disable an inherited per-chunk limit. */
    private void readMaterials(ConfigurationSection section, Map<Material, Integer> out, boolean preserveZero) {
        if (section == null) {
            return;
        }
        for (String name : section.getKeys(false)) {
            Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
            Object raw = section.get(name);
            if (material == null || !material.isBlock() || material.isAir()) {
                plugin.getLogger().warning("limits.yml block-limiter: material inválido o no limitable '" + name + "'");
                continue;
            }
            if (raw == null) {
                continue;
            }
            if (!(raw instanceof Number number)) {
                plugin.getLogger().warning("limits.yml block-limiter: el límite de " + name + " debe ser un número entero; se ignora.");
                continue;
            }
            double numeric = number.doubleValue();
            if (!Double.isFinite(numeric) || numeric < 0 || numeric > Integer.MAX_VALUE
                    || numeric != Math.rint(numeric)) {
                plugin.getLogger().warning("limits.yml block-limiter: límite inválido para " + name + "; se ignora.");
                continue;
            }
            int value = (int) numeric;
            if (value > 0 || preserveZero) {
                out.put(material, value);
            }
        }
    }

    // ---- Conteo ----

    private Counts countsFor(World world, long chunkKey, boolean[] scanned) {
        Key key = new Key(world.getUID(), chunkKey);
        Counts counts = cache.get(key);
        if (counts != null && System.nanoTime() - counts.scannedAtNanos <= rescanNanos) {
            return counts;
        }
        int cx = Chunks.x(chunkKey);
        int cz = Chunks.z(chunkKey);
        if (!world.isChunkLoaded(cx, cz)) {
            return null; // nunca se fuerza la carga de chunks
        }
        counts = scan(world.getChunkAt(cx, cz));
        cache.put(key, counts);
        if (scanned != null) {
            scanned[0] = true;
        }
        return counts;
    }

    private Counts scan(Chunk chunk) {
        Counts counts = new Counts();
        if (tracked.isEmpty()) {
            return counts;
        }
        World world = chunk.getWorld();
        ChunkSnapshot snapshot = chunk.getChunkSnapshot(false, false, false);
        int min = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int top = Math.min(maxY, snapshot.getHighestBlockYAt(x, z));
                for (int y = min; y <= top; y++) {
                    Material material = snapshot.getBlockType(x, y, z);
                    if (tracked.contains(material)) {
                        counts.map.merge(material, 1, Integer::sum);
                    }
                }
            }
        }
        return counts;
    }

    private void adjust(Block block, Material material, int delta) {
        if (cache == null || !tracked.contains(material)) {
            return;
        }
        Counts counts = cache.get(new Key(block.getWorld().getUID(), Chunks.keyOfBlock(block.getX(), block.getZ())));
        if (counts != null) {
            counts.map.merge(material, delta, (a, b) -> Math.max(0, a + b));
        }
    }

    private int limitFor(World world, Material material) {
        return BlockLimitResolver.resolve(chunkLimits, worldLimits.get(world.getName()), material);
    }

    /**
     * Comprueba si colocar {@code material} en el bloque supera algún límite.
     * @param alreadyPlaced true si el bloque ya está en el mundo (evento de colocación)
     * @return null si es válido; en caso contrario, el límite superado
     */
    private Integer violation(Block block, Material material, boolean alreadyPlaced, boolean[] scanState) {
        World world = block.getWorld();
        if (cache == null || !tracked.contains(material) || disabledWorlds.contains(world.getName())) {
            return null;
        }
        long chunkKey = Chunks.keyOfBlock(block.getX(), block.getZ());
        boolean[] scanned = scanState == null ? new boolean[]{false} : scanState;
        Counts counts = countsFor(world, chunkKey, scanned);
        if (counts == null) {
            return null;
        }
        // Si el chunk acaba de escanearse y el bloque ya existe, el recuento ya lo incluye.
        int extra = (alreadyPlaced && scanned[0]) ? 0 : 1;
        int limit = limitFor(world, material);
        if (limit > 0 && counts.map.getOrDefault(material, 0) + extra > limit) {
            return limit;
        }
        Integer area = areaLimits.get(material);
        if (area != null && areaRadius > 0) {
            int cx = Chunks.x(chunkKey);
            int cz = Chunks.z(chunkKey);
            int total = extra;
            for (int x = cx - areaRadius; x <= cx + areaRadius; x++) {
                for (int z = cz - areaRadius; z <= cz + areaRadius; z++) {
                    Counts c = countsFor(world, Chunks.key(x, z), null);
                    if (c != null) {
                        total += c.map.getOrDefault(material, 0);
                    }
                }
            }
            if (total > area) {
                return area;
            }
        }
        return null;
    }

    private void deny(Player player, Block block, Material material, int limit) {
        denied.computeIfAbsent(material, key -> new LongAdder()).increment();
        if (player != null) {
            plugin.messenger().error(player, "limits.block-denied", Messenger.p("block", material.name().toLowerCase(Locale.ROOT)),
                    Messenger.p("limit", limit));
        }
        int cx = block.getX() >> 4;
        int cz = block.getZ() >> 4;
        plugin.alerts().raise("block-limit:" + block.getWorld().getUID() + ":" + cx + ":" + cz + ":" + material.name(), "blocks",
                Severity.INFO, "/sourcecore chunks info " + block.getWorld().getName() + " " + cx + " " + cz, "alerts.block-limit",
                Messenger.p("block", material.name().toLowerCase(Locale.ROOT)), Messenger.p("world", block.getWorld().getName()),
                Messenger.p("x", cx), Messenger.p("z", cz), Messenger.p("limit", limit));
    }

    // ---- Eventos ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Material material = block.getType();
        Player player = event.getPlayer();
        BlockState replaced = event.getBlockReplacedState();
        if (!tracked.contains(material) && !tracked.contains(replaced.getType())) {
            return;
        }
        boolean[] scanned = {false};
        Integer limit = player.hasPermission(BYPASS) ? null : violation(block, material, true, scanned);
        // El resultado se conserva incluso si el evento se cancela; MONITOR siempre libera la entrada.
        placementScans.put(event, scanned[0]);
        if (limit != null) {
            event.setCancelled(true);
            deny(player, block, material, limit);
        }
    }

    /** Actualiza los contadores solo cuando todos los plugins han aceptado finalmente la colocación. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlaceMonitor(BlockPlaceEvent event) {
        Boolean scanned = placementScans.remove(event);
        if (event.isCancelled()) {
            // El snapshot de violation() se tomó después de la colocación; al cancelarse, deja de ser válido.
            if (Boolean.TRUE.equals(scanned)) {
                invalidate(event.getBlockPlaced());
            }
            return;
        }
        Block block = event.getBlockPlaced();
        Material material = block.getType();
        BlockState replaced = event.getBlockReplacedState();
        if (!tracked.contains(material) && !tracked.contains(replaced.getType())) {
            return;
        }
        // Si el chequeo tuvo que escanear el chunk, el snapshot ya refleja el estado posterior
        // a la colocación: no se debe volver a restar el bloque reemplazado ni sumar el nuevo.
        if (!Boolean.TRUE.equals(scanned)) {
            adjust(block, replaced.getType(), -1);
            Counts counts = cache == null ? null
                    : cache.get(new Key(block.getWorld().getUID(), Chunks.keyOfBlock(block.getX(), block.getZ())));
            if (counts != null && tracked.contains(material)) {
                counts.map.merge(material, 1, Integer::sum);
            }
        }
        if (tracked.contains(replaced.getType())) recordChange("break", block, replaced.getType(), event.getPlayer());
        if (tracked.contains(material)) recordChange("place", block, material, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Material material = event.getBlock().getType();
        adjust(event.getBlock(), material, -1);
        recordChange("break", event.getBlock(), material, event.getPlayer());
    }

    private static Material bucketBlock(Material bucket) {
        return switch (bucket) {
            case WATER_BUCKET -> Material.WATER;
            case LAVA_BUCKET -> Material.LAVA;
            case POWDER_SNOW_BUCKET -> Material.POWDER_SNOW;
            default -> null;
        };
    }

    /** En Paper 1.21.11 getBlock() es el bloque que recibirá el fluido. */
    private static Block bucketTarget(PlayerBucketEmptyEvent event) {
        return event.getBlock();
    }

    private static boolean bucketCanPlace(Block target, Material material) {
        if (material == null || !target.isPassable() || target.isLiquid()) {
            return false;
        }
        // En el Nether el agua de un cubo se evapora: no crea un bloque que deba contabilizarse.
        return material != Material.WATER || target.getWorld().getEnvironment() != World.Environment.NETHER;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Material material = bucketBlock(event.getBucket());
        if (!tracked.contains(material)) {
            return;
        }
        Block target = bucketTarget(event);
        if (!bucketCanPlace(target, material)) {
            return;
        }
        Player player = event.getPlayer();
        Integer limit = player.hasPermission(BYPASS) ? null : violation(target, material, false, null);
        if (limit != null) {
            event.setCancelled(true);
            deny(player, target, material, limit);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmptyMonitor(PlayerBucketEmptyEvent event) {
        Material material = bucketBlock(event.getBucket());
        if (!tracked.contains(material)) {
            return;
        }
        Block target = bucketTarget(event);
        if (!bucketCanPlace(target, material)) {
            return;
        }
        invalidate(target);
        UUID playerId = event.getPlayer().getUniqueId();
        later(() -> {
            if (target.getType() == material) {
                recordChange("place", target, material, Bukkit.getPlayer(playerId));
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFillMonitor(PlayerBucketFillEvent event) {
        // Paper 1.21.11 invierte estos campos para el evento de llenado: getBlockClicked() es la fuente retirada.
        Block source = event.getBlockClicked();
        Material material = source.getType();
        if (!tracked.contains(material)) {
            return;
        }
        invalidate(source);
        UUID playerId = event.getPlayer().getUniqueId();
        later(() -> {
            if (source.getType() != material) {
                recordChange("remove", source, material, Bukkit.getPlayer(playerId));
            }
        }, 1L);
    }

    private static Block dispenseTarget(Block dispenser) {
        return dispenser.getBlockData() instanceof Directional directional
                ? dispenser.getRelative(directional.getFacing()) : null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketDispense(BlockDispenseEvent event) {
        // Los droppers expulsan el cubo como objeto; solo un dispenser coloca el fluido.
        if (event.getBlock().getType() != Material.DISPENSER) {
            return;
        }
        Material material = bucketBlock(event.getItem().getType());
        if (!tracked.contains(material)) {
            return;
        }
        Block target = dispenseTarget(event.getBlock());
        if (target == null || !bucketCanPlace(target, material)) {
            return;
        }
        Integer limit = violation(target, material, false, null);
        if (limit != null) {
            event.setCancelled(true);
            deny(null, target, material, limit);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketDispenseMonitor(BlockDispenseEvent event) {
        if (event.getBlock().getType() != Material.DISPENSER) {
            return;
        }
        Material material = bucketBlock(event.getItem().getType());
        if (!tracked.contains(material)) {
            return;
        }
        Block target = dispenseTarget(event.getBlock());
        if (target == null || !bucketCanPlace(target, material)) {
            return;
        }
        invalidate(target);
        later(() -> {
            if (target.getType() == material) {
                recordChange("place", target, material, null);
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        Material material = event.getBlock().getType();
        adjust(event.getBlock(), material, -1);
        recordChange("remove", event.getBlock(), material, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        removeAll(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        removeAll(event.blockList());
    }

    private void removeAll(List<Block> blocks) {
        if (cache == null || tracked.isEmpty()) {
            return;
        }
        for (Block block : blocks) {
            Material material = block.getType();
            adjust(block, material, -1);
            recordChange("remove", block, material, null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        Material material = event.getNewState().getType();
        if (!tracked.contains(material)) {
            return;
        }
        Block block = event.getBlock();
        // El crecimiento de una planta sobre el mismo bloque no aumenta el número de bloques.
        if (block.getType() == material) {
            return;
        }
        Integer limit = violation(block, material, false, null);
        if (limit != null) {
            event.setCancelled(true);
            denied.computeIfAbsent(material, key -> new LongAdder()).increment();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrowMonitor(BlockGrowEvent event) {
        Block block = event.getBlock();
        Material from = block.getType();
        Material to = event.getNewState().getType();
        if (from != to) {
            adjust(block, from, -1);
            adjust(block, to, 1);
            recordChange("remove", block, from, null);
            recordChange("place", block, to, null);
        }
    }

    /**
     * Cambios ambientales que no pasan por BlockPlace/Break. Se invalida la caché del chunk afectado
     * para que el siguiente límite se calcule desde un snapshot actualizado, sin escaneos por evento.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent event) {
        Block block = event.getBlock();
        Material from = block.getType();
        Material to = event.getNewState().getType();
        if (from == to) return;
        if (tracked.contains(from) || tracked.contains(to)) {
            invalidate(block);
            if (tracked.contains(from)) recordChange("remove", block, from, null);
            if (tracked.contains(to)) recordChange("place", block, to, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        Block block = event.getBlock();
        Material from = block.getType();
        Material to = event.getNewState().getType();
        if (from == to) return;
        if (tracked.contains(from) || tracked.contains(to)) {
            invalidate(block);
            if (tracked.contains(from)) recordChange("remove", block, from, null);
            if (tracked.contains(to)) recordChange("place", block, to, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        Block block = event.getBlock();
        Material from = block.getType();
        Material to = event.getNewState().getType();
        if (from == to) return;
        if (tracked.contains(from) || tracked.contains(to)) {
            invalidate(block);
            if (tracked.contains(from)) recordChange("remove", block, from, null);
            if (tracked.contains(to)) recordChange("place", block, to, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent event) {
        Block source = event.getBlock();
        Block target = event.getToBlock();
        Material material = source.getType();
        if (target.getType() == material) return;
        if (tracked.contains(material) || tracked.contains(target.getType())) {
            Material replaced = target.getType();
            invalidate(target);
            if (tracked.contains(replaced)) recordChange("remove", target, replaced, null);
            if (tracked.contains(material)) recordChange("place", target, material, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        for (BlockState state : event.getBlocks()) {
            Block block = state.getBlock();
            Material from = block.getType();
            Material to = state.getType();
            if (from == to) continue;
            if (tracked.contains(from) || tracked.contains(to)) {
                invalidate(block);
                if (tracked.contains(from)) recordChange("remove", block, from, null);
                if (tracked.contains(to)) recordChange("place", block, to, null);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        if (tracked.contains(event.getBlock().getType())) {
            invalidate(event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        Material from = block.getType();
        Material to = event.getTo();
        if (from == to) {
            return;
        }
        adjust(block, from, -1);
        adjust(block, to, 1);
        recordChange("remove", block, from, null);
        recordChange("place", block, to, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        invalidate(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        invalidate(event.getBlocks(), event.getDirection());
    }

    private void invalidate(Block block) {
        if (cache != null) {
            cache.remove(new Key(block.getWorld().getUID(), Chunks.keyOfBlock(block.getX(), block.getZ())));
        }
    }

    /** Los bloques movidos por pistones pueden cambiar de chunk: se descarta la caché de los chunks implicados. */
    private void invalidate(List<Block> moved, org.bukkit.block.BlockFace direction) {
        if (cache == null) {
            return;
        }
        for (Block block : moved) {
            if (tracked.contains(block.getType())) {
                cache.remove(new Key(block.getWorld().getUID(), Chunks.keyOfBlock(block.getX(), block.getZ())));
                Block target = block.getRelative(direction);
                cache.remove(new Key(block.getWorld().getUID(), Chunks.keyOfBlock(target.getX(), target.getZ())));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onChunkUnload(ChunkUnloadEvent event) {
        if (cache != null) {
            cache.remove(new Key(event.getWorld().getUID(), Chunks.key(event.getChunk())));
        }
    }
}
