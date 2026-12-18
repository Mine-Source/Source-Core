package dev.sourcecore.audit;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Shared, bounded audit journal for privileged and economy-affecting operations.
 * Records are append-only; callers never block the server thread on SQLite.
 */
public final class AuditService {

    public record AuditEntry(String id, UUID actor, String actorName, String action,
                             String target, String outcome, String details, long createdAt) { }

    private static final int MAX_RECENT = 100;
    private static final int MAX_RETAINED = 100_000;
    private static final long RETENTION_MILLIS = 90L * 24L * 60L * 60L * 1000L;

    private final SourceCorePlugin plugin;
    private volatile boolean running;
    private BukkitTask pruneTask;

    public AuditService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (running) return;
        running = true;
        prune();
        pruneTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::prune,
                20L * 60L * 60L, 20L * 60L * 60L * 24L);
    }

    public void stop() {
        running = false;
        if (pruneTask != null) {
            pruneTask.cancel();
            pruneTask = null;
        }
    }

    public CompletableFuture<Boolean> record(UUID actor, String actorName, String action,
                                             String target, String outcome, String details) {
        String safeAction = clean(action, 64).toLowerCase(Locale.ROOT);
        if (!safeAction.matches("[a-z0-9_.:-]{1,64}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid audit action."));
        }
        String safeActor = clean(actorName == null || actorName.isBlank() ? "CONSOLE" : actorName, 64);
        String safeTarget = clean(target == null || target.isBlank() ? "-" : target, 128);
        String safeOutcome = clean(outcome == null || outcome.isBlank() ? "INFO" : outcome, 24)
                .toUpperCase(Locale.ROOT);
        if (!List.of("SUCCESS", "FAILURE", "DENIED", "INFO", "MANUAL_REVIEW").contains(safeOutcome)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid audit outcome."));
        }
        String safeDetails = clean(details == null ? "" : details, 2048);
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_audit_log(id,actor_uuid,actor_name,action,target,outcome,details,created_at)"
                            + " VALUES(?,?,?,?,?,?,?,?)")) {
                insert.setString(1, id);
                insert.setString(2, actor == null ? null : actor.toString());
                insert.setString(3, safeActor);
                insert.setString(4, safeAction);
                insert.setString(5, safeTarget);
                insert.setString(6, safeOutcome);
                insert.setString(7, safeDetails);
                insert.setLong(8, now);
                insert.executeUpdate();
            }
            return true;
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.WARNING, "Could not persist audit record " + safeAction, unwrap(failure));
            return false;
        });
    }

    public CompletableFuture<List<AuditEntry>> recent(int requestedLimit) {
        int limit = Math.max(1, Math.min(MAX_RECENT, requestedLimit));
        return plugin.database().supply(connection -> {
            List<AuditEntry> entries = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,actor_uuid,actor_name,action,target,outcome,details,created_at "
                            + "FROM sourcecore_audit_log ORDER BY created_at DESC,id DESC LIMIT ?")) {
                query.setInt(1, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) entries.add(map(rows));
                }
            }
            return List.copyOf(entries);
        });
    }

    public CompletableFuture<List<AuditEntry>> byActor(UUID actor, int requestedLimit) {
        int limit = Math.max(1, Math.min(MAX_RECENT, requestedLimit));
        return plugin.database().supply(connection -> {
            List<AuditEntry> entries = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,actor_uuid,actor_name,action,target,outcome,details,created_at "
                            + "FROM sourcecore_audit_log WHERE actor_uuid=? ORDER BY created_at DESC LIMIT ?")) {
                query.setString(1, actor.toString());
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) entries.add(map(rows));
                }
            }
            return List.copyOf(entries);
        });
    }

    private void prune() {
        if (!running) return;
        long cutoff = System.currentTimeMillis() - RETENTION_MILLIS;
        plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_audit_log WHERE created_at<? OR id NOT IN "
                            + "(SELECT id FROM sourcecore_audit_log ORDER BY created_at DESC LIMIT ?)")) {
                delete.setLong(1, cutoff);
                delete.setInt(2, MAX_RETAINED);
                return delete.executeUpdate();
            }
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.WARNING, "Audit retention cleanup failed.", unwrap(failure));
            return 0;
        });
    }

    private static AuditEntry map(ResultSet row) throws SQLException {
        String actor = row.getString(2);
        UUID uuid = null;
        if (actor != null && !actor.isBlank()) {
            try {
                uuid = UUID.fromString(actor);
            } catch (IllegalArgumentException invalidLegacyActor) {
                // Keep the audit entry visible even if a legacy/manual row has a malformed actor UUID.
            }
        }
        return new AuditEntry(row.getString(1), uuid, row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), row.getString(7), row.getLong(8));
    }

    private static String clean(String value, int maxLength) {
        StringBuilder result = new StringBuilder(Math.min(value.length(), maxLength));
        for (int i = 0; i < value.length() && result.length() < maxLength; i++) {
            char ch = value.charAt(i);
            if (!Character.isISOControl(ch)) result.append(ch);
        }
        return result.toString();
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
