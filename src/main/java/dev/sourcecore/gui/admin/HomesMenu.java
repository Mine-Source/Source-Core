package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.warp.HomeService;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** Searchable home selector. Left-click teleports; right-click toggles the default favorite. */
public final class HomesMenu extends PagedMenu<HomeService.Home> {
    private final HomeService service;
    private final List<HomeService.Home> homes;

    private HomesMenu(SourceCorePlugin plugin, Player viewer, HomeService service, List<HomeService.Home> homes) {
        super(plugin, viewer);
        this.service = service;
        this.homes = List.copyOf(homes);
    }

    public static void openFor(SourceCorePlugin plugin, Player viewer, HomeService service) {
        service.list(viewer.getUniqueId()).whenComplete((homes, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline() || !plugin.modules().isActive("homes")) return;
            if (failure != null || homes == null) {
                plugin.messenger().error(viewer, "homes.operation-failed");
                return;
            }
            new HomesMenu(plugin, viewer, service, homes).open();
        }));
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.homes.title");
    }

    @Override
    protected List<HomeService.Home> entries() {
        return homes;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(HomeService.Home home) {
        return home.name() + " " + home.world() + " " + home.description();
    }

    @Override
    protected ItemStack icon(HomeService.Home home) {
        Material material = Material.matchMaterial(home.icon());
        if (material == null || !material.isItem() || material.isAir()) material = Material.RED_BED;
        return ItemBuilder.of(material)
                .name(msg().item(viewer, "gui.homes.entry.name",
                        Messenger.p("name", home.name()), Messenger.p("favorite", home.favorite() ? "★" : "")))
                .lore(List.of(
                        msg().item(viewer, "gui.homes.entry.location",
                                Messenger.p("world", home.world()),
                                Messenger.p("x", Math.floor(home.x())),
                                Messenger.p("y", Math.floor(home.y())),
                                Messenger.p("z", Math.floor(home.z()))),
                        msg().item(viewer, home.favorite() ? "gui.homes.entry.favorite" : "gui.homes.entry.normal")))
                .build();
    }

    @Override
    protected void onSelect(HomeService.Home home, MenuItem.MenuClick click) {
        if (!plugin.modules().isActive("homes")) {
            viewer.closeInventory();
            return;
        }
        if (click.isRight()) {
            service.toggleFavorite(viewer.getUniqueId(), home.name()).whenComplete((changed, failure) ->
                    plugin.runSync(() -> {
                        if (!viewer.isOnline()) return;
                        if (failure != null) msg().error(viewer, "homes.operation-failed");
                        else if (Boolean.TRUE.equals(changed)) {
                            if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                                    "home.favorite", home.id(), "SUCCESS", "name=" + home.name() + ", source=gui");
                            msg().ok(viewer, "homes.favorite-toggled", Messenger.p("name", home.name()));
                        }
                        openFor(plugin, viewer, service);
                    }));
            return;
        }
        viewer.closeInventory();
        service.teleport(viewer, home);
    }

    @Override
    protected void extraButtons() {
        set(46, ItemBuilder.of(Material.RED_BED)
                .name(msg().item(viewer, "gui.homes.create.name"))
                .lore(msg().itemLines(viewer, "gui.homes.create.lore"))
                .build(), click -> plugin.menus().input().prompt(viewer, "homes.name-prompt", name -> {
                    try {
                        service.create(viewer, name).whenComplete((created, failure) -> plugin.runSync(() -> {
                            if (!viewer.isOnline() || !plugin.modules().isActive("homes")) return;
                            if (failure != null) {
                                String detail = String.valueOf(failure.getMessage()).toLowerCase(java.util.Locale.ROOT);
                                plugin.messenger().error(viewer, detail.contains("unique") ? "homes.exists"
                                        : detail.contains("limit") ? "homes.limit-reached"
                                        : detail.contains("world") ? "homes.world-denied" : "homes.operation-failed");
                            } else {
                                if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                                        "home.create", created.id(), "SUCCESS", "name=" + created.name() + ", source=gui");
                                plugin.messenger().ok(viewer, "homes.created", Messenger.p("name", created.name()));
                            }
                            openFor(plugin, viewer, service);
                        }));
                    } catch (IllegalArgumentException invalid) {
                        plugin.messenger().error(viewer, "homes.invalid-name");
                        openFor(plugin, viewer, service);
                    }
                }, this::open));
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> null;
    }
}
