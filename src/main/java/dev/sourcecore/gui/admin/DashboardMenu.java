package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.lang.LanguageManagerMenu;
import dev.sourcecore.gui.wizard.SetupWizard;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.PerformanceModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** Panel principal de /sourcecore. */
public final class DashboardMenu extends Menu {

    public DashboardMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 5);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.dashboard.title");
    }

    private void button(int slot, String permission, Material material, String key, Runnable action) {
        if (!viewer.hasPermission(permission)) {
            return;
        }
        set(slot, icon(material, key), click -> action.run());
    }

    @Override
    protected void build() {
        fillEmpty();
        set(4, statusIcon(), click -> refresh());

        button(10, "sourcecore.performance", Material.REDSTONE_TORCH, "gui.dashboard.performance",
                () -> new PerformanceMenu(plugin, viewer).open());
        button(11, "sourcecore.modules", Material.COMPARATOR, "gui.dashboard.modules",
                () -> new ModulesMenu(plugin, viewer).open());
        button(12, "sourcecore.admin", Material.WRITABLE_BOOK, "gui.dashboard.settings",
                () -> new SettingsCategoryMenu(plugin, viewer).open());
        button(13, "sourcecore.admin", Material.SHIELD, "gui.dashboard.protection",
                () -> new ProtectionMenu(plugin, viewer).open());
        button(14, "sourcecore.language", Material.BOOK, "gui.dashboard.language",
                () -> new LanguageManagerMenu(plugin, viewer).open());
        button(15, "sourcecore.admin", Material.OAK_SIGN, "gui.dashboard.server",
                () -> new ServerInfoMenu(plugin, viewer).open());
        button(16, "sourcecore.admin", Material.ANVIL, "gui.dashboard.tools",
                () -> new ToolsMenu(plugin, viewer).open());

        button(19, "sourcecore.diagnose", Material.SPYGLASS, "gui.dashboard.diagnose",
                () -> new DiagnoseMenu(plugin, viewer).open());
        button(20, "sourcecore.optimize", Material.EXPERIENCE_BOTTLE, "gui.dashboard.optimize",
                () -> new OptimizeMenu(plugin, viewer).open());
        button(21, "sourcecore.performance", Material.SPAWNER, "gui.dashboard.entities", () -> {
            if (Ui.requireActive(plugin, viewer, "performance")) {
                new EntitiesMenu(plugin, viewer, null).open();
            }
        });
        button(22, "sourcecore.performance", Material.FILLED_MAP, "gui.dashboard.chunks", () -> {
            if (Ui.requireActive(plugin, viewer, "performance")) {
                new ChunksMenu(plugin, viewer).open();
            }
        });
        button(23, "sourcecore.alerts", Material.BELL, "gui.dashboard.alerts", () -> AlertsMenu.openFor(plugin, viewer));
        button(24, "sourcecore.setup", Material.NETHER_STAR, "gui.dashboard.setup",
                () -> new SetupWizard(plugin, viewer).open());
        button(25, "sourcecore.reload", Material.SUGAR, "gui.dashboard.reload", () -> {
            List<String> errors = plugin.reloadAll();
            if (plugin.audit() != null) {
                plugin.audit().record(viewer.getUniqueId(), viewer.getName(), "config.reload", "all",
                        errors.isEmpty() ? "SUCCESS" : "FAILURE",
                        errors.isEmpty() ? "Reloaded from dashboard." : String.join("; ", errors));
            }
            if (errors.isEmpty()) {
                msg().ok(viewer, "system.reloaded");
            } else {
                msg().error(viewer, "system.reload-failed", Messenger.p("errors", String.join("; ", errors)));
            }
            refresh();
        });
        button(26, "sourcecore.audit", Material.WRITABLE_BOOK, "gui.dashboard.audit",
                () -> AuditMenu.openFor(plugin, viewer));
        button(27, "sourcecore.warp.home.use", Material.RED_BED, "gui.dashboard.homes", () -> {
            dev.sourcecore.warp.HomeService homes = plugin.services().find(dev.sourcecore.warp.HomeService.class).orElse(null);
            if (homes == null) {
                msg().error(viewer, "errors.module-disabled", Messenger.p("module", "homes"));
            } else {
                HomesMenu.openFor(plugin, viewer, homes);
            }
        });
        closeButton(40);
    }

    private org.bukkit.inventory.ItemStack statusIcon() {
        PerformanceModule perf = Ui.perf(plugin);
        PerformanceSnapshot snap = perf == null ? null : perf.latest().orElse(null);
        String tps = snap == null || snap.tps() < 0 ? "-" : PerformanceModule.fmt(snap.tps());
        String mspt = snap == null || snap.mspt() < 0 ? "-" : PerformanceModule.fmt(snap.mspt());
        String heap = snap == null ? "-" : PerformanceModule.fmt(snap.heapUsedPercent());
        int active = 0;
        for (var module : plugin.modules().all()) {
            if (plugin.modules().isActive(module.id())) {
                active++;
            }
        }
        boolean healthy = snap == null || snap.tps() < 0 || snap.tps() >= plugin.configs().get("performance.yml")
                .getDouble("alerts.tps-warn", 17.0);
        return iconGlow(healthy ? Material.LIME_DYE : Material.ORANGE_DYE, true, "gui.dashboard.status",
                Messenger.p("version", plugin.getDescription().getVersion()), Messenger.p("tps", tps), Messenger.p("mspt", mspt),
                Messenger.p("heap", heap), Messenger.p("players", plugin.getServer().getOnlinePlayers().size()),
                Messenger.p("modules", active + "/" + plugin.modules().all().size()));
    }
}
