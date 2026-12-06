package dev.sourcecore.config;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Perfiles de servidor del asistente de configuración. Cada perfil aplica valores razonables y
 * explicables a los límites, a los módulos y a la protección. Los cambios se escriben en la
 * configuración en memoria; quien llama decide cuándo guardarlos (con copia de seguridad).
 */
public final class Profiles {

    /** Intensidad de los límites: multiplica los valores numéricos del perfil. */
    public enum Intensity {
        STRICT(0.7), BALANCED(1.0), PERMISSIVE(1.5);

        private final double factor;

        Intensity(double factor) {
            this.factor = factor;
        }

        int scale(int value) {
            return value <= 0 ? 0 : Math.max(1, (int) Math.round(value * factor));
        }
    }

    public record Profile(String id, Material icon, Map<String, Boolean> moduleOverrides, Map<String, Integer> entityPerChunk,
                          Map<String, Integer> blockPerChunk, String redstoneMode, int pearlCooldown) {
    }

    private static final Map<String, Integer> ENTITY_DEFAULT = ordered(
            "HOSTILE", 80, "ANIMAL", 80, "WATER", 40, "AMBIENT", 20, "OTHER_LIVING", 80);

    public static final List<Profile> ALL = List.of(
            new Profile("survival", Material.OAK_SAPLING, Map.of(),
                    ordered("HOSTILE", 80, "ANIMAL", 60, "WATER", 40, "AMBIENT", 20, "OTHER_LIVING", 80),
                    Map.of(), "ALERT", 0),
            new Profile("skyblock", Material.GRASS_BLOCK, Map.of("block-limiter", true),
                    ordered("HOSTILE", 40, "ANIMAL", 40, "WATER", 20, "AMBIENT", 10, "VILLAGER", 40, "OTHER_LIVING", 40),
                    ordered("HOPPER", 40, "CHEST", 100, "PISTON", 50, "STICKY_PISTON", 50, "CACTUS", 100), "ALERT", 0),
            new Profile("factions", Material.IRON_SWORD, Map.of("block-limiter", true, "redstone-limiter", true),
                    ordered("HOSTILE", 60, "ANIMAL", 40, "WATER", 30, "AMBIENT", 15, "OTHER_LIVING", 40),
                    ordered("HOPPER", 60, "CHEST", 150, "PISTON", 60, "STICKY_PISTON", 60), "ALERT", 10),
            new Profile("creative", Material.GOLDEN_PICKAXE, Map.of(),
                    ordered("HOSTILE", 120, "ANIMAL", 100, "WATER", 60, "AMBIENT", 30, "VILLAGER", 100, "OTHER_LIVING", 100),
                    Map.of(), "ALERT", 0),
            new Profile("minigames", Material.FIREWORK_ROCKET, Map.of("afk", false, "guide", false, "entity-limiter", false,
                    "item-stacking", false, "redstone-limiter", false, "block-limiter", false),
                    ordered("HOSTILE", 100, "ANIMAL", 80, "WATER", 50, "AMBIENT", 25, "OTHER_LIVING", 80),
                    Map.of(), "ALERT", 0),
            new Profile("general-purpose", Material.COMPASS, Map.of(),
                    ENTITY_DEFAULT,
                    ordered("HOPPER", 100, "CHEST", 200, "PISTON", 100, "STICKY_PISTON", 100, "CACTUS", 200), "ALERT", 0));

    private Profiles() {
    }

    private static Map<String, Integer> ordered(Object... pairs) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    public static Profile get(String id) {
        for (Profile profile : ALL) {
            if (profile.id().equals(id)) {
                return profile;
            }
        }
        return ALL.get(ALL.size() - 1);
    }

    /** Módulos que quedan activos con ese perfil (por defecto todos menos block-limiter). */
    public static boolean moduleEnabled(Profile profile, String moduleId) {
        Boolean override = profile.moduleOverrides().get(moduleId);
        if (override != null) {
            return override;
        }
        return !moduleId.equals("block-limiter");
    }

    /** Aplica límites, modo de redstone, cooldown de perlas y perfil de rendimiento (sin guardar). */
    public static void applyPreset(SourceCorePlugin plugin, Profile profile, Intensity intensity) {
        YamlConfiguration limits = plugin.configs().get("limits.yml");
        replace(limits, "entity-limiter.per-chunk.categories", profile.entityPerChunk(), intensity);
        replace(limits, "block-limiter.per-chunk", profile.blockPerChunk(), intensity);
        limits.set("redstone-limiter.mode", profile.redstoneMode());
        plugin.configs().get("config.yml").set("protection.ender-pearls.cooldown-seconds", profile.pearlCooldown());
        plugin.configs().get("performance.yml").set("profile", profile.id());
    }

    private static void replace(YamlConfiguration cfg, String path, Map<String, Integer> values, Intensity intensity) {
        cfg.set(path, null);
        var section = cfg.createSection(path);
        for (Map.Entry<String, Integer> entry : values.entrySet()) {
            section.set(entry.getKey(), intensity.scale(entry.getValue()));
        }
    }

    /** Aplica el estado de módulos del perfil a modules.yml (sin guardar). */
    public static void applyModules(SourceCorePlugin plugin, Profile profile) {
        YamlConfiguration modules = plugin.configs().get("modules.yml");
        for (String id : plugin.modules().ids()) {
            modules.set("modules." + id, moduleEnabled(profile, id));
        }
    }
}
