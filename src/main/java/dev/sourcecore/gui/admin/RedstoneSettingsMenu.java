package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.List;

/** Opciones globales de frecuencia y protección de pistones. */
public final class RedstoneSettingsMenu extends Menu {

    private static final String FILE = "limits.yml";
    private static final String ROOT = "redstone-limiter";

    public RedstoneSettingsMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.redstone-settings.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        String mode = cfg().getString(ROOT + ".mode", "ALERT");
        set(11, icon(mode.equalsIgnoreCase("LIMIT") ? Material.REDSTONE_BLOCK : Material.REDSTONE_TORCH,
                "gui.redstone-settings.mode", Messenger.p("value", mode)),
                click -> {
                    cfg().set(ROOT + ".mode", mode.equalsIgnoreCase("LIMIT") ? "ALERT" : "LIMIT");
                    persist();
                });
        set(13, icon(Material.CLOCK, "gui.redstone-settings.window",
                Messenger.p("value", cfg().getInt(ROOT + ".window-ticks", 20))),
                click -> ask(ROOT + ".window-ticks", 5, 72_000));
        set(15, icon(Material.PISTON, "gui.redstone-settings.piston",
                Messenger.p("value", cfg().getInt(ROOT + ".piston-max-moved-blocks", 0))),
                click -> ask(ROOT + ".piston-max-moved-blocks", 0, 12));
        backButton(27, () -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.REDSTONE));
        closeButton(31);
    }

    private void ask(String path, int min, int max) {
        plugin.menus().input().prompt(viewer, "gui.redstone-settings.number-prompt", text -> {
            try {
                int value = Integer.parseInt(text.trim());
                if (value < min || value > max) throw new NumberFormatException();
                cfg().set(path, value);
                persist();
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.out-of-range", Messenger.p("min", min), Messenger.p("max", max));
                open();
            }
        }, this::open);
    }

    private void persist() {
        try {
            plugin.configs().save(FILE);
            plugin.modules().reloadActive();
            msg().ok(viewer, "gui.redstone-settings.saved");
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(List.of(FILE)).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar " + FILE + " en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }
}
