package dev.sourcecore.performance;

import dev.sourcecore.util.Chunks;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChunkRadiusQueryTest {

    @Test
    void includesCenterChunkEvenWhenRadiusIsSmallerThanChunk() {
        Map<Long, Integer> chunks = Map.of(Chunks.key(-4, 7), 3);
        assertEquals(3, ChunkRadiusQuery.count(chunks, -4, 7, -63.5, 112.5, 1, value -> value));
    }

    @Test
    void includesNeighborChunksThatPartiallyIntersectRadiusToAvoidUndercounting() {
        Map<Long, Integer> chunks = Map.of(
                Chunks.key(0, 0), 2,
                Chunks.key(1, 0), 5,
                Chunks.key(0, 1), 7);
        assertEquals(14, ChunkRadiusQuery.count(chunks, 0, 0, 8.0, 8.0, 16, value -> value));
    }

    @Test
    void includesAdjacentChunkWhenRadiusCrossesChunkBoundary() {
        Map<Long, Integer> chunks = Map.of(
                Chunks.key(0, 0), 3,
                Chunks.key(1, 0), 7);
        assertEquals(10, ChunkRadiusQuery.count(chunks, 0, 0, 15.5, 8.0, 1, value -> value));
    }

    @Test
    void supportsNegativeCoordinatesAndBothAdaptiveStrategies() {
        Map<Long, Integer> sparse = new HashMap<>();
        sparse.put(Chunks.key(-12, -9), 4);
        sparse.put(Chunks.key(-11, -9), 2);
        sparse.put(Chunks.key(-12, -8), 3);
        assertEquals(reference(sparse, -12, -9, -184.0, -136.0, 32),
                ChunkRadiusQuery.count(sparse, -12, -9, -184.0, -136.0, 32, value -> value));

        Map<Long, Integer> dense = new HashMap<>();
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) {
                dense.put(Chunks.key(x, z), 1 + Math.floorMod(x * 31 + z * 17, 9));
            }
        }
        assertEquals(reference(dense, -12, -9, -184.0, -136.0, 512),
                ChunkRadiusQuery.count(dense, -12, -9, -184.0, -136.0, 512, value -> value));
    }

    @Test
    void rejectsInvalidRadiusAndCoordinates() {
        Map<Long, Integer> chunks = Map.of(Chunks.key(0, 0), 1);
        assertThrows(IllegalArgumentException.class,
                () -> ChunkRadiusQuery.count(chunks, 0, 0, 0, 0, -1, value -> value));
        assertThrows(IllegalArgumentException.class,
                () -> ChunkRadiusQuery.count(chunks, 0, 0, Double.NaN, 0, 1, value -> value));
    }

    @Test
    void adaptiveResultMatchesReferenceAcrossDeterministicRandomCases() {
        Random random = new Random(0x5C0A_CE01L);
        int[] radii = {1, 16, 32, 64, 128, 256, 512};
        int[] sizes = {1, 8, 40, 250, 2_000, 5_000};
        for (int sample = 0; sample < 2_000; sample++) {
            int centerX = random.nextInt(2_001) - 1_000;
            int centerZ = random.nextInt(2_001) - 1_000;
            double x = centerX * 16.0 + random.nextDouble() * 16.0;
            double z = centerZ * 16.0 + random.nextDouble() * 16.0;
            int radius = radii[random.nextInt(radii.length)];
            int size = sizes[random.nextInt(sizes.length)];
            Map<Long, Integer> chunks = new HashMap<>();
            for (int n = 0; n < size; n++) {
                int chunkX = centerX + random.nextInt(201) - 100;
                int chunkZ = centerZ + random.nextInt(201) - 100;
                chunks.put(Chunks.key(chunkX, chunkZ), 1 + random.nextInt(30));
            }
            assertEquals(reference(chunks, centerX, centerZ, x, z, radius),
                    ChunkRadiusQuery.count(chunks, centerX, centerZ, x, z, radius, value -> value),
                    "sample=" + sample + ", radius=" + radius + ", indexSize=" + chunks.size());
        }
    }

    private static int reference(Map<Long, Integer> chunks, int centerX, int centerZ,
                                 double x, double z, int radius) {
        int span = (radius >> 4) + 1;
        double radiusSquared = (double) radius * radius;
        int total = 0;
        for (int chunkX = centerX - span; chunkX <= centerX + span; chunkX++) {
            for (int chunkZ = centerZ - span; chunkZ <= centerZ + span; chunkZ++) {
                if ((chunkX != centerX || chunkZ != centerZ)
                        && nearestSquared(x, z, chunkX, chunkZ) > radiusSquared) {
                    continue;
                }
                total += chunks.getOrDefault(Chunks.key(chunkX, chunkZ), 0);
            }
        }
        return total;
    }

    private static double nearestSquared(double x, double z, int chunkX, int chunkZ) {
        double minX = chunkX * 16.0;
        double minZ = chunkZ * 16.0;
        double dx = x < minX ? minX - x : Math.max(0.0, x - (minX + 16.0));
        double dz = z < minZ ? minZ - z : Math.max(0.0, z - (minZ + 16.0));
        return dx * dx + dz * dz;
    }
}
