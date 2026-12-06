package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.performance.Diagnostics;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** Diagnóstico guiado: hallazgos con su acción sugerida. */
public final class DiagnoseMenu extends Menu {

    private static final int[] SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};

    public DiagnoseMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 5);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.diagnose.title");
    }

    private static Material material(Diagnostics.Level level) {
        return switch (level) {
            case OK -> Material.LIME_CONCRETE;
            case INFO -> Material.LIGHT_BLUE_CONCRETE;
            case WARNING -> Material.YELLOW_CONCRETE;
            case CRITICAL -> Material.RED_CONCRETE;
        };
    }

    @Override
    protected void build() {
        fillEmpty();
        List<Diagnostics.Finding> findings = Diagnostics.run(plugin);
        for (int i = 0; i < findings.size() && i < SLOTS.length; i++) {
            Diagnostics.Finding finding = findings.get(i);
            ItemBuilder builder = ItemBuilder.of(material(finding.level()))
                    .name(msg().item(viewer, "diag.level." + finding.level().name().toLowerCase()))
                    .lore(msg().itemLines(viewer, finding.key(), finding.resolvers()));
            if (finding.command() != null) {
                builder.lore(msg().item(viewer, "gui.diagnose.action-hint"));
            }
            String command = finding.command();
            String levelId = "finding-" + finding.level().name().toLowerCase();
            set(SLOTS[i], styled(null, levelId, builder), click -> {
                if (command != null) {
                    viewer.closeInventory();
                    viewer.performCommand(command.startsWith("/") ? command.substring(1) : command);
                }
            });
        }
        set(37, icon(Material.LIGHT, "gui.diagnose.rerun"), click -> refresh());
        backButton(36, () -> new DashboardMenu(plugin, viewer));
        closeButton(40);
    }
}
