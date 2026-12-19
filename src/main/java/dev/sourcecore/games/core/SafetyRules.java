package dev.sourcecore.games.core;

import java.nio.file.Path;
import java.util.regex.Pattern;

/** Pure validation rules shared by startup checks and automated tests. */
public final class SafetyRules {

    private static final Pattern ARENA_NAME = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

    private SafetyRules() {}

    public static boolean validArenaName(String name) {
        return name != null && ARENA_NAME.matcher(name).matches();
    }

    public static boolean validTime(String value) {
        return value != null && TIME.matcher(value.trim()).matches();
    }

    public static boolean inRange(double value, double min, double max) {
        return Double.isFinite(value) && value >= min && value <= max;
    }

    public static int boundedInt(int value, int fallback, int min, int max) {
        return value < min || value > max ? fallback : value;
    }

    /** Scheduled events must never bypass the master automatic-events switch. */
    public static boolean scheduleArmed(boolean eventsEnabled, boolean scheduleEnabled) {
        return eventsEnabled && scheduleEnabled;
    }

    /**
     * Resolve a configured data file strictly below the plugin data folder.
     * Absolute paths and lexical traversal are rejected.
     */
    public static Path resolveDataFile(Path dataFolder, String configuredPath) {
        if (dataFolder == null || configuredPath == null || configuredPath.isBlank()) {
            throw new IllegalArgumentException("La ruta de datos está vacía.");
        }
        String portable = configuredPath.replace('\\', '/');
        if (portable.matches("^[A-Za-z]:.*") || portable.startsWith("/")) {
            throw new IllegalArgumentException("La ruta de datos debe ser relativa a la carpeta del plugin.");
        }
        for (String segment : portable.split("/")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("La ruta de datos no puede salir de la carpeta del plugin.");
            }
        }
        Path relative;
        try {
            relative = Path.of(portable);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("La ruta de datos no es válida.", ex);
        }
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("La ruta de datos debe ser relativa a la carpeta del plugin.");
        }
        Path base = dataFolder.toAbsolutePath().normalize();
        Path resolved = base.resolve(relative).normalize();
        if (!resolved.startsWith(base) || resolved.equals(base)) {
            throw new IllegalArgumentException("La ruta de datos debe permanecer dentro de la carpeta del plugin.");
        }
        return resolved;
    }
}
