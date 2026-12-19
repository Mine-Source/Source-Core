package dev.sourcecore.cosmetics;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/** GUI-first catalog for shared cosmetics, with bounded pages and durable actions. */
public final class CosmeticsMenu extends Menu {
    private static final List<CosmeticService.Type> TYPES = List.of(CosmeticService.Type.values());
    private final CosmeticService service;
    private final CosmeticService.Type category;
    private final int page;

    public CosmeticsMenu(SourceCorePlugin plugin, CosmeticService service, Player viewer) {
        this(plugin, service, viewer, null, 0);
    }

    private CosmeticsMenu(SourceCorePlugin plugin, CosmeticService service, Player viewer,
                          CosmeticService.Type category, int page) {
        super(plugin, viewer, 6, false);
        this.service = service;
        this.category = category;
        this.page = Math.max(0, page);
    }

    @Override
    protected Component title() {
        if (category == null) return plugin.messenger().component(viewer, "cosmetics.gui.title");
        return plugin.messenger().component(viewer, "cosmetics.gui.category-title",
                dev.sourcecore.lang.Messenger.p("category", categoryLabel(category)));
    }

    @Override
    protected void build() {
        if (category == null) buildCategories();
        else buildItems();
        closeButton(49);
        fillEmpty();
    }

    private void buildCategories() {
        int[] slots = {10, 12, 14, 16, 28, 30, 32, 34, 19, 25};
        for (int i = 0; i < TYPES.size(); i++) {
            CosmeticService.Type type = TYPES.get(i);
            ItemStack icon = new ItemStack(categoryIcon(type));
            ItemMeta meta = icon.getItemMeta();
            meta.setDisplayName(Platform.legacy(Component.text(categoryLabel(type))));
            meta.setLore(List.of(Platform.legacy(Component.text(service.items(type).size() + " cosméticos"))));
            icon.setItemMeta(meta);
            set(slots[i], icon, click -> new CosmeticsMenu(plugin, service, viewer, type, 0).open());
        }
    }

    private void buildItems() {
        List<CosmeticService.Item> items = service.items(category).stream()
                .filter(item -> service.visibleTo(viewer, item)).toList();
        int start = page * 45;
        int end = Math.min(items.size(), start + 45);
        for (int index = start; index < end; index++) {
            CosmeticService.Item cosmetic = items.get(index);
            ItemStack icon = new ItemStack(cosmetic.icon());
            ItemMeta meta = icon.getItemMeta();
            meta.setDisplayName(Platform.legacy(plugin.localization().parse(cosmetic.display())));
            List<Component> lore = new ArrayList<>();
            lore.add(plugin.localization().parse(cosmetic.value()));
            lore.add(Component.empty());
            boolean owned = service.owns(viewer.getUniqueId(), cosmetic);
            boolean equipped = service.equipped(viewer.getUniqueId(), cosmetic);
            if (equipped) lore.add(plugin.messenger().component(viewer, "cosmetics.gui.equipped"));
            else if (owned) lore.add(plugin.messenger().component(viewer, "cosmetics.gui.owned"));
            else lore.add(plugin.messenger().component(viewer, "cosmetics.gui.price",
                    dev.sourcecore.lang.Messenger.p("price",
                            plugin.api().economy().format(service.currency(), cosmetic.price()))));
            lore.add(plugin.messenger().component(viewer, "cosmetics.gui.click-action"));
            if (!cosmetic.subtitle().isBlank()) lore.add(plugin.localization().parse(cosmetic.subtitle()));
            meta.setLore(lore.stream().map(Platform::legacy).toList());
            icon.setItemMeta(meta);
            int slot = index - start;
            set(slot, icon, click -> activate(cosmetic, click));
        }
        set(45, simple(Material.ARROW, plugin.messenger().component(viewer, "cosmetics.gui.back")),
                click -> new CosmeticsMenu(plugin, service, viewer).open());
        if (page > 0) set(46, simple(Material.SPECTRAL_ARROW,
                plugin.messenger().component(viewer, "cosmetics.gui.previous")),
                click -> new CosmeticsMenu(plugin, service, viewer, category, page - 1).open());
        if (end < items.size()) set(52, simple(Material.SPECTRAL_ARROW,
                plugin.messenger().component(viewer, "cosmetics.gui.next")),
                click -> new CosmeticsMenu(plugin, service, viewer, category, page + 1).open());
        set(48, simple(Material.BARRIER, plugin.messenger().component(viewer, "cosmetics.gui.unequip")),
                click -> service.unequip(viewer, category).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) plugin.messenger().error(viewer, "errors.database");
                    else {
                        plugin.messenger().ok(viewer, "cosmetics.unequipped");
                        refreshIfOpen();
                    }
                })));
    }

    private void activate(CosmeticService.Item cosmetic, MenuItem.MenuClick click) {
        boolean owned = service.owns(viewer.getUniqueId(), cosmetic);
        boolean equipped = service.equipped(viewer.getUniqueId(), cosmetic);
        if (owned && equipped && click.isRight()) {
            service.unequip(viewer, category).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (failure != null) plugin.messenger().error(viewer, "errors.database");
                else {
                    plugin.messenger().ok(viewer, "cosmetics.unequipped");
                    refreshIfOpen();
                }
            }));
            return;
        }
        if (owned) {
            service.equip(viewer, cosmetic).whenComplete((changed, failure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (failure != null) plugin.messenger().error(viewer, "errors.database");
                else if (Boolean.TRUE.equals(changed)) {
                    plugin.messenger().ok(viewer, "cosmetics.equipped",
                            dev.sourcecore.lang.Messenger.p("item", cosmetic.display()));
                    refreshIfOpen();
                } else plugin.messenger().error(viewer, "cosmetics.not-owned");
            }));
            return;
        }
        service.buy(viewer, cosmetic).whenComplete((result, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) return;
            if (failure != null) {
                plugin.getLogger().warning("Cosmetic purchase failed: " + failure.getMessage());
                plugin.messenger().error(viewer, "errors.database");
                return;
            }
            if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
                plugin.messenger().error(viewer, "cosmetics.insufficient");
            } else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.APPLIED
                    || result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.ALREADY_APPLIED) {
                plugin.messenger().ok(viewer, "cosmetics.purchased",
                        dev.sourcecore.lang.Messenger.p("item", cosmetic.display()));
                refreshIfOpen();
            } else {
                plugin.messenger().error(viewer, "cosmetics.purchase-review");
            }
        }));
    }

    private void refreshIfOpen() {
        if (viewer.getOpenInventory().getTopInventory().getHolder() == this) refresh();
    }

    private ItemStack simple(Material material, Component name) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(Platform.legacy(name));
        item.setItemMeta(meta);
        return item;
    }

    private static Material categoryIcon(CosmeticService.Type type) {
        return switch (type) {
            case PREFIX -> Material.NAME_TAG;
            case TAG -> Material.OAK_SIGN;
            case NAMECOLOR -> Material.WHITE_WOOL;
            case CHATCOLOR -> Material.WHITE_DYE;
            case JOINMSG -> Material.OAK_DOOR;
            case QUITMSG -> Material.IRON_DOOR;
            case JOINTITLE -> Material.ENCHANTED_BOOK;
            case GLOW -> Material.GLOW_INK_SAC;
            case PARTICLE -> Material.FIREWORK_STAR;
            case ARROWTRAIL -> Material.ARROW;
        };
    }

    private String categoryLabel(CosmeticService.Type type) {
        return plugin.messenger().plain(viewer, "cosmetics.category." + type.name().toLowerCase(java.util.Locale.ROOT));
    }
}
