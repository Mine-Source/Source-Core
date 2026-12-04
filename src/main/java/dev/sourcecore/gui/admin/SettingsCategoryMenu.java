package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.Settings;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;

/** Índice del editor de configuración: categorías, presets y copias de seguridad. */
public final class SettingsCategoryMenu extends Menu {

    private static final Map<String, Material> ICONS = Map.of(
            "general", Material.COMPARATOR, "player", Material.PLAYER_HEAD, "afk", Material.CLOCK,
            "performance", Material.REDSTONE_TORCH, "limits", Material.HOPPER, "protection", Material.SHIELD,
            "storage", Material.CHEST);

    private static final List<Integer> SLOTS = List.of(10, 11, 12, 13, 14, 15, 16);

    public SettingsCategoryMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.settings.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        List<String> categories = Settings.CATEGORIES;
        for (int i = 0; i < categories.size() && i < SLOTS.size(); i++) {
            String category = categories.get(i);
            set(SLOTS.get(i), icon(ICONS.getOrDefault(category, Material.PAPER), "gui.settings.category." + category,
                    Messenger.p("count", Settings.byCategory(category).size())),
                    click -> new SettingsMenu(plugin, viewer, category, () -> new SettingsCategoryMenu(plugin, viewer)).open());
        }
        int pending = plugin.menus().pending(viewer).size();
        set(20, icon(Material.NETHER_STAR, "gui.settings.presets"), click -> new PresetsMenu(plugin, viewer).open());
        set(22, icon(Material.CLOCK, "gui.settings.backups"), click -> new BackupsMenu(plugin, viewer).open());
        set(24, icon(pending > 0 ? Material.ORANGE_DYE : Material.GRAY_DYE, "gui.settings.pending-info",
                Messenger.p("count", pending)), click -> {
            if (pending > 0) {
                new SettingsMenu(plugin, viewer, "general", () -> new SettingsCategoryMenu(plugin, viewer)).open();
            }
        });
        backButton(27, () -> new DashboardMenu(plugin, viewer));
        closeButton(31);
    }
}
