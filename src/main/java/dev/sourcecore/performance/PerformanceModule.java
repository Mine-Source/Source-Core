package dev.sourcecore.performance;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import dev.sourcecore.util.Platform;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.logging.Level;
import java.util.UUID;

/**
 * Monitor de rendimiento: muestrea TPS, MSPT, memoria, GC, CPU y contadores de mundos a intervalos
 * configurables, mantiene una ventana de historial y emite alertas basadas en medias sobre esa ventana
 * (nunca sobre una muestra aislada).
 */
public final class PerformanceModule extends AbstractModule {

    /** Estadísticas de un mundo en el momento del muestreo. */
    public record WorldStats(UUID id, String name, int players, int chunks, int entities, int tileEntities) {
    }

    private final Deque<PerformanceSnapshot> history = new ArrayDeque<>();
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
    private long lastGcMillis;
    private long lastSampleMillis;
    private long lastSampleNanos;
    /** El ranking de hotspots recorre el índice de chunks; se limita a una consulta por minuto. */
    private long lastHotspotScanNanos;
    private BukkitTask sampleTask;
    private boolean sampleFailureLogged;
    private volatile List<WorldStats> worlds = List.of();

    public PerformanceModule(SourceCorePlugin plugin) {
        super(plugin, "performance");
    }

    @Override
    protected void start() {
        plugin.performanceBudget().reset();
        plugin.tracker().acquire();
        lastGcMillis = totalGcMillis();
        lastSampleMillis = System.currentTimeMillis();
        lastSampleNanos = System.nanoTime();
        lastHotspotScanNanos = 0L;
        scheduleSampling();
    }

    @Override
    protected void stop() {
        cancelTask(sampleTask);
        sampleTask = null;
        plugin.performanceBudget().reset();
        plugin.tracker().release();
        synchronized (history) {
            history.clear();
        }
        worlds = List.of();
        lastHotspotScanNanos = 0L;
    }

    @Override
    public void reload() {
        // Cambiar el intervalo no debe desactivar el módulo ni borrar el historial de muestras.
        cancelTask(sampleTask);
        scheduleSampling();
    }

    private void scheduleSampling() {
        long interval = Math.max(20, plugin.configs().get("performance.yml")
                .getInt("monitor.sample-interval-ticks", 100));
        sampleTask = repeat(this::sampleSafely, interval, interval);
    }

    // ---- Datos ----

    public Optional<PerformanceSnapshot> latest() {
        synchronized (history) {
            return Optional.ofNullable(history.peekLast());
        }
    }

    public List<PerformanceSnapshot> history() {
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }

    public List<WorldStats> worldStats() {
        return worlds;
    }

    /** Media de una magnitud sobre las últimas {@code n} muestras. */
    public double average(int n, java.util.function.ToDoubleFunction<PerformanceSnapshot> getter) {
        List<PerformanceSnapshot> all = history();
        if (all.isEmpty()) {
            return -1.0;
        }
        int from = Math.max(0, all.size() - Math.max(1, n));
        double sum = 0;
        int count = 0;
        for (int i = from; i < all.size(); i++) {
            double value = getter.applyAsDouble(all.get(i));
            if (value >= 0) {
                sum += value;
                count++;
            }
        }
        return count == 0 ? -1.0 : sum / count;
    }

    private long totalGcMillis() {
        long total = 0;
        for (GarbageCollectorMXBean collector : collectors) {
            long time = collector.getCollectionTime();
            if (time > 0) {
                total += time;
            }
        }
        return total;
    }

    private double cpuLoad() {
        try {
            OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
                double load = sun.getProcessCpuLoad();
                return Double.isNaN(load) || load < 0 ? -1.0 : load;
            }
        } catch (LinkageError | RuntimeException ex) {
            return -1.0;
        }
        return -1.0;
    }

    // ---- Muestreo ----

    private void sampleSafely() {
        try {
            sample();
            sampleFailureLogged = false;
        } catch (RuntimeException ex) {
            if (!sampleFailureLogged) {
                plugin.getLogger().log(Level.SEVERE,
                        "Falló una muestra de rendimiento; el monitor seguirá intentando en el siguiente intervalo.", ex);
                sampleFailureLogged = true;
            }
        }
    }

    private void sample() {
        long now = System.currentTimeMillis();
        long nowNanos = System.nanoTime();
        long gc = totalGcMillis();
        double elapsedMillis = Math.max(0.001, (nowNanos - lastSampleNanos) / 1_000_000.0);
        double gcPercent = Math.min(100.0, Math.max(0.0,
                Math.max(0L, gc - lastGcMillis) * 100.0 / elapsedMillis));
        lastGcMillis = gc;
        lastSampleMillis = now;
        lastSampleNanos = nowNanos;

        MemoryUsage heap = memory.getHeapMemoryUsage();
        List<WorldStats> stats = new ArrayList<>();
        int chunks = 0;
        int entities = 0;
        for (World world : Bukkit.getWorlds()) {
            WorldStats ws = new WorldStats(world.getUID(), world.getName(), Platform.playerCount(world),
                    Platform.loadedChunkCount(world), Platform.loadedEntityCount(world), Platform.loadedTileEntityCount(world));
            stats.add(ws);
            chunks += ws.chunks();
            entities += ws.entities();
        }
        worlds = List.copyOf(stats);

        PerformanceSnapshot snapshot = new PerformanceSnapshot(Platform.tps(), Platform.mspt(), heap.getUsed(),
                heap.getMax() > 0 ? heap.getMax() : heap.getCommitted(), Bukkit.getOnlinePlayers().size(), chunks,
                entities, cpuLoad(), gcPercent, now);
        int max = Math.max(10, plugin.configs().get("performance.yml").getInt("monitor.history-samples", 120));
        synchronized (history) {
            history.addLast(snapshot);
            while (history.size() > max) {
                history.removeFirst();
            }
        }
        e    private void evaluate() {
        YamlConfiguration cfg = plugin.configs().get("performance.yml");
        int availableSamples = history().size();
        if (availableSamples == 0) {
            return;
        }
        int window = Math.max(1, Math.min(availableSamples, cfg.getInt("alerts.window-samples", 3)));
        double tps = average(window, PerformanceSnapshot::tps);
        double mspt = average(window, PerformanceSnapshot::mspt);
        double heapPct = average(window, PerformanceSnapshot::heapUsedPercent);
        double gc = average(window, PerformanceSnapshot::gcTimePercent);
        double cpu = average(window, PerformanceSnapshot::cpuLoad);
        String cmd = "/sourcecore performance";
        AlertService alerts = plugin.alerts();

        plugin.performanceBudget().update(tps, mspt, heapPct, gc, cpu, cfg).ifPresent(transition -> {
            if (!cfg.getBoolean("alerts.enabled", true)) {
                return;
            }
            Severity severity = switch (transition.current()) {
                case NORMAL -> Severity.INFO;
                case DEGRADED -> Severity.WARNING;
                case CRITICAL -> Severity.CRITICAL;
            };
            String messageKey = switch (transition.current()) {
                case NORMAL -> "alerts.adaptive-normal";
                case DEGRADED -> "alerts.adaptive-degraded";
                case CRITICAL -> "alerts.adaptive-critical";
            };
            String alertId = "performance-budget:" + transition.current().name().toLowerCase(Locale.ROOT);
            alerts.raise(alertId, "performance", severity, cmd, messageKey,
                    Messenger.p("reason", transition.reason()));
        });

        if (!cfg.getBoolean("alerts.enabled", true)) {
            return;
        }

        if (tps >= 0) {
            if (tps < cfg.getDouble("alerts.tps-critical", 12.0)) {
                alerts.raise("tps-low", "performance", Severity.CRITICAL, cmd, "alerts.tps-critical", Messenger.p("tps", fmt(tps)));
            } else if (tps < cfg.getDouble("alerts.tps-warn", 17.0)) {
                alerts.raise("tps-low", "performance", Severity.WARNING, cmd, "alerts.tps-warn", Messenger.p("tps", fmt(tps)));
            }
        }
        if (mspt >= 0 && mspt > cfg.getDouble("alerts.mspt-warn", 45.0)) {
            alerts.raise("mspt-high", "performance", mspt > 50.0 ? Severity.CRITICAL : Severity.WARNING, cmd,
                    "alerts.mspt-high", Messenger.p("mspt", fmt(mspt)));
        }
        double gcWarn = cfg.getDouble("alerts.gc-warn-percent", 10.0);
        double heapWarn = cfg.getDouble("alerts.heap-warn-percent", 90.0);
        if (gc >= 0 && gc > gcWarn) {
            boolean pressure = heapPct > heapWarn;
            alerts.raise(pressure ? "memory-pressure" : "gc-heavy", "performance", Severity.WARNING, cmd,
                    pressure ? "alerts.memory-pressure" : "alerts.gc-heavy",
                    Messenger.p("heap", fmt(heapPct)), Messenger.p("gc", fmt(gc)));
        }
        long nowNanos = System.nanoTime();
        // El ranking de hotspots se aplaza cuando el servidor está en estado crítico.
        if (!plugin.performanceBudget().shouldDeferNonCriticalWork()
                && plugin.tracker().isPopulated()
                && (lastHotspotScanNanos == 0L || nowNanos - lastHotspotScanNanos >= 60_000_000_000L)) {
            List<EntityTracker.Hotspot> hotspots = plugin.tracker().hotspots(
                    Math.max(1, cfg.getInt("analyzer.hotspot-min-entities", 100)), 1);
            lastHotspotScanNanos = nowNanos;
            if (!hotspots.isEmpty()) {
                EntityTracker.Hotspot h = hotspots.get(0);
                alerts.raise("hotspot:" + h.worldId() + ":" + h.chunkX() + ":" + h.chunkZ(), "entities", Severity.WARNING,
                        "/sourcecore chunks info " + h.worldName() + " " + h.chunkX() + " " + h.chunkZ(), "alerts.hotspot",
                        Messenger.p("world", h.worldName()), Messenger.p("x", h.chunkX()), Messenger.p("z", h.chunkZ()),
                        Messenger.p("count", h.total()), Messenger.p("category", h.dominant().name().toLowerCase(Locale.ROOT)));
            }
        }
    }

ale.ROOT)));
            }
        }
    }

    public static String fmt(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
