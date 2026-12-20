package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyEscrow;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Crash-aware bid workflow. The escrow reservation and auction-row mutation are deliberately
 * separate durable steps joined by AuctionOperationJournal. The auction row and APPLIED journal
 * transition commit atomically, so recovery can distinguish an uncommitted bid from a winning bid.
 */
public final class AuctionBidCoordinator {
    private record Snapshot(long id, UUID seller, String bidder, BigDecimal currentBid, BigDecimal startPrice,
                            BigDecimal buyNow, String currency, String type, String state, long ends, int bidCount,
                            String currentEscrowId) { }

    private final SourceCorePlugin plugin;
    private final AuctionOperationJournal journal;
    private BigDecimal bidIncrementPercent;
    private long antiSnipeWindowMillis;
    private long antiSnipeExtendMillis;
    private int antiSnipeMaxExtensions;

    public AuctionBidCoordinator(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.journal = new AuctionOperationJournal(plugin);
        reloadSettings();
    }

    public void reloadSettings() {
        org.bukkit.configuration.file.FileConfiguration config = plugin.configs().get("economy.yml");
        this.bidIncrementPercent = boundedPercent(config.getString("auction-house.min-bid-increment-percent", "5"), new BigDecimal("5"));
        this.antiSnipeWindowMillis = seconds(config.getLong("auction-house.anti-snipe.window-seconds", 120), 120);
        this.antiSnipeExtendMillis = seconds(config.getLong("auction-house.anti-snipe.extend-seconds", 120), 120);
        this.antiSnipeMaxExtensions = Math.max(0, Math.min(100, config.getInt("auction-house.anti-snipe.max-extensions", 10)));
    }

    public CompletableFuture<Boolean> bid(UUID bidder, String bidderName, long auctionId, BigDecimal rawAmount) {
        if (bidder == null || bidderName == null || bidderName.isBlank() || bidderName.length() > 16
                || auctionId <= 0 || rawAmount == null || rawAmount.signum() <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Puja inválida."));
        }
        return load(auctionId).thenCompose(snapshot -> {
            BigDecimal amount = normalize(snapshot, rawAmount);
            validateBid(snapshot, bidder, amount);
            String operationId = "ah-bid-op-" + UUID.randomUUID();
            String escrowId = "ah-bid-" + UUID.randomUUID();
            long now = System.currentTimeMillis();
            AuctionOperationJournal.Operation intent = new AuctionOperationJournal.Operation(
                    operationId, auctionId, "BID", bidder.toString(), escrowId,
                    snapshot.currentEscrowId(), amount, snapshot.currency(), null, snapshot.bidCount(),
                    AuctionOperationJournal.State.PREPARED, now, now, null);
            return journal.prepare(intent).thenCompose(ignored ->
                    plugin.api().economy().reserve(escrowId, EconomyAccounts.player(bidder),
                            snapshot.currency(), amount, "auction bid #" + auctionId))
                    .thenCompose(result -> {
                        if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                            return journal.transition(operationId, AuctionOperationJournal.State.PREPARED,
                                    AuctionOperationJournal.State.REFUND_PENDING, "insufficient funds")
                                    .thenCompose(changed -> journal.transition(operationId,
                                            AuctionOperationJournal.State.REFUND_PENDING,
                                            AuctionOperationJournal.State.REFUNDED, null))
                                    .thenCompose(changed -> CompletableFuture.failedFuture(
                                            new IllegalStateException("Saldo insuficiente para pujar.")));
                        }
                        if (result != EconomyOperationResult.APPLIED
                                && result != EconomyOperationResult.ALREADY_APPLIED) {
                            return CompletableFuture.failedFuture(
                                    new IllegalStateException("La reserva de fondos no fue confirmada; la operación requiere recuperación."));
                        }
                        return journal.transition(operationId, AuctionOperationJournal.State.PREPARED,
                                AuctionOperationJournal.State.FUNDS_RESERVED, null)
                                .thenCompose(changed -> {
                                    if (!changed) return CompletableFuture.failedFuture(
                                            new IllegalStateException("No se pudo confirmar la reserva de la puja."));
                                    return applyBid(snapshot, bidder, bidderName, amount, escrowId, operationId)
                                            .thenCompose(applied -> {
                                                if (!applied) return refundFailedBid(operationId, escrowId)
                                                        .thenCompose(v -> CompletableFuture.failedFuture(
                                                                new IllegalStateException("La subasta cambió; la puja no fue aplicada.")));
                                                return releasePreviousAndComplete(operationId,
                                                        snapshot.currentEscrowId());
                                            });
                                });
                    });
        });
    }

    public CompletableFuture<List<AuctionOperationJournal.Operation>> manualReview(int limit) {
        return journal.manualReview(limit);
    }

    /** Replays all unfinished bid operations after startup; each side effect has a stable idempotency key. */
    public CompletableFuture<Integer> recover() {
        return recoverBatch(0, 0, 0L, "").thenCompose(result ->
                journal.manualReview(1).thenCompose(manual -> {
                    if (result.unresolved() > 0 || !manual.isEmpty()) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Auction recovery has unresolved or quarantined operations; automatic expiry remains blocked."));
                    }
                    return CompletableFuture.completedFuture(result.recovered());
                }));
    }

    private CompletableFuture<RecoveryBatch> recoverBatch(int totalRecovered, int totalUnresolved,
                                                           long afterCreatedAt, String afterOperationId) {
        return journal.recoverablePage(250, afterCreatedAt, afterOperationId).thenCompose(page -> {
            List<AuctionOperationJournal.Operation> operations = page.operations();
            if (page.rowsRead() == 0) return CompletableFuture.completedFuture(
                    new RecoveryBatch(totalRecovered, totalUnresolved));
            CompletableFuture<RecoveryBatch> batch = CompletableFuture.completedFuture(new RecoveryBatch(0, 0));
            for (AuctionOperationJournal.Operation operation : operations) {
                batch = batch.thenCompose(result -> recoverOne(operation).handle((recovered, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Auction operation recovery remains pending for " + operation.operationId(), failure);
                        return new RecoveryBatch(result.recovered(), result.unresolved() + 1);
                    }
                    return new RecoveryBatch(result.recovered() + (Boolean.TRUE.equals(recovered) ? 1 : 0),
                            result.unresolved() + (Boolean.TRUE.equals(recovered) ? 0 : 1));
                }));
            }
            return batch.thenCompose(result -> {
                int recovered = totalRecovered + result.recovered();
                int unresolved = totalUnresolved + result.unresolved();
                if (page.rowsRead() < 250) return CompletableFuture.completedFuture(
                        new RecoveryBatch(recovered, unresolved));
                return recoverBatch(recovered, unresolved, page.lastCreatedAt(), page.lastOperationId());
            });
        });
    }

    private record RecoveryBatch(int recovered, int unresolved) { }

    private CompletableFuture<Boolean> recoverOne(AuctionOperationJournal.Operation operation) {
        return switch (operation.state()) {
            case PREPARED, FUNDS_RESERVED, REFUND_PENDING ->
                    refundFailedBid(operation.operationId(), operation.escrowId()).thenApply(v -> true);
            case APPLIED -> releasePreviousAndComplete(operation.operationId(),
                    operation.previousEscrowId()).thenApply(v -> true);
            case DELIVERY_PENDING -> CompletableFuture.completedFuture(false);
            case REFUNDED, COMPLETED, MANUAL_REVIEW -> CompletableFuture.completedFuture(false);
        };
    }

    private CompletableFuture<Void> refundFailedBid(String operationId, String escrowId) {
        return journal.transition(operationId, AuctionOperationJournal.State.PREPARED,
                AuctionOperationJournal.State.REFUND_PENDING, "recovery rollback")
                .thenCompose(first -> journal.transition(operationId, AuctionOperationJournal.State.FUNDS_RESERVED,
                        AuctionOperationJournal.State.REFUND_PENDING, "recovery rollback"))
                .thenCompose(ignored -> plugin.api().economy().escrow(escrowId))
                .thenCompose(found -> {
                    if (found.isEmpty()) return CompletableFuture.completedFuture(null);
                    EconomyEscrow escrow = found.get();
                    if ("REFUNDED".equals(escrow.state())) return CompletableFuture.completedFuture(null);
                    if (!"HELD".equals(escrow.state())) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Auction bid escrow requires manual review: " + escrowId + " state=" + escrow.state()));
                    }
                    return plugin.api().economy().refund(escrowId, "auction bid rollback")
                            .thenApply(result -> (Void) null);
                })
                .thenCompose(ignored -> journal.transition(operationId,
                        AuctionOperationJournal.State.REFUND_PENDING,
                        AuctionOperationJournal.State.REFUNDED, null))
                .thenApply(ignored -> (Void) null);
    }

    private CompletableFuture<Void> releasePreviousAndComplete(String operationId, String previousEscrowId) {
        CompletableFuture<Void> release;
        if (previousEscrowId == null || previousEscrowId.isBlank()) {
            release = CompletableFuture.completedFuture(null);
        } else {
            release = plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT bidder FROM sourcecore_economy_auction_bids WHERE escrow_id=? ORDER BY id DESC LIMIT 1")) {
                    query.setString(1, previousEscrowId);
                    try (ResultSet row = query.executeQuery()) {
                        return row.next() ? row.getString(1) : null;
                    }
                }
            }).thenCompose(previousBidder -> {
                if (previousBidder == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Previous auction escrow has no matching bid record: " + previousEscrowId));
                }
                final String expectedOwner;
                try {
                    expectedOwner = EconomyAccounts.player(UUID.fromString(previousBidder));
                } catch (RuntimeException invalid) {
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Previous auction bid has an invalid bidder UUID: " + previousEscrowId, invalid));
                }
                return plugin.api().economy().escrow(previousEscrowId).thenCompose(found -> {
                    if (found.isEmpty()) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Previous auction escrow is missing: " + previousEscrowId));
                    }
                    EconomyEscrow escrow = found.get();
                    if (!expectedOwner.equals(escrow.ownerAccount())) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Previous auction escrow owner does not match its bid record: " + previousEscrowId));
                    }
                    if ("REFUNDED".equals(escrow.state())) return CompletableFuture.completedFuture(null);
                    if (!"HELD".equals(escrow.state())) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Previous auction escrow requires manual review: " + previousEscrowId
                                        + " state=" + escrow.state()));
                    }
                    return plugin.api().economy().refund(previousEscrowId, "auction outbid refund")
                            .thenApply(result -> (Void) null);
                });
            });
        }
        return release.thenCompose(ignored -> journal.transition(operationId,
                AuctionOperationJournal.State.APPLIED, AuctionOperationJournal.State.COMPLETED, null))
                .thenApply(ignored -> null);
    }

    private CompletableFuture<Boolean> applyBid(Snapshot snapshot, UUID bidder, String bidderName,
                                                 BigDecimal amount, String escrowId, String operationId) {
        return plugin.database().transaction(connection -> {
            long now = System.currentTimeMillis();
            long ends = snapshot.ends();
            int extensions = 0;
            try (PreparedStatement read = connection.prepareStatement(
                    "SELECT extensions FROM sourcecore_economy_auctions WHERE id=?")) {
                read.setLong(1, snapshot.id());
                try (ResultSet row = read.executeQuery()) {
                    if (!row.next()) return false;
                    extensions = row.getInt(1);
                }
            }
            if (antiSnipeWindowMillis > 0 && antiSnipeExtendMillis > 0
                    && ends - now <= antiSnipeWindowMillis && extensions < antiSnipeMaxExtensions) {
                ends = Math.addExact(ends, antiSnipeExtendMillis);
                extensions++;
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auctions SET current_bid=?,bidder=?,bidder_name=?,"
                            + "bid_count=bid_count+1,ends=?,extensions=?,current_escrow_id=? "
                            + "WHERE id=? AND state='ACTIVE' AND type='AUCTION' AND ends>? AND bid_count=? AND current_escrow_id IS ? "
                            + "AND current_bid IS ? AND start_price=? AND buy_now IS ? AND currency=?")) {
                update.setString(1, amount.toPlainString());
                update.setString(2, bidder.toString());
                update.setString(3, bidderName);
                update.setLong(4, ends);
                update.setInt(5, extensions);
                update.setString(6, escrowId);
                update.setLong(7, snapshot.id());
                update.setLong(8, now);
                update.setInt(9, snapshot.bidCount());
                update.setString(10, snapshot.currentEscrowId());
                update.setString(11, snapshot.currentBid() == null ? null : snapshot.currentBid().toPlainString());
                update.setString(12, snapshot.startPrice().toPlainString());
                update.setString(13, snapshot.buyNow() == null ? null : snapshot.buyNow().toPlainString());
                update.setString(14, snapshot.currency());
                if (update.executeUpdate() != 1) return false;
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_auction_bids(auction_id,bidder,bidder_name,amount,ts,escrow_id)"
                            + " VALUES(?,?,?,?,?,?)")) {
                insert.setLong(1, snapshot.id());
                insert.setString(2, bidder.toString());
                insert.setString(3, bidderName);
                insert.setString(4, amount.toPlainString());
                insert.setLong(5, now);
                insert.setString(6, escrowId);
                insert.executeUpdate();
            }
            try (PreparedStatement updateOperation = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auction_operations SET state='APPLIED',updated_at=?,last_error=NULL "
                            + "WHERE operation_id=? AND state='FUNDS_RESERVED'")) {
                updateOperation.setLong(1, now);
                updateOperation.setString(2, operationId);
                if (updateOperation.executeUpdate() != 1) {
                    throw new SQLException("Auction journal did not accept the APPLIED transition.");
                }
            }
            return true;
        });
    }

    private CompletableFuture<Snapshot> load(long auctionId) {
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT seller,bidder,current_bid,start_price,buy_now,currency,type,state,ends,bid_count,current_escrow_id "
                            + "FROM sourcecore_economy_auctions WHERE id=?")) {
                query.setLong(1, auctionId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new IllegalArgumentException("No existe esa subasta.");
                    return new Snapshot(auctionId, UUID.fromString(row.getString(1)), row.getString(2),
                            decimal(row.getString(3)), decimal(row.getString(4)), decimal(row.getString(5)), row.getString(6),
                            row.getString(7), row.getString(8), row.getLong(9), row.getInt(10), row.getString(11));
                }
            }
        });
    }

    private BigDecimal normalize(Snapshot snapshot, BigDecimal amount) {
        int decimals = plugin.api().economy().currency(snapshot.currency())
                .orElseThrow(() -> new IllegalArgumentException("Moneda desconocida.")).decimals();
        try {
            return amount.setScale(decimals, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException("La puja supera la precisión de la moneda.", invalid);
        }
    }

    private void validateBid(Snapshot snapshot, UUID bidder, BigDecimal amount) {
        if (!"ACTIVE".equals(snapshot.state()) || !"AUCTION".equals(snapshot.type())) {
            throw new IllegalArgumentException("Esta publicación no admite pujas.");
        }
        if (snapshot.ends() <= System.currentTimeMillis()) throw new IllegalArgumentException("La subasta terminó.");
        BigDecimal maximumPrice = new BigDecimal("1000000000000");
        if (snapshot.startPrice() == null || snapshot.startPrice().signum() <= 0
                || snapshot.startPrice().compareTo(maximumPrice) > 0
                || (snapshot.currentBid() != null && (snapshot.currentBid().signum() <= 0
                || snapshot.currentBid().compareTo(maximumPrice) > 0))
                || (snapshot.buyNow() != null && (snapshot.buyNow().signum() <= 0
                || snapshot.buyNow().compareTo(maximumPrice) > 0))
                || amount.compareTo(maximumPrice) > 0) {
            throw new IllegalStateException("La subasta contiene precios inválidos y requiere revisión.");
        }
        if (snapshot.seller().equals(bidder)) throw new IllegalArgumentException("No puedes pujar por tu propia publicación.");
        if ((snapshot.bidder() == null) != (snapshot.currentBid() == null)) {
            throw new IllegalStateException("La publicación tiene datos de puja inconsistentes y requiere revisión.");
        }
        if ((snapshot.bidder() == null) != (snapshot.currentEscrowId() == null)) {
            throw new IllegalStateException("La publicación tiene un depósito inconsistente y requiere revisión.");
        }
        int decimals = plugin.api().economy().currency(snapshot.currency())
                .orElseThrow(() -> new IllegalArgumentException("Moneda desconocida.")).decimals();
        BigDecimal unit = BigDecimal.ONE.movePointLeft(decimals);
        if (snapshot.buyNow() != null && amount.compareTo(snapshot.buyNow()) >= 0) {
            throw new IllegalArgumentException("La compra directa aún no está habilitada; ofrece una puja inferior.");
        }
        BigDecimal minimum = snapshot.currentBid() == null ? snapshot.startPrice()
                : snapshot.currentBid().add(snapshot.currentBid().multiply(bidIncrementPercent)
                        .divide(BigDecimal.valueOf(100), decimals, RoundingMode.CEILING).max(unit));
        if (amount.compareTo(minimum) < 0) {
            throw new IllegalArgumentException("La puja mínima es " + minimum.toPlainString() + ".");
        }
    }

    private static BigDecimal boundedPercent(String raw, BigDecimal fallback) {
        try {
            BigDecimal value = new BigDecimal(raw);
            return value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0 ? fallback : value;
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private static long seconds(long raw, long fallback) {
        long value = raw < 0 ? fallback : Math.min(raw, 86_400L);
        return Math.multiplyExact(value, 1000L);
    }

    private static BigDecimal decimal(String value) {
        return value == null || value.isBlank() ? null : new BigDecimal(value);
    }
}
