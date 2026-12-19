package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import net.kyori.adventure.key.Key;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Revisa config.yml al arrancar y al recargar. Devuelve los problemas; el plugin usa valores seguros si algo falla. */
public final class ConfigValidator {

    private static final Pattern COMMAND = Pattern.compile("[a-z0-9_]{1,32}");

    private final SourceGamesRuntime plugin;

    public ConfigValidator(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    public List<String> validate() {
        List<String> e = new ArrayList<>();
        ConfigurationSection c = plugin.getConfig();

        enumCheck(e, c, "language", List.of("es", "en"));

        range(e, c, "events.interval-min-minutes", 1, 240);
        range(e, c, "events.interval-max-minutes", 1, 720);
        if (c.getInt("events.interval-max-minutes", 30) < c.getInt("events.interval-min-minutes", 15)) {
            e.add("events.interval-max-minutes no puede ser menor que events.interval-min-minutes");
        }
        range(e, c, "events.signup-seconds", 10, 600);
        range(e, c, "events.countdown-seconds", 3, 30);
        range(e, c, "events.max-players", 2, 32);

        if (c.getBoolean("schedule.enabled", false) && c.getStringList("schedule.times").isEmpty()) {
            e.add("schedule.enabled está activo pero schedule.times está vacío");
        }
        for (String t : c.getStringList("schedule.times")) {
            if (!SafetyRules.validTime(t)) e.add("schedule.times: hora no válida: " + t);
        }

        range(e, c, "lobby.radius", 1, 200);
        range(e, c, "world-control.time", 0, 23999);
        enumCheck(e, c, "world-control.weather", List.of("clear", "rain", "thunder"));
        range(e, c, "holograms.height", 0, 10);
        enumCheck(e, c, "holograms.mode", List.of("event", "always"));
        enumCheck(e, c, "bossbar.color", names(BarColor.values()));
        enumCheck(e, c, "bossbar.style", names(BarStyle.values()));

        ConfigurationSection sounds = c.getConfigurationSection("sounds");
        if (sounds == null) {
            e.add("falta la sección sounds");
        } else {
            for (String key : sounds.getKeys(false)) {
                String base = "sounds." + key;
                range(e, c, base + ".volume", 0, 2);
                range(e, c, base + ".pitch", 0.5, 2);
                try {
                    Key.key(c.getString(base + ".sound", ""));
                } catch (RuntimeException ex) {
                    e.add(base + ".sound no es un sonido válido");
                }
            }
        }

        for (String w : c.getStringList("events.allowed-worlds")) {
            if (org.bukkit.Bukkit.getWorld(w) == null) e.add("events.allowed-worlds: el mundo " + w + " no está cargado (aviso)");
        }
        for (String w : c.getStringList("world-control.worlds")) {
            if (org.bukkit.Bukkit.getWorld(w) == null) e.add("world-control.worlds: el mundo " + w + " no está cargado (aviso)");
        }
        range(e, c, "maps.max-blocks", 1000, 300000);
        range(e, c, "maps.restore-per-tick", 100, 10000);
        range(e, c, "rewards.multiplier", 0, 100);
        try {
            SafetyRules.resolveDataFile(plugin.getDataFolder().toPath(), c.getString("stats.database-file", ""));
        } catch (IllegalArgumentException ex) {
            e.add("stats.database-file no es segura: " + ex.getMessage());
        }
        range(e, c, "backups.keep", 1, 100);

        enumCheck(e, c, "match.return-to", List.of("original", "lobby", "spawn"));
        enumCheck(e, c, "match.fallback", List.of("lobby", "command"));
        if ("command".equalsIgnoreCase(c.getString("match.fallback", "lobby"))
                && c.getString("match.command", "").isBlank()) {
            e.add("match.fallback es command pero match.command está vacío");
        }

        enumCheck(e, c, "match-commands.mode", List.of("all", "listed"));
        for (String list : List.of("match-commands.allowed", "match-commands.blocked")) {
            for (String cmd : c.getStringList(list)) {
                if (!COMMAND.matcher(cmd.trim().toLowerCase(Locale.ROOT)).matches()) {
                    e.add(list + ": nombre de comando no válido: " + cmd);
                }
            }
        }
        if (!c.getStringList("match-commands.allowed").stream()
                .anyMatch(x -> "games".equalsIgnoreCase(x.trim()))) {
            e.add("match-commands.allowed debe incluir games, o nadie podrá usar /games durante una partida");
        }
        return e;
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    private static void range(List<String> e, ConfigurationSection c, String key, double min, double max) {
        if (!c.contains(key)) {
            e.add(key + " falta en config.yml");
            return;
        }
        double v = c.getDouble(key);
        if (!SafetyRules.inRange(v, min, max)) {
            e.add(key + " debe ser un número finito entre " + min + " y " + max + " (valor: " + v + ")");
        }
    }

    private static void enumCheck(List<String> e, ConfigurationSection c, String key, Iterable<String> allowed) {
        String v = c.getString(key, "");
        for (String ok : allowed) {
            if (ok.equalsIgnoreCase(v)) return;
        }
        e.add(key + " debe ser uno de " + allowed + " (valor: " + v + ")");
    }
}
