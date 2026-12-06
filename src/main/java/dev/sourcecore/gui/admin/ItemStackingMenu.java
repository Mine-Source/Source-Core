package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Editor visual de ItemStacking: umbrales y filtros seguros por material/mundo. */
public final class ItemStackingMenu extends Menu {

    private static final String PATH = "item-stacking";
    private static final String FILE = "limits.yml";

    public ItemStackingMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.item-stacking.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        set(10, icon(Material.COMPASS, "gui.item-stacking.radius",
                Messenger.p("value", cfg().getDouble(PATH + ".radius", 3.0))),
                click -> ask("radius", true, 0.5, 16));
        set(11, icon(Material.HOPPER, "gui.item-stacking.max-amount",
                Messenger.p("value", cfg().getInt(PATH + ".max-amount", 0))),
                click -> ask("max-amount", false, 0, 99_999));
        set(12, icon(Material.CLOCK, "gui.item-stacking.min-age",
                Messenger.p("value", cfg().getInt(PATH + ".min-age-ticks", 0))),
                click -> ask("min-age-ticks", false, 0, 72_000));
        set(13, icon(Material.REPEATER, "gui.item-stacking.recheck",
                Messenger.p("value", cfg().getInt(PATH + ".recheck-delay-ticks", 20))),
                click -> ask("recheck-delay-ticks", false, 0, 72_000));
        List<String> whitelist = cfg().getStringList(PATH + ".whitelist");
        List<String> blacklist = cfg().getStringList(PATH + ".blacklist");
        List<String> worlds = cfg().getStringList(PATH + ".disabled-worlds");
        set(14, icon(Material.LIME_DYE, "gui.item-stacking.whitelist", Messenger.p("count", whitelist.size())),
                click -> SelectorMenu.materials(plugin, viewer, "gui.item-stacking.pick-material", false,
                        () -> new ItemStackingMenu(plugin, viewer), material -> toggle(PATH + ".whitelist", material.name())).open());
        set(15, icon(Material.RED_DYE, "gui.item-stacking.blacklist", Messenger.p("count", blacklist.size())),
                click -> SelectorMenu.materials(plugin, viewer, "gui.item-stacking.pick-material", false,
                        () -> new ItemStackingMenu(plugin, viewer), material -> toggle(PATH + ".blacklist", material.name())).open());
        set(16, icon(Material.BARRIER, "gui.item-stacking.disabled-worlds", Messenger.p("count", worlds.size())),
                click -> SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world", () -> new ItemStackingMenu(plugin, viewer),
                        world -> toggle(PATH + ".disabled-worlds", world.getName())).open());
        if (!plugin.modules().isActive("item-stacking")) {
            set(22, icon(Material.RED_STAINED_GLASS_PANE, "gui.limits.module-off", Messenger.p("module", "item-stacking")));
        }
        backButton(27, () -> new ToolsMenu(plugin, viewer));
        closeButton(31);
    }

    private void ask(String key, boolean decimal, double min, double max) {
        plugin.menus().input().prompt(viewer, "gui.item-stacking.number-prompt", text -> {
            try {
                double parsed = Double.parseDouble(text.trim());
                if (!Double.isFinite(parsed) || parsed < min || parsed > max || (!decimal && parsed != Math.rint(parsed))) {
                    throw new NumberFormatException();
                }
                cfg().set(PATH + "." + key, decimal ? parsed : (int) parsed);
                persist();
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.out-of-range", Messenger.p("min", min), Messenger.p("max", max));
                open();
            }
        }, this::open);
    }

    private void toggle(String path, String value) {
        List<String> values = new ArrayList<>(cfg().getStringList(path));
        boolean materialList = path.endsWith(".whitelist") || path.endsWith(".blacklist");
        boolean removed = values.removeIf(existing -> materialList
                ? existing.equalsIgnoreCase(value) : existing.equals(value));
        if (!removed) values.add(value);
        cfg().set(path, values);
        persist();
    }

    private void persist() {
        try {
            plugin.configs().save(FILE);
            plugin.modules().reloadActive();
            msg().ok(viewer, "gui.item-stacking.saved");
        } catch (IOException ex) {
            if (!plugin.configs().reload().isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar " + FILE + " en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }
}
