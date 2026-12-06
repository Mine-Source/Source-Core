package dev.sourcecore.gui.lang;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.gui.admin.DashboardMenu;
import dev.sourcecore.lang.Localization;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Gestor de idiomas: lista, crea, importa y abre el detalle de cada idioma. */
public final class LanguageManagerMenu extends PagedMenu<String> {

    public LanguageManagerMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.languages.title");
    }

    @Override
    protected List<String> entries() {
        return new ArrayList<>(plugin.localization().available());
    }

    @Override
    protected ItemStack icon(String code) {
        Localization loc = plugin.localization();
        boolean isDefault = code.equals(loc.defaultLanguage());
        boolean enabled = plugin.enabledLanguages().contains(code);
        int missing = loc.missingKeys(code, Localization.SPANISH).size();
        return styled("language-" + code, "language", ItemBuilder.of(isDefault ? Material.ENCHANTED_BOOK : enabled ? Material.BOOK : Material.WRITABLE_BOOK)
                .glow(isDefault)
                .name(Component.text(code).decoration(TextDecoration.ITALIC, false))
                .lore(msg().itemLines(viewer, "gui.languages.entry", Messenger.p("default", yesNo(isDefault)),
                        Messenger.p("enabled", yesNo(enabled)), Messenger.p("keys", loc.keys(code).size()),
                        Messenger.p("missing", missing), Messenger.p("bundled", yesNo(loc.isBundled(code))))));
    }

    private String yesNo(boolean value) {
        return msg().plain(viewer, value ? "gui.common.yes" : "gui.common.no");
    }

    @Override
    protected void onSelect(String code, MenuItem.MenuClick click) {
        new LanguageDetailMenu(plugin, viewer, code).open();
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LIME_DYE, "gui.languages.create"), click ->
                plugin.menus().input().prompt(viewer, "gui.languages.code-prompt", text -> {
                    String code = Localization.normalize(text.trim());
                    try {
                        if (plugin.localization().duplicate(Localization.SPANISH, code)) {
                            msg().ok(viewer, "gui.languages.created", Messenger.p("language", code));
                        } else {
                            msg().error(viewer, "gui.languages.create-failed", Messenger.p("language", code));
                        }
                    } catch (IOException ex) {
                        msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
                    }
                    open();
                }, this::open));
        set(51, icon(Material.HOPPER, "gui.languages.import"), click -> {
            List<String> importable = plugin.localization().importable();
            if (importable.isEmpty()) {
                msg().error(viewer, "gui.languages.import-empty");
                return;
            }
            SelectorMenu.strings(plugin, viewer, "gui.languages.import-title", importable, Material.PAPER,
                    () -> new LanguageManagerMenu(plugin, viewer), file -> {
                        String code = Localization.normalize(file);
                        try {
                            if (plugin.localization().importLanguage(code)) {
                                msg().ok(viewer, "gui.languages.imported", Messenger.p("language", code));
                            } else {
                                msg().error(viewer, "gui.languages.import-invalid", Messenger.p("language", file));
                            }
                        } catch (IOException ex) {
                            msg().error(viewer, "gui.languages.import-error", Messenger.p("error", String.valueOf(ex.getMessage())));
                        }
                        new LanguageManagerMenu(plugin, viewer).open();
                    }).open();
        });
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new DashboardMenu(plugin, viewer);
    }
}
