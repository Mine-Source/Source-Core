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

    private static final Map<String, Material> ICONS = Map.ofEntries(
            Map.entry("general", Material.COMPARATOR), Map.entry("player", Material.PLAYER_HEAD),
            Map.entry("afk", Material.CLOCK), Map.entry("interactions", Material.OAK_STAIRS),
            Map.entry("preferences", Material.NAME_TAG), Map.entry("performance", Material.REDSTONE_TORCH),
            Map.entry("entities", Material.ZOMBIE_HEAD), Map.entry("items", Material.HOPPER),
            Map.entry("redstone", Material.REDSTONE), Map.entry("blocks", Material.BRICKS),
            Map.entry("cleanup", Material.SPONGE), Map.entry("protection", Material.SHIELD),
            Map.entry("languages", Material.BOOK), Map.entry("storage", Material.CHEST));

    private static final List<Integer> SLOTS = List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25);

    public SettingsCategoryMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 5);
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
        set(29, icon(Material.NETHER_STAR, "gui.settings.presets"), click -> new PresetsMenu(plugin, viewer).open());
        set(31, icon(Material.CLOCK, "gui.settings.backups"), click -> new BackupsMenu(plugin, viewer).open());
        set(33, icon(pending > 0 ? Material.ORANGE_DYE : Material.GRAY_DYE, "gui.settings.pending-info",
                Messenger.p("count", pending)), click -> {
            if (pending > 0) {
                new SettingsMenu(plugin, viewer, "general", () -> new SettingsCategoryMenu(plugin, viewer)).open();
            }
        });
        backButton(36, () -> new DashboardMenu(plugin, viewer));
        closeButton(40);
    }
}
