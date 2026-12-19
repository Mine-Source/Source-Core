package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.Diagnostics;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.performance.PerformanceBudget;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.Locale;

/** Dashboard de rendimiento: TPS, MSPT, memoria, GC, CPU, chunks, entidades y mundos. */
public final class PerformanceMenu extends Menu {

    public PerformanceMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 5);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.performance.title");
    }

    private static String num(double value) {
        return value < 0 ? "-" : PerformanceModule.fmt(value);
    }

    @Override
    protected void build() {
        fillEmpty();
        PerformanceModule perf = Ui.perf(plugin);
        if (perf == null) {
            set(22, icon(Material.RED_STAINED_GLASS_PANE, "gui.performance.disabled"));
            backButton(36, () -> new DashboardMenu(plugin, viewer));
            closeButton(40);
            return;
        }
        PerformanceSnapshot snap = perf.latest().orElse(null);
        if (snap == null) {
            set(22, icon(Material.CLOCK, "gui.performance.no-samples"));
        } else {
            int window = Math.max(1, plugin.configs().get("performance.yml").getInt("alerts.window-samples", 3));
            double tpsAvg = perf.average(window, PerformanceSnapshot::tps);
            double msptAvg = perf.average(window, PerformanceSnapshot::mspt);
            double tpsWarn = plugin.configs().get("performance.yml").getDouble("alerts.tps-warn", 17.0);
            String langTps = langKey("tps", null, "gui.performance.tps", ".name", ".lore");
            set(10, styled("tps", ItemBuilder.of(snap.tps() >= tpsWarn || snap.tps() < 0 ? Material.LIME_CONCRETE : Material.RED_CONCRETE)
                    .name(msg().item(viewer, langTps + ".name"))
                    .lore(msg().itemLines(viewer, langTps + ".lore", Messenger.p("tps", num(snap.tps())),
                            Messenger.p("avg", num(tpsAvg)), Messenger.c("bar", Ui.bar(plugin, snap.tps() / 20.0, 20, false))))));
            String langMspt = langKey("mspt", null, "gui.performance.mspt", ".name", ".lore");
            set(11, styled("mspt", ItemBuilder.of(Material.CLOCK)
                    .name(msg().item(viewer, langMspt + ".name"))
                    .lore(msg().itemLines(viewer, langMspt + ".lore", Messenger.p("mspt", num(snap.mspt())),
                            Messenger.p("avg", num(msptAvg)), Messenger.c("bar", Ui.bar(plugin, snap.mspt() / 50.0, 20, true))))));
            String langMemory = langKey("memory", null, "gui.performance.memory", ".name", ".lore");
            set(12, styled("memory", ItemBuilder.of(Material.IRON_BLOCK)
                    .name(msg().item(viewer, langMemory + ".name"))
                    .lore(msg().itemLines(viewer, langMemory + ".lore",
                            Messenger.p("used", snap.heapUsedBytes() / 1048576L), Messenger.p("max", snap.heapMaxBytes() / 1048576L),
                            Messenger.p("percent", num(snap.heapUsedPercent())),
                            Messenger.c("bar", Ui.bar(plugin, snap.heapUsedPercent() / 100.0, 20, true))))));
            String langGc = langKey("gc", null, "gui.performance.gc", ".name", ".lore");
            set(13, styled("gc", ItemBuilder.of(Material.COMPOSTER)
                    .name(msg().item(viewer, langGc + ".name"))
                    .lore(msg().itemLines(viewer, langGc + ".lore", Messenger.p("gc", num(snap.gcTimePercent()))))));
            String langCpu = langKey("cpu", null, "gui.performance.cpu", ".name", ".lore");
            set(14, styled("cpu", ItemBuilder.of(Material.REDSTONE_LAMP)
                    .name(msg().item(viewer, langCpu + ".name"))
                    .lore(msg().itemLines(viewer, langCpu + ".lore",
                            Messenger.p("cpu", snap.cpuLoad() < 0 ? "-" : num(snap.cpuLoad() * 100.0))))));
            String langWorldTotals = langKey("world-totals", null, "gui.performance.world-totals", ".name", ".lore");
            set(15, styled("world-totals", ItemBuilder.of(Material.MAP)
                    .name(msg().item(viewer, langWorldTotals + ".name"))
                    .lore(msg().itemLines(viewer, langWorldTotals + ".lore", Messenger.p("chunks", snap.loadedChunks()),
                            Messenger.p("entities", snap.entities()), Messenger.p("players", snap.onlinePlayers())))));
        }

        PerformanceBudget budget = plugin.performanceBudget();
        String adaptiveKey = langKey("adaptive", null, "gui.performance.adaptive", ".name", ".lore");
        String tierName = budget.tier().name().toLowerCase(Locale.ROOT);
        Component adaptiveName = msg().item(viewer, adaptiveKey + ".name")
                .append(Component.text(" "))
                .append(msg().item(viewer, "gui.performance.adaptive." + tierName));
        Material adaptiveMaterial = switch (budget.tier()) {
            case NORMAL -> Material.EMERALD_BLOCK;
            case DEGRADED -> Material.GOLD_BLOCK;
            case CRITICAL -> Material.REDSTONE_BLOCK;
        };
        set(16, styled("adaptive", ItemBuilder.of(adaptiveMaterial)
                .name(adaptiveName)
                .lore(msg().itemLines(viewer, adaptiveKey + ".lore",
                        Messenger.p("reason", budget.reason()),
                        Messenger.p("multiplier", (int) Math.round(budget.tier().workMultiplier() * 100.0))))));

        int slot = 19;
        for (PerformanceModule.WorldStats ws : perf.worldStats()) {
            if (slot > 25) {
                break;
            }
            org.bukkit.World bukkitWorld = plugin.getServer().getWorld(ws.id());
            Material material = switch (bukkitWorld == null ? org.bukkit.World.Environment.NORMAL : bukkitWorld.getEnvironment()) {
                case NETHER -> Material.NETHERRACK;
                case THE_END -> Material.END_STONE;
                default -> Material.GRASS_BLOCK;
            };
            java.util.UUID id = ws.id();
            String worldLang = langKey(null, "world", "gui.performance.world", ".name", ".lore");
            set(slot++, styled(null, "world", ItemBuilder.of(material)
                    .name(msg().item(viewer, worldLang + ".name", Messenger.p("world", ws.name())))
                    .lore(msg().itemLines(viewer, worldLang + ".lore", Messenger.p("players", ws.players()),
                            Messenger.p("chunks", ws.chunks()), Messenger.p("entities", ws.entities()),
                            Messenger.p("tiles", ws.tileEntities())))), click -> new EntitiesMenu(plugin, viewer, id).open());
        }

        set(29, icon(Material.SPYGLASS, "gui.performance.diagnose"), click -> new DiagnoseMenu(plugin, viewer).open());
        set(30, icon(Material.SPAWNER, "gui.performance.entities"), click -> new EntitiesMenu(plugin, viewer, null).open());
        set(31, icon(Material.FILLED_MAP, "gui.performance.chunks"), click -> new ChunksMenu(plugin, viewer).open());
        set(32, icon(Material.EXPERIENCE_BOTTLE, "gui.performance.optimize"), click -> {
            if (viewer.hasPermission("sourcecore.optimize")) {
                new OptimizeMenu(plugin, viewer).open();
            } else {
                msg().error(viewer, "errors.no-permission");
            }
        });
        set(33, icon(Material.LIGHT, "gui.performance.refresh"), click -> refresh());
        if (Diagnostics.sparkAvailable()) {
            set(34, icon(Material.LIGHTNING_ROD, "gui.performance.spark"));
        }
        backButton(36, () -> new DashboardMenu(plugin, viewer));
        closeButton(40);
    }
}
