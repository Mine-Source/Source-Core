package dev.sourcecore.gui.lang;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Localization;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Acciones sobre un idioma: predeterminado, activar, duplicar, editar, exportar, comparar, restaurar, vista previa. */
public final class LanguageDetailMenu extends Menu {

    private final String code;

    public LanguageDetailMenu(SourceCorePlugin plugin, Player viewer, String code) {
        super(plugin, viewer, 4);
        this.code = code;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.language.title", Messenger.p("language", code));
    }

    private void saveLanguageConfig(String message) {
        try {
            plugin.configs().save("config.yml");
            plugin.localization().setDefaultLanguage(plugin.configs().get("config.yml").getString("language.default", Localization.SPANISH));
            msg().ok(viewer, message, Messenger.p("language", code));
        } catch (IOException ex) {
            if (!plugin.configs().reloadFiles(List.of("config.yml")).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar config.yml en memoria después de guardar el idioma.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", "config.yml"));
        }
        refresh();
    }

    @Override
    protected void build() {
        fillEmpty();
        Localization loc = plugin.localization();
        boolean isDefault = code.equals(loc.defaultLanguage());
        boolean enabled = plugin.enabledLanguages().contains(code);

        set(10, iconGlow(Material.NETHER_STAR, isDefault, "gui.language.set-default", Messenger.p("language", code)), click -> {
            if (isDefault) {
                return;
            }
            plugin.configs().get("config.yml").set("language.default", code);
            List<String> list = new java.util.ArrayList<>(plugin.configs().get("config.yml").getStringList("language.enabled"));
            if (!list.contains(code)) {
                list.add(code);
                plugin.configs().get("config.yml").set("language.enabled", list);
            }
            saveLanguageConfig("gui.language.default-set");
        });
        set(11, iconGlow(enabled ? Material.LIME_DYE : Material.GRAY_DYE, enabled, "gui.language.toggle"), click -> {
            if (isDefault) {
                msg().error(viewer, "gui.language.cannot-disable-default");
                return;
            }
            Set<String> set = new LinkedHashSet<>(plugin.configs().get("config.yml").getStringList("language.enabled"));
            if (!set.remove(code)) {
                set.add(code);
            }
            plugin.configs().get("config.yml").set("language.enabled", List.copyOf(set));
            saveLanguageConfig(enabled ? "gui.language.disabled" : "gui.language.enabled");
        });
        set(12, icon(Material.WRITABLE_BOOK, "gui.language.edit"), click -> new TranslationCategoryMenu(plugin, viewer, code).open());
        set(13, icon(Material.SPYGLASS, "gui.language.missing", Messenger.p("count", loc.missingKeys(code, Localization.SPANISH).size())),
                click -> new TranslationKeysMenu(plugin, viewer, code, null, true).open());
        set(14, icon(Material.COMPARATOR, "gui.language.compare"), click -> compare());
        set(15, icon(Material.PAINTING, "gui.language.preview"), click -> preview());
        set(16, icon(Material.CHEST, "gui.language.duplicate"), click ->
                plugin.menus().input().prompt(viewer, "gui.languages.code-prompt", text -> {
                    String target = Localization.normalize(text.trim());
                    try {
                        if (loc.duplicate(code, target)) {
                            msg().ok(viewer, "gui.languages.created", Messenger.p("language", target));
                        } else {
                            msg().error(viewer, "gui.languages.create-failed", Messenger.p("language", target));
                        }
                    } catch (IOException ex) {
                        msg().error(viewer, "errors.save-failed", Messenger.p("file", target + ".yml"));
                    }
                    open();
                }, this::open));
        set(19, icon(Material.ENDER_CHEST, "gui.language.export"), click -> {
            try {
                msg().ok(viewer, "gui.language.exported", Messenger.p("path", loc.export(code).toString()));
            } catch (IOException ex) {
                msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
            }
        });
        if (loc.isBundled(code)) {
            set(20, icon(Material.ANVIL, "gui.language.restore"), click -> new ConfirmMenu(plugin, viewer, "gui.language.confirm-restore", () -> {
                try {
                    loc.restoreFile(code);
                    msg().ok(viewer, "gui.language.restored", Messenger.p("language", code));
                } catch (IOException ex) {
                    msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
                }
            }, () -> new LanguageDetailMenu(plugin, viewer, code).open(), Messenger.p("language", code)).open());
        } else {
            set(20, icon(Material.TNT, "gui.language.delete"), click -> new ConfirmMenu(plugin, viewer, "gui.language.confirm-delete", () -> {
                try {
                    if (isDefault || !loc.exists(code)) {
                        msg().error(viewer, "gui.language.cannot-delete");
                        return;
                    }
                    var config = plugin.configs().get("config.yml");
                    List<String> previousEnabled = new java.util.ArrayList<>(config.getStringList("language.enabled"));
                    List<String> updatedEnabled = new java.util.ArrayList<>(previousEnabled);
                    updatedEnabled.remove(code);
                    config.set("language.enabled", updatedEnabled);
                    try {
                        plugin.configs().save("config.yml");
                    } catch (IOException saveFailure) {
                        if (!plugin.configs().reloadFiles(List.of("config.yml")).isEmpty()) {
                            plugin.getLogger().severe("No se pudo restaurar config.yml en memoria tras fallar la desactivación del idioma.");
                        }
                        throw saveFailure;
                    }
                    try {
                        if (!loc.delete(code)) {
                            throw new IOException("No se pudo eliminar el idioma " + code);
                        }
                        msg().ok(viewer, "gui.language.deleted", Messenger.p("language", code));
                    } catch (IOException deleteFailure) {
                        config.set("language.enabled", previousEnabled);
                        try {
                            plugin.configs().save("config.yml");
                        } catch (IOException rollbackFailure) {
                            deleteFailure.addSuppressed(rollbackFailure);
                            if (!plugin.configs().reloadFiles(List.of("config.yml")).isEmpty()) {
                                plugin.getLogger().severe("Falló también la restauración de language.enabled tras no poder borrar el idioma.");
                            }
                        }
                        throw deleteFailure;
                    }
                } catch (IOException ex) {
                    msg().error(viewer, "errors.save-failed", Messenger.p("file", code + ".yml"));
                }
            }, () -> new LanguageDetailMenu(plugin, viewer, code).open(), Messenger.p("language", code)).open());
        }
        backButton(27, () -> new LanguageManagerMenu(plugin, viewer));
        closeButton(31);
    }

    /** Compara con es_ES y en_US: claves ausentes y claves extra. */
    private void compare() {
        Localization loc = plugin.localization();
        viewer.closeInventory();
        for (String reference : new String[]{Localization.SPANISH, Localization.ENGLISH}) {
            if (reference.equals(code)) {
                continue;
            }
            List<String> missing = loc.missingKeys(code, reference);
            List<String> extra = loc.missingKeys(reference, code);
            msg().send(viewer, "gui.language.compare-result", Messenger.p("language", code), Messenger.p("reference", reference),
                    Messenger.p("missing", missing.size()), Messenger.p("extra", extra.size()));
            for (int i = 0; i < Math.min(5, missing.size()); i++) {
                msg().sendRaw(viewer, "gui.language.compare-line", Messenger.p("key", missing.get(i)));
            }
        }
    }

    /** Muestra mensajes de ejemplo en este idioma sin cambiar el idioma del jugador. */
    private void preview() {
        viewer.closeInventory();
        for (String key : new String[]{"general.prefix", "player.heal.done", "system.reloaded", "errors.no-permission"}) {
            dev.sourcecore.util.Platform.send(viewer, plugin.localization().component(code, key));
        }
    }
}
