package dev.sourcecore.performance;

import dev.sourcecore.util.Chunks;

import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Consulta eficiente del índice de chunks dentro de un radio horizontal.
 * Cuenta conservadoramente cualquier chunk que intersecte el círculo; puede sobrecontar en los bordes, pero nunca omite un chunk cercano.
 */
final class ChunkRadiusQuery {

    private ChunkRadiusQuery() {
    }

    static <T> int count(Map<Long, T> chunks, int centerX, int centerZ,
                         double x, double z, int radiusBlocks, ToIntFunction<T> value) {
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        if (radiusBlocks < 0 || !Double.isFinite(x) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("Radio y coordenadas deben ser finitos y el radio no negativo");
        }

        int span = (radiusBlocks >> 4) + 1;
        double radiusSquared = (double) radiusBlocks * radiusBlocks;
        long gridCells = (2L * span + 1L) * (2L * span + 1L);
        int total = 0;

        // Para radios pequeños, las consultas directas al índice son más baratas. Para radios grandes,
        // recorrer solo los chunks que contienen entidades evita miles de búsquedas vacías.
        if (gridCells <= chunks.size()) {
            for (int chunkX = centerX - span; chunkX <= centerX + span; chunkX++) {
                for (int chunkZ = centerZ - span; chunkZ <= centerZ + span; chunkZ++) {
                    if ((chunkX != centerX || chunkZ != centerZ)
                            && nearestSquared(x, z, chunkX, chunkZ) > radiusSquared) {
                        continue;
                    }
                    T chunk = chunks.get(Chunks.key(chunkX, chunkZ));
                    if (chunk != null) {
                        total += value.applyAsInt(chunk);
                    }
                }
            }
        } else {
            for (Map.Entry<Long, T> entry : chunks.entrySet()) {
                long key = entry.getKey();
                int chunkX = Chunks.x(key);
                int chunkZ = Chunks.z(key);
                if (chunkX < centerX - span || chunkX > centerX + span
                        || chunkZ < centerZ - span || chunkZ > centerZ + span) {
                    continue;
                }
                if ((chunkX != centerX || chunkZ != centerZ)
                        && nearestSquared(x, z, chunkX, chunkZ) > radiusSquared) {
                    continue;
                }
                total += value.applyAsInt(entry.getValue());
            }
        }
        return total;
    }

    /** Distancia mínima al rectángulo del chunk; incluye chunks parcialmente intersectados. */
    private static double nearestSquared(double x, double z, int chunkX, int chunkZ) {
        double minX = chunkX * 16.0;
        double minZ = chunkZ * 16.0;
        double dx = x < minX ? minX - x : Math.max(0.0, x - (minX + 16.0));
        double dz = z < minZ ? minZ - z : Math.max(0.0, z - (minZ + 16.0));
        return dx * dx + dz * dz;
    }
}
