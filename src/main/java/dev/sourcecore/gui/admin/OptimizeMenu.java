package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.OptimizationAdvisor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

/** Asesor de optimización: cada recomendación se explica y solo se aplica con confirmación y copia de seguridad. */
public final class OptimizeMenu extends PagedMenu<OptimizationAdvisor.Recommendation> {

    private final List<OptimizationAdvisor.Recommendation> recommendations;

    public OptimizeMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
        this.recommendations = OptimizationAdvisor.analyze(plugin);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.optimize.title");
    }

    @Override
    protected List<OptimizationAdvisor.Recommendation> entries() {
        return recommendations;
    }

    private TagResolver[] resolvers(OptimizationAdvisor.Recommendation rec) {
        return new TagResolver[]{Messenger.p("file", rec.rule().file()), Messenger.p("path", rec.rule().path()),
                Messenger.p("current", String.valueOf(rec.current())), Messenger.p("recommended", String.valueOf(rec.recommended()))};
    }

    @Override
    protected ItemStack icon(OptimizationAdvisor.Recommendation rec) {
        TagResolver[] r = resolvers(rec);
        ItemBuilder builder = ItemBuilder.of(rec.rule().restart() ? Material.ORANGE_CONCRETE : Material.LIME_CONCRETE)
                .name(msg().item(viewer, "gui.optimize.entry.name", Messenger.p("rule", rec.id())))
                .lore(msg().itemLines(viewer, "gui.optimize.entry.values", r))
                .lore(msg().itemLines(viewer, rec.textKey("reason")))
                .lore(msg().itemLines(viewer, rec.textKey("impact")))
                .lore(msg().itemLines(viewer, rec.textKey("gameplay")));
        if (rec.rule().restart()) {
            builder.lore(msg().item(viewer, "gui.optimize.restart"));
        }
        builder.lore(msg().item(viewer, "gui.optimize.apply-hint"));
        return styled("entry-" + rec.id(), "entry", builder);
    }

    private void apply(List<OptimizationAdvisor.Recommendation> list) {
        int applied = 0;
        Path backup = null;
        for (OptimizationAdvisor.Recommendation rec : list) {
            try {
                backup = OptimizationAdvisor.apply(plugin, rec);
                applied++;
            } catch (IOException ex) {
                msg().error(viewer, "gui.optimize.failed", Messenger.p("rule", rec.id()), Messenger.p("error", String.valueOf(ex.getMessage())));
            }
        }
        if (applied > 0) {
            msg().ok(viewer, "gui.optimize.applied", Messenger.p("count", applied),
                    Messenger.p("backup", OptimizationAdvisor.backupDir(plugin).toString()));
            msg().send(viewer, "gui.optimize.restart-needed");
        }
        if (backup == null && applied == 0) {
            msg().error(viewer, "gui.optimize.nothing");
        }
    }

    @Override
    protected void onSelect(OptimizationAdvisor.Recommendation rec, MenuItem.MenuClick click) {
        new ConfirmMenu(plugin, viewer, "gui.optimize.confirm", () -> apply(List.of(rec)),
                () -> new OptimizeMenu(plugin, viewer).open(), resolvers(rec)).open();
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LIME_DYE, "gui.optimize.apply-all", Messenger.p("count", recommendations.size())), click -> {
            if (recommendations.isEmpty()) {
                msg().error(viewer, "gui.optimize.nothing");
                return;
            }
            new ConfirmMenu(plugin, viewer, "gui.optimize.confirm-all", () -> apply(recommendations),
                    () -> new OptimizeMenu(plugin, viewer).open(), Messenger.p("count", recommendations.size())).open();
        });
        if (recommendations.isEmpty()) {
            set(22, icon(Material.LIME_STAINED_GLASS_PANE, "gui.optimize.none"));
        }
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
