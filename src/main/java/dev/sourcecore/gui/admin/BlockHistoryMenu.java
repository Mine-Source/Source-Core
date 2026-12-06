package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.limits.BlockLimiterModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Historial limitado de cambios de bloques observados por BlockLimiter. */
public final class BlockHistoryMenu extends PagedMenu<BlockLimiterModule.BlockChange> {

    private final BlockLimiterModule module;

    public BlockHistoryMenu(SourceCorePlugin plugin, Player viewer, BlockLimiterModule module) {
        super(plugin, viewer);
        this.module = module;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.block-history.title");
    }

    @Override
    protected List<BlockLimiterModule.BlockChange> entries() {
        return module.recentChanges();
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(BlockLimiterModule.BlockChange change) {
        return change.world() + " " + change.material().name() + " " + change.action() + " " + change.player();
    }

    @Override
    protected ItemStack icon(BlockLimiterModule.BlockChange change) {
        Material icon = change.material().isItem() ? change.material() : Material.PAPER;
        return styled(null, "entry", ItemBuilder.of(icon)
                .name(msg().item(viewer, "gui.block-history.entry.name",
                        Messenger.c("action", msg().component(viewer, "gui.block-history.actions." + change.action())), Messenger.p("material", change.material().name())))
                .lore(msg().itemLines(viewer, "gui.block-history.entry.lore",
                        Messenger.p("world", change.world()), Messenger.p("x", change.x()),
                        Messenger.p("y", change.y()), Messenger.p("z", change.z()),
                        Messenger.p("player", change.player().isBlank() ? "-" : change.player()),
                        Messenger.p("tick", change.tick()))));
    }

    @Override
    protected void extraButtons() {
        List<Map.Entry<Material, BlockLimiterModule.BlockActivity>> activity =
                new ArrayList<>(module.activityByMaterial().entrySet());
        activity.sort(Comparator.comparingLong(entry ->
                -(entry.getValue().placed() + entry.getValue().removed())));
        List<Component> lines = new ArrayList<>();
        for (int i = 0; i < Math.min(8, activity.size()); i++) {
            Map.Entry<Material, BlockLimiterModule.BlockActivity> entry = activity.get(i);
            lines.add(Component.text(entry.getKey().name() + "  +" + entry.getValue().placed()
                    + " / -" + entry.getValue().removed()));
        }
        if (lines.isEmpty()) lines.add(msg().item(viewer, "gui.block-history.activity.empty"));
        set(52, styled("activity", ItemBuilder.of(Material.BOOK)
                .name(msg().item(viewer, "gui.block-history.activity.name"))
                .lore(lines)));
    }

    @Override
    protected void onSelect(BlockLimiterModule.BlockChange change, MenuItem.MenuClick click) {
        World world = Bukkit.getWorld(change.world());
        if (click.isShift()) {
            if (world == null || !world.isChunkLoaded(change.x() >> 4, change.z() >> 4)) {
                msg().send(viewer, "gui.block-history.chunk-not-loaded");
                return;
            }
            int safeY = Math.min(world.getMaxHeight() - 1,
                    Math.max(world.getMinHeight() + 1, world.getHighestBlockYAt(change.x(), change.z()) + 1));
            Location target = new Location(world, change.x() + 0.5, safeY, change.z() + 0.5);
            viewer.teleport(target);
        } else {
            msg().sendRaw(viewer, "gui.block-history.details",
                    Messenger.c("action", msg().component(viewer, "gui.block-history.actions." + change.action())), Messenger.p("material", change.material().name()),
                    Messenger.p("world", change.world()), Messenger.p("x", change.x()),
                    Messenger.p("y", change.y()), Messenger.p("z", change.z()),
                    Messenger.p("player", change.player().isBlank() ? "-" : change.player()),
                    Messenger.p("tick", change.tick()));
        }
    }

    @Override
    protected Supplier<dev.sourcecore.gui.Menu> parent() {
        return () -> new ToolsMenu(plugin, viewer);
    }
}
