package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Catálogo de minijuegos disponibles y su configuración en games/*.yml. */
public final class GameRegistry {

    public static final List<String> IDS = List.of(
            "sumo", "knockback", "boxing", "parkour", "dropper", "tntrun", "spleef", "blockparty");

    private final SourceGamesRuntime plugin;
    private final Map<String, YamlConfiguration> configs = new HashMap<>();

    public GameRegistry(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        configs.clear();
        for (String id : IDS) {
            File file = new File(plugin.getDataFolder(), "games/" + id + ".yml");
            configs.put(id, YamlConfiguration.loadConfiguration(file));
        }
    }

    public boolean exists(String id) { return configs.containsKey(id); }

    /** Configuración del juego; si el id no existe, una configuración vacía (evita errores). */
    public YamlConfiguration config(String id) { return configs.getOrDefault(id, new YamlConfiguration()); }

    public boolean isEnabled(String id) {
        return exists(id) && config(id).getBoolean("enabled", true);
    }

    public List<String> enabledIds() {
        return IDS.stream().filter(this::isEnabled).toList();
    }

    public String plainName(String id) {
        return plugin.messages().plain(config(id).getString("name", id));
    }

    public void setEnabled(String id, boolean value) {
        YamlConfiguration cfg = config(id);
        cfg.set("enabled", value);
        try {
            cfg.save(new File(plugin.getDataFolder(), "games/" + id + ".yml"));
        } catch (IOException ex) {
            plugin.getLogger().warning("No se pudo guardar games/" + id + ".yml: " + ex.getMessage());
        }
    }

    /** Crea una instancia nueva del minijuego para una sesión. */
    public MiniGame create(String id, GameSession session) {
        ConfigurationSection cfg = config(id);
        if (cfg == null) throw new IllegalArgumentException("Minijuego desconocido: " + id);
        return switch (id) {
            case "sumo" -> new SumoGame(plugin, session, cfg);
            case "knockback" -> new KnockbackGame(plugin, session, cfg);
            case "boxing" -> new BoxingGame(plugin, session, cfg);
            case "parkour" -> new ParkourGame(plugin, session, cfg);
            case "dropper" -> new DropperGame(plugin, session, cfg);
            case "tntrun" -> new TntRunGame(plugin, session, cfg);
            case "spleef" -> new SpleefGame(plugin, session, cfg);
            case "blockparty" -> new BlockPartyGame(plugin, session, cfg);
            default -> throw new IllegalArgumentException("Minijuego sin implementar: " + id);
        };
    }

    /**
     * Errores de configuración de un juego (lista vacía = correcto). Una arena cuyo juego tiene
     * errores no se abre, y los errores aparecen en la consola al arrancar y en Verificar arena.
     */
    public List<String> validate(String id) {
        List<String> errors = new ArrayList<>();
        if (!configs.containsKey(id)) {
            errors.add("no existe el archivo games/" + id + ".yml");
            return errors;
        }
        YamlConfiguration c = configs.get(id);
        int min = c.getInt("min-players", 2);
        int max = c.getInt("max-players", 8);
        if (min < 1 || max < min || max > 32) {
            errors.add("min-players y max-players deben estar entre 1 y 32, y min-players no puede ser mayor que max-players");
        }
        range(errors, c, "max-duration-seconds", 30, 3600);
        enumCheck(errors, c, "on-hazard", List.of("none", "checkpoint", "spawn", "eliminate"));
        switch (id) {
            case "sumo" -> range(errors, c, "knockback-multiplier", 0.5, 3.0);
            case "knockback" -> {
                range(errors, c, "kills-to-win", 1, 100);
                range(errors, c, "stick-knockback", 1, 5);
            }
            case "boxing" -> {
                range(errors, c, "hits-to-win", 1, 1000);
                if (max != 2) errors.add("boxing es 1 contra 1: max-players debe ser 2");
            }
            case "parkour" -> enumCheck(errors, c, "fall-action", List.of("checkpoint", "spawn", "eliminate"));
            case "dropper" -> enumCheck(errors, c, "fall-action", List.of("spawn", "eliminate"));
            case "tntrun" -> range(errors, c, "break-delay-ticks", 1, 100);
            case "spleef" -> {
                org.bukkit.Material m = org.bukkit.Material.matchMaterial(c.getString("block-material", ""));
                if (m == null || !m.isBlock() || !m.isSolid()) {
                    errors.add("block-material debe ser un bloque sólido, por ejemplo SNOW_BLOCK");
                }
            }
            case "blockparty" -> {
                range(errors, c, "round-seconds", 3, 60);
                range(errors, c, "rounds-min-seconds-floor", 1, Math.max(1, c.getInt("round-seconds", 10)));
                List<String> bad = new ArrayList<>();
                int good = 0;
                for (String name : c.getStringList("colors")) {
                    org.bukkit.Material m = org.bukkit.Material.matchMaterial(name);
                    if (m != null && m.name().endsWith("_WOOL")) good++;
                    else bad.add(name);
                }
                if (good < 2) errors.add("colors necesita al menos 2 lanas válidas (ej: RED_WOOL)");
                if (!bad.isEmpty()) errors.add("colors con valores no válidos: " + String.join(", ", bad));
            }
            default -> { }
        }
        rewards(errors, c);
        return errors;
    }

    private static void rewards(List<String> errors, YamlConfiguration c) {
        if (!c.isConfigurationSection("rewards")) {
            errors.add("falta la sección rewards");
            return;
        }
        rewardBlock(errors, c, "rewards.participation");
        for (int i = 1; i <= 3; i++) {
            if (c.isConfigurationSection("rewards.positions." + i)) rewardBlock(errors, c, "rewards.positions." + i);
        }
        if (c.getBoolean("rewards.random-bonus.enabled", false)) {
            double chance = c.getDouble("rewards.random-bonus.chance", 0.1);
            if (!Double.isFinite(chance) || chance < 0 || chance > 1) {
                errors.add("rewards.random-bonus.chance debe ser un número finito entre 0 y 1");
            }
            rewardBlock(errors, c, "rewards.random-bonus");
        }
    }

    private static void rewardBlock(List<String> errors, YamlConfiguration c, String path) {
        double money = c.getDouble(path + ".money", 0);
        if (!Double.isFinite(money) || money < 0) {
            errors.add(path + ".money debe ser un número finito no negativo");
        }
        if (c.getInt(path + ".points", 0) < 0) errors.add(path + ".points no puede ser negativo");
        for (Map<?, ?> item : c.getMapList(path + ".items")) {
            Object mat = item.get("material");
            org.bukkit.Material m = mat == null ? null : org.bukkit.Material.matchMaterial(String.valueOf(mat));
            if (m == null || !m.isItem()) {
                errors.add(path + ".items: material no válido: " + mat);
            }
            if (item.get("amount") instanceof Number n) {
                double amount = n.doubleValue();
                int maxStack = m == null ? 64 : m.getMaxStackSize();
                if (!Double.isFinite(amount) || amount != Math.rint(amount)
                        || amount < 1 || amount > maxStack) {
                    errors.add(path + ".items: amount debe ser un entero entre 1 y " + maxStack);
                }
            }
        }
        for (Map<?, ?> cmd : c.getMapList(path + ".commands")) {
            Object run = cmd.get("run");
            if (run == null || String.valueOf(run).isBlank()) errors.add(path + ".commands: falta 'run'");
            Object as = cmd.get("as");
            if (as != null && !List.of("console", "player").contains(String.valueOf(as).toLowerCase(Locale.ROOT))) {
                errors.add(path + ".commands: as debe ser console o player");
            }
        }
    }

    private static void range(List<String> errors, YamlConfiguration c, String key, double min, double max) {
        if (!c.contains(key)) {
            errors.add(key + " falta en la configuración");
            return;
        }
        double v = c.getDouble(key);
        if (!Double.isFinite(v) || v < min || v > max) {
            errors.add(key + " debe ser un número finito entre " + min + " y " + max + " (valor: " + v + ")");
        }
    }

    private static void enumCheck(List<String> errors, YamlConfiguration c, String key, List<String> allowed) {
        String v = c.getString(key, "");
        if (!allowed.contains(v)) errors.add(key + " debe ser uno de " + allowed + " (valor: " + v + ")");
    }
}
