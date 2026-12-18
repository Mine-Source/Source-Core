package dev.sourcecore.performance;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.Optional;

/**
 * Presupuesto adaptativo para reducir únicamente trabajo interno de SourceCore cuando el servidor
 * mantiene presión de rendimiento. Nunca cambia reglas del juego, elimina entidades ni altera
 * configuración de otros plugins.
 */
public final class PerformanceBudget {

    public enum Tier {
        NORMAL(1.0),
        DEGRADED(0.75),
        CRITICAL(0.50);

        private final double workMultiplier;

        Tier(double workMultiplier) {
            this.workMultiplier = workMultiplier;
        }

        public double workMultiplier() {
            return workMultiplier;
        }
    }

    public record Transition(Tier previous, Tier current, String reason) {
    }

    private volatile Tier tier = Tier.NORMAL;
    private volatile String reason = "estable";
    private volatile long changedAtNanos = System.nanoTime();

    private int degradedStreak;
    private int criticalStreak;
    private int recoveryStreak;

    public Tier tier() {
        return tier;
    }

    public String reason() {
        return reason;
    }

    public long changedAtNanos() {
        return changedAtNanos;
    }

    public boolean isDegraded() {
        return tier != Tier.NORMAL;
    }

    public boolean isCritical() {
        return tier == Tier.CRITICAL;
    }

    /** Reduce el tamaño de un lote sin permitir que llegue a cero. */
    public int scaleWork(int configured, int minimum) {
        int floor = Math.max(1, minimum);
        int safe = Math.max(floor, configured);
        return Math.max(floor, (int) Math.floor(safe * tier.workMultiplier()));
    }

    /** Reduce el presupuesto de CPU por tick manteniendo un mínimo para garantizar progreso. */
    public long scaleWorkNanos(long configured, long minimumNanos) {
        long floor = Math.max(1L, minimumNanos);
        long safe = Math.max(floor, configured);
        return Math.max(floor, (long) (safe * tier.workMultiplier()));
    }

    /** En estado crítico se posponen diagnósticos secundarios, no operaciones de juego. */
    public boolean shouldDeferNonCriticalWork() {
        return tier == Tier.CRITICAL;
    }

    /**
     * Actualiza el nivel usando medias ya calculadas por PerformanceModule.
     * Las subidas requieren muestras sostenidas; las bajadas usan umbrales de recuperación
     * e histéresis para evitar oscilaciones.
     */
    public synchronized Optional<Transition> update(double tps, double mspt, double heapPercent,
                                                      double gcPercent, double cpuLoad,
                                                      YamlConfiguration config) {
        if (config == null || !config.getBoolean("adaptive.enabled", true)) {
            return reset();
        }
        if (!valid(tps) && !valid(mspt) && !valid(heapPercent) && !valid(gcPercent) && !valid(cpuLoad)) {
            return Optional.empty();
        }

        double degradedMspt = decimal(config, "adaptive.degraded-mspt", 42.0, 10.0, 200.0);
        double criticalMspt = Math.max(degradedMspt + 1.0,
                decimal(config, "adaptive.critical-mspt", 48.0, 11.0, 250.0));
        double recoverMspt = Math.min(degradedMspt - 1.0,
                decimal(config, "adaptive.recover-mspt", 30.0, 1.0, 199.0));

        double degradedTps = decimal(config, "adaptive.degraded-tps", 18.0, 1.0, 20.0);
        double criticalTps = Math.min(degradedTps - 0.5,
                decimal(config, "adaptive.critical-tps", 12.0, 1.0, 19.5));
        double recoverTps = Math.max(degradedTps + 0.5,
                decimal(config, "adaptive.recover-tps", 19.5, 1.0, 20.0));

        double degradedHeap = decimal(config, "adaptive.degraded-heap-percent", 85.0, 1.0, 100.0);
        double criticalHeap = Math.max(degradedHeap,
                decimal(config, "adaptive.critical-heap-percent", 92.0, 1.0, 100.0));
        double recoverHeap = Math.min(degradedHeap,
                decimal(config, "adaptive.recover-heap-percent", 80.0, 0.0, 100.0));

        double degradedGc = decimal(config, "adaptive.degraded-gc-percent", 15.0, 0.0, 100.0);
        double criticalGc = Math.max(degradedGc,
                decimal(config, "adaptive.critical-gc-percent", 25.0, 0.0, 100.0));
        double recoverGc = Math.min(degradedGc,
                decimal(config, "adaptive.recover-gc-percent", 8.0, 0.0, 100.0));

        double degradedCpu = decimal(config, "adaptive.degraded-cpu-load", 0.90, 0.1, 1.0);
        double criticalCpu = Math.max(degradedCpu,
                decimal(config, "adaptive.critical-cpu-load", 0.98, 0.1, 1.0));
        double recoverCpu = Math.min(degradedCpu,
                decimal(config, "adaptive.recover-cpu-load", 0.75, 0.0, 1.0));

        boolean msptCritical = valid(mspt) && mspt >= criticalMspt;
        boolean tpsCritical = valid(tps) && tps <= criticalTps;
        boolean memoryCritical = valid(gcPercent) && gcPercent >= criticalGc
                && valid(heapPercent) && heapPercent >= criticalHeap;
        boolean cpuCritical = valid(cpuLoad) && cpuLoad >= criticalCpu && (msptCritical || tpsCritical);
        boolean critical = msptCritical || tpsCritical || memoryCritical || cpuCritical;

        boolean cpuPressure = valid(cpuLoad) && cpuLoad >= degradedCpu
                && ((valid(mspt) && mspt >= degradedMspt * 0.80)
                || (valid(tps) && tps <= degradedTps + 1.0));
        boolean memoryPressure = valid(gcPercent) && gcPercent >= degradedGc
                && valid(heapPercent) && heapPercent >= degradedHeap;
        boolean degraded = critical || (valid(mspt) && mspt >= degradedMspt)
                || (valid(tps) && tps <= degradedTps) || memoryPressure || cpuPressure;

        boolean recovered = (!valid(mspt) || mspt <= recoverMspt)
                && (!valid(tps) || tps >= recoverTps)
                && (!valid(heapPercent) || heapPercent <= recoverHeap)
                && (!valid(gcPercent) || gcPercent <= recoverGc)
                && (!valid(cpuLoad) || cpuLoad <= recoverCpu);

        criticalStreak = critical ? criticalStreak + 1 : 0;
        degradedStreak = degraded && !critical ? degradedStreak + 1 : 0;
        recoveryStreak = recovered ? recoveryStreak + 1 : 0;

        int degradedSamples = integer(config, "adaptive.degraded-samples", 3, 1, 20);
        int criticalSamples = integer(config, "adaptive.critical-samples", 2, 1, 20);
        int recoverySamples = integer(config, "adaptive.recovery-samples", 5, 1, 40);
        long minimumHoldNanos = integer(config, "adaptive.minimum-tier-duration-seconds", 15, 0, 600)
                * 1_000_000_000L;
        boolean canRelax = System.nanoTime() - changedAtNanos >= minimumHoldNanos;

        if (tier != Tier.CRITICAL && criticalStreak >= criticalSamples) {
            return transition(Tier.CRITICAL, pressureReason(tps, mspt, heapPercent, gcPercent, cpuLoad));
        }
        if (tier == Tier.NORMAL && degradedStreak >= degradedSamples) {
            return transition(Tier.DEGRADED, pressureReason(tps, mspt, heapPercent, gcPercent, cpuLoad));
        }
        if (tier == Tier.CRITICAL && degradedStreak >= degradedSamples && canRelax) {
            return transition(Tier.DEGRADED, "presión reducida; " + pressureReason(tps, mspt, heapPercent, gcPercent, cpuLoad));
        }
        if (tier != Tier.NORMAL && recoveryStreak >= recoverySamples && canRelax) {
            return transition(Tier.NORMAL, "métricas recuperadas");
        }
        return Optional.empty();
    }

    public synchronized Optional<Transition> reset() {
        degradedStreak = 0;
        criticalStreak = 0;
        recoveryStreak = 0;
        if (tier == Tier.NORMAL) {
            reason = "estable";
            return Optional.empty();
        }
        return transition(Tier.NORMAL, "monitor adaptativo desactivado");
    }

    private Optional<Transition> transition(Tier next, String nextReason) {
        Tier previous = tier;
        tier = next;
        reason = nextReason == null || nextReason.isBlank() ? "sin detalle" : nextReason;
        changedAtNanos = System.nanoTime();
        degradedStreak = 0;
        criticalStreak = 0;
        recoveryStreak = 0;
        return Optional.of(new Transition(previous, next, reason));
    }

    private static boolean valid(double value) {
        return Double.isFinite(value) && value >= 0.0;
    }

    private static double decimal(YamlConfiguration config, String path, double fallback, double min, double max) {
        double value = config.getDouble(path, fallback);
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static int integer(YamlConfiguration config, String path, int fallback, int min, int max) {
        return Math.max(min, Math.min(max, config.getInt(path, fallback)));
    }

    private static String pressureReason(double tps, double mspt, double heap, double gc, double cpu) {
        if (valid(mspt) && mspt >= 42.0) return "MSPT=" + PerformanceModule.fmt(mspt);
        if (valid(tps) && tps <= 18.0) return "TPS=" + PerformanceModule.fmt(tps);
        if (valid(gc) && valid(heap) && gc >= 15.0 && heap >= 85.0) {
            return "GC=" + PerformanceModule.fmt(gc) + "%, heap=" + PerformanceModule.fmt(heap) + "%";
        }
        if (valid(cpu)) return "CPU=" + PerformanceModule.fmt(cpu * 100.0) + "%";
        return "presión sostenida de rendimiento";
    }
}
