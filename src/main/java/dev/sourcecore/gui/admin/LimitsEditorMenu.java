package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.EntityCategory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Editor de listas de límites de limits.yml: categorías y tipos de entidad, bloques por chunk y
 * mecanismos de redstone. Cada cambio se valida, se guarda con copia de seguridad y se aplica al instante.
 */
public final class LimitsEditorMenu extends PagedMenu<String> {

    public enum Kind {
        ENTITY_CATEGORIES("entity-limiter.per-chunk.categories", "entity-limiter", Material.ZOMBIE_HEAD),
        ENTITY_TYPES("entity-limiter.per-chunk.types", "entity-limiter", Material.SPAWNER),
        BLOCKS("block-limiter.per-chunk", "block-limiter", Material.HOPPER),
        REDSTONE("redstone-limiter.mechanisms", "redstone-limiter", Material.REDSTONE);

        private final String path;
        private final String module;
        private final Material icon;

        Kind(String path, String module, Material icon) {
            this.path = path;
            this.module = module;
            this.icon = icon;
        }

        String key() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    private static final String FILE = "limits.yml";

    private final Kind kind;

    public LimitsEditorMenu(SourceCorePlugin plugin, Player viewer, Kind kind) {
        super(plugin, viewer);
        this.kind = kind;
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.limits." + kind.key() + ".title");
    }

    @Override
    protected List<String> entries() {
        ConfigurationSection section = cfg().getConfigurationSection(kind.path);
        return section == null ? new ArrayList<>() : new ArrayList<>(section.getKeys(false));
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(String entry) {
        return entry;
    }

    private int perChunk(String key) {
        return kind == Kind.REDSTONE ? cfg().getInt(kind.path + "." + key + ".per-chunk", 0) : cfg().getInt(kind.path + "." + key, 0);
    }

    private int perBlock(String key) {
        return cfg().getInt(kind.path + "." + key + ".per-block", 0);
    }

    @Override
    protected ItemStack icon(String key) {
        Material material = switch (kind) {
            case ENTITY_CATEGORIES -> kind.icon;
            case ENTITY_TYPES -> {
                Material egg = Material.matchMaterial(key.toUpperCase(Locale.ROOT) + "_SPAWN_EGG");
                yield egg == null ? Material.NAME_TAG : egg;
            }
            case BLOCKS, REDSTONE -> {
                Material block = Material.matchMaterial(key.toUpperCase(Locale.ROOT));
                yield block == null || !block.isItem() ? Material.BARRIER : block;
            }
        };
        return ItemBuilder.of(material)
                .name(Component.text(key).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE))
                .lore(msg().itemLines(viewer, "gui.limits." + kind.key() + ".entry",
                        Messenger.p("value", perChunk(key)), Messenger.p("block", perBlock(key))))
                .build();
    }

    @Override
    protected void onSelect(String key, MenuItem.MenuClick click) {
        if (click.isRight()) {
            cfg().set(kind.path + "." + key, null);
            persist("gui.limits.removed", key);
            return;
        }
        if (kind == Kind.REDSTONE && click.isShift()) {
            askNumber(key, kind.path + "." + key + ".per-block");
            return;
        }
        askNumber(key, kind == Kind.REDSTONE ? kind.path + "." + key + ".per-chunk" : kind.path + "." + key);
    }

    private void askNumber(String key, String path) {
        plugin.menus().input().prompt(viewer, "gui.limits.number-prompt", text -> {
            int value;
            try {
                value = Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.invalid-number", Messenger.p("value", text));
                open();
                return;
            }
            if (value < 0 || value > 100000) {
                msg().error(viewer, "errors.out-of-range", Messenger.p("min", 0), Messenger.p("max", 100000));
                open();
                return;
            }
            cfg().set(path, value);
            persist("gui.limits.updated", key);
        }, this::open);
    }

    private void persist(String messageKey, String key) {
        try {
            plugin.configs().save(FILE);
            plugin.modules().reloadActive();
            msg().ok(viewer, messageKey, Messenger.p("key", key));
        } catch (IOException ex) {
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }

    private void add(String key) {
        String normalized = key.toUpperCase(Locale.ROOT);
        if (cfg().get(kind.path + "." + normalized) != null) {
            msg().error(viewer, "gui.limits.exists", Messenger.p("key", normalized));
            open();
            return;
        }
        String path = kind == Kind.REDSTONE ? kind.path + "." + normalized + ".per-chunk" : kind.path + "." + normalized;
        plugin.menus().input().prompt(viewer, "gui.limits.number-prompt", text -> {
            int value;
            try {
                value = Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                msg().error(viewer, "errors.invalid-number", Messenger.p("value", text));
                open();
                return;
            }
            if (value < 0 || value > 100000) {
                msg().error(viewer, "errors.out-of-range", Messenger.p("min", 0), Messenger.p("max", 100000));
                open();
                return;
            }
            cfg().set(path, value);
            if (kind == Kind.REDSTONE) {
                cfg().set(kind.path + "." + normalized + ".per-block", 0);
            }
            persist("gui.limits.added", normalized);
        }, this::open);
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LIME_DYE, "gui.limits.add"), click -> {
            Supplier<Menu> back = () -> new LimitsEditorMenu(plugin, viewer, kind);
            switch (kind) {
                case ENTITY_CATEGORIES -> {
                    List<String> names = new ArrayList<>();
                    for (EntityCategory category : EntityCategory.values()) {
                        if (category != EntityCategory.ITEM && category != EntityCategory.XP_ORB) {
                            names.add(category.name());
                        }
                    }
                    SelectorMenu.strings(plugin, viewer, "gui.limits.pick-category", names, Material.ZOMBIE_HEAD, back, this::add).open();
                }
                case ENTITY_TYPES -> SelectorMenu.entityTypes(plugin, viewer, "gui.limits.pick-entity", back,
                        (EntityType type) -> add(type.name())).open();
                case BLOCKS, REDSTONE -> SelectorMenu.materials(plugin, viewer, "gui.limits.pick-block", true, back,
                        (Material material) -> add(material.name())).open();
            }
        });
        set(51, icon(Material.BOOK, "gui.limits." + kind.key() + ".help"));
        if (!plugin.modules().isActive(kind.module)) {
            set(52, icon(Material.RED_STAINED_GLASS_PANE, "gui.limits.module-off", Messenger.p("module", kind.module)));
        }
    }

    @Override
    protected Supplier<Menu> parent() {
        return () -> new ToolsMenu(plugin, viewer);
    }
}
