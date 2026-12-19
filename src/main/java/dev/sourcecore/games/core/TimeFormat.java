package dev.sourcecore.games.core;

/** Formato de tiempos para hologramas y mensajes: m:ss. */
public final class TimeFormat {

    private TimeFormat() {}

    /** Tiempo con centésimas: m:ss.cc */
    public static String formatMillis(long millis) {
        long ms = Math.max(0, millis);
        return String.format("%d:%02d.%02d", ms / 60000, (ms / 1000) % 60, (ms % 1000) / 10);
    }

    public static String format(int seconds) {
        int s = Math.max(0, seconds);
        return String.format("%d:%02d", s / 60, s % 60);
    }
}
