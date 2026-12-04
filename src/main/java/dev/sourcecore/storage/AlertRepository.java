package dev.sourcecore.storage;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Historial de alertas (rendimiento, límites, protección). */
public final class AlertRepository {

    private static final int MAX_ROWS = 2000;

    private final Database database;

    public AlertRepository(Database database) {
        this.database = database;
    }

    public CompletableFuture<Void> insert(long createdAt, String category, String severity, String message) {
        return database.transaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO alerts(created_at,category,severity,message) VALUES (?,?,?,?)")) {
                ps.setLong(1, createdAt);
                ps.setString(2, category);
                ps.setString(3, severity);
                ps.setString(4, message);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM alerts WHERE id <= (SELECT MAX(id) FROM alerts) - ?")) {
                ps.setInt(1, MAX_ROWS);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<List<AlertRecord>> recent(int limit) {
        return database.supply(conn -> {
            List<AlertRecord> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id,created_at,category,severity,message FROM alerts ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        list.add(new AlertRecord(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5)));
                    }
                }
            }
            return list;
        });
    }

    public CompletableFuture<Void> clear() {
        return database.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM alerts")) {
                ps.executeUpdate();
            }
            return null;
        });
    }
}
