package dev.sourcecore.games.integration;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.stats.StatsDatabase;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/** Backwards-compatible %sourcegames_*% placeholders, owned by the SourceCore Games module. */
public final class GamesPapiExpansion extends PlaceholderExpansion {

    private final SourceGamesRuntime runtime;

    public GamesPapiExpansion(SourceGamesRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "sourcegames";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SourceCore";
    }

    @Override
    public @NotNull String getVersion() {
        return "1.4.4";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        String key = params.toLowerCase(Locale.ROOT);
        var events = runtime.events();
        if (events != null) {
            switch (key) {
                case "event", "state" -> { return events.phase().name().toLowerCase(Locale.ROOT); }
                case "game" -> { return events.plainGameName(); }
                case "participants" -> { return Integer.toString(events.participantCount()); }
                case "max" -> { return Integer.toString(events.maxPlayers()); }
                case "timeleft" -> { return Integer.toString(events.secondsLeft()); }
                default -> { }
            }
        }
        if (player == null) return "";
        StatsDatabase.Profile profile = runtime.stats().cached(player.getUniqueId());
        return switch (key) {
            case "played" -> Integer.toString(profile.played());
            case "wins" -> Integer.toString(profile.wins());
            case "losses" -> Integer.toString(profile.losses());
            case "score" -> Integer.toString(profile.score());
            case "points" -> Integer.toString(profile.gamePoints());
            case "streak" -> Integer.toString(profile.streak());
            case "rank" -> "-";
            default -> null;
        };
    }
}
