package dev.sourcecore.gui;

import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/** Elemento de un menú: objeto visible y acción opcional al hacer clic. */
public record MenuItem(ItemStack stack, MenuItem.ClickHandler handler) {

    public record MenuClick(Player player, ClickType type, Menu menu, int slot) {
        public boolean isLeft() {
            return type == ClickType.LEFT || type == ClickType.SHIFT_LEFT;
        }

        public boolean isRight() {
            return type == ClickType.RIGHT || type == ClickType.SHIFT_RIGHT;
        }

        public boolean isShift() {
            return type == ClickType.SHIFT_LEFT || type == ClickType.SHIFT_RIGHT;
        }

        public boolean isMiddle() {
            return type == ClickType.MIDDLE;
        }
    }

    @FunctionalInterface
    public interface ClickHandler {
        void click(MenuClick click);
    }
}
