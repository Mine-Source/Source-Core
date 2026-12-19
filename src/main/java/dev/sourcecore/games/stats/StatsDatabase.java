package dev.sourcecore.games.stats;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.SafetyRules;

import java.io.File;
import java.nio.file.Path;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Estadísticas en SQLite.
 * - Toda operación JDBC pasa por el mismo bloqueo (dbLock): nunca hay dos hilos usando la conexión a la vez.
 * - stats.async = true: las operaciones se ejecutan en un hilo dedicado (el hilo principal no espera).
 * - stats.async = false: se ejecutan en el hilo que llama, bajo el mismo bloqueo.
 * - Una lectura que falla no se confunde con un jugador nuevo: al guardar una partida se aborta si no se
 *   pudo leer el perfil, para no sobrescribir estadísticas reales con valores vacíos.
 * - Al cerrar se espera a que terminen los registros pendientes antes de cerrar la conexión.
 */
public final class StatsDatabase {

    public record Profile(int played, int wins, int losses, int score, int gamePoints, int streak, int bestStreak) {
        public static final Profile EMPTY = new Profile(0, 0, 0, 0, 0, 0, 0);
    }

    public record TopEntry(String name, int value) {}

    private final SourceGamesRuntime plugin;
    private final ExecutorService executor;
    private final Object dbLock = new Object();
    private final Map<UUID, Profile> cache = new ConcurrentHashMap<>();
    private Connection connection;
    private volatile boolean closed;

    public StatsDatabase(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "SourceGames-Stats");
            t.setDaemon(true);
            return t;
        });
        Path databasePath;
        try {
            databasePath = SafetyRules.resolveDataFile(plugin.getDataFolder().toPath(),
                    plugin.getConfig().getString("stats.database-file", "data/stats.db"));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().severe("Ruta SQLite rechazada por seguridad: " + ex.getMessage());
            return;
        }
        try {
            Class.forName("org.sqlite.JDBC");
            File file = databasePath.toFile();
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            synchronized (dbLock) {
                connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS players (uuid TEXT PRIMARY KEY, name TEXT, "
                            + "played INTEGER DEFAULT 0, wins INTEGER DEFAULT 0, losses INTEGER DEFAULT 0, "
                            + "score INTEGER DEFAULT 0, game_points INTEGER DEFAULT 0, "
                            + "streak INTEGER DEFAULT 0, best_streak INTEGER DEFAULT 0)");
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS game_stats (uuid TEXT, game TEXT, "
                            + "played INTEGER DEFAULT 0, wins INTEGER DEFAULT 0, score INTEGER DEFAULT 0, "
                            + "PRIMARY KEY (uuid, game))");
                }
            }
        } catch (ClassNotFoundException ex) {
            plugin.getLogger().severe("Driver SQLite no encontrado: las estadísticas estarán desactivadas.");
        } catch (SQLException ex) {
            plugin.getLogger().severe("No se pudo abrir la base de datos de estadísticas: " + ex.getMessage());
        }
    }

    private boolean async() {
        return plugin.getConfig().getBoolean("stats.async", true);
    }

    /** Registra una partida. Si no se puede leer el perfil del jugador, no se guarda nada. */
    public void recordMatch(UUID id, String name, String gameId, boolean won, int score, int points) {
        write(() -> {
            if (connection == null) return;
            try {
                connection.setAutoCommit(false);
                Profile before = fetch(id);
                int streak = won ? before.streak() + 1 : 0;
                Profile after = new Profile(
                        before.played() + 1,
                        before.wins() + (won ? 1 : 0),
                        before.losses() + (won ? 0 : 1),
                        before.score() + score,
                        before.gamePoints() + points,
                        streak,
                        Math.max(before.bestStreak(), streak));

                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO players (uuid, name, played, wins, losses, score, game_points, streak, best_streak) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                                + "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, played = excluded.played, "
                                + "wins = excluded.wins, losses = excluded.losses, score = excluded.score, "
                                + "game_points = excluded.game_points, streak = excluded.streak, "
                                + "best_streak = excluded.best_streak")) {
                    ps.setString(1, id.toString());
                    ps.setString(2, name);
                    ps.setInt(3, after.played());
                    ps.setInt(4, after.wins());
                    ps.setInt(5, after.losses());
                    ps.setInt(6, after.score());
                    ps.setInt(7, after.gamePoints());
                    ps.setInt(8, after.streak());
                    ps.setInt(9, after.bestStreak());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO game_stats (uuid, game, played, wins, score) VALUES (?, ?, 1, ?, ?) "
                                + "ON CONFLICT(uuid, game) DO UPDATE SET played = played + 1, "
                                + "wins = wins + excluded.wins, score = score + excluded.score")) {
                    ps.setString(1, id.toString());
                    ps.setString(2, gameId);
                    ps.setInt(3, won ? 1 : 0);
                    ps.setInt(4, score);
                    ps.executeUpdate();
                }
                connection.commit();
                cache.put(id, after);
            } catch (SQLException ex) {
                rollbackQuietly();
                plugin.getLogger().warning("Error guardando estadísticas de " + name + ": " + ex.getMessage());
            } finally {
                restoreAutoCommit();
            }
        });
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ex) {
            plugin.getLogger().severe("No se pudo deshacer la transacción de estadísticas: " + ex.getMessage());
        }
    }

    private void restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ex) {
            plugin.getLogger().severe("No se pudo restaurar el modo automático de la base de datos: " + ex.getMessage());
        }
    }

    /** Ejecuta una escritura según stats.async, siempre bajo el bloqueo de la base de datos. */
    private void write(Runnable task) {
        if (closed) {
            plugin.getLogger().warning("Estadísticas ya cerradas: un registro de partida no se pudo guardar.");
            return;
        }
        if (async()) {
            try {
                executor.execute(() -> locked(task));
            } catch (RejectedExecutionException ex) {
                locked(task);
            }
        } else {
            locked(task);
        }
    }

    private void locked(Runnable task) {
        synchronized (dbLock) {
            task.run();
        }
    }

    /** Ejecuta una lectura según stats.async. Si la base de datos está cerrada, devuelve el valor por defecto. */
    private <T> CompletableFuture<T> read(Supplier<T> query, T fallback) {
        if (closed) return CompletableFuture.completedFuture(fallback);
        if (!async()) {
            synchronized (dbLock) {
                return CompletableFuture.completedFuture(query.get());
            }
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                synchronized (dbLock) {
                    return query.get();
                }
            }, executor);
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.completedFuture(fallback);
        }
    }

    public CompletableFuture<Profile> profile(UUID id) {
        return read(() -> loadOrEmpty(id), Profile.EMPTY);
    }

    /** Precarga el perfil en memoria (para PlaceholderAPI). */
    public void warm(UUID id) {
        read(() -> {
            cache.put(id, loadOrEmpty(id));
            return null;
        }, null);
    }

    public Profile cached(UUID id) {
        return cache.getOrDefault(id, Profile.EMPTY);
    }

    /** Ranking. gameId null = global. metric: wins, score, points, played. */
    public CompletableFuture<List<TopEntry>> top(String gameId, String metric, int limit) {
        return read(() -> {
            try {
                return queryTop(gameId, metric, limit);
            } catch (SQLException ex) {
                plugin.getLogger().warning("Error consultando el ranking: " + ex.getMessage());
                return new ArrayList<TopEntry>();
            }
        }, List.of());
    }

    /** Lectura estricta: lanza excepción si falla (usada al guardar partidas). Bajo dbLock. */
    private Profile fetch(UUID id) throws SQLException {
        if (connection == null) throw new SQLException("base de datos no disponible");
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT played, wins, losses, score, game_points, streak, best_streak FROM players WHERE uuid = ?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Profile.EMPTY;
                return new Profile(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                        rs.getInt(5), rs.getInt(6), rs.getInt(7));
            }
        }
    }

    /** Lectura tolerante para mostrar datos: ante un error devuelve vacío y lo registra. */
    private Profile loadOrEmpty(UUID id) {
        if (connection == null) return Profile.EMPTY;
        try {
            return fetch(id);
        } catch (SQLException ex) {
            plugin.getLogger().warning("Error leyendo estadísticas: " + ex.getMessage());
            return Profile.EMPTY;
        }
    }

    private List<TopEntry> queryTop(String gameId, String metric, int limit) throws SQLException {
        List<TopEntry> out = new ArrayList<>();
        if (connection == null) return out;
        String sql;
        if (gameId == null) {
            String column = switch (metric) {
                case "score" -> "score";
                case "played" -> "played";
                case "points" -> "game_points";
                default -> "wins";
            };
            sql = "SELECT name, " + column + " AS v FROM players ORDER BY v DESC, name ASC LIMIT ?";
        } else {
            String column = switch (metric) {
                case "score" -> "score";
                case "played" -> "played";
                default -> "wins";
            };
            sql = "SELECT p.name AS name, g." + column + " AS v FROM game_stats g "
                    + "JOIN players p ON p.uuid = g.uuid WHERE g.game = ? ORDER BY v DESC, name ASC LIMIT ?";
        }
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            if (gameId == null) {
                ps.setInt(1, limit);
            } else {
                ps.setString(1, gameId);
                ps.setInt(2, limit);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new TopEntry(rs.getString("name"), rs.getInt("v")));
            }
        }
        return out;
    }

    /** Cierre normal: no acepta nuevos registros, espera a los pendientes y cierra la conexión. */
    public void close() {
        closed = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                plugin.getLogger().severe("Estadísticas: la cola no terminó en 15 s; se cancelarán las tareas aún no iniciadas.");
                List<Runnable> dropped = executor.shutdownNow();
                if (!dropped.isEmpty()) {
                    plugin.getLogger().severe("Estadísticas: " + dropped.size()
                            + " operaciones quedaron sin ejecutar durante el apagado.");
                }
                // Espera breve a la tarea activa. El cierre de la conexión también adquiere dbLock,
                // por lo que nunca se cierra mientras un hilo la está utilizando.
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException ie) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (dbLock) {
            try {
                if (connection != null) connection.close();
            } catch (SQLException ex) {
                plugin.getLogger().warning("Error cerrando la base de datos de estadísticas: " + ex.getMessage());
            }
            connection = null;
        }
    }
}
