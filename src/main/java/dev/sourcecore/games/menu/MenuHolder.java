package dev.sourcecore.games.menu;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Inventario de menú con una acción por slot (clic izquierdo y derecho). */
public final class MenuHolder implements InventoryHolder {

    public record Click(Consumer<Player> left, Consumer<Player> right) {}

    private final Map<Integer, Click> clicks = new HashMap<>();
    private Inventory inventory;
    private boolean adminOnly;

    public void setInventory(Inventory inventory) { this.inventory = inventory; }

    @Override
    public Inventory getInventory() { return inventory; }

    public void on(int slot, Consumer<Player> action) {
        clicks.put(slot, new Click(action, action));
    }

    public void on(int slot, Consumer<Player> left, Consumer<Player> right) {
        clicks.put(slot, new Click(left, right));
    }

    public Click at(int slot) { return clicks.get(slot); }

    public boolean adminOnly() { return adminOnly; }

    public void setAdminOnly(boolean adminOnly) { this.adminOnly = adminOnly; }
}
