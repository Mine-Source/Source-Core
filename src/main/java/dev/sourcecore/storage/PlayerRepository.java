package dev.sourcecore.storage;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Persistencia de {@link PlayerData}. Todas las operaciones son asíncronas. */
public final class PlayerRepository {

    private static final String UPSERT = "INSERT INTO player_data(uuid,name,name_lower,language,ptime,ptime_relative,pweather,"
            + "hide_players,sounds,notifications,actionbar,first_join,last_seen,playtime_ticks,mentions,chat_enabled,private_messages_enabled) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
            + "ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,name_lower=excluded.name_lower,language=excluded.language,"
            + "ptime=excluded.ptime,ptime_relative=excluded.ptime_relative,pweather=excluded.pweather,"
            + "hide_players=excluded.hide_players,sounds=excluded.sounds,notifications=excluded.notifications,"
            + "actionbar=excluded.actionbar,first_join=excluded.first_join,last_seen=excluded.last_seen,mentions=excluded.mentions,"
            + "playtime_ticks=excluded.playtime_ticks,chat_enabled=excluded.chat_enabled,"
            + "private_messages_enabled=excluded.private_messages_enabled";

    private final Database database;

    public PlayerRepository(Database database) {
        this.database = database;
    }

    public CompletableFuture<Optional<PlayerData>> load(UUID uuid) {
        return database.supply(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM player_data WHERE uuid=?")) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.<PlayerData>empty();
                }
            }
        });
    }

    public CompletableFuture<Optional<PlayerData>> findByName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return database.supply(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM player_data WHERE name_lower=? ORDER BY last_seen DESC LIMIT 1")) {
                ps.setString(1, lower);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(map(rs)) : Optional.<PlayerData>empty();
                }
            }
        });
    }

    /** Guarda una copia instantánea de los datos (seguro llamar desde el hilo principal). */
    public CompletableFuture<Void> save(PlayerData data) {
        PlayerData snapshot = data.copy();
        return database.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(UPSERT)) {
                ps.setString(1, snapshot.uuid().toString());
                ps.setString(2, snapshot.name());
                ps.setString(3, snapshot.name().toLowerCase(Locale.ROOT));
                ps.setString(4, snapshot.language());
                ps.setLong(5, snapshot.ptime());
                ps.setInt(6, snapshot.ptimeRelative() ? 1 : 0);
                ps.setString(7, snapshot.pweather());
                ps.setInt(8, snapshot.hidePlayers() ? 1 : 0);
                ps.setInt(9, snapshot.sounds() ? 1 : 0);
                ps.setInt(10, snapshot.notifications() ? 1 : 0);
                ps.setInt(11, snapshot.actionbar() ? 1 : 0);
                ps.setLong(12, snapshot.firstJoin());
                ps.setLong(13, snapshot.lastSeen());
                ps.setLong(14, snapshot.playtimeTicks());
                ps.setInt(15, snapshot.mentions() ? 1 : 0);
                ps.setInt(16, snapshot.chatEnabled() ? 1 : 0);
                ps.setInt(17, snapshot.privateMessages() ? 1 : 0);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private static PlayerData map(ResultSet rs) throws SQLException {
        PlayerData data = new PlayerData(UUID.fromString(rs.getString("uuid")), rs.getString("name"));
        data.language(rs.getString("language"));
        data.ptime(rs.getLong("ptime"));
        data.ptimeRelative(rs.getInt("ptime_relative") == 1);
        data.pweather(rs.getString("pweather"));
        data.hidePlayers(rs.getInt("hide_players") == 1);
        data.sounds(rs.getInt("sounds") == 1);
        data.notifications(rs.getInt("notifications") == 1);
        data.mentions(rs.getInt("mentions") == 1);
        data.chatEnabled(rs.getInt("chat_enabled") == 1);
        data.privateMessages(rs.getInt("private_messages_enabled") == 1);
        data.actionbar(rs.getInt("actionbar") == 1);
        data.firstJoin(rs.getLong("first_join"));
        data.lastSeen(rs.getLong("last_seen"));
        data.playtimeTicks(rs.getLong("playtime_ticks"));
        return data;
    }
}
