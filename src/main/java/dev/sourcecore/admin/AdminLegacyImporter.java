package dev.sourcecore.admin;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.bukkit.Material;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Properties;
import java.util.UUID;

/**
 * Read-only importer for the SourceAdmin SQLite database. It migrates moderation,
 * community history, notes and audit records without changing the original database.
 */
public final class AdminLegacyImporter {
    private static final String SOURCE_ADMIN_ITEMS_HEADER = "SOURCEADMIN-ITEMS-V1\\n";
    private static final int MAX_ROWS_PER_TABLE = 500_000;
    private static final long MAX_TOTAL_ROWS = 200_000L;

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
    private record Preference(UUID uuid, String name, String language, boolean soundsEnabled,
                              long firstJoin, long lastSeen) { }
    private record SnapshotItem(String container, int slot, byte[] data) { }
    private record InventorySnapshot(long sourceId, UUID target, String targetName, String kind,
                                     long createdAt, String createdBy, boolean restored,
                                     String dataFingerprint, List<SnapshotItem> items) {
        @Override public String toString() {
            return sourceId + "|" + target + "|" + targetName + "|" + kind + "|" + createdAt
                    + "|" + createdBy + "|" + restored + "|" + dataFingerprint;
        }
    }
    private record SnapshotImportCount(int snapshots, int items) { }
    private record StaffModeSnapshot(UUID uuid, String playerName, byte[] snapshot, String gameMode,
                                     String world, double x, double y, double z, float yaw, float pitch,
                                     boolean allowFlight, boolean flying, boolean vanishedBefore,
                                     long createdAt, String dataFingerprint) {
        @Override public String toString() {
            return uuid + "|" + playerName + "|" + gameMode + "|" + world + "|" + x + "|" + y + "|" + z
                    + "|" + yaw + "|" + pitch + "|" + allowFlight + "|" + flying + "|" + vanishedBefore
                    + "|" + createdAt + "|" + dataFingerprint;
        }
    }
    private record Snapshot(String sourceKey, String fingerprint, List<Punishment> punishments,
                            List<Note> notes, List<Audit> audit, List<Report> reports,
                            List<ReportComment> reportComments, List<Ticket> tickets,
                            List<TicketMessage> ticketMessages, List<Suggestion> suggestions,
                            List<SuggestionVote> suggestionVotes, List<SuggestionComment> suggestionComments,
                            List<Preference> preferences, List<InventorySnapshot> inventorySnapshots, List<StaffModeSnapshot> staffMode) { }

    private AdminLegacyImporter() { }

    public static void importIfPresent(SourceCorePlugin plugin) throws Exception {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) return;
        Path root = plugins.resolve("SourceAdmin").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return;
        String databaseFile = "sourceadmin.db";
        Path databaseConfig = root.resolve("database.yml").normalize();
        if (Files.exists(databaseConfig, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(databaseConfig) || !Files.isRegularFile(databaseConfig, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(databaseConfig) > 1_048_576L) {
                throw new IllegalStateException("SourceAdmin database.yml is not safe to read.");
            }
            YamlConfiguration config = new YamlConfiguration();
            try {
                config.load(databaseConfig.toFile());
                String configured = config.getString("sqlite.file", "sourceadmin.db");
                Path fileName = Path.of(configured == null ? "" : configured).getFileName();
                if (fileName == null || fileName.toString().isBlank() || fileName.toString().length() > 128) {
                    throw new IllegalStateException("SourceAdmin sqlite.file is invalid.");
                }
                databaseFile = fileName.toString();
            } catch (InvalidConfigurationException invalid) {
                throw new IllegalStateException("SourceAdmin database.yml is malformed; migration was refused.", invalid);
            }
        }
        Path source = root.resolve(databaseFile).normalize();
        if (!source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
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

            if (snapshot.punishments().isEmpty() && snapshot.notes().isEmpty() && snapshot.audit().isEmpty()
                    && snapshot.reports().isEmpty() && snapshot.reportComments().isEmpty()
                    && snapshot.tickets().isEmpty() && snapshot.ticketMessages().isEmpty()
                    && snapshot.suggestions().isEmpty() && snapshot.suggestionVotes().isEmpty()
                    && snapshot.suggestionComments().isEmpty() && snapshot.preferences().isEmpty()
                    && snapshot.inventorySnapshots().isEmpty() && snapshot.staffMode().isEmpty()) {
                return null; // Do not freeze an empty legacy database; a later first-time install may add data.
            }
            int punishmentCount = importPunishments(connection, snapshot.punishments());
            int noteCount = importNotes(connection, snapshot.notes());
            int auditCount = importAudit(connection, snapshot.audit());
            Map<Long, Long> reportIds = importReports(connection, snapshot.reports());
            int reportCommentCount = importReportComments(connection, reportIds, snapshot.reportComments());
            Map<Long, Long> ticketIds = importTickets(connection, snapshot.tickets());
            int ticketMessageCount = importTicketMessages(connection, ticketIds, snapshot.ticketMessages());
            Map<Long, Long> suggestionIds = importSuggestions(connection, snapshot.suggestions());
            int suggestionVoteCount = importSuggestionVotes(connection, suggestionIds, snapshot.suggestionVotes());
            int suggestionCommentCount = importSuggestionComments(connection, suggestionIds, snapshot.suggestionComments());
            int preferenceCount = importPreferences(connection, snapshot.preferences());
            SnapshotImportCount snapshotCount = importInventorySnapshots(connection, snapshot.inventorySnapshots());
            int staffModeCount = importStaffMode(connection, snapshot.staffMode());
            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_admin_imports(source_key,fingerprint,imported_at,punishments,notes,audit_entries,"
                            + "reports,report_comments,helpop_tickets,helpop_messages,suggestions,suggestion_votes,suggestion_comments,"
                            + "preferences,inventory_snapshots,snapshot_items,staff_mode) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                marker.setString(1, snapshot.sourceKey());
                marker.setString(2, snapshot.fingerprint());
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, punishmentCount);
                marker.setInt(5, noteCount);
                marker.setInt(6, auditCount);
                marker.setInt(7, reportIds.size());
                marker.setInt(8, reportCommentCount);
                marker.setInt(9, ticketIds.size());
                marker.setInt(10, ticketMessageCount);
                marker.setInt(11, suggestionIds.size());
                marker.setInt(12, suggestionVoteCount);
                marker.setInt(13, suggestionCommentCount);
                marker.setInt(14, preferenceCount);
                marker.setInt(15, snapshotCount.snapshots());
                marker.setInt(16, snapshotCount.items());
                marker.setInt(17, staffModeCount);
                marker.executeUpdate();
            }
            plugin.getLogger().info("Imported SourceAdmin records: punishments=" + punishmentCount
                    + ", notes=" + noteCount + ", audit=" + auditCount + ", reports=" + reportIds.size()
                    + ", report-comments=" + reportCommentCount + ", HelpOP=" + ticketIds.size()
                    + ", HelpOP-messages=" + ticketMessageCount + ", suggestions=" + suggestionIds.size()
                    + ", votes=" + suggestionVoteCount + ", suggestion-comments=" + suggestionCommentCount
                    + ", preferences=" + preferenceCount + ", inventory-snapshots=" + snapshotCount.snapshots()
                    + ", snapshot-items=" + snapshotCount.items() + ", staff-mode=" + staffModeCount
                    + ". The original SourceAdmin database was left untouched.");
            return null;
        }).join();
    }

    private static Snapshot readSnapshot(Path source, Connection legacy) throws Exception {
        String sourceKey = source.toRealPath().toString();
        long totalRows = 0L;
        for (String table : List.of("punishments", "player_notes", "audit_logs", "reports", "report_comments",
                "helpop_tickets", "helpop_messages", "suggestions", "suggestion_votes", "suggestion_comments",
                "player_preferences", "inventory_snapshots", "staff_mode")) {
            if (tableExists(legacy, table)) {
                long rows = countRows(legacy, table);
                if (rows > MAX_ROWS_PER_TABLE || totalRows + rows > MAX_TOTAL_ROWS) {
                    throw new SQLException("SourceAdmin history exceeds bounded import capacity at table " + table
                            + "; the original database was preserved and no import was applied.");
                }
                totalRows += rows;
            }
        }
        List<Punishment> punishments = new ArrayList<>();
        List<Note> notes = new ArrayList<>();
        List<Audit> audit = new ArrayList<>();
        List<Report> reports = new ArrayList<>();
        List<ReportComment> reportComments = new ArrayList<>();
        List<Ticket> tickets = new ArrayList<>();
        List<TicketMessage> ticketMessages = new ArrayList<>();
        List<Suggestion> suggestions = new ArrayList<>();
        List<SuggestionVote> suggestionVotes = new ArrayList<>();
        List<SuggestionComment> suggestionComments = new ArrayList<>();
        List<Preference> preferences = new ArrayList<>();
        List<InventorySnapshot> inventorySnapshots = new ArrayList<>();
        List<StaffModeSnapshot> staffMode = new ArrayList<>();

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
                                boundedNullableText(rows.getString(13), 512)));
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
                        String text = boundedText(rows.getString(3), 2048, "Legacy note");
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
                            target == null ? "-" : target, boundedNullableText(rows.getString(7), 2000), timestamp));
                }
            }
        }
        if (tableExists(legacy, "reports")) {
            requireBoundedCount(legacy, "reports");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT id,reporter_uuid,reporter_name,target_uuid,target_name,reason,description,status,"
                            + "assigned_uuid,assigned_name,world,x,y,z,created_at,updated_at,resolution,reporter_notified "
                            + "FROM reports ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID reporter = UUID.fromString(rows.getString(2));
                        UUID target = UUID.fromString(rows.getString(4));
                        String status = mapReportStatus(rows.getString(8));
                        String world = boundedNullable(rows.getString(11), 128);
                        Double x = nullableDouble(rows, 12);
                        Double y = nullableDouble(rows, 13);
                        Double z = nullableDouble(rows, 14);
                        if (world == null) { x = null; y = null; z = null; }
                        long created = rows.getLong(15);
                        long updated = rows.getLong(16);
                        if (created < 0 || updated < 0) continue;
                        String resolution = boundedNullableText(rows.getString(17), 512);
                        if ("REJECTED".equalsIgnoreCase(rows.getString(8))
                                || "DUPLICATE".equalsIgnoreCase(rows.getString(8))) {
                            String prefix = "Legacy status: " + rows.getString(8) + ". ";
                            String combined = prefix + (resolution == null ? "" : resolution);
                            resolution = boundedText(combined.length() > 512 ? combined.substring(0, 512) : combined,
                                    512, prefix.trim());
                        }
                        reports.add(new Report(rows.getLong(1), reporter,
                                bounded(rows.getString(3), 64, reporter.toString()), target,
                                bounded(rows.getString(5), 64, target.toString()),
                                bounded(rows.getString(6), 128, "Legacy report"),
                                boundedNullableText(rows.getString(7), 2000) == null ? "" : boundedText(rows.getString(7), 2000, ""),
                                status, parseUuid(rows.getString(9)), boundedNullable(rows.getString(10), 64),
                                world, x, y, z, created, updated, resolution, rows.getInt(18) != 0));
                    } catch (RuntimeException invalid) {
                        // Preserve malformed source rows; valid reports continue to migrate.
                    }
                }
            }
        }

        if (tableExists(legacy, "report_comments")) {
            requireBoundedCount(legacy, "report_comments");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT report_id,author_uuid,author_name,text,created_at FROM report_comments ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        long reportId = rows.getLong(1);
                        long created = rows.getLong(5);
                        if (reportId <= 0 || created < 0) continue;
                        reportComments.add(new ReportComment(reportId, parseUuid(rows.getString(2)),
                                bounded(rows.getString(3), 64, "SourceAdmin"),
                                boundedText(rows.getString(4), 1000, "Legacy report comment"), created));
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy comment. */ }
                }
            }
        }

        if (tableExists(legacy, "helpop_tickets")) {
            requireBoundedCount(legacy, "helpop_tickets");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT id,player_uuid,player_name,category,subject,priority,status,assigned_uuid,assigned_name,"
                            + "created_at,updated_at FROM helpop_tickets ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID player = UUID.fromString(rows.getString(2));
                        long created = rows.getLong(10), updated = rows.getLong(11);
                        if (created < 0 || updated < 0) continue;
                        String priority = mapPriority(rows.getString(6));
                        String status = mapHelpopStatus(rows.getString(7));
                        tickets.add(new Ticket(rows.getLong(1), player,
                                bounded(rows.getString(3), 64, player.toString()),
                                bounded(rows.getString(4), 48, "general"),
                                bounded(rows.getString(5), 128, "Legacy HelpOP"),
                                priority, status, parseUuid(rows.getString(8)),
                                boundedNullable(rows.getString(9), 64), created, updated));
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy ticket. */ }
                }
            }
        }

        if (tableExists(legacy, "helpop_messages")) {
            requireBoundedCount(legacy, "helpop_messages");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT ticket_id,author_uuid,author_name,staff,text,created_at,player_notified "
                            + "FROM helpop_messages ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        long ticketId = rows.getLong(1), created = rows.getLong(6);
                        if (ticketId <= 0 || created < 0) continue;
                        ticketMessages.add(new TicketMessage(ticketId, parseUuid(rows.getString(2)),
                                bounded(rows.getString(3), 64, "SourceAdmin"), rows.getInt(4) != 0,
                                boundedText(rows.getString(5), 1000, "Legacy HelpOP message"),
                                created, rows.getInt(7) != 0));
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy message. */ }
                }
            }
        }

        if (tableExists(legacy, "suggestions")) {
            requireBoundedCount(legacy, "suggestions");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT id,author_uuid,author_name,category,text,text_norm,status,response,created_at,updated_at,author_notified "
                            + "FROM suggestions ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID author = UUID.fromString(rows.getString(2));
                        long created = rows.getLong(9), updated = rows.getLong(10);
                        if (created < 0 || updated < 0) continue;
                        String text = boundedText(rows.getString(5), 2000, "Legacy suggestion");
                        String normalized = boundedNullable(rows.getString(6), 2000);
                        suggestions.add(new Suggestion(rows.getLong(1), author,
                                bounded(rows.getString(3), 64, author.toString()),
                                bounded(rows.getString(4), 48, "general"), text,
                                normalized == null ? text.toLowerCase(java.util.Locale.ROOT) : normalized,
                                mapSuggestionStatus(rows.getString(7)),
                                boundedNullableText(rows.getString(8), 1000), created, updated, rows.getInt(11) != 0));
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy suggestion. */ }
                }
            }
        }

        if (tableExists(legacy, "suggestion_votes")) {
            requireBoundedCount(legacy, "suggestion_votes");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT suggestion_id,voter_uuid,created_at FROM suggestion_votes ORDER BY suggestion_id,voter_uuid");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        long suggestionId = rows.getLong(1), created = rows.getLong(3);
                        if (suggestionId > 0 && created >= 0) {
                            suggestionVotes.add(new SuggestionVote(suggestionId, UUID.fromString(rows.getString(2)), created));
                        }
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy vote. */ }
                }
            }
        }

        if (tableExists(legacy, "suggestion_comments")) {
            requireBoundedCount(legacy, "suggestion_comments");
            try (PreparedStatement query = legacy.prepareStatement(
                    "SELECT suggestion_id,author_uuid,author_name,text,created_at FROM suggestion_comments ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        long suggestionId = rows.getLong(1), created = rows.getLong(5);
                        if (suggestionId > 0 && created >= 0) {
                            suggestionComments.add(new SuggestionComment(suggestionId, parseUuid(rows.getString(2)),
                                    bounded(rows.getString(3), 64, "SourceAdmin"),
                                    boundedText(rows.getString(4), 1000, "Legacy suggestion comment"), created));
                        }
                    } catch (RuntimeException invalid) { /* Preserve malformed legacy comment. */ }
                }
            }
        }

        if (tableExists(legacy, "player_preferences")) {
            requireBoundedCount(legacy, "player_preferences");
            String querySql = tableExists(legacy, "players")
                    ? "SELECT p.uuid,p.language,p.sounds_enabled,pl.name,pl.first_seen,pl.last_seen "
                        + "FROM player_preferences p LEFT JOIN players pl ON pl.uuid=p.uuid ORDER BY p.uuid"
                    : "SELECT uuid,language,sounds_enabled,NULL,0,0 FROM player_preferences ORDER BY uuid";
            try (PreparedStatement query = legacy.prepareStatement(querySql); ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        UUID uuid = UUID.fromString(rows.getString(1));
                        String language = boundedNullable(rows.getString(2), 16);
                        if (language != null && !language.matches("[a-z]{2}_[A-Z]{2}")) language = null;
                        int sounds = rows.getInt(3);
                        if (rows.wasNull() || (sounds != 0 && sounds != 1)) continue;
                        String name = bounded(rows.getString(4), 64, uuid.toString());
                        long firstJoin = rows.getLong(5), lastSeen = rows.getLong(6);
                        if (firstJoin < 0 || lastSeen < 0) continue;
                        preferences.add(new Preference(uuid, name, language, sounds == 1, firstJoin, lastSeen));
                    } catch (RuntimeException invalid) {
                        // Invalid preferences remain in the untouched legacy database.
                    }
                }
            }
        }

        if (tableExists(legacy, "inventory_snapshots")) {
            requireBoundedCount(legacy, "inventory_snapshots");
            String snapshotSql = tableExists(legacy, "players")
                    ? "SELECT s.id,s.uuid,s.kind,s.created_at,s.created_by,s.data,s.restored_at,p.name "
                        + "FROM inventory_snapshots s LEFT JOIN players p ON p.uuid=s.uuid ORDER BY s.id"
                    : "SELECT id,uuid,kind,created_at,created_by,data,restored_at,NULL FROM inventory_snapshots ORDER BY id";
            try (PreparedStatement query = legacy.prepareStatement(snapshotSql); ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    long id = rows.getLong(1), createdAt = rows.getLong(4);
                    UUID target;
                    try { target = UUID.fromString(rows.getString(2)); }
                    catch (RuntimeException invalid) { continue; }
                    if (id <= 0 || createdAt <= 0) continue;
                    String kind = bounded(rows.getString(3), 32, "LEGACY");
                    String createdBy = bounded(rows.getString(5), 64, "SourceAdmin");
                    String targetName = bounded(rows.getString(8), 64, target.toString());
                    byte[] raw = rows.getBytes(6);
                    if (raw == null || raw.length == 0 || raw.length > 8 * 1_048_576) {
                        throw new SQLException("SourceAdmin inventory snapshot #" + id
                                + " has an invalid or oversized payload; no migration was applied.");
                    }
                    long restoredAt = rows.getLong(7);
                    boolean restored = !rows.wasNull();
                    String dataFingerprint = HexFormat.of().formatHex(
                            MessageDigest.getInstance("SHA-256").digest(raw));
                    List<SnapshotItem> items = restored ? List.of() : decodeInventorySnapshot(raw, id);
                    inventorySnapshots.add(new InventorySnapshot(id, target, targetName, kind, createdAt,
                            createdBy, restored, dataFingerprint, items));
                }
            }
        }

        if (tableExists(legacy, "staff_mode")) {
            requireBoundedCount(legacy, "staff_mode");
            boolean hasFlying = columnExists(legacy, "staff_mode", "flying");
            boolean hasVanished = columnExists(legacy, "staff_mode", "vanished_before");
            boolean hasArmor = columnExists(legacy, "staff_mode", "armor_data");
            boolean hasExtra = columnExists(legacy, "staff_mode", "extra_data");
            String querySql = "SELECT uuid,data,gamemode,world,x,y,z,yaw,pitch,allow_flight,"
                    + (hasFlying ? "flying" : "0") + "," + (hasVanished ? "vanished_before" : "0") + ","
                    + (hasArmor ? "armor_data" : "NULL") + "," + (hasExtra ? "extra_data" : "NULL")
                    + ",created_at FROM staff_mode ORDER BY uuid";
            try (PreparedStatement query = legacy.prepareStatement(querySql); ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    UUID uuid;
                    try { uuid = UUID.fromString(rows.getString(1)); }
                    catch (RuntimeException invalid) { continue; }
                    byte[] storageData = rows.getBytes(2);
                    byte[] armorData = rows.getBytes(13);
                    byte[] extraData = rows.getBytes(14);
                    if (storageData == null || storageData.length == 0 || storageData.length > 8 * 1_048_576
                            || (armorData != null && (armorData.length == 0 || armorData.length > 8 * 1_048_576))
                            || (extraData != null && (extraData.length == 0 || extraData.length > 8 * 1_048_576))) {
                        throw new SQLException("SourceAdmin staff-mode snapshot for " + uuid
                                + " has an invalid or oversized payload; no migration was applied.");
                    }
                    String mode = rows.getString(3);
                    if (mode == null || !List.of("SURVIVAL","CREATIVE","ADVENTURE","SPECTATOR")
                            .contains(mode.toUpperCase(java.util.Locale.ROOT))) {
                        throw new SQLException("SourceAdmin staff-mode snapshot for " + uuid + " has an invalid game mode.");
                    }
                    String world = bounded(rows.getString(4), 128, "");
                    double x = rows.getDouble(5), y = rows.getDouble(6), z = rows.getDouble(7);
                    float yaw = (float) rows.getDouble(8), pitch = (float) rows.getDouble(9);
                    if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                            || Math.abs(x) > 30_000_000D || Math.abs(z) > 30_000_000D
                            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                        throw new SQLException("SourceAdmin staff-mode snapshot for " + uuid + " has an invalid location.");
                    }
                    int allowFlight = rows.getInt(10), flying = rows.getInt(11), vanished = rows.getInt(12);
                    if ((allowFlight != 0 && allowFlight != 1) || (flying != 0 && flying != 1)
                            || (vanished != 0 && vanished != 1)) {
                        throw new SQLException("SourceAdmin staff-mode snapshot for " + uuid + " has invalid state flags.");
                    }
                    long created = rows.getLong(15);
                    if (created < 0) throw new SQLException("SourceAdmin staff-mode snapshot has an invalid timestamp.");
                    byte[] converted = encodeCoreStaffSnapshot(storageData, armorData, extraData, uuid);
                    String dataFingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                            concat(storageData, armorData, extraData)));
                    String playerName = uuid.toString();
                    if (tableExists(legacy, "players")) {
                        try (PreparedStatement nameQuery = legacy.prepareStatement("SELECT name FROM players WHERE uuid=?")) {
                            nameQuery.setString(1, uuid.toString());
                            try (ResultSet nameRow = nameQuery.executeQuery()) {
                                if (nameRow.next()) playerName = bounded(nameRow.getString(1), 64, uuid.toString());
                            }
                        }
                    }
                    staffMode.add(new StaffModeSnapshot(uuid, playerName, converted,
                            mode.toUpperCase(java.util.Locale.ROOT), world, x, y, z, yaw, pitch,
                            allowFlight == 1, flying == 1, vanished == 1, created, dataFingerprint));
                }
            }
        }

        String fingerprint = fingerprint(sourceKey, punishments, notes, audit, reports, reportComments,
                tickets, ticketMessages, suggestions, suggestionVotes, suggestionComments, preferences, inventorySnapshots, staffMode);
        return new Snapshot(sourceKey, fingerprint, List.copyOf(punishments), List.copyOf(notes),
                List.copyOf(audit), List.copyOf(reports), List.copyOf(reportComments), List.copyOf(tickets),
                List.copyOf(ticketMessages), List.copyOf(suggestions), List.copyOf(suggestionVotes),
                List.copyOf(suggestionComments), List.copyOf(preferences), List.copyOf(inventorySnapshots), List.copyOf(staffMode));
    }

    private static List<SnapshotItem> decodeInventorySnapshot(byte[] raw, long snapshotId) throws Exception {
        ItemStack[] contents;
        String encoded = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.startsWith("SOURCEADMIN-ITEMS-V1\\n")) {
            YamlConfiguration yaml = new YamlConfiguration();
            try {
                yaml.loadFromString(encoded.substring("SOURCEADMIN-ITEMS-V1\\n".length()));
            } catch (InvalidConfigurationException invalid) {
                throw new SQLException("SourceAdmin snapshot #" + snapshotId + " contains malformed inventory YAML.", invalid);
            }
            if (yaml.getInt("version", -1) != 1) {
                throw new SQLException("SourceAdmin snapshot #" + snapshotId + " uses an unsupported inventory format.");
            }
            List<?> rawItems = yaml.getList("items");
            if (rawItems == null || rawItems.size() > 128) {
                throw new SQLException("SourceAdmin snapshot has a missing or excessive inventory slot list.");
            }
            contents = new ItemStack[rawItems.size()];
            for (int i = 0; i < rawItems.size(); i++) {
                if (!(rawItems.get(i) instanceof Map<?, ?> rawItem)) {
                    throw new SQLException("SourceAdmin snapshot #" + snapshotId + " has a malformed item slot " + i);
                }
                Map<String, Object> serialized = new java.util.LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : rawItem.entrySet()) {
                    if (entry.getKey() != null) serialized.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                try {
                    contents[i] = ItemStack.deserialize(serialized);
                    if (contents[i] == null) throw new IllegalArgumentException("Deserializer returned null.");
                } catch (RuntimeException invalid) {
                    throw new SQLException("SourceAdmin snapshot #" + snapshotId + " contains an invalid item at slot " + i, invalid);
                }
            }
        } else {
            try {
                java.lang.reflect.Method decode = ItemStack.class.getMethod("deserializeItemsFromBytes", byte[].class);
                contents = (ItemStack[]) decode.invoke(null, (Object) raw);
            } catch (NoSuchMethodException unsupported) {
                throw new SQLException("SourceAdmin snapshot #" + snapshotId
                        + " uses legacy Paper NBT. Run SourceAdmin once on Paper to convert it to portable format before migration.", unsupported);
            } catch (ReflectiveOperationException invalid) {
                throw new SQLException("Could not decode legacy Paper snapshot #" + snapshotId, invalid);
            }
        }
        if (contents == null || contents.length > 128) {
            throw new SQLException("SourceAdmin snapshot #" + snapshotId + " has an invalid inventory slot count.");
        }
        List<SnapshotItem> result = new ArrayList<>();
        int totalBytes = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.getType().isAir()) continue;
            String container;
            int mappedSlot;
            if (slot < 36) { container = "storage"; mappedSlot = slot; }
            else if (slot < 40) { container = "armor"; mappedSlot = slot - 36; }
            else if (slot == 40) { container = "offhand"; mappedSlot = 0; }
            else throw new SQLException("SourceAdmin snapshot #" + snapshotId + " has an unsupported slot " + slot);
            byte[] data;
            try { data = item.serializeAsBytes(); }
            catch (RuntimeException invalid) {
                throw new SQLException("Could not convert item in SourceAdmin snapshot #" + snapshotId, invalid);
            }
            if (data == null || data.length == 0 || data.length > 1_048_576 || totalBytes + data.length > 8 * 1_048_576) {
                throw new SQLException("SourceAdmin snapshot #" + snapshotId + " exceeds the safe item payload budget.");
            }
            totalBytes += data.length;
            result.add(new SnapshotItem(container, mappedSlot, data));
        }
        return List.copyOf(result);
    }

    private static SnapshotImportCount importInventorySnapshots(Connection connection,
                                                                  List<InventorySnapshot> rows) throws SQLException {
        int snapshots = 0, items = 0;
        try (PreparedStatement insertSnapshot = connection.prepareStatement(
                "INSERT INTO sourcecore_player_snapshots(target_uuid,target_name,actor_uuid,actor_name,reason,created_at) "
                        + "VALUES(?,?,NULL,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS);
             PreparedStatement insertItem = connection.prepareStatement(
                     "INSERT INTO sourcecore_player_snapshot_items(snapshot_id,container,slot,item_data) VALUES(?,?,?,?)")) {
            for (InventorySnapshot row : rows) {
                if (row.restored()) continue; // Legacy one-shot restores stay consumed; source rows remain untouched.
                insertSnapshot.setString(1, row.target().toString());
                insertSnapshot.setString(2, row.targetName());
                insertSnapshot.setString(3, row.createdBy());
                insertSnapshot.setString(4, "SourceAdmin legacy snapshot #" + row.sourceId()
                        + " (" + row.kind() + ")");
                insertSnapshot.setLong(5, row.createdAt());
                insertSnapshot.executeUpdate();
                long targetId;
                try (ResultSet keys = insertSnapshot.getGeneratedKeys()) {
                    if (!keys.next()) throw new SQLException("Could not allocate SourceCore inventory snapshot ID.");
                    targetId = keys.getLong(1);
                }
                for (SnapshotItem item : row.items()) {
                    insertItem.setLong(1, targetId);
                    insertItem.setString(2, item.container());
                    insertItem.setInt(3, item.slot());
                    insertItem.setBytes(4, item.data());
                    insertItem.addBatch();
                    items++;
                }
                if (!row.items().isEmpty()) insertItem.executeBatch();
                insertItem.clearBatch();
                snapshots++;
            }
        }
        return new SnapshotImportCount(snapshots, items);
    }

    private static int importPreferences(Connection connection, List<Preference> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO player_data(uuid,name,name_lower,language,ptime,ptime_relative,pweather,"
                        + "hide_players,sounds,notifications,actionbar,first_join,last_seen,playtime_ticks) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (Preference row : rows) {
                insert.setString(1, row.uuid().toString());
                insert.setString(2, row.name());
                insert.setString(3, row.name().toLowerCase(java.util.Locale.ROOT));
                if (row.language() == null) insert.setNull(4, java.sql.Types.VARCHAR);
                else insert.setString(4, row.language());
                insert.setLong(5, -1L);
                insert.setInt(6, 0);
                insert.setNull(7, java.sql.Types.VARCHAR);
                insert.setInt(8, 0);
                insert.setInt(9, row.soundsEnabled() ? 1 : 0);
                insert.setInt(10, 1);
                insert.setInt(11, 1);
                insert.setLong(12, row.firstJoin());
                insert.setLong(13, row.lastSeen());
                insert.setLong(14, 0L);
                count += insert.executeUpdate();
            }
        }
        return count;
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

    private static Map<Long, Long> importReports(Connection connection, List<Report> rows) throws SQLException {
        Map<Long, Long> ids = new HashMap<>();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_reports(reporter_uuid,reporter_name,target_uuid,target_name,reason,description,status,"
                        + "world,x,y,z,assigned_uuid,assigned_name,resolution,created_at,updated_at,reporter_notified) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            for (Report row : rows) {
                insert.setString(1, row.reporter().toString());
                insert.setString(2, row.reporterName());
                insert.setString(3, row.target().toString());
                insert.setString(4, row.targetName());
                insert.setString(5, row.reason());
                insert.setString(6, row.description());
                insert.setString(7, row.status());
                if (row.world() == null) {
                    insert.setNull(8, java.sql.Types.VARCHAR);
                    insert.setNull(9, java.sql.Types.REAL);
                    insert.setNull(10, java.sql.Types.REAL);
                    insert.setNull(11, java.sql.Types.REAL);
                } else {
                    insert.setString(8, row.world());
                    setNullableDouble(insert, 9, row.x());
                    setNullableDouble(insert, 10, row.y());
                    setNullableDouble(insert, 11, row.z());
                }
                if (row.assigned() == null) insert.setNull(12, java.sql.Types.VARCHAR);
                else insert.setString(12, row.assigned().toString());
                insert.setString(13, row.assignedName());
                insert.setString(14, row.resolution());
                insert.setLong(15, row.createdAt());
                insert.setLong(16, row.updatedAt());
                insert.setInt(17, row.notified() ? 1 : 0);
                insert.executeUpdate();
                ids.put(row.sourceId(), generatedId(connection, insert));
            }
        }
        return ids;
    }

    private static int importReportComments(Connection connection, Map<Long, Long> ids,
                                             List<ReportComment> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_report_comments(report_id,author_uuid,author_name,text,created_at) VALUES(?,?,?,?,?)")) {
            for (ReportComment row : rows) {
                Long reportId = ids.get(row.sourceId());
                if (reportId == null) continue;
                insert.setLong(1, reportId);
                if (row.author() == null) insert.setNull(2, java.sql.Types.VARCHAR);
                else insert.setString(2, row.author().toString());
                insert.setString(3, row.authorName());
                insert.setString(4, row.text());
                insert.setLong(5, row.createdAt());
                count += insert.executeUpdate();
            }
        }
        return count;
    }

    private static Map<Long, Long> importTickets(Connection connection, List<Ticket> rows) throws SQLException {
        Map<Long, Long> ids = new HashMap<>();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_helpop_tickets(player_uuid,player_name,subject,priority,status,assigned_uuid,"
                        + "assigned_name,created_at,updated_at,category) VALUES(?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            for (Ticket row : rows) {
                insert.setString(1, row.player().toString());
                insert.setString(2, row.playerName());
                insert.setString(3, row.subject());
                insert.setString(4, row.priority());
                insert.setString(5, row.status());
                if (row.assigned() == null) insert.setNull(6, java.sql.Types.VARCHAR);
                else insert.setString(6, row.assigned().toString());
                insert.setString(7, row.assignedName());
                insert.setLong(8, row.createdAt());
                insert.setLong(9, row.updatedAt());
                insert.setString(10, row.category());
                insert.executeUpdate();
                ids.put(row.sourceId(), generatedId(connection, insert));
            }
        }
        return ids;
    }

    private static int importTicketMessages(Connection connection, Map<Long, Long> ids,
                                             List<TicketMessage> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_helpop_messages(ticket_id,author_uuid,author_name,staff,message,created_at,player_notified) "
                        + "VALUES(?,?,?,?,?,?,?)")) {
            for (TicketMessage row : rows) {
                Long ticketId = ids.get(row.sourceId());
                if (ticketId == null) continue;
                insert.setLong(1, ticketId);
                if (row.author() == null) insert.setNull(2, java.sql.Types.VARCHAR);
                else insert.setString(2, row.author().toString());
                insert.setString(3, row.authorName());
                insert.setInt(4, row.staff() ? 1 : 0);
                insert.setString(5, row.text());
                insert.setLong(6, row.createdAt());
                insert.setInt(7, row.notified() ? 1 : 0);
                count += insert.executeUpdate();
            }
        }
        return count;
    }

    private static Map<Long, Long> importSuggestions(Connection connection, List<Suggestion> rows) throws SQLException {
        Map<Long, Long> ids = new HashMap<>();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_suggestions(author_uuid,author_name,category,text,text_norm,status,response,"
                        + "created_at,updated_at,author_notified) VALUES(?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            for (Suggestion row : rows) {
                insert.setString(1, row.author().toString());
                insert.setString(2, row.authorName());
                insert.setString(3, row.category());
                insert.setString(4, row.text());
                insert.setString(5, row.normalized());
                insert.setString(6, row.status());
                insert.setString(7, row.response());
                insert.setLong(8, row.createdAt());
                insert.setLong(9, row.updatedAt());
                insert.setInt(10, row.notified() ? 1 : 0);
                insert.executeUpdate();
                ids.put(row.sourceId(), generatedId(connection, insert));
            }
        }
        return ids;
    }

    private static int importSuggestionVotes(Connection connection, Map<Long, Long> ids,
                                              List<SuggestionVote> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_suggestion_votes(suggestion_id,voter_uuid,created_at) VALUES(?,?,?)")) {
            for (SuggestionVote row : rows) {
                Long suggestionId = ids.get(row.sourceId());
                if (suggestionId == null) continue;
                insert.setLong(1, suggestionId);
                insert.setString(2, row.voter().toString());
                insert.setLong(3, row.createdAt());
                count += insert.executeUpdate();
            }
        }
        return count;
    }

    private static int importSuggestionComments(Connection connection, Map<Long, Long> ids,
                                                 List<SuggestionComment> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_suggestion_comments(suggestion_id,author_uuid,author_name,text,created_at) "
                        + "VALUES(?,?,?,?,?)")) {
            for (SuggestionComment row : rows) {
                Long suggestionId = ids.get(row.sourceId());
                if (suggestionId == null) continue;
                insert.setLong(1, suggestionId);
                if (row.author() == null) insert.setNull(2, java.sql.Types.VARCHAR);
                else insert.setString(2, row.author().toString());
                insert.setString(3, row.authorName());
                insert.setString(4, row.text());
                insert.setLong(5, row.createdAt());
                count += insert.executeUpdate();
            }
        }
        return count;
    }

    private static long generatedId(Connection connection, PreparedStatement insert) throws SQLException {
        try (ResultSet keys = insert.getGeneratedKeys()) {
            if (keys.next()) return keys.getLong(1);
        }
        try (Statement query = connection.createStatement();
             ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
            if (!row.next()) throw new SQLException("Legacy import insert did not return a generated ID.");
            return row.getLong(1);
        }
    }

    private static void setNullableDouble(PreparedStatement statement, int index, Double value) throws SQLException {
        if (value == null || !Double.isFinite(value)) statement.setNull(index, java.sql.Types.REAL);
        else statement.setDouble(index, value);
    }

    private static Double nullableDouble(ResultSet rows, int index) throws SQLException {
        double value = rows.getDouble(index);
        return rows.wasNull() || !Double.isFinite(value) ? null : value;
    }

    private static String mapReportStatus(String raw) {
        return switch (raw == null ? "" : raw.toUpperCase(java.util.Locale.ROOT)) {
            case "IN_REVIEW" -> "IN_REVIEW";
            case "RESOLVED", "REJECTED", "DUPLICATE" -> "RESOLVED";
            default -> "OPEN";
        };
    }

    private static String mapHelpopStatus(String raw) {
        return switch (raw == null ? "" : raw.toUpperCase(java.util.Locale.ROOT)) {
            case "CLAIMED", "IN_PROGRESS" -> "IN_PROGRESS";
            case "RESOLVED", "CLOSED" -> "CLOSED";
            default -> "OPEN";
        };
    }

    private static String mapPriority(String raw) {
        return switch (raw == null ? "" : raw.toUpperCase(java.util.Locale.ROOT)) {
            case "LOW", "HIGH", "URGENT" -> raw.toUpperCase(java.util.Locale.ROOT);
            default -> "NORMAL";
        };
    }

    private static String mapSuggestionStatus(String raw) {
        return switch (raw == null ? "" : raw.toUpperCase(java.util.Locale.ROOT)) {
            case "APPROVED", "PLANNED" -> "PLANNED";
            case "IMPLEMENTED" -> "IMPLEMENTED";
            case "REJECTED", "DECLINED" -> "DECLINED";
            default -> "OPEN";
        };
    }

    private static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) if (column.equalsIgnoreCase(rows.getString("name"))) return true;
        }
        return false;
    }

    private static byte[] concat(byte[] first, byte[] second, byte[] third) {
        int length = (first == null ? 0 : first.length) + (second == null ? 0 : second.length)
                + (third == null ? 0 : third.length);
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] part : new byte[][]{first, second, third}) {
            if (part == null) continue;
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }

    /** Converts SourceAdmin's portable YAML / Paper legacy arrays into Core's bounded 42-slot snapshot. */
    private static byte[] encodeCoreStaffSnapshot(byte[] storageData, byte[] armorData, byte[] extraData, UUID uuid)
            throws Exception {
        ItemStack[] raw = decodeSourceAdminItems(storageData, uuid);
        ItemStack[] storage = copyItems(raw, 0, 36);
        ItemStack[] legacyArmor = copyItems(raw, 36, 4);
        ItemStack[] legacyExtra = copyItems(raw, 40, 1);
        ItemStack[] armor = armorData == null ? legacyArmor : copyItems(decodeSourceAdminItems(armorData, uuid), 0, 4);
        ItemStack[] extra = extraData == null ? legacyExtra : copyItems(decodeSourceAdminItems(extraData, uuid), 0, 1);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x5343534D);
            out.writeInt(1);
            out.writeInt(42);
            for (int slot = 0; slot < 42; slot++) {
                ItemStack item = slot < 36 ? storage[slot] : slot < 40 ? armor[slot - 36]
                        : slot == 40 ? extra[0] : null;
                if (item == null || item.getType().isAir()) {
                    out.writeBoolean(false);
                    continue;
                }
                byte[] payload = item.serializeAsBytes();
                if (payload.length == 0 || payload.length > 1_048_576) {
                    throw new SQLException("SourceAdmin staff-mode inventory contains an invalid item payload for " + uuid);
                }
                out.writeBoolean(true);
                out.writeInt(payload.length);
                out.write(payload);
                if (bytes.size() > 8 * 1_048_576) {
                    throw new SQLException("Converted SourceAdmin staff-mode snapshot exceeds the 8 MiB limit for " + uuid);
                }
            }
        }
        byte[] result = bytes.toByteArray();
        if (result.length > 8 * 1_048_576) throw new SQLException("Converted SourceAdmin staff snapshot exceeds 8 MiB.");
        return result;
    }

    private static ItemStack[] copyItems(ItemStack[] source, int offset, int length) {
        ItemStack[] result = new ItemStack[length];
        if (source == null) return result;
        for (int i = 0; i < length && offset + i < source.length; i++) result[i] = source[offset + i];
        return result;
    }

    private static ItemStack[] decodeSourceAdminItems(byte[] data, UUID uuid) throws Exception {
        if (data == null || data.length == 0 || data.length > 8 * 1_048_576) {
            throw new SQLException("SourceAdmin staff-mode inventory payload is empty or oversized for " + uuid);
        }
        String encoded = new String(data, java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.startsWith("SOURCEADMIN-ITEMS-V1\\n")) {
            YamlConfiguration yaml = new YamlConfiguration();
            try {
                yaml.loadFromString(encoded.substring("SOURCEADMIN-ITEMS-V1\\n".length()));
            } catch (InvalidConfigurationException invalid) {
                throw new SQLException("SourceAdmin staff-mode inventory YAML is malformed for " + uuid, invalid);
            }
            if (yaml.getInt("version", -1) != 1) throw new SQLException("Unsupported SourceAdmin staff inventory version.");
            List<?> rawItems = yaml.getList("items");
            if (rawItems == null || rawItems.size() > 128) throw new SQLException("SourceAdmin staff inventory has invalid slot count.");
            ItemStack[] result = new ItemStack[rawItems.size()];
            for (int i = 0; i < rawItems.size(); i++) {
                if (!(rawItems.get(i) instanceof Map<?, ?> rawItem)) {
                    throw new SQLException("SourceAdmin staff inventory contains a malformed item slot.");
                }
                Map<String, Object> serialized = new java.util.LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : rawItem.entrySet()) {
                    if (entry.getKey() != null) serialized.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                try {
                    result[i] = ItemStack.deserialize(serialized);
                } catch (RuntimeException invalid) {
                    throw new SQLException("SourceAdmin staff inventory contains an invalid item slot.", invalid);
                }
            }
            return result;
        }
        try {
            java.lang.reflect.Method decode = ItemStack.class.getMethod("deserializeItemsFromBytes", byte[].class);
            return (ItemStack[]) decode.invoke(null, (Object) data);
        } catch (NoSuchMethodException unsupported) {
            throw new SQLException("Legacy Paper staff-mode NBT cannot be imported on Spigot; a one-time Paper conversion is required.", unsupported);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new SQLException("Could not convert SourceAdmin legacy Paper staff-mode inventory.", failure);
        }
    }

    private static int importStaffMode(Connection connection, List<StaffModeSnapshot> rows) throws SQLException {
        int count = 0;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_staff_mode_sessions(player_uuid,player_name,snapshot_data,game_mode,"
                        + "allow_flight,flying,invulnerable,collidable,can_pickup,state,created_at,updated_at,last_error,"
                        + "world,x,y,z,yaw,pitch,vanished_before) VALUES(?,?,?,?,?,?,?, ?,?,'RESTORING',?,?,NULL,?,?,?,?,?,?,?)")) {
            for (StaffModeSnapshot row : rows) {
                insert.setString(1, row.uuid().toString());
                insert.setString(2, row.playerName());
                insert.setBytes(3, row.snapshot());
                insert.setString(4, row.gameMode());
                insert.setInt(5, row.allowFlight() ? 1 : 0);
                insert.setInt(6, row.flying() ? 1 : 0);
                insert.setInt(7, 0);
                insert.setInt(8, 1);
                insert.setInt(9, 1);
                insert.setLong(10, row.createdAt());
                insert.setLong(11, System.currentTimeMillis());
                insert.setString(12, row.world());
                insert.setDouble(13, row.x());
                insert.setDouble(14, row.y());
                insert.setDouble(15, row.z());
                insert.setDouble(16, row.yaw());
                insert.setDouble(17, row.pitch());
                insert.setInt(18, row.vanishedBefore() ? 1 : 0);
                count += insert.executeUpdate();
            }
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

    private static long countRows(Connection connection, String table) throws SQLException {
        try (Statement query = connection.createStatement();
             ResultSet row = query.executeQuery("SELECT COUNT(*) FROM " + table)) {
            if (!row.next()) return 0L;
            return row.getLong(1);
        }
    }

    private static void requireBoundedCount(Connection connection, String table) throws SQLException {
        if (countRows(connection, table) > MAX_ROWS_PER_TABLE) {
            throw new SQLException("SourceAdmin " + table + " table exceeds safe import bound.");
        }
    }

    private static String fingerprint(String sourceKey, List<Punishment> punishments, List<Note> notes,
                                      List<Audit> audit, List<Report> reports,
                                      List<ReportComment> reportComments, List<Ticket> tickets,
                                      List<TicketMessage> ticketMessages, List<Suggestion> suggestions,
                                      List<SuggestionVote> suggestionVotes, List<SuggestionComment> suggestionComments,
                                      List<Preference> preferences, List<InventorySnapshot> inventorySnapshots,
                                      List<StaffModeSnapshot> staffMode) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(sourceKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Punishment row : punishments) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Note row : notes) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Audit row : audit) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Report row : reports) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (ReportComment row : reportComments) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Ticket row : tickets) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (TicketMessage row : ticketMessages) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Suggestion row : suggestions) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (SuggestionVote row : suggestionVotes) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (SuggestionComment row : suggestionComments) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Preference row : preferences) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (InventorySnapshot row : inventorySnapshots) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (StaffModeSnapshot row : staffMode) digest.update(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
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

    private static String boundedText(String raw, int maximum, String fallback) {
        String value = raw == null || raw.isBlank() ? fallback : raw;
        if (value.length() > maximum || value.chars().anyMatch(ch ->
                Character.isISOControl(ch) && ch != '\\n' && ch != '\\r' && ch != '\\t')) {
            throw new IllegalArgumentException("Legacy text exceeds safe bounds.");
        }
        return value;
    }

    private static String boundedNullableText(String raw, int maximum) {
        if (raw == null) return null;
        if (raw.length() > maximum || raw.chars().anyMatch(ch ->
                Character.isISOControl(ch) && ch != '\\n' && ch != '\\r' && ch != '\\t')) {
            throw new IllegalArgumentException("Legacy text exceeds safe bounds.");
        }
        return raw;
    }

    private static String boundedNullable(String raw, int maximum) {
        if (raw == null) return null;
        if (raw.length() > maximum || raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Legacy field exceeds safe bounds.");
        }
        return raw;
    }
}
