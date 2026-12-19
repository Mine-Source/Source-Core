package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.Setting;
import dev.sourcecore.config.SettingType;
import dev.sourcecore.config.Settings;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.gui.lang.LanguageManagerMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Editor de ajustes de una categoría con cambios pendientes: nada se escribe hasta pulsar "Guardar".
 * Booleanos: clic. Números: clic izquierdo +paso, derecho -paso, Mayús+izquierdo escribir valor,
 * Mayús+derecho restablecer. Opciones: clic para alternar. Al guardar se crea una copia de seguridad.
 */
public final class SettingsMenu extends PagedMenu<Setting> {

    private final String category;
    private final Supplier<Menu> parent;

    public SettingsMenu(SourceCorePlugin plugin, Player viewer, String category, Supplier<Menu> parent) {
        super(plugin, viewer);
        this.category = category;
        this.parent = parent;
    }

    private Map<String, Object> pending() {
        return plugin.menus().pending(viewer);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.settings.category." + category + ".name");
    }

    @Override
    protected List<Setting> entries() {
        return Settings.byCategory(category);
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(Setting setting) {
        return msg().plain(viewer, setting.nameKey()) + " " + setting.id();
    }

    @Override
    protected Supplier<Menu> parent() {
        return parent;
    }

    private Object persisted(Setting setting) {
        return Settings.current(plugin.configs(), setting);
    }

    private Object effective(Setting setting) {
        Object value = pending().get(setting.id());
        return value != null ? value : persisted(setting);
    }

    private static String show(Object value) {
        return value == null ? "-" : String.valueOf(value);
    }

    @Override
    protected ItemStack icon(Setting setting) {
        if (!setting.simple()) {
            return specialIcon(setting);
        }
        Object current = persisted(setting);
        Object shown = effective(setting);
        boolean changed = pending().containsKey(setting.id());
        Material material = switch (setting.type()) {
            case BOOLEAN -> Material.LEVER;
            case INTEGER -> Material.REPEATER;
            case DOUBLE -> Material.COMPARATOR;
            case ENUM -> Material.HOPPER;
            case LIST -> Material.WRITABLE_BOOK;
            case EDITOR -> Material.ANVIL;
            default -> Material.NAME_TAG;
        };
        boolean glow = setting.type() == SettingType.BOOLEAN ? Boolean.TRUE.equals(shown) : changed;
        String lang = settingLang(setting);
        ItemBuilder builder = ItemBuilder.of(material).glow(glow)
                .name(msg().item(viewer, lang + ".name"))
                .lore(msg().itemLines(viewer, lang + ".desc"))
                .lore(msg().itemLines(viewer, "gui.settings.state",
                        Messenger.p("current", show(current)),
                        Messenger.p("new", changed ? show(shown) : "-"),
                        Messenger.p("recommended", show(Settings.defaultOf(plugin.configs(), setting)))));
        if (setting.restart()) {
            builder.lore(msg().item(viewer, "gui.settings.restart"));
        }
        String help = switch (setting.type()) {
            case BOOLEAN -> "gui.settings.help-bool";
            case INTEGER, DOUBLE -> "gui.settings.help-number";
            case ENUM -> "gui.settings.help-enum";
            default -> "gui.settings.help-text";
        };
        builder.lore(msg().itemLines(viewer, help));
        return styled("setting-" + setting.id(), "setting", builder);
    }

    private String settingLang(Setting setting) {
        String base = setting.nameKey().substring(0, setting.nameKey().length() - ".name".length());
        return langKey("setting-" + setting.id(), "setting", base, ".name", ".desc");
    }

    /** Listas y editores propios: se abren en su menú, que guarda los cambios al instante. */
    private ItemStack specialIcon(Setting setting) {
        boolean list = setting.type() == SettingType.LIST;
        int count = list ? plugin.configs().get(setting.file()).getStringList(setting.path()).size() : 0;
        String lang = settingLang(setting);
        ItemBuilder builder = ItemBuilder.of(list ? Material.WRITABLE_BOOK : Material.ANVIL)
                .name(msg().item(viewer, lang + ".name"))
                .lore(msg().itemLines(viewer, lang + ".desc"));
        if (list) {
            builder.lore(msg().itemLines(viewer, "gui.settings.list-count", Messenger.p("count", count)));
        }
        builder.lore(msg().itemLines(viewer, "gui.settings.help-editor"));
        return styled("setting-" + setting.id(), "setting", builder);
    }

    private void openSpecial(Setting setting) {
        Supplier<Menu> back = () -> new SettingsMenu(plugin, viewer, category, parent);
        if (setting.type() == SettingType.LIST) {
            new ListEditorMenu(plugin, viewer, setting, back).open();
            return;
        }
        String target = setting.options().get(0);
        if (target.equals("LANGUAGES")) {
            new LanguageManagerMenu(plugin, viewer).open();
            return;
        }
        LimitsEditorMenu.Kind kind = LimitsEditorMenu.Kind.parse(target);
        if (kind == null) {
            return;
        }
        if (kind == LimitsEditorMenu.Kind.ENTITY_WORLD || kind == LimitsEditorMenu.Kind.ENTITY_WORLD_TYPES
                || kind == LimitsEditorMenu.Kind.BLOCK_WORLD) {
            SelectorMenu.worlds(plugin, viewer, "gui.limits.pick-world", back,
                    (World world) -> new LimitsEditorMenu(plugin, viewer, kind, world.getName(), back).open()).open();
            return;
        }
        new LimitsEditorMenu(plugin, viewer, kind, null, back).open();
    }

    @Override
    protected void onSelect(Setting setting, MenuItem.MenuClick click) {
        if (!setting.simple()) {
            openSpecial(setting);
            return;
        }
        Object shown = effective(setting);
        Object next = null;
        switch (setting.type()) {
            case BOOLEAN -> next = !Boolean.TRUE.equals(shown);
            case ENUM -> {
                List<String> options = setting.options();
                int index = options.indexOf(String.valueOf(shown).toUpperCase(Locale.ROOT));
                next = options.get((index + 1) % options.size());
            }
            case INTEGER, DOUBLE -> {
                if (click.isShift() && click.isLeft()) {
                    askValue(setting);
                    return;
                }
                if (click.isShift() && click.isRight()) {
                    next = Settings.defaultOf(plugin.configs(), setting);
                } else {
                    double base = shown instanceof Number n ? n.doubleValue() : 0.0;
                    double value = base + (click.isRight() ? -setting.step() : setting.step());
                    value = Math.max(setting.min(), Math.min(setting.max(), value));
                    next = setting.type() == SettingType.INTEGER ? (Object) (int) Math.round(value) : (Object) (Math.round(value * 1000.0) / 1000.0);
                }
            }
            default -> {
                askValue(setting);
                return;
            }
        }
        stage(setting, next);
        refresh();
    }

    private void stage(Setting setting, Object value) {
        Object coerced = setting.coerce(value);
        if (coerced == null) {
            msg().error(viewer, "gui.settings.invalid", Messenger.p("value", show(value)));
            return;
        }
        Object current = persisted(setting);
        if (String.valueOf(coerced).equalsIgnoreCase(String.valueOf(current))) {
            pending().remove(setting.id());
        } else {
            pending().put(setting.id(), coerced);
        }
    }

    private void askValue(Setting setting) {
        plugin.menus().input().prompt(viewer, setting.nameKey(), text -> {
            Object coerced = setting.coerce(text);
            if (coerced == null) {
                msg().error(viewer, "gui.settings.invalid", Messenger.p("value", text));
            } else {
                stage(setting, coerced);
            }
            open();
        }, this::open);
    }

    @Override
    protected void extraButtons() {
        int count = pending().size();
        set(46, iconGlow(count > 0 ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE, count > 0, "gui.settings.save",
                Messenger.p("count", count)), click -> save());
        set(51, icon(count > 0 ? Material.RED_CONCRETE : Material.GRAY_CONCRETE, "gui.settings.cancel",
                Messenger.p("count", count)), click -> {
            pending().clear();
            msg().ok(viewer, "gui.settings.cancelled");
            refresh();
        });
        set(52, icon(Material.TNT, "gui.settings.restore-defaults"), click ->
                new ConfirmMenu(plugin, viewer, "gui.settings.restore-confirm", () -> {
                    for (Setting setting : Settings.byCategory(category)) {
                        if (!setting.simple()) {
                            continue;
                        }
                        stage(setting, Settings.defaultOf(plugin.configs(), setting));
                    }
                    msg().ok(viewer, "gui.settings.restored-pending");
                    open();
                }, this::open).open());
    }

    /** Valida todos los cambios pendientes y los escribe (con copia de seguridad previa). */
    private void save() {
        Map<String, Object> pending = pending();
        if (pending.isEmpty()) {
            msg().error(viewer, "gui.settings.nothing-to-save");
            return;
        }
        Set<String> files = new HashSet<>();
        boolean restart = false;
        int applied = 0;
        for (Map.Entry<String, Object> entry : pending.entrySet()) {
            Setting setting = Settings.get(entry.getKey());
            Object value = setting == null ? null : setting.coerce(entry.getValue());
            if (value == null) {
                msg().error(viewer, "gui.settings.invalid", Messenger.p("value", show(entry.getValue())));
                return;
            }
        }
        for (Map.Entry<String, Object> entry : pending.entrySet()) {
            Setting setting = Settings.get(entry.getKey());
            plugin.configs().get(setting.file()).set(setting.path(), setting.coerce(entry.getValue()));
            files.add(setting.file());
            restart |= setting.restart();
            applied++;
        }
        Set<String> correctedFiles = new HashSet<>();
        int corrected = Settings.validateAll(plugin.configs(), plugin.getLogger(), correctedFiles);
        files.addAll(correctedFiles);
        try {
            plugin.configs().saveAll(files);
        } catch (IOException ex) {
            if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                    "settings.save", category, "FAILURE", "files=" + String.join(",", files)
                            + ", settings=" + String.join(",", pending.keySet()));
            if (!plugin.configs().reloadFiles(files).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar la configuración en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", String.join(", ", files)));
            return;
        }
        if (plugin.audit() != null) plugin.audit().record(viewer.getUniqueId(), viewer.getName(),
                "settings.save", category, "SUCCESS", "count=" + applied + ", files=" + String.join(",", files)
                        + ", settings=" + String.join(",", pending.keySet()));
        pending.clear();
        plugin.modules().reloadActive();
        msg().ok(viewer, "gui.settings.saved", Messenger.p("count", applied));
        if (restart) {
            msg().send(viewer, "gui.settings.restart-needed");
        }
        refresh();
    }

    @Override
    protected void onClose() {
        if (pending().isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (viewer.isOnline() && !(viewer.getOpenInventory().getTopInventory().getHolder() instanceof Menu)
                    && !plugin.menus().input().isWaiting(viewer) && !pending().isEmpty()) {
                dev.sourcecore.util.Platform.send(viewer, plugin.messenger().component(viewer, "general.prefix")
                        .append(plugin.messenger().component(viewer, "gui.settings.pending-warning",
                                Messenger.p("count", pending().size())))
                        .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/sourcecore settings"))
                        .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(
                                plugin.messenger().component(viewer, "gui.settings.pending-hover"))));
            }
        });
    }
}
