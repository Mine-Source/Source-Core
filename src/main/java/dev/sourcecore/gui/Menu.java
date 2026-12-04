package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Level;

/** Base de todos los menús de SourceCore. */
public abstract class Menu implements InventoryHolder {

    protected final SourceCorePlugin plugin;
    protected final Player viewer;
    private final int rows;
    private final Map<Integer, MenuItem> items = new HashMap<>();
    private Inventory inventory;

    protected Menu(SourceCorePlugin plugin, Player viewer, int rows) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.rows = Math.max(1, Math.min(6, rows));
    }

    protected abstract Component title();

    /** Rellena los elementos del menú mediante {@link #set}. */
    protected abstract void build();

    protected Messenger msg() {
        return plugin.messenger();
    }

    public void open() {
        inventory = Bukkit.createInventory(this, rows * 9, title());
        render();
        viewer.openInventory(inventory);
        msg().sound(viewer, Sound.UI_BUTTON_CLICK, 0.4f, 1.3f);
    }

    /** Vuelve a dibujar el contenido sin cerrar el inventario. */
    public void refresh() {
        if (inventory == null) {
            return;
        }
        render();
        viewer.updateInventory();
    }

    private void render() {
        items.clear();
        inventory.clear();
        build();
        for (Map.Entry<Integer, MenuItem> entry : items.entrySet()) {
            inventory.setItem(entry.getKey(), entry.getValue().stack());
        }
    }

    protected final void set(int slot, ItemStack stack, MenuItem.ClickHandler handler) {
        if (slot < 0 || slot >= rows * 9) {
            return;
        }
        items.put(slot, new MenuItem(stack, handler));
    }

    protected final void set(int slot, ItemStack stack) {
        set(slot, stack, null);
    }

    protected final int size() {
        return rows * 9;
    }

    protected final boolean isEmpty(int slot) {
        return !items.containsKey(slot);
    }

    /** Rellena los huecos libres con el material decorativo configurado. */
    protected final void fillEmpty() {
        ItemStack filler = filler();
        for (int slot = 0; slot < rows * 9; slot++) {
            if (!items.containsKey(slot)) {
                items.put(slot, new MenuItem(filler, null));
            }
        }
    }

    protected final ItemStack filler() {
        String name = plugin.configs().get("menus.yml").getString("style.filler", "GRAY_STAINED_GLASS_PANE");
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isItem()) {
            material = Material.GRAY_STAINED_GLASS_PANE;
        }
        return ItemBuilder.of(material).name(Component.empty()).build();
    }

    /** Icono localizado: nombre en {@code key.name}, lore en {@code key.lore}. */
    protected final ItemStack icon(Material material, String key, TagResolver... resolvers) {
        ItemBuilder builder = ItemBuilder.of(material).name(msg().item(viewer, key + ".name", resolvers));
        if (plugin.localization().raw(msg().language(viewer), key + ".lore") != null) {
            builder.lore(msg().itemLines(viewer, key + ".lore", resolvers));
        }
        return builder.build();
    }

    protected final ItemStack iconGlow(Material material, boolean glow, String key, TagResolver... resolvers) {
        ItemBuilder builder = ItemBuilder.of(material).glow(glow).name(msg().item(viewer, key + ".name", resolvers));
        if (plugin.localization().raw(msg().language(viewer), key + ".lore") != null) {
            builder.lore(msg().itemLines(viewer, key + ".lore", resolvers));
        }
        return builder.build();
    }

    protected final void backButton(int slot, Supplier<Menu> parent) {
        set(slot, icon(Material.ARROW, "gui.common.back"), click -> {
            Menu menu = parent.get();
            if (menu != null) {
                menu.open();
            } else {
                viewer.closeInventory();
            }
        });
    }

    protected final void closeButton(int slot) {
        set(slot, icon(Material.BARRIER, "gui.common.close"), click -> viewer.closeInventory());
    }

    final void handleClick(MenuItem.MenuClick click) {
        MenuItem item = items.get(click.slot());
        if (item == null || item.handler() == null) {
            return;
        }
        try {
            item.handler().click(click);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "Error en un clic de menú (" + getClass().getSimpleName() + ")", ex);
            msg().error(viewer, "errors.internal");
        }
        if (inventory != null && viewer.getOpenInventory().getTopInventory().getHolder() == this) {
            msg().sound(viewer, Sound.UI_BUTTON_CLICK, 0.3f, 1.5f);
        }
    }

    /** Se invoca cuando el jugador cierra el menú. */
    protected void onClose() {
    }

    final void handleClose() {
        try {
            onClose();
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Error al cerrar el menú " + getClass().getSimpleName(), ex);
        }
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public Player viewer() {
        return viewer;
    }

    /** Utilidad para reabrir este mismo menú. */
    public void reopen() {
        open();
    }

    /** Para pruebas: ¿tiene un elemento en el slot? */
    public boolean hasItemAt(int slot) {
        return items.containsKey(slot);
    }
}
