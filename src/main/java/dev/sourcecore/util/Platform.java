package dev.sourcecore.util;

import org.bukkit.Bukkit;

/**
 * Adaptador de plataforma: aísla las llamadas específicas de Paper (TPS y tiempo de tick) para que un
 * servidor sin ellas degrade a "dato no disponible" en lugar de fallar.
 */
public final class Platform {

    private Platform() {
    }

    /** TPS (media de 1 minuto) limitado a 20.0, o -1 si la plataforma no lo ofrece. */
    public static double tps() {
        try {
            double[] tps = Bukkit.getTPS();
            return tps.length == 0 ? -1.0 : Math.min(20.0, tps[0]);
        } catch (NoSuchMethodError | UnsupportedOperationException ex) {
            return -1.0;
        }
    }

    /** Tiempo medio de tick en ms (Paper), o -1 si no está disponible. */
    public static double mspt() {
        try {
            return Bukkit.getAverageTickTime();
        } catch (NoSuchMethodError | UnsupportedOperationException ex) {
            return -1.0;
        }
    }

    public static boolean isPaper() {
        try {
            Class.forName("io.papermc.paper.event.player.AsyncChatEvent");
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }
}
