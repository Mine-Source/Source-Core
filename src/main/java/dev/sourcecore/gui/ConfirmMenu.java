package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Diálogo de confirmación genérico para toda operación destructiva o con cambios pendientes. */
public final class ConfirmMenu extends Menu {

    private final String key;
    private final TagResolver[] resolvers;
    private final Runnable onConfirm;
    private final Runnable onCancel;

    /**
     * @param key clave base: {@code key.title}, {@code key.info.name}, {@code key.info.lore},
     *            {@code key.confirm.name}, {@code key.cancel.name} (los dos últimos son opcionales)
     */
    public ConfirmMenu(SourceCorePlugin plugin, Player viewer, String key, Runnable onConfirm, Runnable onCancel,
                       TagResolver... resolvers) {
        super(plugin, viewer, 3);
        this.key = key;
        this.onConfirm = onConfirm;
        this.onCancel = onCancel;
        this.resolvers = resolvers;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, key + ".title", resolvers);
    }

    @Override
    protected void build() {
        fillEmpty();
        set(13, icon(Material.PAPER, key + ".info", resolvers));
        set(11, confirmIcon(), click -> {
            viewer.closeInventory();
            onConfirm.run();
        });
        set(15, cancelIcon(), click -> {
            viewer.closeInventory();
            if (onCancel != null) {
                onCancel.run();
            }
        });
    }

    private org.bukkit.inventory.ItemStack confirmIcon() {
        String k = plugin.localization().raw(msg().language(viewer), key + ".confirm.name") != null
                ? key + ".confirm" : "gui.common.confirm";
        return icon(Material.LIME_CONCRETE, k, resolvers);
    }

    private org.bukkit.inventory.ItemStack cancelIcon() {
        String k = plugin.localization().raw(msg().language(viewer), key + ".cancel.name") != null
                ? key + ".cancel" : "gui.common.cancel";
        return icon(Material.RED_CONCRETE, k, resolvers);
    }
}
