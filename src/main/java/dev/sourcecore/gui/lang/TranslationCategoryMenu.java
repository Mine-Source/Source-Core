package dev.sourcecore.gui.lang;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Localization;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** Editor de traducciones: las 13 categorías con el número de claves y de claves ausentes. */
public final class TranslationCategoryMenu extends PagedMenu<String> {

    private final String code;

    public TranslationCategoryMenu(SourceCorePlugin plugin, Player viewer, String code) {
        super(plugin, viewer);
        this.code = code;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.translations.title", Messenger.p("language", code));
    }

    @Override
    protected List<String> entries() {
        return Localization.CATEGORIES;
    }

    @Override
    protected ItemStack icon(String category) {
        Localization loc = plugin.localization();
        int total = 0;
        for (String key : loc.keys(Localization.SPANISH)) {
            if (loc.categoryOf(key).equals(category)) {
                total++;
            }
        }
        int missing = 0;
        for (String key : loc.missingKeys(code, Localization.SPANISH)) {
            if (loc.categoryOf(key).equals(category)) {
                missing++;
            }
        }
        return ItemBuilder.of(missing > 0 ? Material.ORANGE_CONCRETE : Material.LIME_CONCRETE)
                .name(Component.text(category).decoration(TextDecoration.ITALIC, false))
                .lore(msg().itemLines(viewer, "gui.translations.category", Messenger.p("total", total), Messenger.p("missing", missing)))
                .build();
    }

    @Override
    protected void onSelect(String category, MenuItem.MenuClick click) {
        new TranslationKeysMenu(plugin, viewer, code, category, false).open();
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new LanguageDetailMenu(plugin, viewer, code);
    }
}
