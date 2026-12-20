package dev.sourcecore.games.stats;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.storage.Database;
import dev.sourcecore.games.core.SafetyRules;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Game statistics in SourceCore's canonical SQLite database. */
public final class StatsDatabase {

    private static final long MAX_LEGACY_FILE_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_LEGACY_PLAYERS = 250_000;
    private static final int MAX_LEGACY_GAME_ROWS = 1_000_000;
    private static final String IMPORT_KEY = "sourcegames.stats.v1";

    public record Profile(int played, int wins, int losses, int score, int gamePoints, int streak, int bestStreak) {
        public static final Profile EMPTY = new Profile(0, 0, 0, 0, 0, 0, 0);
    }

    public record TopEntry(String name, int value) {}

    private final SourceGamesRuntime plugin;
    private final Database database;
    private final Map<UUID, Profile> cache = new ConcurrentHashMap<>();

    public StatsDatabase(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.database = plugin.core().database();
        importLegacyIfPresent();
    }

    private void importLegacyIfPresent() {
        Path path;
        try {
            path = SafetyRules.resolveDataFile(plugin.getDataFolder().toPath(),
                    plugin.getConfig().getString("stats.database-file", "data/stats.db"));
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().log(Level.SEVERE, "Legacy SourceGames statistics path was rejected; the original file remains untouched.", invalid);
            return;
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            plugin.getLogger().severe("Legacy SourceGames statistics file is not a regular file; import was refused.");
            return;
        }
        try {
            long size = Files.size(path);
            if (size <= 0 || size > MAX_LEGACY_FILE_BYTES) {
                plugin.getLogger().severe("Legacy SourceGames statistics file is empty or exceeds the 256 MiB import limit; it was retained.");
                return;
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not inspect legacy SourceGames statistics file.", ex);
            return;
        }

        database.transaction(connection -> {
            String existing = importedFingerprint(connection);
            String fingerprint = fingerprint(path);
            if (existing != null) {
                if (!existing.equals(fingerprint)) {
                    plugin.getLogger().warning("The legacy SourceGames statistics file changed after its first import. "
                            + "It remains untouched; manual reconciliation is required to avoid duplicate totals.");
                }
                return 0;
            }

            try {
                Class.forName("dev.sourcecore.lib.sqlite.JDBC", true, Database.class.getClassLoader());
            } catch (ClassNotFoundException ex) {
                throw new SQLException("SQLite driver is not available for the bounded legacy import.", ex);
            }
            int players = 0;
            int gameRows = 0;
            try (Connection legacy = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
                 Statement readOnly = legacy.createStatement()) {
                readOnly.execute("PRAGMA query_only=ON");
                if (!tableExists(legacy, "players") || !tableExists(legacy, "game_stats")) {
                    throw new SQLException("Legacy SourceGames statistics schema is incomplete.");
                }

                try (Statement statement = legacy.createStatement();
                     ResultSet rows = statement.executeQuery("SELECT uuid,name,played,wins,losses,score,game_points,streak,best_streak FROM players");
                     PreparedStatement insert = connection.prepareStatement(
                             "INSERT OR IGNORE INTO sourcecore_games_players "
                                     + "(uuid,name,played,wins,losses,score,game_points,streak,best_streak) VALUES (?,?,?,?,?,?,?,?,?)")) {
                    while (rows.next()) {
                        if (++players > MAX_LEGACY_PLAYERS) {
                            throw new SQLException("Legacy SourceGames player rows exceed the bounded import limit.");
                        }
                        UUID.fromString(rows.getString("uuid"));
                        insert.setString(1, rows.getString("uuid"));
                        insert.setString(2, boundedName(rows.getString("name")));
                        insert.setInt(3, Math.max(0, rows.getInt("played")));
                        insert.setInt(4, Math.max(0, rows.getInt("wins")));
                        insert.setInt(5, Math.max(0, rows.getInt("losses")));
                        insert.setInt(6, rows.getInt("score"));
                        insert.setInt(7, rows.getInt("game_points"));
                        insert.setInt(8, Math.max(0, rows.getInt("streak")));
                        insert.setInt(9, Math.max(0, rows.getInt("best_streak")));
                        insert.executeUpdate();
                    }
                } catch (IllegalArgumentException invalidUuid) {
                    throw new SQLException("Legacy SourceGames statistics contain an invalid player UUID.", invalidUuid);
                }

                try (Statement statement = legacy.createStatement();
                     ResultSet rows = statement.executeQuery("SELECT uuid,game,played,wins,score FROM game_stats");
                     PreparedStatement insert = connection.prepareStatement(
                             "INSERT OR IGNORE INTO sourcecore_games_game_stats (uuid,game,played,wins,score) VALUES (?,?,?,?,?)")) {
                    while (rows.next()) {
                        if (++gameRows > MAX_LEGACY_GAME_ROWS) {
                            throw new SQLException("Legacy SourceGames game-stat rows exceed the bounded import limit.");
                        }
                        UUID.fromString(rows.getString("uuid"));
                        String game = rows.getString("game");
                        if (game == null || !game.matches("[a-z0-9_-]{1,32}")) {
                            throw new SQLException("Legacy SourceGames statistics contain an invalid game ID.");
                        }
                        insert.setString(1, rows.getString("uuid"));
                        insert.setString(2, game);
                        insert.setInt(3, Math.max(0, rows.getInt("played")));
                        insert.setInt(4, Math.max(0, rows.getInt("wins")));
                        insert.setInt(5, rows.getInt("score"));
                        insert.executeUpdate();
                    }
                } catch (IllegalArgumentException invalidUuid) {
                    throw new SQLException("Legacy SourceGames statistics contain an invalid player UUID.", invalidUuid);
                }
            }

            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_games_imports(source_key,fingerprint,imported_at,players,game_stats) VALUES (?,?,?,?,?)")) {
                marker.setString(1, IMPORT_KEY);
                marker.setString(2, fingerprint);
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, players);
                marker.setInt(5, gameRows);
                marker.executeUpdate();
            }
            plugin.getLogger().info("Imported legacy SourceGames statistics: " + players + " players and " + gameRows + " game-stat rows. The original database was read-only.");
            return players + gameRows;
        }).whenComplete((count, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE, "Legacy SourceGames statistics import failed. The original database was retained and no import marker was committed.", failure);
            }
        });
    }

    private static String boundedName(String raw) throws SQLException {
        if (raw == null || raw.isBlank()) return "Unknown";
        String value = raw.replaceAll("[\\p{Cntrl}]", "");
        if (value.isBlank()) return "Unknown";
        return value.substring(0, Math.min(64, value.length()));
    }

    private static boolean tableExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static String importedFingerprint(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT fingerprint FROM sourcecore_games_imports WHERE source_key=?")) {
            statement.setString(1, IMPORT_KEY);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static String fingerprint(Path path) throws SQLException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | IOException ex) {
            throw new SQLException("Could not fingerprint the legacy SourceGames database.", ex);
        }
    }

    /** Register one player's match result exactly once. */
    public void recordMatch(UUID id, String name, String gameId, String matchId, boolean won, int score, int points) {
        if (id == null || matchId == null || !matchId.matches("[A-Za-z0-9._:-]{1,128}")
                || gameId == null || !gameId.matches("[a-z0-9_-]{1,32}")) {
            plugin.getLogger().warning("Ignored a SourceGames result with invalid match/player identity.");
            return;
        }
        database.transaction(connection -> {
            try (PreparedStatement once = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_games_match_results(match_id,uuid,game,recorded_at) VALUES (?,?,?,?)")) {
                once.setString(1, matchId);
                once.setString(2, id.toString());
                once.setString(3, gameId);
                once.setLong(4, System.currentTimeMillis());
                if (once.executeUpdate() == 0) return fetch(connection, id);
            }

            Profile before = fetch(connection, id);
            int streak = won ? safeIncrement(before.streak()) : 0;
            Profile after = new Profile(
                    safeIncrement(before.played()),
                    won ? safeIncrement(before.wins()) : before.wins(),
                    won ? before.losses() : safeIncrement(before.losses()),
                    safeAdd(before.score(), score),
                    safeAdd(before.gamePoints(), points),
                    streak,
                    Math.max(before.bestStreak(), streak));

            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_games_players(uuid,name,played,wins,losses,score,game_points,streak,best_streak) "
                            + "VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET "
                            + "name=excluded.name,played=excluded.played,wins=excluded.wins,losses=excluded.losses,"
                            + "score=excluded.score,game_points=excluded.game_points,streak=excluded.streak,best_streak=excluded.best_streak")) {
                update.setString(1, id.toString());
                update.setString(2, boundedName(name));
                update.setInt(3, after.played());
                update.setInt(4, after.wins());
                update.setInt(5, after.losses());
                update.setInt(6, after.score());
                update.setInt(7, after.gamePoints());
                update.setInt(8, after.streak());
                update.setInt(9, after.bestStreak());
                update.executeUpdate();
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_games_game_stats(uuid,game,played,wins,score) VALUES(?,?,1,?,?) "
                            + "ON CONFLICT(uuid,game) DO UPDATE SET played=played+1,wins=wins+excluded.wins,score=score+excluded.score")) {
                update.setString(1, id.toString());
                update.setString(2, gameId);
                update.setInt(3, won ? 1 : 0);
                update.setInt(4, score);
                update.executeUpdate();
            }
            return after;
        }).whenComplete((profile, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not record SourceGames result for " + id + ".", failure);
            } else if (profile != null) cache.put(id, profile);
        });
    }

    private static int safeIncrement(int value) {
        return value == Integer.MAX_VALUE ? value : value + 1;
    }

    private static int safeAdd(int value, int amount) {
        long result = (long) value + amount;
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, result));
    }

    public CompletableFuture<Profile> profile(UUID id) {
        return database.supply(connection -> fetch(connection, id))
                .thenApply(profile -> {
                    cache.put(id, profile);
                    return profile;
                })
                .exceptionally(failure -> {
                    plugin.getLogger().log(Level.WARNING, "Could not read SourceGames profile for " + id + ".", failure);
                    return Profile.EMPTY;
                });
    }

    public void warm(UUID id) {
        profile(id);
    }

    public Profile cached(UUID id) {
        return cache.getOrDefault(id, Profile.EMPTY);
    }

    /** Ranking. gameId null = global. metric: wins, score, points, played. */
    public CompletableFuture<List<TopEntry>> top(String gameId, String metric, int limit) {
        int boundedLimit = Math.max(1, Math.min(100, limit));
        String game = gameId == null ? null : gameId.toLowerCase(java.util.Locale.ROOT);
        String column = switch (metric == null ? "wins" : metric.toLowerCase(java.util.Locale.ROOT)) {
            case "score" -> "score";
            case "played" -> "played";
            case "points" -> game == null ? "game_points" : "wins";
            default -> "wins";
        };
        return database.supply(connection -> queryTop(connection, game, column, boundedLimit))
                .exceptionally(failure -> {
                    plugin.getLogger().log(Level.WARNING, "Could not query SourceGames ranking.", failure);
                    return List.of();
                });
    }

    private static Profile fetch(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT played,wins,losses,score,game_points,streak,best_streak "
                        + "FROM sourcecore_games_players WHERE uuid=?")) {
            statement.setString(1, id.toString());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Profile.EMPTY;
                return new Profile(Math.max(0, rows.getInt(1)), Math.max(0, rows.getInt(2)),
                        Math.max(0, rows.getInt(3)), rows.getInt(4), rows.getInt(5),
                        Math.max(0, rows.getInt(6)), Math.max(0, rows.getInt(7)));
            }
        }
    }

    private static List<TopEntry> queryTop(Connection connection, String gameId, String column, int limit) throws SQLException {
        List<TopEntry> entries = new ArrayList<>();
        String sql = gameId == null
                ? "SELECT name," + column + " AS value FROM sourcecore_games_players ORDER BY value DESC,name ASC LIMIT ?"
                : "SELECT p.name AS name,g." + (column.equals("game_points") ? "score" : column)
                        + " AS value FROM sourcecore_games_game_stats g JOIN sourcecore_games_players p ON p.uuid=g.uuid "
                        + "WHERE g.game=? ORDER BY value DESC,name ASC LIMIT ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (gameId == null) {
                statement.setInt(1, limit);
            } else {
                statement.setString(1, gameId);
                statement.setInt(2, limit);
            }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) entries.add(new TopEntry(rows.getString("name"), rows.getInt("value")));
            }
        }
        return List.copyOf(entries);
    }

    /** The shared SQLite connection is owned and closed by SourceCore. */
    public void close() {
        cache.clear();
    }
}
