package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.config.Setting;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Editor de listas de texto de la configuración (mundos, materiales, tipos de entidad, motivos de aparición).
 * Cada elemento se valida según el selector del ajuste; los cambios se guardan al instante con copia de seguridad.
 * Clic derecho sobre un elemento lo elimina.
 */
public final class ListEditorMenu extends PagedMenu<String> {

    private final Setting setting;
    private final Supplier<Menu> parent;

    public ListEditorMenu(SourceCorePlugin plugin, Player viewer, Setting setting, Supplier<Menu> parent) {
        super(plugin, viewer);
        this.setting = setting;
        this.parent = parent;
    }

    private String selector() {
        return setting.options().get(0);
    }

    private List<String> values() {
        return new ArrayList<>(plugin.configs().get(setting.file()).getStringList(setting.path()));
    }

    @Override
    protected Component title() {
        return msg().component(viewer, setting.nameKey());
    }

    @Override
    protected List<String> entries() {
        return values();
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(String entry) {
        return entry;
    }

    @Override
    protected Supplier<Menu> parent() {
        return parent;
    }

    @Override
    protected ItemStack icon(String entry) {
        Material material = switch (selector()) {
            case "MATERIAL" -> {
                Material found = Material.matchMaterial(entry);
                yield found == null || !found.isItem() ? Material.BARRIER : found;
            }
            case "ENTITY_TYPE" -> {
                Material egg = Material.matchMaterial(entry.toUpperCase(Locale.ROOT) + "_SPAWN_EGG");
                yield egg == null ? Material.NAME_TAG : egg;
            }
            case "WORLD" -> Material.GRASS_BLOCK;
            default -> Material.PAPER;
        };
        return styled(null, "entry", ItemBuilder.of(material)
                .name(Component.text(entry).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE))
                .lore(msg().itemLines(viewer, "gui.list.entry")));
    }

    @Override
    protected void onSelect(String entry, MenuItem.MenuClick click) {
        if (click.isRight()) {
            List<String> list = values();
            if (list.remove(entry)) {
                persist(list, "gui.list.removed", entry);
            }
        }
    }

    private void persist(List<String> list, String messageKey, String entry) {
        List<String> previous = values();
        var config = plugin.configs().get(setting.file());
        try {
            config.set(setting.path(), list);
            plugin.configs().save(setting.file());
            plugin.modules().reloadActive();
            msg().ok(viewer, messageKey, Messenger.p("value", entry));
        } catch (IOException ex) {
            // La escritura atómica revierte el archivo; restaura también el objeto YAML en memoria.
            config.set(setting.path(), previous);
            msg().error(viewer, "errors.save-failed", Messenger.p("file", setting.file()));
        }
        open();
    }

    private void add(String value) {
        String input = value == null ? "" : value.trim();
        if (input.isEmpty()) {
            msg().error(viewer, "errors.invalid-number", Messenger.p("value", value == null ? "" : value));
            open();
            return;
        }
        String normalized = switch (selector()) {
            case "MATERIAL", "ENTITY_TYPE", "SPAWN_REASON" -> input.toUpperCase(Locale.ROOT);
            default -> input;
        };
        List<String> list = values();
        if (list.contains(normalized)) {
            msg().error(viewer, "gui.list.exists", Messenger.p("value", normalized));
            open();
            return;
        }
        list.add(normalized);
        persist(list, "gui.list.added", normalized);
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LIME_DYE, "gui.list.add"), click -> {
            Supplier<Menu> again = () -> new ListEditorMenu(plugin, viewer, setting, parent);
            switch (selector()) {
                case "MATERIAL" -> SelectorMenu.materials(plugin, viewer, "gui.list.pick-material", setting.id().equals("sit-materials"), again,
                        (Material material) -> add(material.name())).open();
                case "ENTITY_TYPE" -> SelectorMenu.entityTypes(plugin, viewer, "gui.list.pick-entity", again,
                        (EntityType type) -> add(type.name())).open();
                case "WORLD" -> SelectorMenu.worlds(plugin, viewer, "gui.list.pick-world", again,
                        (World world) -> add(world.getName())).open();
                case "SPAWN_REASON" -> {
                    List<String> reasons = new ArrayList<>();
                    for (CreatureSpawnEvent.SpawnReason reason : CreatureSpawnEvent.SpawnReason.values()) {
                        reasons.add(reason.name());
                    }
                    SelectorMenu.strings(plugin, viewer, "gui.list.pick-reason", reasons, Material.SPAWNER, again, this::add).open();
                }
                default -> plugin.menus().input().prompt(viewer, "gui.list.text-prompt", this::add, this::open);
            }
        });
        set(51, icon(Material.BOOK, "gui.list.help"));
    }
}
