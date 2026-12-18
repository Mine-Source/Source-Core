package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.audit.AuditService;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import dev.sourcecore.util.Platform;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Supplier;

/** Paginated, read-only view of the shared administrative audit journal. */
public final class AuditMenu extends PagedMenu<AuditService.AuditEntry> {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final List<AuditService.AuditEntry> records;

    private AuditMenu(SourceCorePlugin plugin, Player viewer, List<AuditService.AuditEntry> records) {
        super(plugin, viewer);
        this.records = List.copyOf(records);
    }

    public static void openFor(SourceCorePlugin plugin, Player viewer) {
        if (!viewer.hasPermission("sourcecore.audit")) {
            plugin.messenger().error(viewer, "errors.no-permission");
            return;
        }
        if (plugin.audit() == null) {
            plugin.messenger().error(viewer, "errors.database");
            return;
        }
        plugin.audit().recent(100).whenComplete((entries, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) return;
            if (failure != null || entries == null) {
                plugin.messenger().error(viewer, "errors.database");
                return;
            }
            new AuditMenu(plugin, viewer, entries).open();
        }));
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.audit.title");
    }

    @Override
    protected List<AuditService.AuditEntry> entries() {
        return records;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(AuditService.AuditEntry entry) {
        return entry.actorName() + " " + entry.action() + " " + entry.target() + " "
                + entry.outcome() + " " + entry.details();
    }

    @Override
    protected ItemStack icon(AuditService.AuditEntry entry) {
        Material material = switch (entry.outcome()) {
            case "FAILURE", "DENIED" -> Material.RED_CONCRETE;
            case "MANUAL_REVIEW" -> Material.ORANGE_CONCRETE;
            case "SUCCESS" -> Material.LIME_CONCRETE;
            default -> Material.LIGHT_BLUE_CONCRETE;
        };
        return ItemBuilder.of(material)
                .name(msg().item(viewer, "gui.audit.entry.name",
                        Messenger.p("action", entry.action()), Messenger.p("outcome", entry.outcome())))
                .lore(List.of(Component.text(TIME.format(Instant.ofEpochMilli(entry.createdAt()))),
                        Component.text(entry.actorName() + " -> " + entry.target()),
                        Component.text(entry.details())))
                .build();
    }

    @Override
    protected void onSelect(AuditService.AuditEntry entry, MenuItem.MenuClick click) {
        viewer.closeInventory();
        Platform.send(viewer, Component.text("[" + TIME.format(Instant.ofEpochMilli(entry.createdAt())) + "] "
                + entry.outcome() + " " + entry.actorName() + " -> " + entry.action()
                + " (" + entry.target() + "): " + entry.details()));
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
