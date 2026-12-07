package dev.sourcecore.performance;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import dev.sourcecore.util.EntityCategory;

/**
 * Diagnóstico basado en datos ya recogidos por el monitor y el rastreador de entidades.
 * Nunca afirma una causa exacta de lag: señala indicios y recomienda perfilar con Spark.
 */
public final class Diagnostics {

    public enum Level { OK, INFO, WARNING, CRITICAL }

    /** Hallazgo localizable con una acción opcional al hacer clic. */
    public record Finding(Level level, String key, TagResolver[] resolvers, String command) {
    }

    private Diagnostics() {
    }

    public static boolean sparkAvailable() {
        return Bukkit.getCommandMap().getCommand("spark") != null || Bukkit.getPluginManager().isPluginEnabled("spark");
    }

    public static List<Finding> run(SourceCorePlugin plugin) {
        List<Finding> out = new ArrayList<>();
        PerformanceModule perf = plugin.modules().active(PerformanceModule.class);
        YamlConfiguration cfg = plugin.configs().get("performance.yml");
        if (perf == null) {
            out.add(new Finding(Level.INFO, "diag.performance-off", new TagResolver[0], "/sourcecore modules"));
            addSpark(out);
            return out;
        }
        PerformanceSnapshot latest = perf.latest().orElse(null);
        if (latest == null) {
            out.add(new Finding(Level.INFO, "diag.no-samples", new TagResolver[0], null));
            addSpark(out);
            return out;
        }
        int window = Math.max(1, cfg.getInt("alerts.window-samples", 3));
        double tps = perf.average(window, PerformanceSnapshot::tps);
        double mspt = perf.average(window, PerformanceSnapshot::mspt);
        double heap = perf.average(window, PerformanceSnapshot::heapUsedPercent);
        double gc = perf.average(window, PerformanceSnapshot::gcTimePercent);
        String cmd = "/sourcecore performance";

        if (tps >= 0 && tps < cfg.getDouble("alerts.tps-critical", 12.0)) {
            out.add(new Finding(Level.CRITICAL, "diag.tps-critical", new TagResolver[]{Messenger.p("tps", PerformanceModule.fmt(tps))}, cmd));
        } else if (tps >= 0 && tps < cfg.getDouble("alerts.tps-warn", 17.0)) {
            out.add(new Finding(Level.WARNING, "diag.tps-low", new TagResolver[]{Messenger.p("tps", PerformanceModule.fmt(tps))}, cmd));
        }
        if (mspt >= 0 && mspt > cfg.getDouble("alerts.mspt-warn", 45.0)) {
            out.add(new Finding(Level.WARNING, "diag.mspt-high", new TagResolver[]{Messenger.p("mspt", PerformanceModule.fmt(mspt))}, cmd));
        }
        if (gc >= 0 && gc > cfg.getDouble("alerts.gc-warn-percent", 10.0)) {
            out.add(new Finding(Level.WARNING, "diag.gc-heavy", new TagResolver[]{Messenger.p("gc", PerformanceModule.fmt(gc)),
                    Messenger.p("heap", PerformanceModule.fmt(heap))}, cmd));
        } else if (heap >= 0 && heap > cfg.getDouble("alerts.heap-warn-percent", 90.0)) {
            out.add(new Finding(Level.INFO, "diag.heap-high-note", new TagResolver[]{Messenger.p("heap", PerformanceModule.fmt(heap))}, cmd));
        }

        int players = Math.max(1, latest.onlinePlayers());
        int perPlayer = cfg.getInt("analyzer.chunks-per-player-warn", 900);
        if (latest.onlinePlayers() > 0 && latest.loadedChunks() / players > perPlayer) {
            out.add(new Finding(Level.INFO, "diag.chunks-per-player", new TagResolver[]{
                    Messenger.p("chunks", latest.loadedChunks()), Messenger.p("players", latest.onlinePlayers()),
                    Messenger.p("ratio", latest.loadedChunks() / players)}, "/sourcecore optimize"));
        }

        if (plugin.tracker().isPopulated()) {
            int itemWarn = cfg.getInt("analyzer.item-warn-count", 1000);
            for (Map.Entry<UUID, Integer> entry : worldItems(plugin).entrySet()) {
                if (entry.getValue() > itemWarn) {
                    var world = Bukkit.getWorld(entry.getKey());
                    out.add(new Finding(Level.WARNING, "diag.items-high", new TagResolver[]{
                            Messenger.p("world", world == null ? "?" : world.getName()), Messenger.p("count", entry.getValue())},
                            "/sourcecore entities"));
                }
            }

            int min = Math.max(1, cfg.getInt("analyzer.hotspot-min-entities", 100));
            for (EntityTracker.Hotspot h : plugin.tracker().hotspots(min, 3)) {
                out.add(new Finding(Level.WARNING, "diag.hotspot", new TagResolver[]{
                        Messenger.p("world", h.worldName()), Messenger.p("x", h.chunkX()), Messenger.p("z", h.chunkZ()),
                        Messenger.p("count", h.total()), Messenger.p("category", h.dominant().name().toLowerCase(Locale.ROOT))},
                        "/sourcecore chunks info " + h.worldName() + " " + h.chunkX() + " " + h.chunkZ()));
            }
        } else if (plugin.tracker().isRunning()) {
            out.add(new Finding(Level.INFO, "diag.entities-initializing", new TagResolver[0], null));
        }
        if (out.isEmpty()) {
            out.add(new Finding(Level.OK, "diag.all-good", new TagResolver[0], null));
        } else {
            out.add(new Finding(Level.INFO, "diag.not-a-cause", new TagResolver[0], null));
        }
        addSpark(out);
        return out;
    }

    private static Map<UUID, Integer> worldItems(SourceCorePlugin plugin) {
        Map<UUID, Integer> map = new java.util.HashMap<>();
        for (var world : Bukkit.getWorlds()) {
            map.put(world.getUID(), plugin.tracker().worldCategoryCount(world.getUID(), EntityCategory.ITEM));
        }
        return map;
    }

    private static void addSpark(List<Finding> out) {
        if (sparkAvailable()) {
            out.add(new Finding(Level.INFO, "diag.spark-available", new TagResolver[0], "/spark profiler start"));
        } else {
            out.add(new Finding(Level.INFO, "diag.spark-missing", new TagResolver[0], null));
        }
    }
}
