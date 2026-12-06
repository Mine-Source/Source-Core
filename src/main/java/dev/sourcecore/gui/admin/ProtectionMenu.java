package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.limits.BlockLimiterModule;
import dev.sourcecore.performance.limits.EntityLimiterModule;
import dev.sourcecore.performance.limits.ItemStackingModule;
import dev.sourcecore.performance.limits.RedstoneLimiterModule;
import dev.sourcecore.protection.ProtectionModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.Map;

/** Panel de protección y límites: estado de cada sistema y estadísticas desde que arrancó el servidor. */
public final class ProtectionMenu extends Menu {

    public ProtectionMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.protection.title");
    }

    private Component state(String moduleId) {
        return msg().component(viewer, plugin.modules().isActive(moduleId) ? "gui.common.on" : "gui.common.off");
    }

    private static long sum(Map<?, Long> map) {
        long total = 0;
        for (long value : map.values()) {
            total += value;
        }
        return total;
    }

    @Override
    protected void build() {
        fillEmpty();
        ProtectionModule protection = plugin.modules().active(ProtectionModule.class);
        EntityLimiterModule entities = plugin.modules().active(EntityLimiterModule.class);
        ItemStackingModule stacking = plugin.modules().active(ItemStackingModule.class);
        RedstoneLimiterModule redstone = plugin.modules().active(RedstoneLimiterModule.class);
        BlockLimiterModule blocks = plugin.modules().active(BlockLimiterModule.class);

        set(10, iconGlow(Material.SHIELD, protection != null, "gui.protection.server", Messenger.c("state", state("protection")),
                Messenger.p("violations", protection == null ? 0 : sum(protection.violations())),
                Messenger.p("splits", protection == null ? 0 : protection.oversizeSplits())),
                click -> new ModulesMenu(plugin, viewer).open());
        set(11, iconGlow(Material.ZOMBIE_HEAD, entities != null, "gui.protection.entities", Messenger.c("state", state("entity-limiter")),
                Messenger.p("blocked", entities == null ? 0 : entities.blockedTotal())),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.ENTITY_CATEGORIES).open());
        set(12, iconGlow(Material.HOPPER, stacking != null, "gui.protection.items", Messenger.c("state", state("item-stacking")),
                Messenger.p("merged", stacking == null ? 0 : stacking.mergedTotal())),
                click -> new SettingsMenu(plugin, viewer, "items", () -> new ProtectionMenu(plugin, viewer)).open());
        set(13, iconGlow(Material.REDSTONE, redstone != null, "gui.protection.redstone", Messenger.c("state", state("redstone-limiter")),
                Messenger.p("blocked", redstone == null ? 0 : sum(redstone.blockedByMechanism()))),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.REDSTONE).open());
        set(14, iconGlow(Material.BARRIER, blocks != null, "gui.protection.blocks", Messenger.c("state", state("block-limiter")),
                Messenger.p("denied", blocks == null ? 0 : sum(blocks.deniedByMaterial()))),
                click -> new LimitsEditorMenu(plugin, viewer, LimitsEditorMenu.Kind.BLOCKS).open());
        set(16, icon(Material.WRITABLE_BOOK, "gui.protection.settings"),
                click -> new SettingsMenu(plugin, viewer, "protection", () -> new ProtectionMenu(plugin, viewer)).open());
        backButton(27, () -> new DashboardMenu(plugin, viewer));
        closeButton(31);
    }
}
