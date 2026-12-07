package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.ConfigManager;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;

/** Copias de seguridad de la configuración: restaurar (rollback) la copia más reciente de un archivo. */
public final class BackupsMenu extends PagedMenu<String> {

    public BackupsMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.backups.title");
    }

    @Override
    protected List<String> entries() {
        return ConfigManager.FILES;
    }

    private int count(String file) {
        try {
            return plugin.configs().listBackups(file).size();
        } catch (IOException ex) {
            return 0;
        }
    }

    @Override
    protected ItemStack icon(String file) {
        int count = count(file);
        return styled("entry-" + file, "entry", ItemBuilder.of(count > 0 ? Material.CHEST : Material.BARREL)
                .name(Component.text(file).decorationIfAbsent(net.kyori.adventure.text.format.TextDecoration.ITALIC,
                        net.kyori.adventure.text.format.TextDecoration.State.FALSE))
                .lore(msg().itemLines(viewer, "gui.backups.entry", Messenger.p("count", count))));
    }

    @Override
    protected void onSelect(String file, MenuItem.MenuClick click) {
        if (count(file) == 0) {
            msg().error(viewer, "gui.backups.none", Messenger.p("file", file));
            return;
        }
        new ConfirmMenu(plugin, viewer, "gui.backups.confirm", () -> {
            try {
                if (plugin.configs().rollback(file)) {
                    List<String> errors = plugin.reloadAll();
                    if (!errors.isEmpty()) {
                        plugin.getLogger().warning("Backup restored for " + file
                                + " but the full configuration reload failed: " + String.join("; ", errors));
                        msg().error(viewer, "gui.backups.reload-failed", Messenger.p("file", file));
                        if (plugin.storageRestartPending() || "storage.yml".equals(file)) {
                            msg().sendRaw(viewer, "gui.backups.restart-required", Messenger.p("file", file));
                        }
                        return;
                    }
                    if (plugin.storageRestartPending()) {
                        msg().sendRaw(viewer, "gui.backups.restart-required", Messenger.p("file", file));
                        return;
                    }
                    msg().ok(viewer, "gui.backups.restored", Messenger.p("file", file));
                }
            } catch (IOException | org.bukkit.configuration.InvalidConfigurationException ex) {
                msg().error(viewer, "errors.save-failed", Messenger.p("file", file));
            }
        }, () -> new BackupsMenu(plugin, viewer).open(), Messenger.p("file", file)).open();
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new SettingsCategoryMenu(plugin, viewer);
    }
}
