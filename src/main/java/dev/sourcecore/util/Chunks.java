package dev.sourcecore.util;

import org.bukkit.Chunk;
import org.bukkit.Location;

/** Utilidades para claves de chunk compactas. */
public final class Chunks {

    private Chunks() {
    }

    public static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public static int x(long key) {
        return (int) (key >> 32);
    }

    public static int z(long key) {
        return (int) key;
    }

    public static long key(Chunk chunk) {
        return key(chunk.getX(), chunk.getZ());
    }

    public static long key(Location location) {
        return key(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    public static long keyOfBlock(int blockX, int blockZ) {
        return key(blockX >> 4, blockZ >> 4);
    }

    /** Clave de bloque compacta (x,z de 26 bits y y de 12 bits). */
    public static long blockKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }
}
