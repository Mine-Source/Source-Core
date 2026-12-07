package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.EntityCategory;
import dev.sourcecore.util.WorldKeys;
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
        ENTITY_RADIUS_CATEGORIES("entity-limiter.per-radius.categories", "entity-limiter", Material.COMPASS),
        ENTITY_RADIUS_TYPES("entity-limiter.per-radius.types", "entity-limiter", Material.COMPASS),
        ENTITY_WORLD_DEFAULT("entity-limiter.per-world.default", "entity-limiter", Material.GRASS_BLOCK),
        ENTITY_WORLD("entity-limiter.per-world.worlds", "entity-limiter", Material.NETHERRACK),
        ENTITY_WORLD_TYPES("entity-limiter.per-world.types", "entity-limiter", Material.SPAWNER),
        BLOCKS("block-limiter.per-chunk", "block-limiter", Material.HOPPER),
        BLOCK_AREA("block-limiter.per-area.limits", "block-limiter", Material.COMPASS),
        BLOCK_WORLD("block-limiter.worlds", "block-limiter", Material.GRASS_BLOCK),
        REDSTONE("redstone-limiter.mechanisms", "redstone-limiter", Material.REDSTONE),
        REDSTONE_REGION("redstone-limiter.regions", "redstone-limiter", Material.REDSTONE_BLOCK);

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

        /** Los límites de esta lista se identifican por categoría de entidad. */
        boolean byCategory() {
            return this == ENTITY_CATEGORIES || this == ENTITY_RADIUS_CATEGORIES || this == ENTITY_WORLD_DEFAULT
                    || this == ENTITY_WORLD;
        }

        /** Los límites de esta lista se identifican por tipo exacto de entidad. */
        boolean byType() {
            return this == ENTITY_TYPES || this == ENTITY_RADIUS_TYPES || this == ENTITY_WORLD_TYPES;
        }

        /** Se ordena el valor mediante la tabla de mecanismos de redstone (por chunk y por bloque). */
        static Kind parse(String name) {
            try {
                return valueOf(name);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    private static final String FILE = "limits.yml";

    private final Kind kind;
    private final String path;
    private final String world;
    private final Supplier<Menu> back;

    public LimitsEditorMenu(SourceCorePlugin plugin, Player viewer, Kind kind) {
        this(plugin, viewer, kind, null, null);
    }

    /** {@code world} identifica el mundo o la región, según el tipo de editor. */
    public LimitsEditorMenu(SourceCorePlugin plugin, Player viewer, Kind kind, String world, Supplier<Menu> back) {
        super(plugin, viewer);
        this.kind = kind;
        this.world = world;
        this.path = (kind == Kind.ENTITY_WORLD || kind == Kind.ENTITY_WORLD_TYPES || kind == Kind.BLOCK_WORLD) && world != null
                ? kind.path + "." + WorldKeys.encode(world)
                : kind == Kind.REDSTONE_REGION && world != null ? kind.path + "." + world + ".mechanisms" : kind.path;
        this.back = back;
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get(FILE);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.limits." + kind.key() + ".title", Messenger.p("world", world == null ? "" : world));
    }

    @Override
    protected List<String> entries() {
        ConfigurationSection section = cfg().getConfigurationSection(path);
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
        return kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION ? cfg().getInt(path + "." + key + ".per-chunk", 0) : cfg().getInt(path + "." + key, 0);
    }

    private int perBlock(String key) {
        return kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION ? cfg().getInt(path + "." + key + ".per-block", 0) : 0;
    }

    @Override
    protected ItemStack icon(String key) {
        Material material = switch (kind) {
            case ENTITY_CATEGORIES, ENTITY_RADIUS_CATEGORIES, ENTITY_WORLD_DEFAULT, ENTITY_WORLD -> kind.icon;
            case ENTITY_WORLD_TYPES -> { Material egg = Material.matchMaterial(key.toUpperCase(Locale.ROOT) + "_SPAWN_EGG"); yield egg == null ? Material.NAME_TAG : egg; }
            case ENTITY_TYPES, ENTITY_RADIUS_TYPES -> {
                Material egg = Material.matchMaterial(key.toUpperCase(Locale.ROOT) + "_SPAWN_EGG");
                yield egg == null ? Material.NAME_TAG : egg;
            }
            case BLOCKS, BLOCK_AREA, BLOCK_WORLD, REDSTONE, REDSTONE_REGION -> {
                Material block = Material.matchMaterial(key.toUpperCase(Locale.ROOT));
                yield block == Material.REDSTONE_WIRE ? Material.REDSTONE
                        : block == null || !block.isItem() ? Material.BARRIER : block;
            }
        };
        return styled(null, "entry", ItemBuilder.of(material)
                .name(Component.text(key).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE))
                .lore(msg().itemLines(viewer, "gui.limits." + kind.key() + ".entry",
                        Messenger.p("value", perChunk(key)), Messenger.p("block", perBlock(key)))));
    }

    @Override
    protected void onSelect(String key, MenuItem.MenuClick click) {
        if (click.isRight()) {
            new ConfirmMenu(plugin, viewer, "gui.limits.remove-confirm", () -> {
                cfg().set(path + "." + key, null);
                persist("gui.limits.removed", key);
            }, this::open, Messenger.p("key", key)).open();
            return;
        }
        if ((kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION) && click.isShift()) {
            askNumber(key, path + "." + key + ".per-block");
            return;
        }
        askNumber(key, kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION ? path + "." + key + ".per-chunk" : path + "." + key);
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
            if (!plugin.configs().reloadFiles(List.of(FILE)).isEmpty()) {
                plugin.getLogger().severe("No se pudo restaurar " + FILE + " en memoria después de un guardado fallido.");
            }
            msg().error(viewer, "errors.save-failed", Messenger.p("file", FILE));
        }
        open();
    }

    private void add(String key) {
        String normalized = key.toUpperCase(Locale.ROOT);
        if (cfg().get(path + "." + normalized) != null) {
            msg().error(viewer, "gui.limits.exists", Messenger.p("key", normalized));
            open();
            return;
        }
        String target = kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION ? path + "." + normalized + ".per-chunk" : path + "." + normalized;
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
            cfg().set(target, value);
            if (kind == Kind.REDSTONE || kind == Kind.REDSTONE_REGION) {
                cfg().set(path + "." + normalized + ".per-block", 0);
            }
            persist("gui.limits.added", normalized);
        }, this::open);
    }

    @Override
    protected void extraButtons() {
        set(46, icon(Material.LIME_DYE, "gui.limits.add"), click -> {
            Supplier<Menu> back = () -> new LimitsEditorMenu(plugin, viewer, kind, world, this.back);
            switch (kind) {
                case ENTITY_CATEGORIES, ENTITY_RADIUS_CATEGORIES, ENTITY_WORLD_DEFAULT, ENTITY_WORLD -> {
                    List<String> names = new ArrayList<>();
                    for (EntityCategory category : EntityCategory.values()) {
                        if (category.limitable()) {
                            names.add(category.name());
                        }
                    }
                    SelectorMenu.strings(plugin, viewer, "gui.limits.pick-category", names, Material.ZOMBIE_HEAD, back, this::add).open();
                }
                case ENTITY_TYPES, ENTITY_RADIUS_TYPES, ENTITY_WORLD_TYPES -> SelectorMenu.entityTypes(plugin, viewer, "gui.limits.pick-entity", back,
                        (EntityType type) -> add(type.name())).open();
                case BLOCKS, BLOCK_AREA, BLOCK_WORLD, REDSTONE, REDSTONE_REGION ->
                        SelectorMenu.blockLimitMaterials(plugin, viewer, "gui.limits.pick-block", back,
                                (Material material) -> add(material.name())).open();
            }
        });
        if (kind == Kind.REDSTONE) {
            set(51, icon(Material.REPEATER, "gui.limits.redstone-options"),
                    click -> new RedstoneSettingsMenu(plugin, viewer).open());
        } else {
            set(51, icon(Material.BOOK, "gui.limits." + kind.key() + ".help"));
        }
        if (!plugin.modules().isActive(kind.module)) {
            set(52, icon(Material.RED_STAINED_GLASS_PANE, "gui.limits.module-off", Messenger.p("module", kind.module)));
        }
    }

    @Override
    protected Supplier<Menu> parent() {
        return back != null ? back : () -> new ToolsMenu(plugin, viewer);
    }
}
