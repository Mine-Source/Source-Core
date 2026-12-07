package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Selector visual con búsqueda y paginación (materiales, entidades, mundos u opciones). */
public final class SelectorMenu<T> extends PagedMenu<T> {

    private final String titleKey;
    private final List<T> options;
    private final Function<T, ItemBuilder> iconFn;
    private final Function<T, String> labelFn;
    private final Consumer<T> onPick;
    private final Supplier<Menu> parent;

    private SelectorMenu(SourceCorePlugin plugin, Player viewer, String titleKey, List<T> options,
                         Function<T, ItemBuilder> iconFn, Function<T, String> labelFn,
                         Consumer<T> onPick, Supplier<Menu> parent) {
        super(plugin, viewer);
        this.titleKey = titleKey;
        this.options = options;
        this.iconFn = iconFn;
        this.labelFn = labelFn;
        this.onPick = onPick;
        this.parent = parent;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, titleKey);
    }

    @Override
    protected List<T> entries() {
        return options;
    }

    @Override
    protected ItemStack icon(T entry) {
        return styled(null, "entry", iconFn.apply(entry));
    }

    @Override
    protected void onSelect(T entry, MenuItem.MenuClick click) {
        onPick.accept(entry);
    }

    @Override
    protected Supplier<Menu> parent() {
        return parent;
    }

    @Override
    protected boolean searchable() {
        return true;
    }

    @Override
    protected String searchText(T entry) {
        return labelFn.apply(entry);
    }

    private static ItemBuilder entry(SourceCorePlugin plugin, Player viewer, Material icon, String label) {
        return ItemBuilder.of(icon)
                .name(Component.text(label).decorationIfAbsent(net.kyori.adventure.text.format.TextDecoration.ITALIC,
                        net.kyori.adventure.text.format.TextDecoration.State.FALSE))
                .lore(plugin.messenger().itemLines(viewer, "gui.selector.pick"));
    }

    public static SelectorMenu<Material> materials(SourceCorePlugin plugin, Player viewer, String titleKey,
                                                   boolean blocksOnly, Supplier<Menu> parent, Consumer<Material> onPick) {
        List<Material> list = new ArrayList<>();
        for (Material material : Material.values()) {
            if (material.isLegacy() || material.isAir() || !material.isItem()) {
                continue;
            }
            if (blocksOnly && !material.isBlock()) {
                continue;
            }
            list.add(material);
        }
        list.sort(Comparator.comparing(Material::name));
        return new SelectorMenu<>(plugin, viewer, titleKey, list,
                material -> entry(plugin, viewer, material, material.name()),
                material -> material.name(), onPick, parent);
    }

    /** Selector de mecanismos de redstone; incluye REDSTONE_WIRE aunque no tenga item propio. */
    public static SelectorMenu<Material> blockLimitMaterials(SourceCorePlugin plugin, Player viewer, String titleKey,
                                                           Supplier<Menu> parent, Consumer<Material> onPick) {
        List<Material> list = new ArrayList<>();
        for (Material material : Material.values()) {
            if (material.isLegacy() || material.isAir()
                    || !material.isBlock() || (!material.isItem() && material != Material.REDSTONE_WIRE)) {
                continue;
            }
            list.add(material);
        }
        list.sort(Comparator.comparing(Material::name));
        return new SelectorMenu<>(plugin, viewer, titleKey, list,
                material -> entry(plugin, viewer,
                        material == Material.REDSTONE_WIRE ? Material.REDSTONE : material, material.name()),
                material -> material.name(), onPick, parent);
    }

    public static SelectorMenu<EntityType> entityTypes(SourceCorePlugin plugin, Player viewer, String titleKey,
                                                       Supplier<Menu> parent, Consumer<EntityType> onPick) {
        List<EntityType> list = new ArrayList<>();
        for (EntityType type : EntityType.values()) {
            if (type.isAlive() && type != EntityType.PLAYER) {
                list.add(type);
            }
        }
        list.sort(Comparator.comparing(EntityType::name));
        return new SelectorMenu<>(plugin, viewer, titleKey, list,
                type -> {
                    Material egg = Material.matchMaterial(type.name() + "_SPAWN_EGG");
                    return entry(plugin, viewer, egg == null ? Material.NAME_TAG : egg, type.name());
                },
                type -> type.name(), onPick, parent);
    }

    public static SelectorMenu<World> worlds(SourceCorePlugin plugin, Player viewer, String titleKey,
                                             Supplier<Menu> parent, Consumer<World> onPick) {
        List<World> list = new ArrayList<>(Bukkit.getWorlds());
        return new SelectorMenu<>(plugin, viewer, titleKey, list,
                world -> {
                    Material icon = switch (world.getEnvironment()) {
                        case NETHER -> Material.NETHERRACK;
                        case THE_END -> Material.END_STONE;
                        default -> Material.GRASS_BLOCK;
                    };
                    return entry(plugin, viewer, icon, world.getName());
                },
                world -> world.getName(), onPick, parent);
    }

    public static SelectorMenu<String> strings(SourceCorePlugin plugin, Player viewer, String titleKey, List<String> values,
                                               Material icon, Supplier<Menu> parent, Consumer<String> onPick) {
        return new SelectorMenu<>(plugin, viewer, titleKey, new ArrayList<>(values),
                value -> entry(plugin, viewer, icon, value),
                value -> value.toLowerCase(Locale.ROOT), onPick, parent);
    }
}
