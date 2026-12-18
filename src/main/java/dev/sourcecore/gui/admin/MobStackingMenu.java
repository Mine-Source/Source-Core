package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Editor visual de MobStacking: límites, recompensas y filtros por aparición, entidad y mundo. */
public final class MobStackingMenu extends Menu {

    private static final String FILE = "limits.yml";
    private static final String PATH = "mob-stacking";

    public MobStackingMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected net.kyori.adventure.text.Component title() {
        return msg().component(viewer, "gui.mob-stacking.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        set(10, icon(Material.COMPASS, "gui.mob-stacking.radius",
                Messenger.p("value", cfg().getDouble(PATH + ".merge-radius", 4.0))),
                click -> ask("merge-radius", true, 1, 16));
        set(11, icon(Material.SPAWNER, "gui.mob-stacking.max-stack-size",
                Messenger.p("value", cfg().getInt(PATH + ".max-stack-size", 64))),
                click -> ask("max-stack-size", false, 2, 256));
        set(12, icon(Material.CLOCK, "gui.mob-stacking.batch-size",
                Messenger.p("value", cfg().getInt(PATH + ".batch-size", 64))),
                click -> ask("batch-size", false, 1, 256));

        boolean drops = cfg().getBoolean(PATH + ".multiply-drops", true);
        set(13, icon(drops ? Material.LIME_DYE : Material.GRAY_DYE,
                drops ? "gui.mob-stacking.drops-on" : "gui.mob-stacking.drops-off"),
                click -> { cfg().set(PATH + ".multiply-drops", !drops); persist(); });

        boolean experience = cfg().getBoolean(PATH + ".multiply-experience", true);
        set(14, icon(experience ? Material.LIME_DYE : Material.GRAY_DYE,
                experience ? "gui.mob-stacking.experience-on" : "gui.mob-stacking.experience-off"),
                click -> { cfg().set(PATH + ".multiply-experience", !experience); persist(); });

        List<String> reasons = cfg().getStringList(PATH + ".allowed-spawn-reasons");
        set(15, icon(Material.ZOMBIE_SPAWN_EGG, "gui.mob-stacking.spawn-reasons",
                Messenger.p("count", reasons.size())),
                click -> SelectorMenu.strings(plugin, viewer, "gui.mob-stacking.pick-spawn-reason",
                        Arrays.stream(CreatureSpawnEvent.SpawnReason.values()).map(Enum::name).sorted().toList(),
                        Material.SPAWNER, () -> new MobStackingMenu(plugin, viewer),
                        reason -> toggleList(PATH + ".allowed-spawn-reasons", reason)).open());

        List<String> entities = cfg().getStringList(PATH + ".disabled-entities");
        set(16, icon(Material.SKELETON_SPAWN_EGG, "gui.mob-stacking.disabled-entities",
                Messenger.p("count", entities.size())),
                click -> SelectorMenu.entityTypes(plugin, viewer, "gui.mob-stacking.pick-entity",
                        () -> new MobStackingMenu(plugin, viewer),
                        type -> toggleList(PATH + ".disabled-entities", type.name())).open());

        List<String> worlds = cfg().getStringList(PATH + ".disabled-worlds");
        set(20, icon(Material.GRASS_BLOCK, "gui.mob-stacking.disabled-worlds",
                Messenger.p("count", worlds.size())),
                click -> SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world",
                        () -> new MobStackingMenu(plugin, viewer),
                        world -> toggleList(PATH + ".disabled-worlds", world.getName())).open());

        if (!plugin.modules().isActive("mob-stacking")) {
            set(22, icon(Material.RED_STAINED_GLASS_PANE, "gui.limits.module-off",
                    Messenger.p("module", "mob-stacking")));
        }
        backButton(27, () -> new ToolsMenu(plugin, viewer));
        closeButton(31);
    }

    private void ask(String key, boolean decimal, double min, double max) {
        plugin.menus().input().prompt(viewer, "gui.mob-stacking.number-prompt", text -> {
            try {
                double parsed = Double.parseDouble(text.trim());
                if (!Double.isFinite(parsed) || parsed < min || parsed > max
                        || (!decimal && parsed != Math.rint(parsed))) {
                    throw new NumberFormatException();
                }
                cfg().set(PATH + "." + key, decimal ? parsed : (int) parsed);
                persist();
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.out-of-range",
                        Messenger.p("min", min), Messenger.p("max", max));
                open();
            }
        }, this::open);
    }

    private void toggleList(String path, String value) {
        List<String> values = new ArrayList<>(cfg().getStringList(path));
        boolean removed = values.removeIf(existing -> existing.equalsIgnoreCase(value));
        if (!removed) values.add(value);
        cfg().set(path, values);
        persist();
    }

    private void persist() {
        try {
            plugin.configs().save(FILE);
            plugin.modules().reloadActive();
            msg().ok(viewer, "gui.mob-stacking.saved");
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(List.of(FILE)).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar limits.yml en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }
}
