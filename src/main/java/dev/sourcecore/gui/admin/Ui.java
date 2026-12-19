package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.performance.PerformanceModule;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.Map;

/** Utilidades visuales compartidas por los paneles de administración. */
public final class Ui {

    private static final Map<String, Material> MODULE_ICONS = Map.ofEntries(
            Map.entry("player-utilities", Material.CRAFTING_TABLE),
            Map.entry("player-info", Material.PLAYER_HEAD),
            Map.entry("preferences", Material.COMPARATOR),
            Map.entry("afk", Material.CLOCK),
            Map.entry("interactions", Material.OAK_STAIRS),
            Map.entry("server-utilities", Material.COMMAND_BLOCK),
            Map.entry("guide", Material.WRITTEN_BOOK),
            Map.entry("performance", Material.REDSTONE_TORCH),
            Map.entry("entity-limiter", Material.ZOMBIE_HEAD),
            Map.entry("item-stacking", Material.HOPPER),
            Map.entry("redstone-limiter", Material.REDSTONE),
            Map.entry("block-limiter", Material.BARRIER),
            Map.entry("cleanup", Material.SPONGE),
            Map.entry("protection", Material.SHIELD),
            Map.entry("permissions", Material.NAME_TAG),
            Map.entry("punishments", Material.IRON_SWORD),
            Map.entry("staff-mode", Material.SHIELD));

    private Ui() {
    }

    public static Material moduleIcon(String id) {
        return MODULE_ICONS.getOrDefault(id, Material.PAPER);
    }

    /** Categoría de ajustes asociada a un módulo (para el atajo clic derecho del panel de módulos). */
    public static String settingsCategory(String moduleId) {
        return switch (moduleId) {
            case "afk" -> "afk";
            case "interactions" -> "interactions";
            case "preferences" -> "preferences";
            case "player-utilities", "player-info" -> "player";
            case "performance" -> "performance";
            case "cleanup" -> "cleanup";
            case "entity-limiter" -> "entities";
            case "item-stacking" -> "items";
            case "redstone-limiter" -> "redstone";
            case "block-limiter" -> "blocks";
            case "protection" -> "protection";
            default -> "general";
        };
    }

    /** Barra de progreso con colores: verde (bien) a rojo (mal). {@code fraction} entre 0 y 1. */
    public static Component bar(SourceCorePlugin plugin, double fraction, int length, boolean highIsBad) {
        double f = Math.max(0.0, Math.min(1.0, fraction));
        int filled = (int) Math.round(f * length);
        double badness = highIsBad ? f : 1.0 - f;
        String color = badness < 0.6 ? "green" : badness < 0.85 ? "yellow" : "red";
        StringBuilder sb = new StringBuilder("<").append(color).append(">");
        sb.append("|".repeat(filled)).append("</").append(color).append("><dark_gray>").append("|".repeat(length - filled));
        return plugin.localization().parse(sb.toString());
    }

    public static PerformanceModule perf(SourceCorePlugin plugin) {
        return plugin.modules().active(PerformanceModule.class);
    }

    /** Envía el aviso de módulo desactivado. Devuelve true si el módulo está activo. */
    public static boolean requireActive(SourceCorePlugin plugin, Player viewer, String moduleId) {
        if (plugin.modules().isActive(moduleId)) {
            return true;
        }
        plugin.messenger().error(viewer, "errors.module-disabled",
                dev.sourcecore.lang.Messenger.p("module", moduleId));
        return false;
    }
}
