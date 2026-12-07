package dev.sourcecore.gui.lang;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.lang.Localization;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import java.util.function.Supplier;

/**
 * Lista de claves de una categoría (o solo las ausentes) con clave, texto en español, texto en inglés
 * y estado. Clic izquierdo: editar; clic derecho: restaurar el valor original del JAR.
 */
public final class TranslationKeysMenu extends PagedMenu<String> {

    private static final int MAX_PREVIEW = 70;

    private final String code;
    private final String category;
    private final boolean onlyMissing;
    private final Map<String, String> bundledDefaults;

    public TranslationKeysMenu(SourceCorePlugin plugin, Player viewer, String code, String category, boolean onlyMissing) {
        super(plugin, viewer);
        this.code = code;
        this.category = category;
        this.onlyMissing = onlyMissing;
        this.bundledDefaults = plugin.localization().bundledDefaults(code);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.translations.keys-title",
                Messenger.p("language", code), Messenger.p("category", category == null ? "*" : category));
    }

    @Override
    protected List<String> entries() {
        Localization loc = plugin.localization();
        List<String> out = new ArrayList<>();
        if (onlyMissing) {
            out.addAll(loc.missingKeys(code, Localization.SPANISH));
            return out;
        }
        java.util.Set<String> all = new java.util.TreeSet<>(loc.keys(Localization.SPANISH));
        all.addAll(loc.keys(code));
        for (String key : all) {
            if (category == null || loc.categoryOf(key).equals(category)) {
                out.add(key);
            }
        }
        return out;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(String key) {
        String own = plugin.localization().exact(code, key);
        return key + " " + (own == null ? "" : own);
    }

    private static String cut(String text) {
        if (text == null) {
            return "-";
        }
        String flat = text.replace('\n', ' ');
        return flat.length() > MAX_PREVIEW ? flat.substring(0, MAX_PREVIEW) + "..." : flat;
    }

    private Component line(String label, String value, NamedTextColor color) {
        return Component.text(label + ": ", NamedTextColor.DARK_GRAY).append(Component.text(cut(value), color))
                .decoration(TextDecoration.ITALIC, false);
    }

    /** MISSING, MODIFIED u OK. */
    private String status(String key) {
        Localization loc = plugin.localization();
        String own = loc.exact(code, key);
        if (own == null) {
            return "missing";
        }
        String original = bundledDefaults.get(key);
        return original != null && !original.equals(own) ? "modified" : "ok";
    }

    @Override
    protected ItemStack icon(String key) {
        Localization loc = plugin.localization();
        String status = status(key);
        Material material = switch (status) {
            case "missing" -> Material.RED_CONCRETE;
            case "modified" -> Material.YELLOW_CONCRETE;
            default -> Material.LIME_CONCRETE;
        };
        return styled(null, "entry-" + status, ItemBuilder.of(material)
                .name(Component.text(key, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false))
                .lore(line("es_ES", loc.exact(Localization.SPANISH, key), NamedTextColor.GRAY))
                .lore(line("en_US", loc.exact(Localization.ENGLISH, key), NamedTextColor.GRAY))
                .lore(line(code, loc.exact(code, key), NamedTextColor.AQUA))
                .lore(msg().item(viewer, "gui.translations.status." + status))
                .lore(msg().item(viewer, "gui.translations.edit-hint")));
    }

    @Override
    protected void onSelect(String key, MenuItem.MenuClick click) {
        Localization loc = plugin.localization();
        if (click.isRight()) {
            try {
                if (loc.restoreKey(code, key)) {
                    msg().ok(viewer, "gui.translations.restored", Messenger.p("key", key));
                } else {
                    msg().error(viewer, "gui.translations.no-original", Messenger.p("key", key));
                }
            } catch (IOException ex) {
                msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
            }
            refresh();
            return;
        }
        plugin.menus().input().prompt(viewer, "gui.translations.value-prompt", text -> {
            try {
                loc.setValue(code, key, text);
                msg().ok(viewer, "gui.translations.updated", Messenger.p("key", key));
            } catch (IOException ex) {
                msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
            }
            open();
        }, this::open);
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> category == null ? new LanguageDetailMenu(plugin, viewer, code) : new TranslationCategoryMenu(plugin, viewer, code);
    }
}
