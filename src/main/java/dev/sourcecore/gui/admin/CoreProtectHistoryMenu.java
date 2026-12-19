package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.admin.CoreProtectService;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** Read-only paginated CoreProtect activity history for a resolved player identity. */
public final class CoreProtectHistoryMenu extends PagedMenu<CoreProtectService.Activity> {
    private final String targetName;
    private final List<CoreProtectService.Activity> history;

    public CoreProtectHistoryMenu(SourceCorePlugin plugin, Player viewer, String targetName,
                                  List<CoreProtectService.Activity> history) {
        super(plugin, viewer);
        this.targetName = targetName;
        this.history = history == null ? List.of() : List.copyOf(history);
    }

    @Override
    protected Component title() {
        return Component.text("CoreProtect — " + targetName);
    }

    @Override
    protected List<CoreProtectService.Activity> entries() {
        return history;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(CoreProtectService.Activity row) {
        return row.actor() + " " + row.action() + " " + row.object() + " " + row.world();
    }

    @Override
    protected ItemStack icon(CoreProtectService.Activity row) {
        return ItemBuilder.of(Material.PAPER)
                .name(Component.text(row.action() + " · " + row.object()))
                .lore(List.of(
                        Component.text("Actor: " + row.actor()),
                        Component.text("Fecha: " + row.date()),
                        Component.text("Cantidad: " + row.amount()),
                        Component.text("Mundo: " + row.world()),
                        Component.text("Coordenadas: " + row.x() + ", " + row.y() + ", " + row.z()),
                        Component.text(row.rolledBack() ? "Estado: revertido" : "Estado: registrado"),
                        Component.text("Clic: detalles · Shift-clic: ir a zona (chunk cargado)")))
                .build();
    }

    @Override
    protected void onSelect(CoreProtectService.Activity row, MenuItem.MenuClick click) {
        if (!click.isShift()) {
            viewer.sendMessage(Component.text(row.date() + " | " + row.actor() + " | " + row.action()
                    + " | " + row.object() + " | " + row.world() + " " + row.x() + "," + row.y() + "," + row.z()
                    + (row.rolledBack() ? " | revertido" : "")));
            return;
        }
        World world = Bukkit.getWorld(row.world());
        if (world == null || !world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
            viewer.sendMessage(Component.text("El mundo o chunk de ese registro no está cargado; no se forzará su carga."));
            return;
        }
        int safeY = Math.min(world.getMaxHeight() - 1,
                Math.max(world.getMinHeight() + 1, world.getHighestBlockYAt(row.x(), row.z()) + 1));
        viewer.teleport(new Location(world, row.x() + 0.5, safeY, row.z() + 0.5));
    }

    @Override
    protected Supplier<dev.sourcecore.gui.Menu> parent() {
        return () -> new ToolsMenu(plugin, viewer);
    }
}
