package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.EntityTracker;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** Analizador de chunks: los chunks con más entidades (datos del tracker, sin cargar chunks). */
public final class ChunksMenu extends PagedMenu<EntityTracker.Hotspot> {

    public ChunksMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.chunks.title");
    }

    @Override
    protected List<EntityTracker.Hotspot> entries() {
        if (!plugin.tracker().isPopulated()) {
            return List.of();
        }
        int min = Math.max(1, plugin.configs().get("performance.yml").getInt("analyzer.hotspot-min-entities", 100) / 4);
        return plugin.tracker().hotspots(min, 200);
    }

    @Override
    protected void extraButtons() {
        EntityTracker tracker = plugin.tracker();
        if (!tracker.isRunning()) {
            set(22, icon(Material.BARRIER, "gui.chunks.tracker-off"));
        } else if (!tracker.isPopulated()) {
            set(22, icon(Material.CLOCK, "gui.chunks.initializing",
                    Messenger.p("percent", tracker.populationPercent())));
        }
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(EntityTracker.Hotspot h) {
        return h.worldName() + " " + h.dominant().name();
    }

    @Override
    protected ItemStack icon(EntityTracker.Hotspot h) {
        int warn = plugin.configs().get("performance.yml").getInt("analyzer.hotspot-min-entities", 100);
        return styled(null, "entry", ItemBuilder.of(h.total() >= warn ? Material.RED_CONCRETE : Material.YELLOW_CONCRETE)
                .name(msg().item(viewer, "gui.chunks.entry.name", Messenger.p("world", h.worldName()),
                        Messenger.p("x", h.chunkX()), Messenger.p("z", h.chunkZ())))
                .lore(msg().itemLines(viewer, "gui.chunks.entry.lore", Messenger.p("total", h.total()),
                        Messenger.p("category", h.dominant().name().toLowerCase()), Messenger.p("count", h.dominantCount()))));
    }

    @Override
    protected void onSelect(EntityTracker.Hotspot h, MenuItem.MenuClick click) {
        if (click.isShift()) {
            World world = Bukkit.getWorld(h.worldName());
            if (world == null || !world.isChunkLoaded(h.chunkX(), h.chunkZ())) {
                msg().send(viewer, "gui.chunks.chunk-not-loaded");
                return;
            }
            int x = (h.chunkX() << 4) + 8;
            int z = (h.chunkZ() << 4) + 8;
            int y = Math.min(world.getMaxHeight() - 1, world.getHighestBlockYAt(x, z) + 1);
            viewer.teleport(new Location(world, x + 0.5, Math.max(world.getMinHeight() + 1, y), z + 0.5));
            return;
        }
        viewer.closeInventory();
        viewer.performCommand("sourcecore chunks info " + h.worldName() + " " + h.chunkX() + " " + h.chunkZ());
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
