package dev.sourcecore.integration;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.module.afk.AfkModule;
import dev.sourcecore.module.playerutils.PlayerUtilitiesModule;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.util.Durations;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Expansión opcional de PlaceholderAPI. Un placeholder solo se resuelve si el módulo que lo
 * respalda está activo; si no, devuelve null y PlaceholderAPI deja el texto sin sustituir.
 * <ul>
 *   <li>%sourcecore_afk% / %sourcecore_idle_seconds% (módulo afk)</li>
 *   <li>%sourcecore_ping% / %sourcecore_playtime% (módulo player-info)</li>
 *   <li>%sourcecore_god% (módulo player-utilities)</li>
 *   <li>%sourcecore_language% / %sourcecore_sounds% (módulo preferences)</li>
 *   <li>%sourcecore_tps% / %sourcecore_mspt% / %sourcecore_memory_percent% (módulo performance)</li>
 * </ul>
 */
public final class PapiHook extends PlaceholderExpansion {

    private final SourceCorePlugin plugin;

    public PapiHook(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "sourcecore";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SourceCore";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onPlaceholderRequest(Player player, @NotNull String params) {
        String key = params.toLowerCase(Locale.ROOT);
        switch (key) {
            case "tps", "mspt", "memory_percent" -> {
                return performance(key);
            }
            default -> {
            }
        }
        if (player == null) {
            return null;
        }
        switch (key) {
            case "afk" -> {
                AfkModule afk = plugin.modules().active(AfkModule.class);
                return afk == null ? null : String.valueOf(afk.isAfk(player));
            }
            case "idle_seconds" -> {
                AfkModule afk = plugin.modules().active(AfkModule.class);
                return afk == null ? null : String.valueOf(afk.idleMillis(player) / 1000L);
            }
            case "ping" -> {
                return plugin.modules().isActive("player-info") ? String.valueOf(player.getPing()) : null;
            }
            case "playtime" -> {
                return plugin.modules().isActive("player-info")
                        ? Durations.ticks(dev.sourcecore.storage.PlayerService.playtimeTicks(player)) : null;
            }
            case "god" -> {
                PlayerUtilitiesModule utilities = plugin.modules().active(PlayerUtilitiesModule.class);
                return utilities == null ? null : String.valueOf(utilities.isGod(player.getUniqueId()));
            }
            case "language" -> {
                return plugin.modules().isActive("preferences") ? plugin.messenger().language(player) : null;
            }
            case "sounds" -> {
                if (!plugin.modules().isActive("preferences")) {
                    return null;
                }
                PlayerData data = plugin.players().get(player.getUniqueId());
                return String.valueOf(data == null || data.sounds());
            }
            default -> {
                return null;
            }
        }
    }

    @Override
    public String onRequest(OfflinePlayer offline, @NotNull String params) {
        return offline instanceof Player online ? onPlaceholderRequest(online, params) : onPlaceholderRequest(null, params);
    }

    private String performance(String key) {
        PerformanceModule module = plugin.modules().active(PerformanceModule.class);
        PerformanceSnapshot snapshot = module == null ? null : module.latest().orElse(null);
        if (snapshot == null) {
            return null;
        }
        return switch (key) {
            case "tps" -> PerformanceModule.fmt(snapshot.tps());
            case "mspt" -> PerformanceModule.fmt(snapshot.mspt());
            default -> PerformanceModule.fmt(snapshot.heapUsedPercent());
        };
    }
}
