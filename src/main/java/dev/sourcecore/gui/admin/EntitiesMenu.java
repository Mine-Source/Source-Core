package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.EntityTracker;
import dev.sourcecore.util.EntityCategory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Analizador de entidades: totales por categoría y tipos más frecuentes (global o por mundo). */
public final class EntitiesMenu extends Menu {

    private UUID world;

    public EntitiesMenu(SourceCorePlugin plugin, Player viewer, UUID world) {
        super(plugin, viewer, 5);
        this.world = world;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.entities.title");
    }

    private static Material icon(EntityCategory category) {
        return switch (category) {
            case ITEM -> Material.HOPPER;
            case XP_ORB -> Material.EXPERIENCE_BOTTLE;
            case HOSTILE -> Material.ZOMBIE_HEAD;
            case ANIMAL -> Material.WHEAT;
            case VILLAGER -> Material.EMERALD;
            case WATER -> Material.COD;
            case AMBIENT -> Material.FEATHER;
            case VEHICLE -> Material.MINECART;
            case PROJECTILE -> Material.ARROW;
            case ARMOR_STAND -> Material.ARMOR_STAND;
            case OTHER_LIVING -> Material.NAME_TAG;
            case OTHER -> Material.PAPER;
        };
    }

    @Override
    protected void build() {
        fillEmpty();
        if (!Ui.requireActive(plugin, viewer, "performance")) {
            closeButton(40);
            return;
        }
        EntityTracker tracker = plugin.tracker();
        List<UUID> worlds = new ArrayList<>();
        if (world != null && Bukkit.getWorld(world) != null) {
            worlds.add(world);
        } else {
            world = null;
            for (World w : Bukkit.getWorlds()) {
                worlds.add(w.getUID());
            }
        }
        Map<EntityCategory, Integer> categories = new EnumMap<>(EntityCategory.class);
        Map<EntityType, Integer> types = new HashMap<>();
        for (UUID id : worlds) {
            tracker.categoryTotals(id).forEach((k, v) -> categories.merge(k, v, Integer::sum));
            tracker.typeTotals(id).forEach((k, v) -> types.merge(k, v, Integer::sum));
        }
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23};
        int index = 0;
        for (EntityCategory category : EntityCategory.values()) {
            int count = categories.getOrDefault(category, 0);
            String id = "category-" + category.name().toLowerCase();
            String lang = langKey(id, "category", "gui.entities.category", ".name", ".lore");
            set(slots[index++], styled(id, "category", ItemBuilder.of(icon(category)).amount(Math.max(1, Math.min(64, count)))
                    .name(msg().item(viewer, lang + ".name",
                            Messenger.c("category", msg().component(viewer, "gui.entities.categories." + category.name().toLowerCase()))))
                    .lore(msg().itemLines(viewer, lang + ".lore", Messenger.p("count", count)))));
        }
        List<Map.Entry<EntityType, Integer>> top = new ArrayList<>(types.entrySet());
        top.sort(Map.Entry.<EntityType, Integer>comparingByValue().reversed());
        List<Component> lines = new ArrayList<>();
        for (int i = 0; i < Math.min(10, top.size()); i++) {
            lines.add(Component.text(top.get(i).getKey().name() + ": " + top.get(i).getValue(), NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        }
        String topLang = langKey("top", null, "gui.entities.top", ".name", ".empty");
        set(31, styled("top", ItemBuilder.of(Material.SPAWNER).name(msg().item(viewer, topLang + ".name"))
                .lore(lines.isEmpty() ? List.of(msg().item(viewer, topLang + ".empty")) : lines)));
        set(30, icon(Material.FILLED_MAP, "gui.entities.world", Messenger.p("world", world == null || Bukkit.getWorld(world) == null ? "*" : Bukkit.getWorld(world).getName())),
                click -> {
                    List<World> all = Bukkit.getWorlds();
                    int next = 0;
                    for (int i = 0; i < all.size(); i++) {
                        if (all.get(i).getUID().equals(world)) {
                            next = i + 1;
                        }
                    }
                    world = next >= all.size() ? null : all.get(next).getUID();
                    refresh();
                });
        if (tracker.isRunning() && !tracker.isPopulated()) {
            set(38, icon(Material.CLOCK, "gui.entities.initializing", Messenger.p("percent", tracker.populationPercent())),
                    click -> refresh());
        }
        set(32, icon(Material.COMPASS, "gui.entities.chunks"), click -> new ChunksMenu(plugin, viewer).open());
        backButton(36, () -> new DashboardMenu(plugin, viewer));
        closeButton(40);
    }
}
