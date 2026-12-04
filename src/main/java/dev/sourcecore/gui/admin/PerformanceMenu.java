package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.Diagnostics;
import dev.sourcecore.performance.PerformanceModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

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
            set(10, ItemBuilder.of(snap.tps() >= tpsWarn || snap.tps() < 0 ? Material.LIME_CONCRETE : Material.RED_CONCRETE)
                    .name(msg().item(viewer, "gui.performance.tps.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.tps.lore", Messenger.p("tps", num(snap.tps())),
                            Messenger.p("avg", num(tpsAvg)), Messenger.c("bar", Ui.bar(plugin, snap.tps() / 20.0, 20, false))))
                    .build());
            set(11, ItemBuilder.of(Material.CLOCK)
                    .name(msg().item(viewer, "gui.performance.mspt.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.mspt.lore", Messenger.p("mspt", num(snap.mspt())),
                            Messenger.p("avg", num(msptAvg)), Messenger.c("bar", Ui.bar(plugin, snap.mspt() / 50.0, 20, true))))
                    .build());
            set(12, ItemBuilder.of(Material.IRON_BLOCK)
                    .name(msg().item(viewer, "gui.performance.memory.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.memory.lore",
                            Messenger.p("used", snap.heapUsedBytes() / 1048576L), Messenger.p("max", snap.heapMaxBytes() / 1048576L),
                            Messenger.p("percent", num(snap.heapUsedPercent())),
                            Messenger.c("bar", Ui.bar(plugin, snap.heapUsedPercent() / 100.0, 20, true))))
                    .build());
            set(13, ItemBuilder.of(Material.COMPOSTER)
                    .name(msg().item(viewer, "gui.performance.gc.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.gc.lore", Messenger.p("gc", num(snap.gcTimePercent()))))
                    .build());
            set(14, ItemBuilder.of(Material.REDSTONE_LAMP)
                    .name(msg().item(viewer, "gui.performance.cpu.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.cpu.lore",
                            Messenger.p("cpu", snap.cpuLoad() < 0 ? "-" : num(snap.cpuLoad() * 100.0))))
                    .build());
            set(15, ItemBuilder.of(Material.MAP)
                    .name(msg().item(viewer, "gui.performance.world-totals.name"))
                    .lore(msg().itemLines(viewer, "gui.performance.world-totals.lore", Messenger.p("chunks", snap.loadedChunks()),
                            Messenger.p("entities", snap.entities()), Messenger.p("players", snap.onlinePlayers())))
                    .build());
        }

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
            set(slot++, ItemBuilder.of(material)
                    .name(msg().item(viewer, "gui.performance.world.name", Messenger.p("world", ws.name())))
                    .lore(msg().itemLines(viewer, "gui.performance.world.lore", Messenger.p("players", ws.players()),
                            Messenger.p("chunks", ws.chunks()), Messenger.p("entities", ws.entities()),
                            Messenger.p("tiles", ws.tileEntities())))
                    .build(), click -> new EntitiesMenu(plugin, viewer, id).open());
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
