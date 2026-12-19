package dev.sourcecore.performance.cleanup;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.EntityCategory;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.Locale;

/** GUI de limpieza segura: selección, vista previa con cantidades y confirmación. */
public final class CleanupMenu extends Menu {

    private final CleanupModule module;
    private final CleanupModule.Selection selection;
    private CleanupModule.Preview preview;

    public CleanupMenu(SourceCorePlugin plugin, Player viewer, CleanupModule module, CleanupModule.Selection selection) {
        super(plugin, viewer, 4);
        this.module = module;
        this.selection = selection;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.cleanup.title");
    }

    private Material categoryIcon(EntityCategory category) {
        return switch (category) {
            case HOSTILE -> Material.ZOMBIE_HEAD;
            case ANIMAL -> Material.WHEAT;
            case WATER -> Material.COD;
            default -> Material.FEATHER;
        };
    }

    @Override
    protected void build() {
        preview = module.preview(selection);
        fillEmpty();

        String worldName = selection.world == null ? msg().plain(viewer, "gui.common.all")
                : (Bukkit.getWorld(selection.world) == null ? "?" : Bukkit.getWorld(selection.world).getName());
        set(10, icon(Material.GRASS_BLOCK, "gui.cleanup.world", Messenger.p("world", worldName)), click ->
                SelectorMenu.worlds(plugin, viewer, "gui.cleanup.world-title", () -> this, world -> {
                    selection.world = world.getUID();
                    open();
                }).open());
        set(11, icon(Material.BARRIER, "gui.cleanup.all-worlds"), click -> {
            selection.world = null;
            refresh();
        });

        set(12, iconGlow(Material.DROPPER, selection.items, "gui.cleanup.items",
                Messenger.p("count", preview.items()), Messenger.p("protected", preview.itemsProtected()),
                Messenger.c("state", msg().component(viewer, selection.items ? "gui.common.on" : "gui.common.off"))),
                click -> {
                    selection.items = !selection.items;
                    refresh();
                });

        int slot = 14;
        for (EntityCategory category : CleanupModule.MOB_CATEGORIES) {
            boolean on = selection.mobs.contains(category);
            set(slot++, iconGlow(categoryIcon(category), on, "gui.cleanup.mobs",
                    Messenger.p("category", category.name().toLowerCase(Locale.ROOT)),
                    Messenger.p("count", preview.mobs().getOrDefault(category, 0)),
                    Messenger.p("protected", preview.mobsProtected().getOrDefault(category, 0)),
                    Messenger.c("state", msg().component(viewer, on ? "gui.common.on" : "gui.common.off"))), click -> {
                if (on) {
                    selection.mobs.remove(category);
                } else {
                    selection.mobs.add(category);
                }
                refresh();
            });
        }

        boolean autoEnabled = plugin.configs().get("performance.yml").getBoolean("cleanup.auto.enabled", false);
        set(19, iconGlow(Material.CLOCK, autoEnabled, "gui.cleanup.auto",
                Messenger.p("interval", plugin.configs().get("performance.yml").getInt("cleanup.auto.interval-minutes", 30)),
                Messenger.p("countdown", plugin.configs().get("performance.yml").getInt("cleanup.auto.countdown-seconds", 30)),
                Messenger.c("state", msg().component(viewer, autoEnabled ? "gui.common.on" : "gui.common.off"))), click -> {
            plugin.configs().get("performance.yml").set("cleanup.auto.enabled", !autoEnabled);
            try {
                plugin.configs().save("performance.yml");
                module.reload();
                msg().ok(viewer, "gui.cleanup.auto-saved");
            } catch (java.io.IOException ex) {
                if (!plugin.configs().reloadFiles(java.util.List.of("performance.yml")).isEmpty()) {
                    plugin.getLogger().severe("No se pudo restaurar performance.yml en memoria después de un guardado fallido.");
                }
                module.reload();
                msg().error(viewer, "errors.save-failed", Messenger.p("file", "performance.yml"));
            }
            refresh();
        });

        set(22, icon(Material.LIME_CONCRETE, "gui.cleanup.execute", Messenger.p("count", preview.totalToRemove())), click -> {
            if (preview.totalToRemove() == 0) {
                msg().error(viewer, "cleanup.nothing");
                return;
            }
            if (preview.exceedsSafeCandidateLimit()) {
                msg().error(viewer, "cleanup.too-many", Messenger.p("limit", 20_000));
                return;
            }
            // La confirmación conserva exactamente la selección y los UUID que se mostraron en esta vista previa.
            CleanupModule.Selection confirmedSelection = selection.copy();
            java.util.List<java.util.UUID> confirmedCandidates = preview.candidateIds();
            new ConfirmMenu(plugin, viewer, "gui.cleanup.confirm", () -> {
                CleanupModule active = plugin.modules().active(CleanupModule.class);
                if (active != null) {
                    active.execute(viewer, confirmedSelection, confirmedCandidates);
                }
            }, () -> new CleanupMenu(plugin, viewer, module, selection).open(),
                    Messenger.p("count", preview.totalToRemove())).open();
        });
        set(31, icon(Material.BARRIER, "gui.common.close"), click -> viewer.closeInventory());
        backButton(27, () -> new dev.sourcecore.gui.admin.DashboardMenu(plugin, viewer));
    }
}
