package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.performance.limits.BlockLimiterModule;
import dev.sourcecore.performance.cleanup.CleanupMenu;
import dev.sourcecore.performance.limits.MobStackingModule;
import dev.sourcecore.performance.cleanup.CleanupModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Herramientas administrativas: limpieza, editores de límites, optimización y copias de seguridad. */
public final class ToolsMenu extends Menu {

    public ToolsMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.tools.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        if (viewer.hasPermission("sourcecore.cleanup")) {
            set(10, icon(Material.SPONGE, "gui.tools.cleanup"), click -> {
                CleanupModule module = plugin.modules().active(CleanupModule.class);
                if (module == null) {
                    Ui.requireActive(plugin, viewer, "cleanup");
                    return;
                }
                new CleanupMenu(plugin, viewer, module, module.defaultSelection(true, true)).open();
            });
        }
        set(8, icon(Material.SHEEP_SPAWN_EGG, "gui.tools.mob-stacking"),
                click -> new MobStackingMenu(plugin, viewer).open());
        set(11, icon(Material.ZOMBIE_HEAD, "gui.tools.entity-limits"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_CATEGORIES).open());
        set(12, icon(Material.SPAWNER, "gui.tools.entity-types"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_TYPES).open());
        set(21, icon(Material.GRASS_BLOCK, "gui.tools.entity-world-limits"), click ->
                SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world", () -> new ToolsMenu(plugin, viewer),
                        world -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_WORLD_TYPES, world.getName(),
                                () -> new ToolsMenu(plugin, viewer))).open());
        set(22, icon(Material.NETHERRACK, "gui.tools.entity-world-categories"), click ->
                SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world", () -> new ToolsMenu(plugin, viewer),
                        world -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_WORLD, world.getName(),
                                () -> new ToolsMenu(plugin, viewer))).open());
        set(23, icon(Material.COMPASS, "gui.tools.entity-radius-categories"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_RADIUS_CATEGORIES).open());
        set(24, icon(Material.SPYGLASS, "gui.tools.entity-radius-types"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_RADIUS_TYPES).open());
        set(25, icon(Material.HOPPER, "gui.tools.item-stacking"),
                click -> new ItemStackingMenu(plugin, viewer).open());
        set(26, icon(Material.BRICKS, "gui.tools.block-history"), click -> {
            BlockLimiterModule module = plugin.modules().active(BlockLimiterModule.class);
            if (module == null) {
                Ui.requireActive(plugin, viewer, "block-limiter");
                return;
            }
            new BlockHistoryMenu(plugin, viewer, module).open();
        });
        set(13, icon(Material.HOPPER, "gui.tools.block-limits"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.BLOCKS).open());
        set(14, icon(Material.REDSTONE, "gui.tools.redstone-limits"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.REDSTONE).open());
        if (viewer.hasPermission("sourcecore.alerts")) {
            set(15, icon(Material.BELL, "gui.tools.alerts"), click -> AlertsMenu.openFor(plugin, viewer));
        }
        if (viewer.hasPermission("sourcecore.optimize")) {
            set(16, icon(Material.EXPERIENCE_BOTTLE, "gui.tools.optimize"), click -> new OptimizeMenu(plugin, viewer).open());
        }
        set(17, icon(Material.GRASS_BLOCK, "gui.tools.entity-world-defaults"),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_WORLD_DEFAULT).open());
        set(18, icon(Material.BEACON, "gui.tools.redstone-regions"),
                click -> new RedstoneRegionsMenu(plugin, viewer).open());
        set(19, icon(Material.CLOCK, "gui.tools.backups"), click -> new BackupsMenu(plugin, viewer).open());
        set(20, icon(Material.NETHER_STAR, "gui.tools.presets"), click -> new PresetsMenu(plugin, viewer).open());
        backButton(27, () -> new DashboardMenu(plugin, viewer));
        closeButton(31);
    }
}
