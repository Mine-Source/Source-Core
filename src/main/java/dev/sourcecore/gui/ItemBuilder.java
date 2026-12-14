package dev.sourcecore.gui;

import net.kyori.adventure.text.Component;
import dev.sourcecore.util.Platform;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/** Construcción de objetos de GUI con Adventure (sin cursiva ni tooltips adicionales). */
public final class ItemBuilder {

    private Material material;
    private Component name;
    private final List<Component> lore = new ArrayList<>();
    private int amount = 1;
    private boolean glow;

    private ItemBuilder(Material material) {
        this.material = material;
    }

    public static ItemBuilder of(Material material) {
        return new ItemBuilder(material == null || !material.isItem() ? Material.PAPER : material);
    }

    public ItemBuilder material(Material material) {
        if (material != null && material.isItem() && !material.isAir()) {
            this.material = material;
        }
        return this;
    }

    public ItemBuilder name(Component name) {
        this.name = name;
        return this;
    }

    public ItemBuilder lore(List<Component> lines) {
        this.lore.addAll(lines);
        return this;
    }

    public ItemBuilder lore(Component line) {
        this.lore.add(line);
        return this;
    }

    public ItemBuilder amount(int amount) {
        this.amount = Math.max(1, Math.min(64, amount));
        return this;
    }

    public ItemBuilder glow(boolean glow) {
        this.glow = glow;
        return this;
    }

    public ItemStack build() {
        ItemStack stack = new ItemStack(material, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        if (name != null) {
            meta.setDisplayName(Platform.legacy(name));
        }
        if (!lore.isEmpty()) {
            meta.setLore(lore.stream().map(Platform::legacy).toList());
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        if (glow) {
            meta.addEnchant(org.bukkit.enchantments.Enchantment.DURABILITY, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        stack.setItemMeta(meta);
        return stack;
    }
}
