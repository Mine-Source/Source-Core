package dev.sourcecore.config;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/** Registro central de ajustes editables desde la GUI. */
public final class Settings {

    public static final String CFG = "config.yml";
    public static final String PERF = "performance.yml";
    public static final String LIM = "limits.yml";
    public static final String STO = "storage.yml";

    public static final String MENUS = "menus.yml";

    /** Orden de categorías mostrado en la GUI. */
    public static final List<String> CATEGORIES = List.of(
            "general", "player", "afk", "interactions", "preferences", "performance", "entities",
            "items", "redstone", "blocks", "cleanup", "protection", "languages", "storage");

    private static final Map<String, Setting> ALL = new LinkedHashMap<>();

    static {
        // General
        add(Setting.bool("messages-sounds", "general", CFG, "messages.sounds"));
        add(Setting.bool("messages-actionbar", "general", CFG, "messages.actionbar"));
        add(Setting.integer("backups-keep", "general", CFG, "backups.keep", 1, 100, 1));
        add(Setting.bool("commands-override", "general", CFG, "commands.override-builtin").needsRestart());
        add(Setting.bool("guide-first-join", "general", MENUS, "guide.show-on-first-join"));

        // Jugadores
        add(Setting.integer("speed-max", "player", CFG, "player-utilities.speed-max", 1, 10, 1));
        add(Setting.bool("heal-restore-food", "player", CFG, "player-utilities.heal.restore-food"));
        add(Setting.bool("heal-extinguish", "player", CFG, "player-utilities.heal.extinguish"));
        add(Setting.bool("heal-clear-effects", "player", CFG, "player-utilities.heal.clear-negative-effects"));
        add(Setting.integer("feed-saturation", "player", CFG, "player-utilities.feed.saturation", 0, 20, 1));
        add(Setting.bool("repair-armor", "player", CFG, "player-utilities.repair.include-armor"));
        add(Setting.integer("near-default", "player", CFG, "player-info.near.default-radius", 10, 1000, 10));
        add(Setting.integer("near-max", "player", CFG, "player-info.near.max-radius", 50, 5000, 50));

        // AFK
        add(Setting.integer("afk-timeout", "afk", CFG, "afk.timeout-seconds", 30, 86400, 30));
        add(Setting.integer("afk-interval", "afk", CFG, "afk.check-interval-seconds", 1, 60, 1));
        add(Setting.bool("afk-broadcast", "afk", CFG, "afk.broadcast"));
        add(Setting.bool("afk-tab-prefix", "afk", CFG, "afk.visual.tab-prefix"));
        add(Setting.bool("afk-rotation", "afk", CFG, "afk.detect-rotation"));
        add(Setting.bool("afk-exempt-creative", "afk", CFG, "afk.exempt-creative"));
        add(Setting.bool("afk-exempt-spectator", "afk", CFG, "afk.exempt-spectator"));
        add(Setting.bool("afk-exempt-vehicle", "afk", CFG, "afk.exempt-vehicle"));

        // Interacciones
        add(Setting.bool("sit-sneak", "interactions", CFG, "interactions.sit.require-sneak"));
        add(Setting.bool("sit-empty-hand", "interactions", CFG, "interactions.sit.require-empty-hand"));
        add(Setting.bool("sit-slabs", "interactions", CFG, "interactions.sit.slabs"));
        add(Setting.decimal("sit-offset", "interactions", CFG, "interactions.sit.y-offset", -1.0, 1.0, 0.05));
        add(Setting.decimal("sit-distance", "interactions", CFG, "interactions.sit.max-distance", 0.5, 10.0, 0.5));
        add(Setting.list("sit-materials", "interactions", CFG, "interactions.sit.extra-materials", "MATERIAL"));
        add(Setting.list("sit-worlds", "interactions", CFG, "interactions.sit.disabled-worlds", "WORLD"));

        // Preferencias
        add(Setting.bool("pref-time", "preferences", CFG, "preferences.allow-time"));
        add(Setting.bool("pref-weather", "preferences", CFG, "preferences.allow-weather"));
        add(Setting.bool("pref-hide", "preferences", CFG, "preferences.allow-hide-players"));
        add(Setting.bool("pref-language", "preferences", CFG, "preferences.allow-language"));

        // Rendimiento
        add(Setting.integer("monitor-interval", "performance", PERF, "monitor.sample-interval-ticks", 20, 1200, 20));
        add(Setting.integer("monitor-history", "performance", PERF, "monitor.history-samples", 10, 1000, 10));
        add(Setting.bool("alerts-enabled", "performance", PERF, "alerts.enabled"));
        add(Setting.integer("alert-window", "performance", PERF, "alerts.window-samples", 1, 30, 1));
        add(Setting.decimal("tps-warn", "performance", PERF, "alerts.tps-warn", 5.0, 20.0, 0.5));
        add(Setting.decimal("tps-critical", "performance", PERF, "alerts.tps-critical", 1.0, 20.0, 0.5));
        add(Setting.decimal("mspt-warn", "performance", PERF, "alerts.mspt-warn", 10.0, 200.0, 5.0));
        add(Setting.decimal("gc-warn", "performance", PERF, "alerts.gc-warn-percent", 1.0, 100.0, 1.0));
        add(Setting.decimal("heap-warn", "performance", PERF, "alerts.heap-warn-percent", 50.0, 100.0, 1.0));
        add(Setting.integer("alert-cooldown", "performance", PERF, "alerts.cooldown-seconds", 30, 3600, 30));
        add(Setting.bool("alert-notify", "performance", PERF, "alerts.notify-staff"));
        add(Setting.bool("alert-database", "performance", PERF, "alerts.log-to-database"));
        add(Setting.integer("hotspot-min", "performance", PERF, "analyzer.hotspot-min-entities", 10, 1000, 10));
        add(Setting.integer("chunks-per-player", "performance", PERF, "analyzer.chunks-per-player-warn", 100, 5000, 100));
        add(Setting.integer("item-warn", "performance", PERF, "analyzer.item-warn-count", 100, 20000, 100));
        add(Setting.integer("tracker-cycle", "performance", PERF, "analyzer.tracker-cycle-ticks", 5, 200, 5));

        // Límites de entidades
        add(Setting.editor("entity-categories", "entities", LIM, "ENTITY_CATEGORIES"));
        add(Setting.editor("entity-types", "entities", LIM, "ENTITY_TYPES"));
        add(Setting.integer("entity-radius", "entities", LIM, "entity-limiter.per-radius.radius", 0, 512, 16));
        add(Setting.editor("entity-radius-categories", "entities", LIM, "ENTITY_RADIUS_CATEGORIES"));
        add(Setting.editor("entity-radius-types", "entities", LIM, "ENTITY_RADIUS_TYPES"));
        add(Setting.editor("entity-world-default", "entities", LIM, "ENTITY_WORLD_DEFAULT"));
        add(Setting.editor("entity-world-override", "entities", LIM, "ENTITY_WORLD"));
        add(Setting.editor("entity-world-types", "entities", LIM, "ENTITY_WORLD_TYPES"));
        add(Setting.list("entity-reasons", "entities", LIM, "entity-limiter.limited-spawn-reasons", "SPAWN_REASON"));
        add(Setting.list("entity-exempt", "entities", LIM, "entity-limiter.exempt-types", "ENTITY_TYPE"));
        add(Setting.list("entity-worlds", "entities", LIM, "entity-limiter.disabled-worlds", "WORLD"));
        // Apilado virtual de criaturas
        add(Setting.decimal("mob-stack-radius", "entities", LIM, "mob-stacking.merge-radius", 1.0, 16.0, 0.5));
        add(Setting.integer("mob-stack-max", "entities", LIM, "mob-stacking.max-stack-size", 2, 256, 2));
        add(Setting.integer("mob-stack-batch", "entities", LIM, "mob-stacking.batch-size", 1, 256, 1));
        add(Setting.bool("mob-stack-drops", "entities", LIM, "mob-stacking.multiply-drops"));
        add(Setting.bool("mob-stack-experience", "entities", LIM, "mob-stacking.multiply-experience"));
        add(Setting.list("mob-stack-worlds", "entities", LIM, "mob-stacking.disabled-worlds", "WORLD"));
        add(Setting.list("mob-stack-disabled-types", "entities", LIM, "mob-stacking.disabled-entities", "ENTITY_TYPE"));
        add(Setting.list("mob-stack-reasons", "entities", LIM, "mob-stacking.allowed-spawn-reasons", "SPAWN_REASON"));

        // Apilado de objetos
        add(Setting.decimal("item-stack-radius", "items", LIM, "item-stacking.radius", 0.5, 16.0, 0.5));
        add(Setting.integer("item-stack-max", "items", LIM, "item-stacking.max-amount", 0, 100, 4));
        add(Setting.integer("item-stack-age", "items", LIM, "item-stacking.min-age-ticks", 0, 1200, 10));
        add(Setting.integer("item-stack-recheck", "items", LIM, "item-stacking.recheck-delay-ticks", 5, 200, 5));
        add(Setting.list("item-stack-whitelist", "items", LIM, "item-stacking.whitelist", "MATERIAL"));
        add(Setting.list("item-stack-blacklist", "items", LIM, "item-stacking.blacklist", "MATERIAL"));
        add(Setting.list("item-stack-worlds", "items", LIM, "item-stacking.disabled-worlds", "WORLD"));

        // Redstone
        add(Setting.choice("redstone-mode", "redstone", LIM, "redstone-limiter.mode", List.of("LIMIT", "ALERT")));
        add(Setting.integer("redstone-window", "redstone", LIM, "redstone-limiter.window-ticks", 5, 200, 5));
        add(Setting.editor("redstone-mechanisms", "redstone", LIM, "REDSTONE"));
        add(Setting.list("redstone-worlds", "redstone", LIM, "redstone-limiter.exempt-worlds", "WORLD"));

        // Bloques
        add(Setting.editor("block-limits", "blocks", LIM, "BLOCKS"));
        add(Setting.integer("block-area-radius", "blocks", LIM, "block-limiter.per-area.radius-chunks", 0, 3, 1));
        add(Setting.editor("block-area-limits", "blocks", LIM, "BLOCK_AREA"));
        add(Setting.editor("block-world-limits", "blocks", LIM, "BLOCK_WORLD"));
        add(Setting.integer("block-cache", "blocks", LIM, "block-limiter.cache-max-chunks", 128, 16384, 128));
        add(Setting.integer("block-rescan", "blocks", LIM, "block-limiter.rescan-interval-seconds", 60, 86400, 60));
        add(Setting.list("block-worlds", "blocks", LIM, "block-limiter.disabled-worlds", "WORLD"));

        // Limpieza
        add(Setting.bool("cleanup-protect-valuables", "cleanup", PERF, "cleanup.protect-valuable-items"));
        add(Setting.integer("cleanup-min-age", "cleanup", PERF, "cleanup.item-min-age-seconds", 0, 3600, 10));
        add(Setting.integer("cleanup-timeout", "cleanup", PERF, "cleanup.confirm-timeout-seconds", 10, 600, 10));
        add(Setting.decimal("cleanup-protect", "cleanup", PERF, "cleanup.protect-near-players-radius", 0.0, 128.0, 4.0));
        add(Setting.integer("cleanup-batch", "cleanup", PERF, "cleanup.batch-size", 10, 2000, 10));
        add(Setting.list("cleanup-exclude", "cleanup", PERF, "cleanup.exclude-items", "MATERIAL"));

        // Protección
        add(Setting.bool("rl-enabled", "protection", CFG, "protection.rate-limits.enabled"));
        add(Setting.integer("rl-interact", "protection", CFG, "protection.rate-limits.interact", 1, 500, 5));
        add(Setting.integer("rl-click", "protection", CFG, "protection.rate-limits.inventory-click", 1, 500, 5));
        add(Setting.integer("rl-drop", "protection", CFG, "protection.rate-limits.drop", 1, 500, 5));
        add(Setting.integer("rl-command", "protection", CFG, "protection.rate-limits.command", 1, 200, 1));
        add(Setting.integer("rl-place", "protection", CFG, "protection.rate-limits.block-place", 1, 500, 5));
        add(Setting.integer("pearl-cooldown", "protection", CFG, "protection.ender-pearls.cooldown-seconds", 0, 60, 1));
        add(Setting.bool("pearl-endermites", "protection", CFG, "protection.ender-pearls.block-endermites"));
        add(Setting.list("pearl-worlds", "protection", CFG, "protection.ender-pearls.disabled-worlds", "WORLD"));
        add(Setting.bool("items-detect", "protection", CFG, "protection.items.detect-oversized"));
        add(Setting.bool("items-split", "protection", CFG, "protection.items.split-oversized"));
        add(Setting.bool("protection-notify", "protection", CFG, "protection.notify-staff"));
        add(Setting.bool("protection-log", "protection", CFG, "protection.log-to-console"));

        // Idiomas
        add(Setting.editor("language-manager", "languages", CFG, "LANGUAGES"));

        // Almacenamiento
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
        return validateAll(configs, logger, null);
    }

    /** Variante que informa qué archivos requieren persistir las correcciones automáticas. */
    public static int validateAll(ConfigManager configs, Logger logger, Set<String> correctedFiles) {
        int fixed = 0;
        for (Setting setting : ALL.values()) {
            if (!setting.simple()) {
                continue;
            }
            YamlConfiguration cfg = configs.get(setting.file());
            Object value = cfg.get(setting.path());
            if (setting.coerce(value) == null) {
                Object def = defaultOf(configs, setting);
                logger.warning("Valor inválido en " + setting.file() + " -> " + setting.path()
                        + " (" + value + "). Se usa el predeterminado: " + def);
                cfg.set(setting.path(), def);
                if (correctedFiles != null) {
                    correctedFiles.add(setting.file());
                }
                fixed++;
            }
        }
        YamlConfiguration performance = configs.get(PERF);
        double tpsWarn = performance.getDouble("alerts.tps-warn", 17.0);
        double tpsCritical = performance.getDouble("alerts.tps-critical", 12.0);
        if (tpsCritical > tpsWarn) {
            performance.set("alerts.tps-critical", tpsWarn);
            if (correctedFiles != null) {
                correctedFiles.add(PERF);
            }
            logger.warning("performance.yml: alerts.tps-critical no puede ser mayor que alerts.tps-warn; se ajustó a "
                    + tpsWarn + ".");
            fixed++;
        }
        int historySamples = performance.getInt("monitor.history-samples", 120);
        int alertWindow = Math.max(1, performance.getInt("alerts.window-samples", 3));
        if (historySamples < alertWindow) {
            performance.set("monitor.history-samples", alertWindow);
            if (correctedFiles != null) {
                correctedFiles.add(PERF);
            }
            logger.warning("performance.yml: monitor.history-samples no puede ser menor que alerts.window-samples; se ajustó a "
                    + alertWindow + ".");
            fixed++;
        }

        YamlConfiguration config = configs.get(CFG);
        int nearDefault = config.getInt("player-info.near.default-radius", 50);
        int nearMax = config.getInt("player-info.near.max-radius", 500);
        if (nearMax < nearDefault) {
            config.set("player-info.near.max-radius", nearDefault);
            if (correctedFiles != null) {
                correctedFiles.add(CFG);
            }
            logger.warning("config.yml: player-info.near.max-radius no puede ser menor que default-radius; se ajustó a "
                    + nearDefault + ".");
            fixed++;
        }
        return fixed;
    }
}
