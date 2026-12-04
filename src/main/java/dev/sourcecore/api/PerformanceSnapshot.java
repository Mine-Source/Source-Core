package dev.sourcecore.api;

/**
 * Muestra instantánea del rendimiento del servidor.
 *
 * @param tps             TPS de la última muestra (media de 1 minuto de Paper, limitada a 20)
 * @param mspt            tiempo medio de tick en milisegundos
 * @param heapUsedBytes   memoria heap en uso (incluye objetos recolectables, no implica una fuga)
 * @param heapMaxBytes    memoria heap máxima de la JVM
 * @param onlinePlayers   jugadores conectados
 * @param loadedChunks    chunks cargados en todos los mundos
 * @param entities        entidades en todos los mundos
 * @param cpuLoad         carga de CPU del proceso (0.0 - 1.0) o -1 si no hay datos fiables
 * @param gcTimePercent   porcentaje de tiempo dedicado a GC durante el intervalo de la muestra
 * @param timestampMillis momento de la muestra
 */
public record PerformanceSnapshot(
        double tps,
        double mspt,
        long heapUsedBytes,
        long heapMaxBytes,
        int onlinePlayers,
        int loadedChunks,
        int entities,
        double cpuLoad,
        double gcTimePercent,
        long timestampMillis) {

    /** Porcentaje del heap máximo ocupado actualmente (0-100). */
    public double heapUsedPercent() {
        return heapMaxBytes <= 0 ? 0.0 : heapUsedBytes * 100.0 / heapMaxBytes;
    }
}
