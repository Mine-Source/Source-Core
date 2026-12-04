package dev.sourcecore.util;

/** Conversión de ángulos a puntos cardinales. */
public final class Compass {

    private static final String[] KEYS = {"s", "sw", "w", "nw", "n", "ne", "e", "se"};

    private Compass() {
    }

    /** Sufijo de clave de dirección (n, ne, e, se, s, sw, w, nw) para un yaw de Minecraft. */
    public static String directionKey(float yaw) {
        double normalized = ((yaw % 360.0) + 360.0) % 360.0; // 0 = sur, 90 = oeste, 180 = norte, 270 = este
        int index = (int) Math.round(normalized / 45.0) % 8;
        return KEYS[index];
    }

    /** Rumbo en grados (0 = norte, 90 = este) a partir del yaw de Minecraft. */
    public static int bearing(float yaw) {
        double normalized = ((yaw % 360.0) + 360.0) % 360.0;
        return (int) Math.round((normalized + 180.0) % 360.0);
    }
}
