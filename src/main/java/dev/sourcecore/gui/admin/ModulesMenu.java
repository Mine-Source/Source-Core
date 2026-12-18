package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Activar y desactivar módulos. Clic izquierdo: alternar. Clic derecho: ajustes del módulo. */
public final class ModulesMenu extends PagedMenu<Module> {

    public ModulesMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.modules.title");
    }

    @Override
    protected List<Module> entries() {
        return new ArrayList<>(plugin.modules().all());
    }

    @Override
    protected ItemStack icon(Module module) {
        boolean active = plugin.modules().isActive(module.id());
        String id = "module-" + module.id();
        String key = langKey(id, "module", "gui.modules." + module.id(), ".name", ".desc");
        return styled(id, "module", ItemBuilder.of(Ui.moduleIcon(module.id()))
                .glow(active)
                .name(msg().item(viewer, key + ".name"))
                .lore(msg().itemLines(viewer, key + ".desc"))
                .lore(msg().item(viewer, active ? "gui.modules.state-on" : "gui.modules.state-off"))
                .lore(msg().itemLines(viewer, "gui.modules.hint")));
    }

    @Override
    protected void onSelect(Module module, MenuItem.MenuClick click) {
        if (click.isRight()) {
            if (module.id().equals("mob-stacking")) {
                new MobStackingMenu(plugin, viewer).open();
            } else {
                new SettingsMenu(plugin, viewer, Ui.settingsCategory(module.id()), () -> new ModulesMenu(plugin, viewer)).open();
            }
            return;
        }
        boolean enable = !plugin.modules().isActive(module.id());
        plugin.configs().get("modules.yml").set("modules." + module.id(), enable);
        try {
            plugin.configs().save("modules.yml");
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(List.of("modules.yml")).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar modules.yml en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", "modules.yml"));
            return;
        }
        plugin.modules().reconcile();
        boolean active = plugin.modules().isActive(module.id());
        if (plugin.audit() != null) {
            plugin.audit().record(viewer.getUniqueId(), viewer.getName(), "module." + (enable ? "enable" : "disable"),
                    module.id(), active == enable ? "SUCCESS" : "FAILURE",
                    "requested=" + enable + ", active=" + active + ", source=gui");
        }
        if (enable && !active) {
            msg().error(viewer, "gui.modules.failed", Messenger.p("module", module.id()));
        } else {
            msg().ok(viewer, enable ? "gui.modules.enabled" : "gui.modules.disabled", Messenger.p("module", module.id()));
        }
        refresh();
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
