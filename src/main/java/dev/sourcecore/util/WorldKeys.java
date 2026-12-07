package dev.sourcecore.util;

/**
 * Codifica nombres de mundos usados como claves de ConfigurationSection.
 * Bukkit usa el punto como separador de rutas, aunque los nombres de mundo pueden contenerlo.
 */
public final class WorldKeys {

    private static final String PREFIX = "~sc~";

    private WorldKeys() {
    }

    public static String encode(String worldName) {
        if (!worldName.contains(".") && !worldName.contains("%") && !worldName.startsWith(PREFIX)) {
            return worldName;
        }
        return PREFIX + worldName.replace("%", "%25").replace(".", "%2E");
    }

    public static String decode(String key) {
        if (!key.startsWith(PREFIX)) {
            return key;
        }
        String escaped = key.substring(PREFIX.length());
        return escaped.replace("%2E", ".").replace("%2e", ".").replace("%25", "%");
    }
}
