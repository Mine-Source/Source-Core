package dev.sourcecore.admin;

import dev.sourcecore.SourceCorePlugin;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Read-only importer for the SourceAdmin SQLite database. It migrates moderation history,
 * notes and audit records without changing or deleting the original database.
 */
public final class AdminLegacyImporter {
    private static final int MAX_ROWS_PER_TABLE = 500_000;

    private record Punishment(String id, UUID target, String targetName, String type, String reason,
                              UUID actor, String actorName, long createdAt, Long expiresAt,
                              boolean active, Long revokedAt, String revokedBy, String revokeReason) { }
    private record Note(UUID target, String targetName, String text, UUID author,
                        String authorName, long createdAt, Long editedAt, String editedBy) { }
    private record Audit(String id, UUID actor, String actorName, String action,
                         String target, String details, long timestamp) { }
    private record Report(long sourceId, UUID reporter, String reporterName, UUID target, String targetName,
                          String reason, String description, String status, UUID assigned, String assignedName,
                          String world, Double x, Double y, Double z, long createdAt, long updatedAt,
                          String resolution, boolean notified) { }
    private record ReportComment(long sourceId, UUID author, String authorName, String text, long createdAt) { }
    private record Ticket(long sourceId, UUID player, String playerName, String category, String subject,
                          String priority, String status, UUID assigned, String assignedName,
                          long createdAt, long updatedAt) { }
    private record TicketMessage(long sourceId, UUID author, String authorName, boolean staff,
                                 String text, long createdAt, boolean notified) { }
    private record Suggestion(long sourceId, UUID author, String authorName, String category, String text,
                              String normalized, String status, String response, long createdAt, long updatedAt,
                              boolean notified) { }
    private record SuggestionVote(long sourceId, UUID voter, long createdAt) { }
    private record SuggestionComment(long sourceId, UUID author, String authorName, String text, long createdAt) { }
    private record Snapshot(String sourceKey, String fingerprint, List<Punishment> punishments,
                            List<Note> notes, List<Audit> audit, List<Report> reports,
                            List<ReportComment> reportComments, List<Ticket> tickets,
                            List<TicketMessage> ticketMessages, List<Suggestion> suggestions,
                            List<SuggestionVote> suggestionVotes, List<SuggestionComment> suggestionComments) { }

    private AdminLegacyImporter() { }

    public static void importIfPresent(SourceCorePlugin plugin) throws Exception {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) return;
        Path root = plugins.resolve("SourceAdmin").normalize();
        Path source = root.resolve("sourceadmin.db").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("SourceAdmin database is not a regular non-symlink file.");
        }

        Snapshot snapshot;
        try (Connection legacy = openReadOnly(source)) {
            legacy.setAutoCommit(false); // One stable read snapshot across all imported tables.
            snapshot = readSnapshot(source, legacy);
            legacy.commit();
        }
        plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT fingerprint FROM sourcecore_admin_imports WHERE source_key=?")) {
                check.setString(1, snapshot.sourceKey());
                try (ResultSet row = check.executeQuery()) {
                    if (row.next()) {
                        if (!snapshot.fingerprint().equals(row.getString(1))) {
                            throw new SQLException("SourceAdmin database changed after its one-time import; manual reconciliation is required.");
                        }
                        return null;
                    }
                }
            }

            int punishmentCount = importPunishments(connection, snapshot.punishments());
            int noteCount = importNotes(connection, snapshot.notes());
            int auditCount = importAudit(connection, snapshot.audit());
            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_admin_imports(source_key,fingerprint,imported_at,punishments,notes,audit_entries) "
                            + "VALUES(?,?,?,?,?,?)")) {
                marker.setString(1, snapshot.sourceKey());
                marker.setString(2, snapshot.fingerprint());
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, punishmentCount);
                marker.setInt(5, noteCount);
                marker.setInt(6, auditCount);
                marker.executeUpdate();
            }
            plugin.getLogger().info("Imported SourceAdmin records: punishments=" + punishmentCount
                    + ", notes=" + noteCount + ", audit=" + auditCount
                    + ". The original SourceAdmin database was left untouched.");
            return null;
        }).join();
    }

    private static Snapshot readSnapshot(Path source, Connection legacy) throws Exception {
        String sourceKey = source.toRealPath().toString();
        List<Punishment> punishments = new ArrayList<>();
        List<Note> notes = new ArrayList<>();
        List<Audit> audit = new ArrayList<>();

        if (tableExists(legacy, "punishments")) {
            requireBoundedCount(legacy, "punishments");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT id,uuid,name,type,reason,actor_uuid,actor_name,created_at,expires_at,active,"
                            + "revoked_at,revoked_by,revoke_reason FROM punishments ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID target = UUID.fromString(rows.getString(2));
                        String type = rows.getString(4);
                        if (type == null || !List.of("BAN", "TEMPBAN", "MUTE", "TEMPMUTE", "WARN", "KICK")
                                .contains(type.toUpperCase(java.util.Locale.ROOT))) continue;
                        UUID actor = parseUuid(rows.getString(6));
                        long created = rows.getLong(8);
                        if (created < 0) continue;
                        long expires = rows.getLong(9);
                        Long expiresAt = rows.wasNull() ? null : expires;
                        long revoked = rows.getLong(11);
                        Long revokedAt = rows.wasNull() ? null : revoked;
                        punishments.add(new Punishment("legacy-admin:" + rows.getLong(1), target,
                                bounded(rows.getString(3), 64, target.toString()), type.toUpperCase(java.util.Locale.ROOT),
                                bounded(rows.getString(5), 512, "Legacy punishment"), actor,
                                bounded(rows.getString(7), 64, "SourceAdmin"), created, expiresAt,
                                rows.getInt(10) != 0, revokedAt, boundedNullable(rows.getString(12), 64),
                                boundedNullable(rows.getString(13), 512)));
                    } catch (RuntimeException invalid) {
                        // Keep processing unrelated records; malformed rows remain in the source database.
                    }
                }
            }
        }

        if (tableExists(legacy, "player_notes")) {
            requireBoundedCount(legacy, "player_notes");
            String sql = tableExists(legacy, "players")
                    ? "SELECT n.uuid,p.name,n.text,n.author_uuid,n.author_name,n.created_at,n.edited_at,n.edited_by "
                        + "FROM player_notes n LEFT JOIN players p ON p.uuid=n.uuid ORDER BY n.id"
                    : "SELECT uuid,NULL,text,author_uuid,author_name,created_at,edited_at,edited_by FROM player_notes ORDER BY rowid";
            try (PreparedStatement query = legacy.prepareStatement(sql); ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID target = UUID.fromString(rows.getString(1));
                        String targetName = bounded(rows.getString(2), 64, target.toString());
                        String text = bounded(rows.getString(3), 2048, "Legacy note");
                        UUID author = parseUuid(rows.getString(4));
                        String authorName = bounded(rows.getString(5), 64, "SourceAdmin");
                        long created = rows.getLong(6);
                        if (created < 0) continue;
                        long edited = rows.getLong(7);
                        Long editedAt = rows.wasNull() ? null : edited;
                        notes.add(new Note(target, targetName, text, author, authorName, created,
                                editedAt, boundedNullable(rows.getString(8), 64)));
                    } catch (RuntimeException invalid) {
                        // Preserve invalid rows in the untouched legacy database.
                    }
                }
            }
        }

        if (tableExists(legacy, "audit_logs")) {
            requireBoundedCount(legacy, "audit_logs");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT id,timestamp,actor_uuid,actor_name,action,target_uuid,details FROM audit_logs ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    long timestamp = rows.getLong(2);
                    if (timestamp < 0) continue;
                    String action = rows.getString(5);
                    if (action == null || !action.matches("[a-zA-Z0-9_.:-]{1,64}")) action = "legacy.unknown";
                    String target = boundedNullable(rows.getString(6), 256);
                    audit.add(new Audit("legacy-admin-audit:" + rows.getLong(1), parseUuid(rows.getString(3)),
                            bounded(rows.getString(4), 64, "SourceAdmin"), action,
                            target == null ? "-" : target, boundedNullable(rows.getString(7), 2000), timestamp));
                }
            }
        }
        String fingerprint = fingerprint(sourceKey, punishments, notes, audit);
        return new Snapshot(sourceKey, fingerprint, List.copyOf(punishments), List.copyOf(notes), List.copyOf(audit));
    }

    private static int importPunishments(Connection connection, List<Punishment> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_punishments(id,target_uuid,target_name,actor_uuid,actor_name,type,reason,"
                        + "created_at,expires_at,active,revoked_at,revoked_by_uuid,revoked_by_name,revoke_reason) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (Punishment row : rows) {
                insert.setString(1, row.id());
                insert.setString(2, row.target().toString());
                insert.setString(3, row.targetName());
                if (row.actor() == null) insert.setNull(4, java.sql.Types.VARCHAR);
                else insert.setString(4, row.actor().toString());
                insert.setString(5, row.actorName());
                insert.setString(6, row.type());
                insert.setString(7, row.reason());
                insert.setLong(8, row.createdAt());
                if (row.expiresAt() == null) insert.setNull(9, java.sql.Types.BIGINT);
                else insert.setLong(9, row.expiresAt());
                insert.setInt(10, row.active() ? 1 : 0);
                if (row.revokedAt() == null) insert.setNull(11, java.sql.Types.BIGINT);
                else insert.setLong(11, row.revokedAt());
                UUID revokedBy = parseUuid(row.revokedBy());
                if (revokedBy == null) insert.setNull(12, java.sql.Types.VARCHAR);
                else insert.setString(12, revokedBy.toString());
                insert.setString(13, row.revokedBy());
                insert.setString(14, row.revokeReason());
                insert.addBatch();
            }
            for (int result : insert.executeBatch()) if (result > 0 || result == Statement.SUCCESS_NO_INFO) count++;
        }
        return count;
    }

    private static int importNotes(Connection connection, List<Note> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_player_notes(target_uuid,target_name,author_uuid,author_name,note,created_at,edited_at,edited_by) "
                        + "VALUES(?,?,?,?,?,?,?,?)")) {
            for (Note row : rows) {
                insert.setString(1, row.target().toString());
                insert.setString(2, row.targetName());
                if (row.author() == null) insert.setNull(3, java.sql.Types.VARCHAR);
                else insert.setString(3, row.author().toString());
                insert.setString(4, row.authorName());
                insert.setString(5, row.text());
                insert.setLong(6, row.createdAt());
                if (row.editedAt() == null) insert.setNull(7, java.sql.Types.BIGINT);
                else insert.setLong(7, row.editedAt());
                insert.setString(8, row.editedBy());
                insert.addBatch();
            }
            for (int result : insert.executeBatch()) if (result > 0 || result == Statement.SUCCESS_NO_INFO) count++;
        }
        return count;
    }

    private static int importAudit(Connection connection, List<Audit> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_audit_log(id,actor_uuid,actor_name,action,target,outcome,details,created_at) "
                        + "VALUES(?,?,?,?,?,'INFO',?,?)")) {
            for (Audit row : rows) {
                insert.setString(1, row.id());
                if (row.actor() == null) insert.setNull(2, java.sql.Types.VARCHAR);
                else insert.setString(2, row.actor().toString());
                insert.setString(3, row.actorName());
                insert.setString(4, row.action());
                insert.setString(5, row.target());
                insert.setString(6, row.details() == null ? "" : row.details());
                insert.setLong(7, row.timestamp());
                insert.addBatch();
            }
            for (int result : insert.executeBatch()) if (result > 0 || result == Statement.SUCCESS_NO_INFO) count++;
        }
        return count;
    }

    private static Connection openReadOnly(Path source) throws Exception {
        Class<?> driverClass = Class.forName("org.sqlite.JDBC", true, AdminLegacyImporter.class.getClassLoader());
        Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
        Properties properties = new Properties();
        properties.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        Connection connection = driver.connect("jdbc:sqlite:" + source.toAbsolutePath(), properties);
        if (connection == null) throw new SQLException("SQLite JDBC refused the SourceAdmin database URL.");
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA query_only=ON");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA foreign_keys=ON");
        } catch (SQLException failure) {
            try { connection.close(); } catch (SQLException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
        return connection;
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            query.setString(1, table);
            try (ResultSet row = query.executeQuery()) { return row.next(); }
        }
    }

    private static void requireBoundedCount(Connection connection, String table) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet row = query.executeQuery("SELECT COUNT(*) FROM " + table)) {
            if (row.next() && row.getLong(1) > MAX_ROWS_PER_TABLE) {
                throw new SQLException("SourceAdmin " + table + " table exceeds safe import bound.");
            }
        }
    }

    private static String fingerprint(String sourceKey, List<Punishment> punishments,
                                      List<Note> notes, List<Audit> audit) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(sourceKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Punishment row : punishments) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Note row : notes) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Audit row : audit) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static String bounded(String raw, int maximum, String fallback) {
        String value = raw == null || raw.isBlank() ? fallback : raw;
        if (value.length() > maximum || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Legacy field exceeds safe bounds.");
        }
        return value;
    }

    private static String boundedNullable(String raw, int maximum) {
        if (raw == null) return null;
        if (raw.length() > maximum || raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Legacy field exceeds safe bounds.");
        }
        return raw;
    }
}
