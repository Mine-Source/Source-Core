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
import java.util.logging.Level;

/**
 * Durable escrow workflow for paid server warps. A payment is never charged before a successful
 * safe teleport. Ambiguous crashes during the teleport window are quarantined for staff review.
 */
public final class WarpPaymentCoordinator {
    private record Operation(String id, UUID owner, String warp, String escrow, BigDecimal amount,
                             String currency, String state) { }

    private final SourceCorePlugin plugin;

    public WarpPaymentCoordinator(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public CompletableFuture<String> prepare(UUID owner, String warp, BigDecimal amount, String currency) {
        if (owner == null || warp == null || warp.isBlank() || warp.length() > 48
                || amount == null || amount.signum() <= 0 || currency == null
                || !currency.matches("[a-z0-9_-]{1,32}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid warp payment."));
        }
        String operationId = "warp-payment-op-" + UUID.randomUUID();
        String escrowId = "warp-payment-" + UUID.randomUUID();
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_payment_operations(operation_id,owner_uuid,warp_name,escrow_id,amount,currency,state,created_at,updated_at) "
                            + "VALUES(?,?,?,?,?,?,'PREPARED',?,?)")) {
                insert.setString(1, operationId);
                insert.setString(2, owner.toString());
                insert.setString(3, warp);
                insert.setString(4, escrowId);
                insert.setString(5, amount.toPlainString());
                insert.setString(6, currency);
                insert.setLong(7, now);
                insert.setLong(8, now);
                insert.executeUpdate();
            }
            return null;
        }).thenCompose(ignored -> plugin.api().economy().reserve(escrowId, EconomyAccounts.player(owner),
                currency, amount, "server warp " + warp))
                .thenCompose(result -> {
                    if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                        return transition(operationId, "PREPARED", "REFUND_PENDING", "insufficient funds")
                                .thenCompose(changed -> transition(operationId, "REFUND_PENDING", "REFUNDED", null))
                                .thenCompose(changed -> CompletableFuture.failedFuture(
                                        new IllegalStateException("Saldo insuficiente para usar este warp.")));
                    }
                    return transition(operationId, "PREPARED", "RESERVED", null).thenApply(changed -> {
                        if (!changed) throw new IllegalStateException("No se pudo confirmar la reserva del pago.");
                        return operationId;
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
                    if (!EconomyAccounts.treasury().equals(escrow.beneficiaryAccount())) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Settled warp escrow has an unexpected beneficiary: " + operation.escrow()));
                    }
                    return transition(operationId, "TELEPORTED", "SETTLED", null).thenApply(changed -> (Void) null);
                }
                if (!"HELD".equals(escrow.state())) return CompletableFuture.failedFuture(
                        new IllegalStateException("Warp payment escrow requires review: " + escrow.state()));
                return plugin.api().economy().settle(operation.escrow(), EconomyAccounts.treasury(),
                        "paid server warp " + operation.warp())
                        .thenCompose(result -> transition(operationId, "TELEPORTED", "SETTLED", null))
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
        return plugin.database().supply(connection -> {
            List<Operation> operations = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner_uuid,warp_name,escrow_id,amount,currency,state "
                            + "FROM sourcecore_warp_payment_operations WHERE state IN "
                            + "('PREPARED','RESERVED','TELEPORTING','TELEPORTED','REFUND_PENDING') "
                            + "ORDER BY created_at ASC LIMIT 500");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        operations.add(new Operation(rows.getString(1), UUID.fromString(rows.getString(2)),
                                rows.getString(3), rows.getString(4), new BigDecimal(rows.getString(5)),
                                rows.getString(6), rows.getString(7)));
                    } catch (RuntimeException corrupt) {
                        plugin.getLogger().log(Level.SEVERE, "Corrupt warp payment journal row; preserved for manual review.", corrupt);
                    }
                }
            }
            return operations;
        }).thenCompose(operations -> {
            CompletableFuture<Integer> recovered = CompletableFuture.completedFuture(0);
            for (Operation operation : operations) {
                recovered = recovered.thenCompose(count -> recoverOne(operation)
                        .handle((done, failure) -> {
                            if (failure != null) {
                                plugin.getLogger().log(Level.SEVERE, "Could not recover paid warp operation "
                                        + operation.id() + "; it remains journaled.", unwrap(failure));
                                return count;
                            }
                            return count + (Boolean.TRUE.equals(done) ? 1 : 0);
                        }));
            }
            return recovered;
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
                    "SELECT operation_id,owner_uuid,warp_name,escrow_id,amount,currency,state "
                            + "FROM sourcecore_warp_payment_operations WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    return new Operation(row.getString(1), UUID.fromString(row.getString(2)),
                            row.getString(3), row.getString(4), new BigDecimal(row.getString(5)),
                            row.getString(6), row.getString(7));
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
