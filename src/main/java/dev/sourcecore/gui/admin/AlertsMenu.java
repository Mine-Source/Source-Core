package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.storage.AlertRecord;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Supplier;

/** Historial de alertas. Los datos se cargan de forma asíncrona desde SQLite antes de abrir el menú. */
public final class AlertsMenu extends PagedMenu<AlertRecord> {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss").withZone(ZoneId.systemDefault());

    private final List<AlertRecord> records;

    private AlertsMenu(SourceCorePlugin plugin, Player viewer, List<AlertRecord> records) {
        super(plugin, viewer);
        this.records = records;
    }

    public static void openFor(SourceCorePlugin plugin, Player viewer) {
        plugin.alerts().recent(200).whenComplete((list, error) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) {
                return;
            }
            if (error != null || list == null) {
                plugin.messenger().error(viewer, "errors.database");
                return;
            }
            new AlertsMenu(plugin, viewer, list).open();
        }));
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.alerts.title");
    }

    @Override
    protected List<AlertRecord> entries() {
        return records;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(AlertRecord record) {
        return record.category() + " " + record.severity() + " " + record.message();
    }

    @Override
    protected ItemStack icon(AlertRecord record) {
        Material material = switch (record.severity()) {
            case "CRITICAL" -> Material.RED_CONCRETE;
            case "WARNING" -> Material.YELLOW_CONCRETE;
            default -> Material.LIGHT_BLUE_CONCRETE;
        };
        return styled(null, "entry-" + record.severity().toLowerCase(), ItemBuilder.of(material)
                .name(msg().item(viewer, "gui.alerts.entry.name", Messenger.p("time", TIME.format(Instant.ofEpochMilli(record.createdAt()))),
                        Messenger.p("category", record.category())))
                .lore(Component.text(record.message()).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
    }

    @Override
    protected void onSelect(AlertRecord record, MenuItem.MenuClick click) {
        viewer.closeInventory();
        dev.sourcecore.util.Platform.send(viewer, Component.text(TIME.format(Instant.ofEpochMilli(record.createdAt())) + " [" + record.severity() + "/"
                + record.category() + "] " + record.message()));
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LAVA_BUCKET, "gui.alerts.clear"), click -> new ConfirmMenu(plugin, viewer, "gui.alerts.confirm-clear", () ->
                plugin.alerts().clearHistory().whenComplete((ignored, error) -> plugin.runSync(() -> {
                    if (!viewer.isOnline()) {
                        return;
                    }
                    if (error == null) {
                        if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                                "alerts.clear", "all", "SUCCESS", "Alert history cleared from GUI.");
                        msg().ok(viewer, "gui.alerts.cleared");
                    } else {
                        if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                                "alerts.clear", "all", "FAILURE", "Database error while clearing alert history from GUI.");
                        msg().error(viewer, "errors.database");
                    }
                })), () -> openFor(plugin, viewer)).open());
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
