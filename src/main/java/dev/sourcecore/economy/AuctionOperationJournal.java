package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Durable state journal for multi-resource auction operations.
 *
 * This class intentionally does not perform economy or item mutations. Callers must persist
 * intent before reserving funds, then advance the journal only after each idempotent side effect.
 * Recovery code can safely replay operations by their stable operation/escrow/delivery IDs.
 */
public final class AuctionOperationJournal {
    public enum State {
        PREPARED,
        FUNDS_RESERVED,
        APPLIED,
        DELIVERY_PENDING,
        REFUND_PENDING,
        REFUNDED,
        COMPLETED,
        MANUAL_REVIEW
    }

    public record Operation(String operationId, long auctionId, String kind, String actor,
                            String escrowId, String previousEscrowId, BigDecimal amount,
                            String currency, String payloadHash, Integer expectedBidCount,
                            State state, long createdAt, long updatedAt, String lastError) { }

    private final SourceCorePlugin plugin;

    public AuctionOperationJournal(SourceCorePlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /** Inserts an intent exactly once. Reusing an ID with different data is rejected. */
    public CompletableFuture<Operation> prepare(Operation operation) {
        validate(operation);
        if (operation.state() != State.PREPARED) {
            throw new IllegalArgumentException("New auction operations must start in PREPARED.");
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT auction_id,kind,actor,escrow_id,previous_escrow_id,amount,currency,"
                            + "payload_hash,expected_bid_count,state,created_at,updated_at,last_error "
                            + "FROM sourcecore_economy_auction_operations WHERE operation_id=?")) {
                query.setString(1, operation.operationId());
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) {
                        Operation existing = map(operation.operationId(), row);
                        if (!sameIntent(existing, operation)) {
                            throw new SQLException("Auction operation ID was reused with different intent.");
                        }
                        return existing;
                    }
                }
            }
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT operation_id,state FROM sourcecore_economy_auction_operations "
                            + "WHERE auction_id=? AND state NOT IN ('REFUNDED','COMPLETED') LIMIT 1")) {
                pending.setLong(1, operation.auctionId());
                try (ResultSet row = pending.executeQuery()) {
                    if (row.next()) {
                        throw new SQLException("Auction " + operation.auctionId()
                                + " has an unresolved operation " + row.getString(1)
                                + " in state " + row.getString(2) + ".");
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_auction_operations(operation_id,auction_id,kind,actor,"
                            + "escrow_id,previous_escrow_id,amount,currency,payload_hash,expected_bid_count,"
                            + "state,created_at,updated_at,last_error) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,NULL)")) {
                int i = 1;
                insert.setString(i++, operation.operationId());
                insert.setLong(i++, operation.auctionId());
                insert.setString(i++, operation.kind());
                insert.setString(i++, operation.actor());
                insert.setString(i++, operation.escrowId());
                insert.setString(i++, operation.previousEscrowId());
                insert.setString(i++, operation.amount() == null ? null : operation.amount().toPlainString());
                insert.setString(i++, operation.currency());
                insert.setString(i++, operation.payloadHash());
                if (operation.expectedBidCount() == null) insert.setNull(i++, java.sql.Types.INTEGER);
                else insert.setInt(i++, operation.expectedBidCount());
                insert.setString(i++, State.PREPARED.name());
                insert.setLong(i++, operation.createdAt());
                insert.setLong(i, operation.updatedAt());
                insert.executeUpdate();
            }
            return operation;
        });
    }

    /** Compare-and-set state transition; duplicate transition to the same state is idempotent. */
    public CompletableFuture<Boolean> transition(String operationId, State expected, State next, String error) {
        requireId(operationId);
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        if (!allowed(expected, next)) {
            throw new IllegalArgumentException("Illegal auction operation transition: " + expected + " -> " + next);
        }
        String safeError = error == null ? null : error.substring(0, Math.min(1000, error.length()));
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auction_operations SET state=?,updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state=?")) {
                update.setString(1, next.name());
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, safeError);
                update.setString(4, operationId);
                update.setString(5, expected.name());
                if (update.executeUpdate() == 1) return true;
            }
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT state FROM sourcecore_economy_auction_operations WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    return row.next() && next.name().equals(row.getString(1));
                }
            }
        });
    }

    /** Oldest-first bounded recovery queue. Terminal operations are never returned. */
    public record RecoveryPage(List<Operation> operations, int rowsRead, long lastCreatedAt,
                               String lastOperationId) { }

    public CompletableFuture<List<Operation>> recoverable(int requestedLimit) {
        return recoverablePage(requestedLimit, 0L, "").thenApply(RecoveryPage::operations);
    }

    public CompletableFuture<List<Operation>> recoverable(int requestedLimit, long afterCreatedAt, String afterOperationId) {
        return recoverablePage(requestedLimit, afterCreatedAt, afterOperationId).thenApply(RecoveryPage::operations);
    }

    /** Cursor-based recovery page quarantines corrupt rows and advances over every selected source row. */
    public CompletableFuture<RecoveryPage> recoverablePage(int requestedLimit, long afterCreatedAt, String afterOperationId) {
        int limit = Math.max(1, Math.min(250, requestedLimit));
        String cursor = afterOperationId == null ? "" : afterOperationId;
        long cursorTime = Math.max(0L, afterCreatedAt);
        return plugin.database().supply(connection -> {
            List<Operation> operations = new ArrayList<>();
            List<String> corruptIds = new ArrayList<>();
            int rowsRead = 0;
            long lastCreatedAt = cursorTime;
            String lastOperationId = cursor;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,auction_id,kind,actor,escrow_id,previous_escrow_id,amount,currency,payload_hash,"
                            + "expected_bid_count,state,created_at,updated_at,last_error "
                            + "FROM sourcecore_economy_auction_operations "
                            + "WHERE kind='BID' AND state NOT IN ('REFUNDED','COMPLETED','MANUAL_REVIEW') "
                            + "AND (created_at>? OR (created_at=? AND operation_id>?)) "
                            + "ORDER BY created_at ASC,operation_id ASC LIMIT ?")) {
                query.setLong(1, cursorTime);
                query.setLong(2, cursorTime);
                query.setString(3, cursor);
                query.setInt(4, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        rowsRead++;
                        String operationId = rows.getString("operation_id");
                        lastCreatedAt = rows.getLong("created_at");
                        lastOperationId = operationId;
                        try {
                            operations.add(map(operationId, rows));
                        } catch (SQLException | RuntimeException corrupt) {
                            if (operationId != null && !operationId.isBlank()) corruptIds.add(operationId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Corrupt auction operation journal row; quarantined for manual review.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auction_operations SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state NOT IN ('REFUNDED','COMPLETED','MANUAL_REVIEW')")) {
                for (String operationId : corruptIds) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Corrupt operation journal data; manual reconciliation required.");
                    quarantine.setString(3, operationId);
                    quarantine.addBatch();
                }
                if (!corruptIds.isEmpty()) quarantine.executeBatch();
            }
            return new RecoveryPage(List.copyOf(operations), rowsRead, lastCreatedAt, lastOperationId);
        });
    }

    public CompletableFuture<List<Operation>> manualReview(int requestedLimit) {
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return plugin.database().supply(connection -> {
            List<Operation> operations = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,auction_id,kind,actor,escrow_id,previous_escrow_id,amount,currency,payload_hash,"
                            + "expected_bid_count,state,created_at,updated_at,last_error "
                            + "FROM sourcecore_economy_auction_operations WHERE state='MANUAL_REVIEW' "
                            + "ORDER BY updated_at ASC,operation_id ASC LIMIT ?")) {
                query.setInt(1, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String operationId = rows.getString("operation_id");
                        try {
                            operations.add(map(operationId, rows));
                        } catch (SQLException | RuntimeException corrupt) {
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Auction manual-review row is malformed and remains preserved: " + operationId, corrupt);
                        }
                    }
                }
            }
            return List.copyOf(operations);
        });
    }

    private static Operation map(String id, ResultSet row) throws SQLException {
        String rawAmount = row.getString("amount");
        int expected = row.getInt("expected_bid_count");
        Integer expectedCount = row.wasNull() ? null : expected;
        return new Operation(id, row.getLong("auction_id"), row.getString("kind"), row.getString("actor"),
                row.getString("escrow_id"), row.getString("previous_escrow_id"),
                rawAmount == null ? null : new BigDecimal(rawAmount), row.getString("currency"),
                row.getString("payload_hash"), expectedCount, State.valueOf(row.getString("state")),
                row.getLong("created_at"), row.getLong("updated_at"), row.getString("last_error"));
    }

    private static boolean sameIntent(Operation a, Operation b) {
        return a.auctionId() == b.auctionId() && a.kind().equals(b.kind()) && a.actor().equals(b.actor())
                && Objects.equals(a.escrowId(), b.escrowId())
                && Objects.equals(a.previousEscrowId(), b.previousEscrowId())
                && (a.amount() == null ? b.amount() == null : b.amount() != null && a.amount().compareTo(b.amount()) == 0)
                && Objects.equals(a.currency(), b.currency())
                && Objects.equals(a.payloadHash(), b.payloadHash())
                && Objects.equals(a.expectedBidCount(), b.expectedBidCount());
    }

    private static boolean allowed(State from, State to) {
        return switch (from) {
            case PREPARED -> to == State.FUNDS_RESERVED || to == State.REFUND_PENDING
                    || to == State.MANUAL_REVIEW;
            case FUNDS_RESERVED -> to == State.APPLIED || to == State.REFUND_PENDING
                    || to == State.MANUAL_REVIEW;
            case APPLIED -> to == State.DELIVERY_PENDING || to == State.COMPLETED
                    || to == State.MANUAL_REVIEW;
            case DELIVERY_PENDING -> to == State.COMPLETED || to == State.MANUAL_REVIEW;
            case REFUND_PENDING -> to == State.REFUNDED || to == State.MANUAL_REVIEW;
            case REFUNDED, COMPLETED, MANUAL_REVIEW -> false;
        };
    }

    private static void validate(Operation operation) {
        Objects.requireNonNull(operation, "operation");
        requireId(operation.operationId());
        if (operation.auctionId() <= 0) throw new IllegalArgumentException("Invalid auction ID.");
        requireText(operation.kind(), "kind", 32);
        requireText(operation.actor(), "actor", 128);
        if (operation.escrowId() != null) requireText(operation.escrowId(), "escrowId", 96);
        if (operation.previousEscrowId() != null) requireText(operation.previousEscrowId(), "previousEscrowId", 96);
        if (operation.amount() != null && operation.amount().signum() <= 0)
            throw new IllegalArgumentException("Auction operation amount must be positive.");
        if (operation.currency() != null) requireText(operation.currency(), "currency", 32);
        if (operation.payloadHash() != null) requireText(operation.payloadHash(), "payloadHash", 128);
        if (operation.expectedBidCount() != null && operation.expectedBidCount() < 0)
            throw new IllegalArgumentException("Invalid expected bid count.");
        Objects.requireNonNull(operation.state(), "state");
        if (operation.createdAt() <= 0 || operation.updatedAt() <= 0)
            throw new IllegalArgumentException("Invalid operation timestamps.");
    }

    private static void requireId(String value) {
        requireText(value, "operationId", 96);
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,95}"))
            throw new IllegalArgumentException("Invalid auction operation ID.");
    }

    private static void requireText(String value, String field, int max) {
        if (value == null || value.isBlank() || value.length() > max)
            throw new IllegalArgumentException("Invalid " + field + ".");
    }
}
