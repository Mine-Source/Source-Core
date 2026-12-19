package dev.sourcecore.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyEscrow;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Durable escrow workflow for paid server warps. A payment is never charged before a successful
 * safe teleport. Ambiguous crashes during the teleport window are quarantined for staff review.
 */
public final class WarpPaymentCoordinator {
    private record Operation(String id, UUID owner, String warp, String escrow, BigDecimal amount,
                             String currency, String beneficiary, String targetType, String state) { }

    private final SourceCorePlugin plugin;
    private final AtomicBoolean recoveryInFlight = new AtomicBoolean();

    public WarpPaymentCoordinator(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public CompletableFuture<String> prepare(UUID owner, String warp, BigDecimal amount, String currency) {
        return prepareInternal(owner, warp, amount, currency, EconomyAccounts.treasury(), "SERVER_WARP");
    }

    public CompletableFuture<String> prepare(UUID owner, String warp, BigDecimal amount, String currency,
                                             String beneficiaryAccount) {
        String type = beneficiaryAccount != null && beneficiaryAccount.startsWith("player:")
                ? "PLAYER_WARP" : "SERVER_WARP";
        return prepareInternal(owner, warp, amount, currency, beneficiaryAccount, type);
    }

    public CompletableFuture<String> preparePortal(UUID owner, String portalName, BigDecimal amount, String currency) {
        return prepareInternal(owner, portalName, amount, currency, EconomyAccounts.treasury(), "PORTAL");
    }

    private CompletableFuture<String> prepareInternal(UUID owner, String warp, BigDecimal amount, String currency,
                                                      String beneficiaryAccount, String targetType) {
        if (owner == null || warp == null || warp.isBlank() || warp.length() > 48
                || amount == null || amount.signum() <= 0 || currency == null
                || !currency.matches("[a-z0-9_-]{1,32}")
                || beneficiaryAccount == null || beneficiaryAccount.isBlank() || beneficiaryAccount.length() > 128
                || !List.of("SERVER_WARP", "PLAYER_WARP", "PORTAL").contains(targetType)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid warp payment."));
        }
        if ("SERVER_WARP".equals(targetType) && !EconomyAccounts.treasury().equals(beneficiaryAccount)
                || "PORTAL".equals(targetType) && !EconomyAccounts.treasury().equals(beneficiaryAccount)
                || "PLAYER_WARP".equals(targetType) && !beneficiaryAccount.startsWith("player:")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid paid-warp beneficiary."));
        }
        String operationId = "warp-payment-op-" + UUID.randomUUID();
        String escrowId = "warp-payment-" + UUID.randomUUID();
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            if ("SERVER_WARP".equals(targetType)) {
                try (PreparedStatement target = connection.prepareStatement(
                        "SELECT cost,cost_currency FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    target.setString(1, warp);
                    try (ResultSet row = target.executeQuery()) {
                        if (!row.next()) throw new SQLException("Server warp no longer exists.");
                        String rawPrice = row.getString(1);
                        BigDecimal currentPrice = rawPrice == null || rawPrice.isBlank()
                                ? BigDecimal.ZERO : new BigDecimal(rawPrice);
                        if (currentPrice.compareTo(amount) != 0 || !currency.equals(row.getString(2))) {
                            throw new SQLException("Server warp price or currency changed; retry the command.");
                        }
                    }
                }
            } else if ("PLAYER_WARP".equals(targetType)) {
                final String beneficiaryUuid = beneficiaryAccount.substring("player:".length());
                UUID ownerId;
                try { ownerId = UUID.fromString(beneficiaryUuid); }
                catch (IllegalArgumentException invalid) { throw new SQLException("Invalid player-warp beneficiary.", invalid); }
                try (PreparedStatement target = connection.prepareStatement(
                        "SELECT price,price_currency FROM sourcecore_warp_player_warps "
                                + "WHERE name_key=? AND owner_uuid=? AND active=1 AND suspended=0 AND is_public=1")) {
                    target.setString(1, warp);
                    target.setString(2, ownerId.toString());
                    try (ResultSet row = target.executeQuery()) {
                        if (!row.next()) throw new SQLException("Player warp no longer exists or is unavailable.");
                        String rawPrice = row.getString(1);
                        BigDecimal currentPrice = rawPrice == null || rawPrice.isBlank()
                                ? BigDecimal.ZERO : new BigDecimal(rawPrice);
                        if (currentPrice.compareTo(amount) != 0 || !currency.equals(row.getString(2))) {
                            throw new SQLException("Player warp price or currency changed; retry the command.");
                        }
                    }
                }
            } else {
                try (PreparedStatement target = connection.prepareStatement(
                        "SELECT cost,cost_currency FROM sourcecore_warp_portals WHERE lower(name)=? AND enabled=1")) {
                    target.setString(1, warp);
                    try (ResultSet row = target.executeQuery()) {
                        if (!row.next()) throw new SQLException("Portal no longer exists or is disabled.");
                        String rawPrice = row.getString(1);
                        BigDecimal currentPrice = rawPrice == null || rawPrice.isBlank()
                                ? BigDecimal.ZERO : new BigDecimal(rawPrice);
                        if (currentPrice.compareTo(amount) != 0 || !currency.equals(row.getString(2))) {
                            throw new SQLException("Portal price or currency changed; retry the command.");
                        }
                    }
                }
            }
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_warp_payment_operations WHERE owner_uuid=? AND warp_name=? "
                            + "AND beneficiary_account=? AND target_type=? AND state NOT IN ('SETTLED','REFUNDED') LIMIT 1")) {
                pending.setString(1, owner.toString());
                pending.setString(2, warp);
                pending.setString(3, beneficiaryAccount);
                pending.setString(4, targetType);
                try (ResultSet row = pending.executeQuery()) {
                    if (row.next()) throw new SQLException("A previous paid-warp operation requires recovery or staff review.");
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_payment_operations(operation_id,owner_uuid,warp_name,escrow_id,amount,currency,state,created_at,updated_at,beneficiary_account,target_type) "
                            + "VALUES(?,?,?,?,?,?,'PREPARED',?,?,?,?)")) {
                insert.setString(1, operationId);
                insert.setString(2, owner.toString());
                insert.setString(3, warp);
                insert.setString(4, escrowId);
                insert.setString(5, amount.toPlainString());
                insert.setString(6, currency);
                insert.setLong(7, now);
                insert.setLong(8, now);
                insert.setString(9, beneficiaryAccount);
                insert.setString(10, targetType);
                insert.executeUpdate();
            }
            return null;
        }).thenCompose(ignored -> plugin.api().economy().reserve(escrowId, EconomyAccounts.player(owner),
                currency, amount, "paid " + targetType.toLowerCase(java.util.Locale.ROOT) + " " + warp))
                .thenCompose(result -> {
                    if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                        return transition(operationId, "PREPARED", "REFUND_PENDING", "insufficient funds")
                                .thenCompose(changed -> transition(operationId, "REFUND_PENDING", "REFUNDED", null))
                                .thenCompose(changed -> CompletableFuture.failedFuture(
                                        new IllegalStateException("Saldo insuficiente para usar este destino.")));
                    }
                    return transition(operationId, "PREPARED", "RESERVED", null).thenCompose(changed -> {
                        if (changed) return CompletableFuture.completedFuture(operationId);
                        return refund(operationId, "reservation completed after operation was recovered")
                                .thenCompose(ignored -> CompletableFuture.failedFuture(
                                        new IllegalStateException("La reserva terminó después de que la operación expirara; se reembolsó de forma segura.")));
                    });
                });
    }

    public CompletableFuture<Void> markTeleporting(String operationId) {
        return transition(operationId, "RESERVED", "TELEPORTING", null).thenApply(changed -> {
            if (!changed) throw new IllegalStateException("La operación de pago no está reservada.");
            return null;
        });
    }

    public CompletableFuture<Void> markTeleported(String operationId) {
        return transition(operationId, "TELEPORTING", "TELEPORTED", null).thenApply(changed -> {
            if (!changed) throw new IllegalStateException("No se pudo registrar el teletransporte completado.");
            return null;
        });
    }

    public CompletableFuture<Void> settle(String operationId) {
        return find(operationId).thenCompose(operation -> {
            if (operation == null) return CompletableFuture.failedFuture(new IllegalStateException("Warp payment operation missing."));
            return plugin.api().economy().escrow(operation.escrow()).thenCompose(found -> {
                if (found.isEmpty()) return CompletableFuture.failedFuture(
                        new IllegalStateException("Warp payment escrow is missing: " + operation.escrow()));
                EconomyEscrow escrow = found.get();
                validateEscrow(operation, escrow);
                if ("SETTLED".equals(escrow.state())) {
                    if (!operation.beneficiary().equals(escrow.beneficiaryAccount())) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Settled warp escrow has an unexpected beneficiary: " + operation.escrow()));
                    }
                    return applyPlayerWarpStatsOrQuarantine(operation).thenCompose(ignored ->
                            transition(operationId, "TELEPORTED", "SETTLED", null)).thenApply(changed -> (Void) null);
                }
                if (!"HELD".equals(escrow.state())) return CompletableFuture.failedFuture(
                        new IllegalStateException("Warp payment escrow requires review: " + escrow.state()));
                return plugin.api().economy().settle(operation.escrow(), operation.beneficiary(),
                        "paid warp " + operation.warp())
                        .thenCompose(result -> applyPlayerWarpStatsOrQuarantine(operation))
                        .thenCompose(ignored -> transition(operationId, "TELEPORTED", "SETTLED", null))
                        .thenApply(changed -> (Void) null);
            });
        });
    }

    public CompletableFuture<Void> refund(String operationId, String reason) {
        return transitionAny(operationId, List.of("PREPARED", "RESERVED", "TELEPORTING"), "REFUND_PENDING", reason)
                .thenCompose(ignored -> find(operationId))
                .thenCompose(operation -> {
                    if (operation == null) return CompletableFuture.failedFuture(
                            new IllegalStateException("Warp payment operation missing."));
                    return plugin.api().economy().escrow(operation.escrow()).thenCompose(found -> {
                        if (found.isEmpty()) return CompletableFuture.completedFuture(null);
                        EconomyEscrow escrow = found.get();
                        validateEscrow(operation, escrow);
                        if ("REFUNDED".equals(escrow.state())) return CompletableFuture.completedFuture(null);
                        if (!"HELD".equals(escrow.state())) {
                            if ("SETTLED".equals(escrow.state())) {
                                return transition(operationId, "REFUND_PENDING", "MANUAL_REVIEW",
                                        "Escrow was already settled; verify the teleport and ledger before any correction.")
                                        .thenCompose(changed -> CompletableFuture.failedFuture(
                                                new IllegalStateException("Warp payment was already settled and requires manual review.")));
                            }
                            return CompletableFuture.failedFuture(
                                    new IllegalStateException("Warp payment cannot be refunded from escrow state " + escrow.state()));
                        }
                        return plugin.api().economy().refund(operation.escrow(), reason)
                                .thenApply(result -> (Void) null);
                    });
                }).thenCompose(ignored -> transition(operationId, "REFUND_PENDING", "REFUNDED", null))
                .thenApply(ignored -> (Void) null);
    }

    public CompletableFuture<Integer> recover() {
        if (!recoveryInFlight.compareAndSet(false, true)) return CompletableFuture.completedFuture(0);
        long staleBefore = System.currentTimeMillis() - 300_000L;
        CompletableFuture<Integer> recovery = recoverBatch(0, "", staleBefore);
        return recovery.whenComplete((ignored, failure) -> recoveryInFlight.set(false));
    }

    private record RecoveryPage(List<Operation> operations, int rowsRead, String lastOperationId) { }

    private CompletableFuture<Integer> recoverBatch(int total, String afterOperationId, long staleBefore) {
        return plugin.database().supply(connection -> {
            List<Operation> operations = new ArrayList<>();
            List<String> corruptIds = new ArrayList<>();
            int rowsRead = 0;
            String lastOperationId = afterOperationId == null ? "" : afterOperationId;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner_uuid,warp_name,escrow_id,amount,currency,beneficiary_account,target_type,state "
                            + "FROM sourcecore_warp_payment_operations WHERE state IN "
                            + "('PREPARED','RESERVED','TELEPORTING','TELEPORTED','REFUND_PENDING') "
                            + "AND updated_at<=? AND operation_id>? ORDER BY operation_id ASC LIMIT 500")) {
                query.setLong(1, staleBefore);
                query.setString(2, afterOperationId == null ? "" : afterOperationId);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        rowsRead++;
                        String operationId = rows.getString(1);
                        lastOperationId = operationId;
                        try {
                            operations.add(new Operation(operationId, UUID.fromString(rows.getString(2)),
                                    rows.getString(3), rows.getString(4), new BigDecimal(rows.getString(5)),
                                    rows.getString(6), rows.getString(7), rows.getString(8), rows.getString(9)));
                        } catch (RuntimeException corrupt) {
                            if (operationId != null && !operationId.isBlank()) corruptIds.add(operationId);
                            plugin.getLogger().log(Level.SEVERE,
                                    "Corrupt warp payment journal row; preserved for manual review.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_warp_payment_operations SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state IN ('PREPARED','RESERVED','TELEPORTING','TELEPORTED','REFUND_PENDING')")) {
                for (String id : corruptIds) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Corrupt journal data; manual database reconciliation required.");
                    quarantine.setString(3, id);
                    quarantine.addBatch();
                }
                if (!corruptIds.isEmpty()) quarantine.executeBatch();
            }
            return new RecoveryPage(List.copyOf(operations), rowsRead, lastOperationId);
        }).thenCompose(page -> {
            List<Operation> operations = page.operations();
            CompletableFuture<Integer> batch = CompletableFuture.completedFuture(0);
            for (Operation operation : operations) {
                batch = batch.thenCompose(count -> recoverOne(operation).handle((done, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not recover paid warp operation "
                                + operation.id() + "; it remains journaled.", unwrap(failure));
                        return count;
                    }
                    return count + (Boolean.TRUE.equals(done) ? 1 : 0);
                }));
            }
            if (page.rowsRead() < 500) return batch.thenApply(count -> total + count);
            return batch.thenCompose(count -> recoverBatch(total + count, page.lastOperationId(), staleBefore));
        });
    }

    private CompletableFuture<Boolean> recoverOne(Operation operation) {
        return switch (operation.state()) {
            case "PREPARED", "RESERVED", "REFUND_PENDING" -> refund(operation.id(), "startup recovery")
                    .thenApply(ignored -> true);
            case "TELEPORTED" -> settle(operation.id()).thenApply(ignored -> true);
            case "TELEPORTING" -> transition(operation.id(), "TELEPORTING", "MANUAL_REVIEW",
                    "Server stopped during teleport; verify player location before settling or refunding.")
                    .thenApply(ignored -> false);
            default -> CompletableFuture.completedFuture(false);
        };
    }

    public record PaymentReview(String operationId, String owner, String warp, String amount,
                                String currency, String targetType, String state, long updatedAt, String lastError) { }

    public CompletableFuture<List<PaymentReview>> manualReview(int requestedLimit) {
        int limit = Math.max(1, Math.min(50, requestedLimit));
        return plugin.database().supply(connection -> {
            List<PaymentReview> entries = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner_uuid,warp_name,amount,currency,target_type,state,updated_at,last_error "
                            + "FROM sourcecore_warp_payment_operations WHERE state='MANUAL_REVIEW' "
                            + "ORDER BY updated_at ASC LIMIT ?")) {
                query.setInt(1, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        try {
                            entries.add(new PaymentReview(rows.getString(1), rows.getString(2),
                                    rows.getString(3), rows.getString(4), rows.getString(5), rows.getString(6),
                                    rows.getString(7), rows.getLong(8), rows.getString(9)));
                        } catch (RuntimeException corrupt) {
                            plugin.getLogger().log(Level.SEVERE,
                                    "Corrupt paid-warp manual-review row; it remains preserved.", corrupt);
                        }
                    }
                }
            }
            return List.copyOf(entries);
        });
    }

    /** Resolves an ambiguous crash only after staff verifies whether the player reached the destination. */
    public CompletableFuture<Void> resolveManual(String operationId, boolean playerArrived) {
        return find(operationId).thenCompose(operation -> {
            if (operation == null || !"MANUAL_REVIEW".equals(operation.state())) {
                return CompletableFuture.failedFuture(new IllegalStateException("Operation is not awaiting manual review."));
            }
            return plugin.api().economy().escrow(operation.escrow()).thenCompose(found -> {
                if (found.isEmpty()) return CompletableFuture.failedFuture(
                        new IllegalStateException("The payment escrow is missing; manual ledger reconciliation is required."));
                EconomyEscrow escrow = found.get();
                validateEscrow(operation, escrow);
                if (playerArrived) {
                    if ("REFUNDED".equals(escrow.state())) return CompletableFuture.failedFuture(
                            new IllegalStateException("The escrow was already refunded; a separate recovery charge is required."));
                    CompletableFuture<?> settlement;
                    if ("SETTLED".equals(escrow.state())) {
                        if (!operation.beneficiary().equals(escrow.beneficiaryAccount())) {
                            return CompletableFuture.failedFuture(new IllegalStateException("Unexpected settlement beneficiary."));
                        }
                        settlement = CompletableFuture.completedFuture(null);
                    } else if ("HELD".equals(escrow.state())) {
                        settlement = plugin.api().economy().settle(operation.escrow(), operation.beneficiary(),
                                "manual recovery: player arrived at warp " + operation.warp());
                    } else {
                        return CompletableFuture.failedFuture(new IllegalStateException("Unknown escrow state."));
                    }
                    return settlement.thenCompose(ignored -> applyPlayerWarpStats(operation))
                            .thenCompose(ignored -> transition(operationId, "MANUAL_REVIEW", "SETTLED",
                                    "Resolved by staff: player confirmed at destination.")).thenApply(changed -> {
                        if (!changed) throw new IllegalStateException("Manual-review state changed concurrently.");
                        return null;
                    });
                }
                if ("SETTLED".equals(escrow.state())) return CompletableFuture.failedFuture(
                        new IllegalStateException("The payment is already settled; refund requires a separate ledger correction."));
                CompletableFuture<?> refund;
                if ("REFUNDED".equals(escrow.state())) refund = CompletableFuture.completedFuture(null);
                else if ("HELD".equals(escrow.state())) refund = plugin.api().economy().refund(operation.escrow(),
                        "manual recovery: player did not reach warp " + operation.warp());
                else return CompletableFuture.failedFuture(new IllegalStateException("Unknown escrow state."));
                return refund.thenCompose(ignored -> transition(operationId, "MANUAL_REVIEW", "REFUNDED",
                        "Resolved by staff: player confirmed not at destination.")).thenApply(changed -> {
                    if (!changed) throw new IllegalStateException("Manual-review state changed concurrently.");
                    return null;
                });
            });
        });
    }

    private CompletableFuture<Void> applyPlayerWarpStatsOrQuarantine(Operation operation) {
        return applyPlayerWarpStats(operation).exceptionallyCompose(failure -> {
            String message = unwrap(failure).getMessage();
            String detail = message == null ? "Player-warp earnings accounting failed." : message;
            return transition(operation.id(), "TELEPORTED", "MANUAL_REVIEW",
                    "Payment settled; player-warp statistics need reconciliation: " + detail)
                    .thenCompose(ignored -> CompletableFuture.failedFuture(unwrap(failure)));
        });
    }

    private CompletableFuture<Void> applyPlayerWarpStats(Operation operation) {
        if (!"PLAYER_WARP".equals(operation.targetType())) return CompletableFuture.completedFuture(null);
        String beneficiary = operation.beneficiary();
        if (beneficiary == null || !beneficiary.startsWith("player:")) {
            return CompletableFuture.completedFuture(null);
        }
        final UUID beneficiaryOwner;
        try {
            beneficiaryOwner = UUID.fromString(beneficiary.substring("player:".length()));
        } catch (IllegalArgumentException invalidOwner) {
            return CompletableFuture.failedFuture(new IllegalStateException("Invalid player-warp beneficiary account."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT stats_applied FROM sourcecore_warp_payment_operations WHERE operation_id=?")) {
                check.setString(1, operation.id());
                try (ResultSet row = check.executeQuery()) {
                    if (!row.next()) throw new SQLException("Warp payment operation disappeared before stats accounting.");
                    if (row.getInt(1) != 0) return null;
                }
            }
            String earningsCurrency;
            String warpId;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner_uuid,earnings_currency FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                query.setString(1, operation.warp());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Paid player warp no longer exists; earnings need manual reconciliation.");
                    warpId = row.getString(1);
                    if (!beneficiaryOwner.toString().equals(row.getString(2))) {
                        throw new SQLException("Player-warp owner changed before payment statistics were applied.");
                    }
                    earningsCurrency = row.getString(3);
                }
            }
            BigDecimal currentEarnings = BigDecimal.ZERO;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT amount FROM sourcecore_warp_player_earnings WHERE warp_id=? AND currency=?")) {
                query.setString(1, warpId);
                query.setString(2, operation.currency());
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) currentEarnings = new BigDecimal(row.getString(1));
                }
            }
            BigDecimal next = currentEarnings.add(operation.amount());
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_player_earnings(warp_id,currency,amount) VALUES(?,?,?) "
                            + "ON CONFLICT(warp_id,currency) DO UPDATE SET amount=excluded.amount")) {
                update.setString(1, warpId);
                update.setString(2, operation.currency());
                update.setString(3, next.toPlainString());
                update.executeUpdate();
            }
            if (operation.currency().equals(earningsCurrency)) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET earnings=?,visits=visits+1,updated_at=? WHERE name_key=?")) {
                    update.setString(1, next.toPlainString());
                    update.setLong(2, System.currentTimeMillis());
                    update.setString(3, operation.warp());
                    if (update.executeUpdate() != 1) throw new SQLException("Could not update player warp earnings.");
                }
            } else {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET visits=visits+1,updated_at=? WHERE name_key=?")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setString(2, operation.warp());
                    if (update.executeUpdate() != 1) throw new SQLException("Could not update player warp visits.");
                }
            }
            try (PreparedStatement mark = connection.prepareStatement(
                    "UPDATE sourcecore_warp_payment_operations SET stats_applied=1,updated_at=? "
                            + "WHERE operation_id=? AND stats_applied=0")) {
                mark.setLong(1, System.currentTimeMillis());
                mark.setString(2, operation.id());
                if (mark.executeUpdate() != 1) throw new SQLException("Could not mark player warp earnings as applied.");
            }
            return null;
        });
    }

    private static void validateEscrow(Operation operation, EconomyEscrow escrow) {
        String expectedOwner = EconomyAccounts.player(operation.owner());
        if (!operation.escrow().equals(escrow.id())
                || !expectedOwner.equals(escrow.ownerAccount())
                || !operation.currency().equals(escrow.currencyId())
                || operation.amount().compareTo(escrow.amount()) != 0) {
            throw new IllegalStateException("Warp payment escrow identity does not match its durable operation: "
                    + operation.id());
        }
    }

    private CompletableFuture<Operation> find(String operationId) {
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner_uuid,warp_name,escrow_id,amount,currency,beneficiary_account,target_type,state "
                            + "FROM sourcecore_warp_payment_operations WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    return new Operation(row.getString(1), UUID.fromString(row.getString(2)),
                            row.getString(3), row.getString(4), new BigDecimal(row.getString(5)),
                            row.getString(6), row.getString(7), row.getString(8), row.getString(9));
                }
            }
        });
    }

    private CompletableFuture<Boolean> transition(String id, String from, String to, String error) {
        return transitionAny(id, List.of(from), to, error);
    }

    private CompletableFuture<Boolean> transitionAny(String id, List<String> from, String to, String error) {
        return plugin.database().transaction(connection -> {
            String placeholders = String.join(",", java.util.Collections.nCopies(from.size(), "?"));
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_payment_operations SET state=?,updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state IN (" + placeholders + ")")) {
                update.setString(1, to);
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, error);
                update.setString(4, id);
                int index = 5;
                for (String state : from) update.setString(index++, state);
                return update.executeUpdate() == 1;
            }
        });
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
