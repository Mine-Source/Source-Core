package dev.sourcecore.util;

import org.bukkit.Bukkit;

import java.lang.reflect.Method;

/**
 * Adaptador de capacidades opcionales del servidor. No enlaza estáticamente con métodos
 * exclusivos de Paper, por lo que la clase también puede cargarse en Spigot.
 */
public final class Platform {

    private Platform() {
    }

    /** TPS (media de 1 minuto), o -1 cuando la plataforma no expone la métrica. */
    public static double tps() {
        Object value = invokeStatic(Bukkit.class, "getTPS");
        if (value instanceof double[] tps && tps.length > 0 && Double.isFinite(tps[0])) {
            return Math.min(20.0, tps[0]);
        }
        return -1.0;
    }

    /** Tiempo medio de tick en ms, o -1 cuando no está disponible. */
    public static double mspt() {
        Object value = invokeStatic(Bukkit.class, "getAverageTickTime");
        return value instanceof Number number && Double.isFinite(number.doubleValue())
                ? number.doubleValue() : -1.0;
    }

    /**
     * Contador monotónico de ticks. En Paper usa el contador nativo; en Spigot
     * devuelve una aproximación basada en reloj monotónico (20 ticks/s).
     */
    public static long currentTick() {
        Object value = invokeStatic(Bukkit.class, "getCurrentTick");
        return value instanceof Number number ? number.longValue() : System.nanoTime() / 50_000_000L;
    }

    public static boolean isPaper() {
        try {
            Class.forName("io.papermc.paper.event.player.AsyncChatEvent", false, Platform.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }

    private static Object invokeStatic(Class<?> owner, String methodName) {
        try {
            Method method = owner.getMethod(methodName);
            return method.invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }
}
