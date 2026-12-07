package dev.sourcecore.util;

/**
 * Codifica nombres de mundos usados como claves de ConfigurationSection.
 * Bukkit usa el punto como separador de rutas, aunque los nombres de mundo pueden contenerlo.
 */
public final class WorldKeys {

    private WorldKeys() {
    }

    public static String encode(String worldName) {
        return worldName.replace("%", "%25").replace(".", "%2E");
    }

    public static String decode(String key) {
        return key.replace("%2E", ".").replace("%2e", ".").replace("%25", "%");
    }
}
