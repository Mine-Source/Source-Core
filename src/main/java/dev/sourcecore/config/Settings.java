package dev.sourcecore.config;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/** Registro central de ajustes editables desde la GUI. */
public final class Settings {

    public static final String CFG = "config.yml";
    public static final String PERF = "performance.yml";
    public static final String LIM = "limits.yml";
    public static final String STO = "storage.yml";

    /** Orden de categorías mostrado en la GUI. */
    public static final List<String> CATEGORIES = List.of(
            "general", "player", "afk", "performance", "limits", "protection", "storage");

    private static final Map<String, Setting> ALL = new LinkedHashMap<>();

    static {
        add(Setting.bool("messages-sounds", "general", CFG, "messages.sounds"));
        add(Setting.bool("messages-actionbar", "general", CFG, "messages.actionbar"));
        add(Setting.integer("backups-keep", "general", CFG, "backups.keep", 1, 100, 1));

        add(Setting.integer("speed-max", "player", CFG, "player-utilities.speed-max", 1, 10, 1));
        add(Setting.bool("heal-restore-food", "player", CFG, "player-utilities.heal.restore-food"));
        add(Setting.bool("heal-extinguish", "player", CFG, "player-utilities.heal.extinguish"));
        add(Setting.bool("heal-clear-effects", "player", CFG, "player-utilities.heal.clear-negative-effects"));
        add(Setting.integer("feed-saturation", "player", CFG, "player-utilities.feed.saturation", 0, 20, 1));
        add(Setting.bool("repair-armor", "player", CFG, "player-utilities.repair.include-armor"));
        add(Setting.integer("near-default", "player", CFG, "player-info.near.default-radius", 10, 1000, 10));
        add(Setting.integer("near-max", "player", CFG, "player-info.near.max-radius", 50, 5000, 50));

        add(Setting.integer("afk-timeout", "afk", CFG, "afk.timeout-seconds", 30, 86400, 30));
        add(Setting.integer("afk-interval", "afk", CFG, "afk.check-interval-seconds", 1, 60, 1));
        add(Setting.bool("afk-broadcast", "afk", CFG, "afk.broadcast"));
        add(Setting.bool("afk-tab-prefix", "afk", CFG, "afk.visual.tab-prefix"));
        add(Setting.bool("sit-sneak", "afk", CFG, "interactions.sit.require-sneak"));
        add(Setting.bool("sit-empty-hand", "afk", CFG, "interactions.sit.require-empty-hand"));
        add(Setting.bool("sit-slabs", "afk", CFG, "interactions.sit.slabs"));
        add(Setting.decimal("sit-offset", "afk", CFG, "interactions.sit.y-offset", -1.0, 1.0, 0.05));

        add(Setting.integer("monitor-interval", "performance", PERF, "monitor.sample-interval-ticks", 20, 1200, 20));
        add(Setting.bool("alerts-enabled", "performance", PERF, "alerts.enabled"));
        add(Setting.decimal("tps-warn", "performance", PERF, "alerts.tps-warn", 5.0, 20.0, 0.5));
        add(Setting.decimal("tps-critical", "performance", PERF, "alerts.tps-critical", 1.0, 20.0, 0.5));
        add(Setting.decimal("mspt-warn", "performance", PERF, "alerts.mspt-warn", 10.0, 200.0, 5.0));
        add(Setting.integer("alert-cooldown", "performance", PERF, "alerts.cooldown-seconds", 30, 3600, 30));
        add(Setting.integer("hotspot-min", "performance", PERF, "analyzer.hotspot-min-entities", 10, 1000, 10));
        add(Setting.integer("cleanup-min-age", "performance", PERF, "cleanup.item-min-age-seconds", 0, 3600, 10));
        add(Setting.integer("cleanup-timeout", "performance", PERF, "cleanup.confirm-timeout-seconds", 10, 600, 10));

        add(Setting.decimal("item-stack-radius", "limits", LIM, "item-stacking.radius", 0.5, 16.0, 0.5));
        add(Setting.integer("redstone-window", "limits", LIM, "redstone-limiter.window-ticks", 5, 200, 5));
        add(Setting.choice("redstone-mode", "limits", LIM, "redstone-limiter.mode", List.of("LIMIT", "ALERT")));
        add(Setting.integer("block-cache", "limits", LIM, "block-limiter.cache-max-chunks", 128, 16384, 128));

        add(Setting.bool("rl-enabled", "protection", CFG, "protection.rate-limits.enabled"));
        add(Setting.integer("rl-interact", "protection", CFG, "protection.rate-limits.interact", 1, 500, 5));
        add(Setting.integer("rl-click", "protection", CFG, "protection.rate-limits.inventory-click", 1, 500, 5));
        add(Setting.integer("rl-drop", "protection", CFG, "protection.rate-limits.drop", 1, 500, 5));
        add(Setting.integer("rl-command", "protection", CFG, "protection.rate-limits.command", 1, 200, 1));
        add(Setting.integer("rl-place", "protection", CFG, "protection.rate-limits.block-place", 1, 500, 5));
        add(Setting.integer("pearl-cooldown", "protection", CFG, "protection.ender-pearls.cooldown-seconds", 0, 60, 1));
        add(Setting.bool("pearl-endermites", "protection", CFG, "protection.ender-pearls.block-endermites"));
        add(Setting.bool("items-detect", "protection", CFG, "protection.items.detect-oversized"));
        add(Setting.bool("items-clamp", "protection", CFG, "protection.items.clamp-oversized"));
        add(Setting.bool("protection-notify", "protection", CFG, "protection.notify-staff"));

        add(Setting.bool("sqlite-wal", "storage", STO, "sqlite.wal").needsRestart());
        add(Setting.integer("sqlite-busy", "storage", STO, "sqlite.busy-timeout-ms", 100, 60000, 500).needsRestart());
    }

    private Settings() {
    }

    private static void add(Setting setting) {
        ALL.put(setting.id(), setting);
    }

    public static List<Setting> all() {
        return new ArrayList<>(ALL.values());
    }

    public static Setting get(String id) {
        return ALL.get(id);
    }

    public static List<Setting> byCategory(String category) {
        List<Setting> list = new ArrayList<>();
        for (Setting s : ALL.values()) {
            if (s.category().equals(category)) {
                list.add(s);
            }
        }
        return list;
    }

    /** Lee el valor actual (o el predeterminado si falta). */
    public static Object current(ConfigManager configs, Setting setting) {
        return configs.get(setting.file()).get(setting.path());
    }

    public static Object defaultOf(ConfigManager configs, Setting setting) {
        return configs.defaultsOf(setting.file()).get(setting.path());
    }

    /**
     * Comprueba todos los ajustes registrados y reemplaza en memoria los inválidos
     * por su valor predeterminado. Devuelve el número de correcciones.
     */
    public static int validateAll(ConfigManager configs, Logger logger) {
        int fixed = 0;
        for (Setting setting : ALL.values()) {
            YamlConfiguration cfg = configs.get(setting.file());
            Object value = cfg.get(setting.path());
            if (setting.coerce(value) == null) {
                Object def = defaultOf(configs, setting);
                logger.warning("Valor inválido en " + setting.file() + " -> " + setting.path()
                        + " (" + value + "). Se usa el predeterminado: " + def);
                cfg.set(setting.path(), def);
                fixed++;
            }
        }
        return fixed;
    }
}
