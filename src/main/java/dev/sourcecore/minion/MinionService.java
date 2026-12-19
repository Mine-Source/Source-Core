package dev.sourcecore.minion;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyEscrow;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Virtual minion engine. Minions are database records, never ticking entities or chunk tickets.
 * Offline output is derived from elapsed wall-clock cycles and delivered through the durable,
 * idempotent shared mailbox. The engine never loads a world or chunk to simulate production.
 */
public final class MinionService {
    public enum Type {
        MINER(Material.COBBLESTONE),
        FARMER(Material.WHEAT),
        LUMBERJACK(Material.OAK_LOG),
        FISHER(Material.COD);

        private final Material output;
        Type(Material output) { this.output = output; }
        public Material output() { return output; }

        public static Type parse(String input) {
            if (input == null) return null;
            try { return valueOf(input.toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException invalid) { return null; }
        }
    }

    public record Minion(String id, UUID owner, String world, int x, int y, int z, Type type,
                         int level, int intervalSeconds, int amountPerCycle, long lastProcessedCycle,
                         boolean enabled, long createdAt, long nextCycleAt, int storedAmount, int storageCapacity, long fuelUntil) { }

    public record MinionSummary(int total, int active, long stored) { }

    private static final int MAX_BATCH = 100;
    private final SourceCorePlugin plugin;
    private volatile boolean running;
    private final AtomicBoolean tickInFlight = new AtomicBoolean();
    private final AtomicBoolean summaryRefreshInFlight = new AtomicBoolean();
    private final AtomicLong summaryGeneration = new AtomicLong();
    private volatile Map<UUID, MinionSummary> summaryCache = Map.of();
    private volatile long lastSummaryRefreshAt;

    public MinionService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public CompletableFuture<Minion> create(Player owner, Type type) {
        if (owner == null || type == null || !owner.isOnline()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid minion owner or type."));
        }
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minions must be placed from the server thread."));
        }
        World world = owner.getWorld();
        int x = owner.getLocation().getBlockX();
        int y = owner.getLocation().getBlockY();
        int z = owner.getLocation().getBlockZ();
        String worldId = world.getUID().toString();
        UUID ownerId = owner.getUniqueId();
        int maximum = Math.max(1, Math.min(100, plugin.configs().get("minions.yml").getInt("limits.per-player", 5)));
        int interval = Math.max(30, Math.min(86_400,
                plugin.configs().get("minions.yml").getInt("production.interval-seconds", 300)));
        int amount = Math.max(1, Math.min(64,
                plugin.configs().get("minions.yml").getInt("production.amount-per-cycle", 1)));
        String currency = plugin.configs().get("minions.yml").getString("costs.currency",
                plugin.api().economy().defaultCurrency());
        java.math.BigDecimal rawCost;
        try {
            rawCost = new java.math.BigDecimal(plugin.configs().get("minions.yml")
                    .getString("costs." + type.name().toLowerCase(Locale.ROOT), "1000"));
            if (rawCost.signum() <= 0 || rawCost.compareTo(new java.math.BigDecimal("1000000000000")) > 0
                    || currency == null || !currency.matches("[a-z0-9_-]{1,32}")) {
                throw new NumberFormatException("cost or currency outside supported bounds");
            }
        } catch (RuntimeException invalid) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minion purchase price or currency is invalid."));
        }
        var currencyInfo = plugin.api().economy().currency(currency);
        if (currencyInfo.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minion currency is not registered."));
        }
        final java.math.BigDecimal cost;
        try {
            cost = rawCost.setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidPrecision) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minion purchase price exceeds currency precision."));
        }

        long now = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        String purchaseId = UUID.randomUUID().toString();
        String escrowId = "minion-purchase:" + purchaseId;
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_minion_purchases(purchase_id,owner,minion_id,type,currency,amount,"
                            + "escrow_id,state,created_at,updated_at,last_error) VALUES(?,?,?,?,?,?,?,'PREPARED',?,?,NULL)")) {
                insert.setString(1, purchaseId);
                insert.setString(2, ownerId.toString());
                insert.setString(3, id);
                insert.setString(4, type.name());
                insert.setString(5, currency);
                insert.setString(6, cost.toPlainString());
                insert.setString(7, escrowId);
                insert.setLong(8, now);
                insert.setLong(9, now);
                insert.executeUpdate();
            }
            return null;
        }).thenCompose(ignored -> plugin.api().economy().reserve(escrowId,
                EconomyAccounts.player(ownerId), currency, cost, "minion purchase " + type.name()))
                .thenCompose(result -> {
                    if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                        return markPurchase(purchaseId, "REFUNDED", "insufficient funds")
                                .thenCompose(done -> CompletableFuture.failedFuture(
                                        new IllegalStateException("Saldo insuficiente para comprar este minion.")));
                    }
                    return plugin.database().transaction(connection -> {
                        try (PreparedStatement count = connection.prepareStatement(
                                "SELECT COUNT(*) FROM sourcecore_minions WHERE owner=?")) {
                            count.setString(1, ownerId.toString());
                            try (ResultSet rows = count.executeQuery()) {
                                if (rows.next() && rows.getInt(1) >= maximum) {
                                    throw new SQLException("Has alcanzado el límite de minions.");
                                }
                            }
                        }
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO sourcecore_minions(id,owner,world,x,y,z,type,level,interval_seconds,resource,"
                                        + "amount_per_cycle,last_processed_cycle,enabled,created_at,updated_at,next_cycle_at,stored_amount,storage_capacity)"
                                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1,?,?,?,0,?)")) {
                            insert.setString(1, id);
                            insert.setString(2, ownerId.toString());
                            insert.setString(3, worldId);
                            insert.setInt(4, x);
                            insert.setInt(5, y);
                            insert.setInt(6, z);
                            insert.setString(7, type.name());
                            insert.setInt(8, 1);
                            insert.setInt(9, interval);
                            insert.setString(10, type.output().name());
                            insert.setInt(11, amount);
                            insert.setLong(12, 0);
                            insert.setLong(13, now);
                            insert.setLong(14, now);
                            insert.setLong(15, now + interval * 1000L);
                            insert.setInt(16, Math.max(64, Math.min(100_000,
                                    plugin.configs().get("minions.yml").getInt("storage.base-capacity", 576))));
                            insert.executeUpdate();
                        }
                        try (PreparedStatement update = connection.prepareStatement(
                                "UPDATE sourcecore_minion_purchases SET state='CREATED',updated_at=? "
                                        + "WHERE purchase_id=? AND state='PREPARED'")) {
                            update.setLong(1, System.currentTimeMillis());
                            update.setString(2, purchaseId);
                            if (update.executeUpdate() != 1) throw new SQLException("Minion purchase journal changed unexpectedly.");
                        }
                        return new Minion(id, ownerId, worldId, x, y, z, type, 1, interval, amount, 0, true, now, now + interval * 1000L, 0,
                                Math.max(64, Math.min(100_000,
                                        plugin.configs().get("minions.yml").getInt("storage.base-capacity", 576))), 0L);
                    }).handle((minion, failure) -> {
                        if (failure != null) {
                            return refundPurchase(purchaseId, escrowId, failure).thenCompose(ignoredRefund ->
                                    CompletableFuture.<Minion>failedFuture(unwrap(failure)));
                        }
                        return plugin.api().economy().settle(escrowId, EconomyAccounts.treasury(),
                                "minion purchase " + type.name()).handle((settled, settlementFailure) -> {
                            if (settlementFailure != null || settled == null
                                    || (settled != EconomyOperationResult.APPLIED
                                    && settled != EconomyOperationResult.ALREADY_APPLIED)) {
                                plugin.getLogger().warning("Minion purchase " + purchaseId
                                        + " is awaiting escrow settlement recovery.");
                            } else {
                                markPurchase(purchaseId, "COMPLETED", null).exceptionally(markFailure -> {
                                    plugin.getLogger().warning("Could not finalize minion purchase journal " + purchaseId);
                                    return null;
                                });
                            }
                            return minion;
                        });
                    }).thenCompose(future -> future);
                });
    }

    private CompletableFuture<Void> markPurchase(String purchaseId, String state, String error) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_minion_purchases SET state=?,updated_at=?,last_error=? WHERE purchase_id=?")) {
                update.setString(1, state);
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, error == null ? null : error.substring(0, Math.min(1000, error.length())));
                update.setString(4, purchaseId);
                update.executeUpdate();
            }
            return null;
        });
    }

    private CompletableFuture<Void> refundPurchase(String purchaseId, String escrowId, Throwable cause) {
        return plugin.api().economy().escrow(escrowId).thenCompose(found -> {
            if (found.isEmpty()) return markPurchase(purchaseId, "REFUNDED", cause.getMessage());
            EconomyEscrow escrow = found.get();
            if ("REFUNDED".equals(escrow.state())) return markPurchase(purchaseId, "REFUNDED", cause.getMessage());
            if (!"HELD".equals(escrow.state())) {
                return markPurchase(purchaseId, "MANUAL_REVIEW", "Unexpected escrow state: " + escrow.state());
            }
            return plugin.api().economy().refund(escrowId, "failed minion purchase")
                    .thenCompose(result -> markPurchase(purchaseId, "REFUNDED", cause.getMessage()));
        });
    }

    private CompletableFuture<Void> deferRecovery(String table, String idColumn, String id, Throwable failure) {
        if (!List.of("sourcecore_minion_collections", "sourcecore_minion_fuel_operations",
                "sourcecore_minion_operations", "sourcecore_minion_upgrades", "sourcecore_minion_purchases").contains(table)
                || !List.of("collection_id", "operation_id", "purchase_id").contains(idColumn)
                || id == null || id.isBlank()) return CompletableFuture.completedFuture(null);
        Throwable cause = unwrap(failure);
        String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        String lastError = message.length() > 512 ? message.substring(0, 512) : message;
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + table + " SET updated_at=?,last_error=? WHERE " + idColumn
                            + "=? AND state NOT IN ('COMPLETED','REFUNDED','DELIVERED','MANUAL_REVIEW')")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, lastError);
                update.setString(3, id);
                update.executeUpdate();
            }
            return null;
        });
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current;
    }

    public CompletableFuture<List<Minion>> list(UUID owner) {
        return plugin.database().transaction(connection -> {
            List<Minion> result = new ArrayList<>();
            List<String> corrupt = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,world,x,y,z,type,level,interval_seconds,amount_per_cycle,"
                            + "last_processed_cycle,enabled,created_at,next_cycle_at,stored_amount,storage_capacity,fuel_until "
                            + "FROM sourcecore_minions WHERE owner=? AND health_state='ACTIVE' ORDER BY created_at DESC LIMIT 100")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        try {
                            result.add(map(rows));
                        } catch (SQLException | RuntimeException invalid) {
                            corrupt.add(id);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion " + id + " has invalid persisted data; quarantining it.", invalid);
                        }
                    }
                }
            }
            quarantineMinions(connection, corrupt);
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Boolean> remove(UUID owner, String id) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement health = connection.prepareStatement(
                    "SELECT health_state FROM sourcecore_minions WHERE id=? AND owner=?")) {
                health.setString(1, id);
                health.setString(2, owner.toString());
                try (ResultSet row = health.executeQuery()) {
                    if (row.next() && !"ACTIVE".equals(row.getString(1))) {
                        throw new SQLException("Este minion está en revisión manual y no puede eliminarse automáticamente.");
                    }
                }
            }
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sourcecore_minion_operations WHERE minion_id=? AND state IN ('PREPARED','MANUAL_REVIEW')")) {
                pending.setString(1, id);
                try (ResultSet rows = pending.executeQuery()) {
                    if (rows.next() && rows.getInt(1) > 0) {
                        throw new SQLException("Este minion tiene una entrega pendiente; inténtalo de nuevo en unos segundos.");
                    }
                }
            }
            for (String pendingSql : List.of(
                    "SELECT COUNT(*) FROM sourcecore_minion_upgrades WHERE minion_id=? AND state IN ('PREPARED','MANUAL_REVIEW')",
                    "SELECT COUNT(*) FROM sourcecore_minion_fuel_operations WHERE minion_id=? AND state IN ('PREPARED','MANUAL_REVIEW')",
                    "SELECT COUNT(*) FROM sourcecore_minion_collections WHERE minion_id=? AND state IN ('PREPARED','MANUAL_REVIEW')",
                    "SELECT COUNT(*) FROM sourcecore_minion_purchases WHERE minion_id=? AND state IN ('PREPARED','RESERVED','CREATED','MANUAL_REVIEW')")) {
                try (PreparedStatement pending = connection.prepareStatement(pendingSql)) {
                    pending.setString(1, id);
                    try (ResultSet rows = pending.executeQuery()) {
                        if (rows.next() && rows.getInt(1) > 0) {
                            throw new SQLException("Este minion tiene una operación económica o entrega pendiente; inténtalo de nuevo en unos segundos.");
                        }
                    }
                }
            }
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_minions WHERE id=? AND owner=?")) {
                delete.setString(1, id);
                delete.setString(2, owner.toString());
                int removed = delete.executeUpdate();
                if (removed == 1) {
                    for (String table : List.of("sourcecore_minion_operations", "sourcecore_minion_upgrades",
                            "sourcecore_minion_fuel_operations", "sourcecore_minion_collections",
                            "sourcecore_minion_purchases")) {
                        try (PreparedStatement cleanup = connection.prepareStatement(
                                "DELETE FROM " + table + " WHERE minion_id=?")) {
                            cleanup.setString(1, id);
                            cleanup.executeUpdate();
                        }
                    }
                }
                return removed == 1;
            }
        });
    }

    public CompletableFuture<Integer> collect(UUID owner, String id) {
        String collectionId = UUID.randomUUID().toString();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement health = connection.prepareStatement(
                    "SELECT health_state FROM sourcecore_minions WHERE id=? AND owner=?")) {
                health.setString(1, id);
                health.setString(2, owner.toString());
                try (ResultSet row = health.executeQuery()) {
                    if (!row.next()) return null;
                    if (!"ACTIVE".equals(row.getString(1))) {
                        throw new SQLException("Este minion está en revisión manual y no puede recogerse automáticamente.");
                    }
                }
            }
            try (PreparedStatement review = connection.prepareStatement(
                    "SELECT collection_id FROM sourcecore_minion_collections "
                            + "WHERE minion_id=? AND owner=? AND state='MANUAL_REVIEW' LIMIT 1")) {
                review.setString(1, id);
                review.setString(2, owner.toString());
                try (ResultSet row = review.executeQuery()) {
                    if (row.next()) throw new SQLException("A prior collection requires manual review: " + row.getString(1));
                }
            }
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT collection_id,resource,amount FROM sourcecore_minion_collections "
                            + "WHERE minion_id=? AND owner=? AND state='PREPARED' ORDER BY created_at ASC LIMIT 1")) {
                pending.setString(1, id);
                pending.setString(2, owner.toString());
                try (ResultSet row = pending.executeQuery()) {
                    if (row.next()) {
                        Material material = Material.matchMaterial(row.getString(2));
                        int pendingAmount = row.getInt(3);
                        if (material == null || !material.isItem() || material.isAir() || pendingAmount <= 0) {
                            throw new SQLException("Pending minion collection is corrupt; preserved for manual review.");
                        }
                        return new Collection(row.getString(1), owner, material, pendingAmount);
                    }
                }
            }
            String resource;
            int amount;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT resource,stored_amount FROM sourcecore_minions WHERE id=? AND owner=?")) {
                query.setString(1, id);
                query.setString(2, owner.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    resource = row.getString(1);
                    amount = row.getInt(2);
                }
            }
            Material material = Material.matchMaterial(resource);
            if (material == null || !material.isItem() || material.isAir()) {
                throw new SQLException("Minion storage contains an invalid resource; contents were preserved.");
            }
            if (amount <= 0) return new Collection(collectionId, owner, material, 0);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_minion_collections(collection_id,minion_id,owner,resource,amount,state,created_at,updated_at,last_error)"
                            + " VALUES(?,?,?,?,?,'PREPARED',?,?,NULL)")) {
                long now = System.currentTimeMillis();
                insert.setString(1, collectionId);
                insert.setString(2, id);
                insert.setString(3, owner.toString());
                insert.setString(4, material.name());
                insert.setInt(5, amount);
                insert.setLong(6, now);
                insert.setLong(7, now);
                insert.executeUpdate();
            }
            try (PreparedStatement clear = connection.prepareStatement(
                    "UPDATE sourcecore_minions SET stored_amount=0,updated_at=? WHERE id=? AND owner=? AND stored_amount=?")) {
                clear.setLong(1, System.currentTimeMillis());
                clear.setString(2, id);
                clear.setString(3, owner.toString());
                clear.setInt(4, amount);
                if (clear.executeUpdate() != 1) throw new SQLException("Minion storage changed during collection.");
            }
            return new Collection(collectionId, owner, material, amount);
        }).thenCompose(collection -> {
            if (collection == null) return CompletableFuture.completedFuture(-1);
            if (collection.amount() == 0) return CompletableFuture.completedFuture(0);
            return enqueueOnMain(collection.owner(), collection.material(), collection.amount(),
                    "minion-collection", collection.collectionId())
                    .thenCompose(ignored -> markCollectionCompleted(collection.collectionId()))
                    .thenApply(ignored -> collection.amount());
        });
    }

    private CompletableFuture<Void> markCollectionCompleted(String collectionId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_minion_collections SET state='COMPLETED',updated_at=?,last_error=NULL "
                            + "WHERE collection_id=? AND state='PREPARED'")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, collectionId);
                update.executeUpdate();
            }
            return null;
        });
    }

    private CompletableFuture<Integer> recoverCollections() {
        long staleBefore = System.currentTimeMillis() - 300_000L;
        return plugin.database().supply(connection -> {
            List<Collection> pending = new ArrayList<>();
            List<String> invalidCollections = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT collection_id,owner,resource,amount FROM sourcecore_minion_collections "
                            + "WHERE state='PREPARED' AND updated_at<? ORDER BY created_at ASC LIMIT ?")) {
                query.setLong(1, staleBefore);
                query.setInt(2, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String collectionId = rows.getString(1);
                        try {
                            Material material = Material.matchMaterial(rows.getString(3));
                            UUID owner = UUID.fromString(rows.getString(2));
                            int amount = rows.getInt(4);
                            if (material == null || !material.isItem() || material.isAir() || amount <= 0) {
                                invalidCollections.add(collectionId);
                                continue;
                            }
                            pending.add(new Collection(collectionId, owner, material, amount));
                        } catch (RuntimeException invalid) {
                            invalidCollections.add(collectionId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion collection " + collectionId + " has corrupt journal data; preserved for manual recovery.", invalid);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_minion_collections SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE collection_id=? AND state='PREPARED'")) {
                for (String invalidId : invalidCollections) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Invalid resource payload or owner UUID; manual recovery required.");
                    quarantine.setString(3, invalidId);
                    quarantine.addBatch();
                }
                if (!invalidCollections.isEmpty()) quarantine.executeBatch();
            }
            return pending;
        }).thenCompose(pending -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (Collection collection : pending) {
                chain = chain.thenCompose(count -> enqueueOnMain(collection.owner(), collection.material(),
                        collection.amount(), "minion-collection", collection.collectionId())
                        .thenCompose(ignored -> markCollectionCompleted(collection.collectionId()))
                        .thenApply(ignored -> count + 1)
                        .exceptionally(failure -> {
                            plugin.getLogger().warning("Minion collection recovery pending for "
                                    + collection.collectionId() + ": " + unwrap(failure).getMessage());
                            deferRecovery("sourcecore_minion_collections", "collection_id", collection.collectionId(), failure)
                                    .exceptionally(deferFailure -> {
                                        plugin.getLogger().log(Level.SEVERE,
                                                "Could not defer a failed minion recovery journal row.", unwrap(deferFailure));
                                        return null;
                                    });
                            return count;
                        }));
            }
            return chain;
        });
    }

    public CompletableFuture<Long> refuel(UUID owner, String id, int hours) {
        boolean enabled = plugin.configs().get("minions.yml").getBoolean("fuel.enabled", false);
        if (!enabled) return CompletableFuture.failedFuture(new IllegalStateException("El combustible está desactivado."));
        int maxHours = Math.max(1, Math.min(720,
                plugin.configs().get("minions.yml").getInt("fuel.max-hours-per-refuel", 168)));
        if (hours < 1 || hours > maxHours) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Las horas deben estar entre 1 y " + maxHours + "."));
        }
        return list(owner).thenCompose(minions -> {
            Minion minion = minions.stream().filter(candidate -> candidate.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No se encontró ese minion."));
            String currency = plugin.configs().get("minions.yml").getString("fuel.currency",
                    plugin.configs().get("minions.yml").getString("costs.currency", plugin.api().economy().defaultCurrency()));
            var currencyInfo = currency == null || !currency.matches("[a-z0-9_-]{1,32}")
                    ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                    : plugin.api().economy().currency(currency);
            java.math.BigDecimal costPerHour;
            java.math.BigDecimal cost;
            try {
                costPerHour = new java.math.BigDecimal(plugin.configs().get("minions.yml")
                        .getString("fuel.cost-per-hour", "25"));
                if (costPerHour.signum() <= 0 || costPerHour.compareTo(new java.math.BigDecimal("1000000000")) > 0
                        || currencyInfo.isEmpty()) {
                    throw new NumberFormatException("invalid fuel price or currency");
                }
                cost = costPerHour.setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY)
                        .multiply(java.math.BigDecimal.valueOf(hours));
                if (cost.compareTo(new java.math.BigDecimal("1000000000000")) > 0) {
                    throw new ArithmeticException("fuel cost exceeds supported range");
                }
            } catch (RuntimeException invalid) {
                return CompletableFuture.failedFuture(new IllegalStateException("El precio, precisión o moneda del combustible está mal configurado."));
            }
            long now = System.currentTimeMillis();
            long newFuelUntil;
            try {
                newFuelUntil = Math.addExact(Math.max(now, minion.fuelUntil()), Math.multiplyExact(hours, 3_600_000L));
            } catch (ArithmeticException overflow) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("La duración de combustible es demasiado grande."));
            }
            String operationId = "minion-fuel:" + minion.id() + ":" + newFuelUntil;
            return plugin.database().transaction(connection -> {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_minion_fuel_operations(operation_id,minion_id,owner,fuel_until,"
                                + "hours,currency,cost,state,created_at,updated_at,last_error)"
                                + " VALUES(?,?,?,?,?,?,?,'PREPARED',?,?,NULL)")) {
                    insert.setString(1, operationId);
                    insert.setString(2, minion.id());
                    insert.setString(3, owner.toString());
                    insert.setLong(4, newFuelUntil);
                    insert.setInt(5, hours);
                    insert.setString(6, currency);
                    insert.setString(7, cost.toPlainString());
                    insert.setLong(8, now);
                    insert.setLong(9, now);
                    int inserted = insert.executeUpdate();
                    if (inserted == 1) {
                        try (PreparedStatement current = connection.prepareStatement(
                                "SELECT fuel_until FROM sourcecore_minions WHERE id=? AND owner=?")) {
                            current.setString(1, minion.id());
                            current.setString(2, owner.toString());
                            try (ResultSet row = current.executeQuery()) {
                                if (!row.next() || row.getLong(1) != minion.fuelUntil()) {
                                    throw new SQLException("Fuel balance changed; retry the refuel command.");
                                }
                            }
                        }
                        try (PreparedStatement pending = connection.prepareStatement(
                                "SELECT COUNT(*) FROM sourcecore_minion_fuel_operations "
                                        + "WHERE minion_id=? AND state IN ('PREPARED','MANUAL_REVIEW') AND operation_id<>?")) {
                            pending.setString(1, minion.id());
                            pending.setString(2, operationId);
                            try (ResultSet row = pending.executeQuery()) {
                                if (row.next() && row.getInt(1) > 0) {
                                    throw new SQLException("Another fuel purchase is still pending for this minion.");
                                }
                            }
                        }
                    }
                }
                try (PreparedStatement verify = connection.prepareStatement(
                        "SELECT owner,hours,currency,cost,state FROM sourcecore_minion_fuel_operations WHERE operation_id=?")) {
                    verify.setString(1, operationId);
                    try (ResultSet row = verify.executeQuery()) {
                        if (!row.next() || !owner.toString().equals(row.getString(1)) || row.getInt(2) != hours
                                || !currency.equals(row.getString(3))
                                || cost.compareTo(new java.math.BigDecimal(row.getString(4))) != 0
                                || "FAILED".equals(row.getString(5))
                                || "MANUAL_REVIEW".equals(row.getString(5))) {
                            throw new SQLException("Fuel operation conflicts with an existing journal entry.");
                        }
                        if ("COMPLETED".equals(row.getString(5))) return newFuelUntil;
                    }
                }
                return 0L;
            }).thenCompose(existing -> {
                if (existing > 0) return CompletableFuture.completedFuture(existing);
                return plugin.api().economy().transfer(EconomyAccounts.player(owner), EconomyAccounts.treasury(),
                        currency, cost, operationId, "minion fuel purchase " + hours + " hours")
                        .thenCompose(result -> {
                            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                return plugin.database().transaction(connection -> {
                                    try (PreparedStatement delete = connection.prepareStatement(
                                            "DELETE FROM sourcecore_minion_fuel_operations WHERE operation_id=? AND state='PREPARED'")) {
                                        delete.setString(1, operationId);
                                        delete.executeUpdate();
                                    }
                                    return 0L;
                                }).thenCompose(ignored -> CompletableFuture.failedFuture(
                                        new IllegalStateException("Saldo insuficiente para comprar combustible.")));
                            }
                            return applyFuel(operationId);
                        });
            });
        });
    }

    private CompletableFuture<Long> applyFuel(String operationId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT minion_id,owner,fuel_until,state FROM sourcecore_minion_fuel_operations WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Fuel journal entry is missing.");
                    String minionId = row.getString(1);
                    String owner = row.getString(2);
                    long fuelUntil = row.getLong(3);
                    String state = row.getString(4);
                    if ("COMPLETED".equals(state)) return fuelUntil;
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_minions SET fuel_until=MAX(fuel_until,?),updated_at=? WHERE id=? AND owner=?")) {
                        update.setLong(1, fuelUntil);
                        update.setLong(2, System.currentTimeMillis());
                        update.setString(3, minionId);
                        update.setString(4, owner);
                        if (update.executeUpdate() != 1) {
                            throw new SQLException("Fuel was charged but could not be applied; journal recovery will retry.");
                        }
                    }
                    try (PreparedStatement complete = connection.prepareStatement(
                            "UPDATE sourcecore_minion_fuel_operations SET state='COMPLETED',updated_at=?,last_error=NULL "
                                    + "WHERE operation_id=?")) {
                        complete.setLong(1, System.currentTimeMillis());
                        complete.setString(2, operationId);
                        complete.executeUpdate();
                    }
                    return fuelUntil;
                }
            }
        });
    }

    private CompletableFuture<Integer> recoverFuelPurchases() {
        long staleBefore = System.currentTimeMillis() - 300_000L;
        return plugin.database().supply(connection -> {
            List<FuelRecovery> pending = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner,currency,cost FROM sourcecore_minion_fuel_operations "
                            + "WHERE state='PREPARED' AND updated_at<? ORDER BY created_at ASC LIMIT ?")) {
                query.setLong(1, staleBefore);
                query.setInt(2, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String operationId = rows.getString(1);
                        try {
                            pending.add(new FuelRecovery(operationId, UUID.fromString(rows.getString(2)),
                                    rows.getString(3), new java.math.BigDecimal(rows.getString(4))));
                        } catch (RuntimeException corrupt) {
                            invalid.add(operationId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion fuel journal " + operationId + " is corrupt; manual recovery required.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_minion_fuel_operations SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state='PREPARED'")) {
                for (String operationId : invalid) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Invalid owner UUID or cost; manual recovery required.");
                    quarantine.setString(3, operationId);
                    quarantine.addBatch();
                }
                if (!invalid.isEmpty()) quarantine.executeBatch();
            }
            return pending;
        }).thenCompose(operations -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (FuelRecovery fuel : operations) {
                chain = chain.thenCompose(count -> plugin.api().economy().transfer(EconomyAccounts.player(fuel.owner()),
                        EconomyAccounts.treasury(), fuel.currency(), fuel.cost(), fuel.operationId(),
                        "minion fuel purchase recovery")
                        .thenCompose(result -> {
                            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                return plugin.database().transaction(connection -> {
                                    try (PreparedStatement delete = connection.prepareStatement(
                                            "DELETE FROM sourcecore_minion_fuel_operations WHERE operation_id=? AND state='PREPARED'")) {
                                        delete.setString(1, fuel.operationId());
                                        delete.executeUpdate();
                                    }
                                    return count;
                                });
                            }
                            return applyFuel(fuel.operationId()).thenApply(until -> count + 1);
                        }).exceptionally(failure -> {
                            plugin.getLogger().warning("Minion fuel recovery pending for " + fuel.operationId()
                                    + ": " + unwrap(failure).getMessage());
                            deferRecovery("sourcecore_minion_fuel_operations", "operation_id", fuel.operationId(), failure)
                                    .exceptionally(deferFailure -> {
                                        plugin.getLogger().log(Level.SEVERE,
                                                "Could not defer a failed minion recovery journal row.", unwrap(deferFailure));
                                        return null;
                                    });
                            return count;
                        }));
            }
            return chain;
        });
    }

    public CompletableFuture<Integer> upgrade(UUID owner, String id) {
        return list(owner).thenCompose(minions -> {
            Minion minion = minions.stream().filter(candidate -> candidate.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No se encontró ese minion."));
            int maxLevel = Math.max(1, Math.min(10,
                    plugin.configs().get("minions.yml").getInt("upgrades.max-level", 5)));
            int targetLevel = minion.level() + 1;
            if (targetLevel > maxLevel) {
                return CompletableFuture.failedFuture(new IllegalStateException("Este minion ya alcanzó su nivel máximo."));
            }
            String currency = plugin.configs().get("minions.yml").getString("costs.currency",
                    plugin.api().economy().defaultCurrency());
            java.math.BigDecimal base;
            java.math.BigDecimal multiplier;
            var currencyInfo = currency == null || !currency.matches("[a-z0-9_-]{1,32}")
                    ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                    : plugin.api().economy().currency(currency);
            try {
                var config = plugin.configs().get("minions.yml");
                base = new java.math.BigDecimal(config.getString("upgrades.base-cost", "500"));
                multiplier = new java.math.BigDecimal(config.getString("upgrades.cost-multiplier", "2"));
                if (base.signum() <= 0 || base.compareTo(new java.math.BigDecimal("1000000000")) > 0
                        || multiplier.compareTo(java.math.BigDecimal.ONE) < 0
                        || multiplier.compareTo(new java.math.BigDecimal("10")) > 0 || currencyInfo.isEmpty()) {
                    throw new NumberFormatException("invalid upgrade price or currency");
                }
            } catch (RuntimeException invalid) {
                return CompletableFuture.failedFuture(new IllegalStateException("El precio o moneda de mejora está mal configurado."));
            }
            java.math.BigDecimal cost;
            try {
                cost = base.multiply(multiplier.pow(targetLevel - 1))
                        .setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY);
                if (cost.signum() <= 0 || cost.compareTo(new java.math.BigDecimal("1000000000000")) > 0) {
                    throw new ArithmeticException("upgrade cost exceeds supported range");
                }
            } catch (ArithmeticException invalidCost) {
                return CompletableFuture.failedFuture(new IllegalStateException("El coste de mejora supera el rango o precisión permitidos."));
            }
            int nextAmount = Math.min(64, minion.amountPerCycle() * 2);
            int nextInterval = Math.max(30, minion.intervalSeconds() - 15);
            int storageIncrease = Math.max(64, Math.min(100_000,
                    plugin.configs().get("minions.yml").getInt("storage.per-level-increase", 288)));
            int nextStorageCapacity = Math.min(100_000, minion.storageCapacity() + storageIncrease);
            String operationId = "minion-upgrade:" + minion.id() + ":" + targetLevel;
            long now = System.currentTimeMillis();
            return plugin.database().transaction(connection -> {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_minion_upgrades(operation_id,minion_id,owner,target_level,"
                                + "amount_per_cycle,interval_seconds,currency,cost,state,created_at,updated_at,last_error,storage_capacity)"
                                + " VALUES(?,?,?,?,?,?,?,?,'PREPARED',?,?,NULL,?)")) {
                    insert.setString(1, operationId);
                    insert.setString(2, minion.id());
                    insert.setString(3, owner.toString());
                    insert.setInt(4, targetLevel);
                    insert.setInt(5, nextAmount);
                    insert.setInt(6, nextInterval);
                    insert.setString(7, currency);
                    insert.setString(8, cost.toPlainString());
                    insert.setLong(9, now);
                    insert.setLong(10, now);
                    insert.setInt(11, nextStorageCapacity);
                    insert.executeUpdate();
                }
                try (PreparedStatement verify = connection.prepareStatement(
                        "SELECT owner,target_level,amount_per_cycle,interval_seconds,currency,cost,state,storage_capacity "
                                + "FROM sourcecore_minion_upgrades WHERE operation_id=?")) {
                    verify.setString(1, operationId);
                    try (ResultSet row = verify.executeQuery()) {
                        if (!row.next() || !owner.toString().equals(row.getString(1))
                                || row.getInt(2) != targetLevel || row.getInt(3) != nextAmount
                                || row.getInt(4) != nextInterval || !currency.equals(row.getString(5))
                                || cost.compareTo(new java.math.BigDecimal(row.getString(6))) != 0
                                || row.getInt(8) != nextStorageCapacity || "FAILED".equals(row.getString(7))
                                || "MANUAL_REVIEW".equals(row.getString(7))) {
                            throw new SQLException("Upgrade operation conflicts with an existing journal entry.");
                        }
                        if ("COMPLETED".equals(row.getString(7))) return targetLevel;
                    }
                }
                return -1;
            }).thenCompose(existing -> {
                if (existing >= 0) return CompletableFuture.completedFuture(existing);
                return plugin.api().economy().transfer(EconomyAccounts.player(owner), EconomyAccounts.treasury(),
                        currency, cost, operationId, "minion upgrade to level " + targetLevel)
                        .thenCompose(result -> {
                            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                return plugin.database().transaction(connection -> {
                                    try (PreparedStatement delete = connection.prepareStatement(
                                            "DELETE FROM sourcecore_minion_upgrades WHERE operation_id=? AND state='PREPARED'")) {
                                        delete.setString(1, operationId);
                                        delete.executeUpdate();
                                    }
                                    return null;
                                }).thenCompose(ignored -> CompletableFuture.failedFuture(
                                        new IllegalStateException("Saldo insuficiente para mejorar el minion.")));
                            }
                            return applyUpgrade(operationId);
                        });
            });
        });
    }

    private CompletableFuture<Integer> applyUpgrade(String operationId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT minion_id,owner,target_level,amount_per_cycle,interval_seconds,state,storage_capacity "
                            + "FROM sourcecore_minion_upgrades WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Upgrade journal entry is missing.");
                    String minionId = row.getString(1);
                    String owner = row.getString(2);
                    int target = row.getInt(3);
                    int amount = row.getInt(4);
                    int interval = row.getInt(5);
                    String state = row.getString(6);
                    int storageCapacity = row.getInt(7);
                    if ("COMPLETED".equals(state)) return target;
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_minions SET level=?,amount_per_cycle=?,interval_seconds=?,storage_capacity=?,updated_at=? "
                                    + "WHERE id=? AND owner=? AND level=?")) {
                        update.setInt(1, target);
                        update.setInt(2, amount);
                        update.setInt(3, interval);
                        update.setInt(4, storageCapacity);
                        update.setLong(5, System.currentTimeMillis());
                        update.setString(6, minionId);
                        update.setString(7, owner);
                        update.setInt(8, target - 1);
                        int changed = update.executeUpdate();
                        if (changed != 1) {
                            try (PreparedStatement verify = connection.prepareStatement(
                                    "SELECT level FROM sourcecore_minions WHERE id=? AND owner=?")) {
                                verify.setString(1, minionId);
                                verify.setString(2, owner);
                                try (ResultSet current = verify.executeQuery()) {
                                    if (!current.next() || current.getInt(1) < target) {
                                        throw new SQLException("Upgrade was charged but could not be applied; journal recovery will retry.");
                                    }
                                }
                            }
                        }
                    }
                    try (PreparedStatement complete = connection.prepareStatement(
                            "UPDATE sourcecore_minion_upgrades SET state='COMPLETED',updated_at=?,last_error=NULL "
                                    + "WHERE operation_id=?")) {
                        complete.setLong(1, System.currentTimeMillis());
                        complete.setString(2, operationId);
                        complete.executeUpdate();
                    }
                    return target;
                }
            }
        });
    }

    public CompletableFuture<Boolean> setEnabled(UUID owner, String id, boolean enabled) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_minions SET enabled=?,updated_at=?,"
                            + "next_cycle_at=CASE WHEN ?=1 THEN ?+(interval_seconds*1000) ELSE next_cycle_at END "
                            + "WHERE id=? AND owner=? AND health_state='ACTIVE' AND enabled<>?")) {
                long now = System.currentTimeMillis();
                update.setInt(1, enabled ? 1 : 0);
                update.setLong(2, now);
                update.setInt(3, enabled ? 1 : 0);
                update.setLong(4, now);
                update.setString(5, id);
                update.setString(6, owner.toString());
                update.setInt(7, enabled ? 1 : 0);
                return update.executeUpdate() == 1;
            }
        });
    }

    /** Processes a bounded page of pending delivery operations and due virtual cycles. */
    public MinionSummary summary(UUID owner) {
        return summaryCache.getOrDefault(owner, new MinionSummary(0, 0, 0));
    }

    private void refreshSummaryCache() {
        if (!running || !summaryRefreshInFlight.compareAndSet(false, true)) return;
        long generation = summaryGeneration.get();
        plugin.database().supply(connection -> {
            Map<UUID, MinionSummary> next = new java.util.HashMap<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT owner,COUNT(*),SUM(CASE WHEN enabled=1 THEN 1 ELSE 0 END),COALESCE(SUM(stored_amount),0) "
                            + "FROM sourcecore_minions WHERE health_state='ACTIVE' GROUP BY owner");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        next.put(UUID.fromString(rows.getString(1)),
                                new MinionSummary(rows.getInt(2), rows.getInt(3), rows.getLong(4)));
                    } catch (IllegalArgumentException invalidOwner) {
                        plugin.getLogger().warning("Skipping minion summary row with invalid owner UUID.");
                    }
                }
            }
            return Map.copyOf(next);
        }).whenComplete((next, failure) -> {
            if (generation == summaryGeneration.get() && failure == null && next != null && running) {
                summaryCache = next;
                lastSummaryRefreshAt = System.currentTimeMillis();
            } else if (generation == summaryGeneration.get() && failure != null && running) {
                lastSummaryRefreshAt = System.currentTimeMillis();
                plugin.getLogger().warning("Minion summary cache refresh failed: " + unwrap(failure).getMessage());
            }
            summaryRefreshInFlight.set(false);
        });
    }

    public CompletableFuture<Integer> tick() {
        if (!running || !tickInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(0);
        }
        if (System.currentTimeMillis() - lastSummaryRefreshAt >= 30_000L) refreshSummaryCache();
        CompletableFuture<Integer> work = recoverPurchases().thenCompose(purchases ->
                recoverUpgrades().thenCompose(upgrades -> recoverFuelPurchases().thenCompose(fuelPurchases -> {
                    CompletableFuture<Integer> deliveryRecovery = plugin.api().itemDelivery().isAvailable()
                            ? recoverPending().thenCompose(pending -> recoverCollections().thenApply(collections -> pending + collections))
                            : CompletableFuture.completedFuture(0);
                    return deliveryRecovery.thenCompose(recovered -> dueMinions().thenCompose(minions -> {
                        CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
                        for (Minion minion : minions) {
                            chain = chain.thenCompose(count -> processDue(minion).handle((done, failure) -> {
                                if (failure != null) {
                                    plugin.getLogger().warning("Minion " + minion.id()
                                            + " cycle failed: " + unwrap(failure).getMessage());
                                    return count;
                                }
                                return count + done;
                            }));
                        }
                        return chain.thenApply(done -> done + purchases + upgrades + fuelPurchases + recovered);
                    }));
                })));
        return work.whenComplete((ignored, failure) -> tickInFlight.set(false));
    }

    private CompletableFuture<List<Minion>> dueMinions() {
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            List<Minion> result = new ArrayList<>();
            List<String> corrupt = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,world,x,y,z,type,level,interval_seconds,amount_per_cycle,"
                            + "last_processed_cycle,enabled,created_at,next_cycle_at,stored_amount,storage_capacity,fuel_until "
                            + "FROM sourcecore_minions WHERE enabled=1 AND health_state='ACTIVE' "
                            + "AND next_cycle_at>0 AND next_cycle_at<=? ORDER BY next_cycle_at ASC LIMIT ?")) {
                query.setLong(1, now);
                query.setInt(2, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        try {
                            Minion minion = map(rows);
                            result.add(minion);
                        } catch (SQLException | RuntimeException invalid) {
                            corrupt.add(id);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Due minion " + id + " has invalid persisted data; quarantining it.", invalid);
                        }
                    }
                }
            }
            quarantineMinions(connection, corrupt);
            return result;
        });
    }

    private CompletableFuture<Integer> processDue(Minion minion) {
        long now = System.currentTimeMillis();
        long intervalMillis = minion.intervalSeconds() * 1000L;
        long dueCycles = 1L + Math.max(0L, now - minion.nextCycleAt()) / intervalMillis;
        long catchupCap = Math.max(1, Math.min(10_000, plugin.configs().get("minions.yml")
                .getLong("production.max-catchup-cycles", 288)));
        long perPass = Math.max(1, Math.min(24, plugin.configs().get("minions.yml")
                .getLong("production.max-cycles-per-pass", 4)));
        long skippedCycles = Math.max(0L, dueCycles - catchupCap);
        CompletableFuture<Boolean> skip = skippedCycles == 0
                ? CompletableFuture.completedFuture(true)
                : plugin.database().transaction(connection -> {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_minions SET next_cycle_at=next_cycle_at+?,updated_at=? "
                                    + "WHERE id=? AND enabled=1 AND last_processed_cycle=? AND next_cycle_at=?")) {
                        update.setLong(1, Math.multiplyExact(skippedCycles, intervalMillis));
                        update.setLong(2, System.currentTimeMillis());
                        update.setString(3, minion.id());
                        update.setLong(4, minion.lastProcessedCycle());
                        update.setLong(5, minion.nextCycleAt());
                        return update.executeUpdate() == 1;
                    }
                });
        return skip.thenCompose(applied -> {
            if (!applied) return CompletableFuture.completedFuture(0);
            long cycles = Math.min(Math.min(dueCycles, catchupCap), perPass);
            if (cycles <= 0) return CompletableFuture.completedFuture(0);
            boolean fuelEnabled = plugin.configs().get("minions.yml").getBoolean("fuel.enabled", false);
            long firstDueAt = minion.nextCycleAt() + skippedCycles * intervalMillis;
            long firstCycle = minion.lastProcessedCycle() + 1;
            return processCycles(minion, firstCycle, (int) cycles, firstDueAt, fuelEnabled);
        });
    }

    private CompletableFuture<Integer> processCycles(Minion minion, long firstCycle, int cycles,
                                                       long firstDueAt, boolean fuelEnabled) {
        return plugin.database().transaction(connection -> {
            long now = System.currentTimeMillis();
            int amountPerCycle;
            int intervalSeconds;
            int storedAmount;
            int storageCapacity;
            long fuelUntil;
            try (PreparedStatement current = connection.prepareStatement(
                    "SELECT amount_per_cycle,interval_seconds,fuel_until,last_processed_cycle,next_cycle_at,enabled,"
                            + "stored_amount,storage_capacity FROM sourcecore_minions WHERE id=?")) {
                current.setString(1, minion.id());
                try (ResultSet row = current.executeQuery()) {
                    if (!row.next() || row.getInt(6) != 1
                            || row.getLong(4) != firstCycle - 1
                            || row.getLong(5) != firstDueAt
                            || row.getInt(1) != minion.amountPerCycle()
                            || row.getInt(2) != minion.intervalSeconds()
                            || row.getLong(3) != minion.fuelUntil()) {
                        return 0;
                    }
                    amountPerCycle = row.getInt(1);
                    intervalSeconds = row.getInt(2);
                    fuelUntil = row.getLong(3);
                    storedAmount = row.getInt(7);
                    storageCapacity = row.getInt(8);
                    if (storedAmount < 0 || storageCapacity < 1 || storedAmount > storageCapacity) {
                        throw new SQLException("Minion storage is outside its configured capacity.");
                    }
                }
            }
            long currentIntervalMillis = intervalSeconds * 1000L;
            int processedCycles = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_minion_operations(operation_id,minion_id,cycle,state,created_at)"
                            + " VALUES(?,?,?,?,?)");
                 PreparedStatement update = connection.prepareStatement(
                         "UPDATE sourcecore_minions SET stored_amount=stored_amount+?,"
                                 + "last_processed_cycle=?,next_cycle_at=next_cycle_at+?,updated_at=? "
                                 + "WHERE id=? AND last_processed_cycle=? AND enabled=1 "
                                 + "AND stored_amount<=storage_capacity-?");
                 PreparedStatement verify = connection.prepareStatement(
                         "SELECT state FROM sourcecore_minion_operations WHERE operation_id=?")) {
                for (int offset = 0; offset < cycles; offset++) {
                    long cycle = firstCycle + offset;
                    long dueAt = firstDueAt + offset * currentIntervalMillis;
                    boolean produce = !fuelEnabled || dueAt <= fuelUntil;
                    // Never consume a production cycle while storage cannot hold the full output.
                    // The cycle remains due and is retried after the owner collects resources.
                    if (produce && storageCapacity - storedAmount < amountPerCycle) break;
                    String operationId = "minion:" + minion.id() + ":" + cycle;
                    String state = produce ? "STORED" : "NO_FUEL";
                    insert.setString(1, operationId);
                    insert.setString(2, minion.id());
                    insert.setLong(3, cycle);
                    insert.setString(4, state);
                    insert.setLong(5, now);
                    if (insert.executeUpdate() == 1) {
                        update.setInt(1, produce ? amountPerCycle : 0);
                        update.setLong(2, cycle);
                        update.setLong(3, currentIntervalMillis);
                        update.setLong(4, now);
                        update.setString(5, minion.id());
                        update.setLong(6, cycle - 1);
                        update.setInt(7, produce ? amountPerCycle : 0);
                        if (update.executeUpdate() != 1) {
                            throw new SQLException("Minion cycle changed concurrently; transaction rolled back.");
                        }
                        if (produce) storedAmount += amountPerCycle;
                    } else {
                        verify.setString(1, operationId);
                        try (ResultSet row = verify.executeQuery()) {
                            if (!row.next() || !state.equals(row.getString(1))) {
                                throw new SQLException("Minion cycle journal is inconsistent.");
                            }
                        }
                    }
                    processedCycles++;
                }
            }
            if (processedCycles == 0) return 0;
            long lastCycle = firstCycle + processedCycles - 1L;
            long pruneBefore = lastCycle - 1_000L;
            if (pruneBefore > 0) {
                try (PreparedStatement prune = connection.prepareStatement(
                        "DELETE FROM sourcecore_minion_operations WHERE minion_id=? AND cycle<? "
                                + "AND state IN ('STORED','NO_FUEL','DELIVERED')")) {
                    prune.setString(1, minion.id());
                    prune.setLong(2, pruneBefore);
                    prune.executeUpdate();
                }
            }
            return processedCycles;
        });
    }

    private CompletableFuture<Integer> recoverPurchases() {
        long staleBefore = System.currentTimeMillis() - 300_000L;
        return plugin.database().transaction(connection -> {
            List<Purchase> purchases = new ArrayList<>();
            List<String> invalidPurchases = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT purchase_id,escrow_id,state FROM sourcecore_minion_purchases "
                            + "WHERE state IN ('PREPARED','RESERVED','CREATED') AND created_at<? AND updated_at<? "
                            + "ORDER BY created_at ASC LIMIT ?")) {
                query.setLong(1, staleBefore);
                query.setLong(2, staleBefore);
                query.setInt(3, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String purchaseId = rows.getString(1);
                        String escrowId = rows.getString(2);
                        String state = rows.getString(3);
                        try {
                            UUID.fromString(purchaseId);
                            if (escrowId == null || !escrowId.startsWith("minion-purchase:")
                                    || !escrowId.substring("minion-purchase:".length()).equals(purchaseId)
                                    || !List.of("PREPARED", "RESERVED", "CREATED").contains(state)) {
                                throw new IllegalArgumentException("Invalid purchase journal fields.");
                            }
                            purchases.add(new Purchase(purchaseId, escrowId, state));
                        } catch (RuntimeException corrupt) {
                            invalidPurchases.add(purchaseId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion purchase journal " + purchaseId + " is corrupt; manual recovery required.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_minion_purchases SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE purchase_id=? AND state IN ('PREPARED','RESERVED','CREATED')")) {
                for (String purchaseId : invalidPurchases) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Invalid purchase or escrow identifier/state; manual recovery required.");
                    quarantine.setString(3, purchaseId);
                    quarantine.addBatch();
                }
                if (!invalidPurchases.isEmpty()) quarantine.executeBatch();
            }
            return purchases;
        }).thenCompose(purchases -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (Purchase purchase : purchases) {
                chain = chain.thenCompose(count -> plugin.api().economy().escrow(purchase.escrowId())
                        .thenCompose(found -> {
                            if (found.isEmpty()) {
                                return markPurchase(purchase.purchaseId(), "REFUNDED", "Escrow not created before interruption")
                                        .thenApply(ignored -> count + 1);
                            }
                            EconomyEscrow escrow = found.get();
                            if ("CREATED".equals(purchase.state())) {
                                if ("SETTLED".equals(escrow.state())) {
                                    return markPurchase(purchase.purchaseId(), "COMPLETED", null).thenApply(ignored -> count + 1);
                                }
                                if (!"HELD".equals(escrow.state())) {
                                    return markPurchase(purchase.purchaseId(), "MANUAL_REVIEW",
                                            "Unexpected created-purchase escrow state: " + escrow.state())
                                            .thenApply(ignored -> count);
                                }
                                return plugin.api().economy().settle(purchase.escrowId(), EconomyAccounts.treasury(),
                                        "minion purchase recovery").thenCompose(result -> {
                                    if (result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED) {
                                        return markPurchase(purchase.purchaseId(), "COMPLETED", null).thenApply(ignored -> count + 1);
                                    }
                                    return CompletableFuture.completedFuture(count);
                                });
                            }
                            if ("REFUNDED".equals(escrow.state())) {
                                return markPurchase(purchase.purchaseId(), "REFUNDED", "Recovered refunded purchase")
                                        .thenApply(ignored -> count + 1);
                            }
                            if ("HELD".equals(escrow.state())) {
                                return plugin.api().economy().refund(purchase.escrowId(), "interrupted minion purchase")
                                        .thenCompose(result -> markPurchase(purchase.purchaseId(), "REFUNDED",
                                                "Rolled back interrupted purchase"))
                                        .thenApply(ignored -> count + 1);
                            }
                            return markPurchase(purchase.purchaseId(), "MANUAL_REVIEW",
                                    "Unexpected interrupted-purchase escrow state: " + escrow.state())
                                    .thenApply(ignored -> count);
                        }).exceptionally(failure -> {
                            plugin.getLogger().warning("Minion purchase recovery pending for "
                                    + purchase.purchaseId() + ": " + unwrap(failure).getMessage());
                            deferRecovery("sourcecore_minion_purchases", "purchase_id", purchase.purchaseId(), failure)
                                    .exceptionally(deferFailure -> {
                                        plugin.getLogger().log(Level.SEVERE,
                                                "Could not defer a failed minion recovery journal row.", unwrap(deferFailure));
                                        return null;
                                    });
                            return count;
                        }));
            }
            return chain;
        });
    }

    private CompletableFuture<Integer> recoverUpgrades() {
        long staleBefore = System.currentTimeMillis() - 300_000L;
        return plugin.database().transaction(connection -> {
            List<UpgradeRecovery> pending = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner,currency,cost,target_level,amount_per_cycle,interval_seconds,storage_capacity FROM sourcecore_minion_upgrades "
                            + "WHERE state='PREPARED' AND created_at<? AND updated_at<? ORDER BY created_at ASC LIMIT ?")) {
                query.setLong(1, staleBefore);
                query.setLong(2, staleBefore);
                query.setInt(3, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String operationId = rows.getString(1);
                        try {
                            UUID owner = UUID.fromString(rows.getString(2));
                            String currency = rows.getString(3);
                            java.math.BigDecimal cost = new java.math.BigDecimal(rows.getString(4));
                            int targetLevel = rows.getInt(5);
                            int amount = rows.getInt(6);
                            int interval = rows.getInt(7);
                            int capacity = rows.getInt(8);
                            if (currency == null || currency.isBlank() || cost.signum() <= 0 || targetLevel < 2
                                    || amount < 1 || amount > 64 || interval < 30 || interval > 86_400
                                    || capacity < 64 || capacity > 100_000) {
                                throw new IllegalArgumentException("Invalid upgrade journal fields.");
                            }
                            pending.add(new UpgradeRecovery(operationId, owner, currency, cost, targetLevel));
                        } catch (RuntimeException corrupt) {
                            invalid.add(operationId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion upgrade journal " + operationId + " is corrupt; manual recovery required.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_minion_upgrades SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state='PREPARED'")) {
                for (String operationId : invalid) {
                    quarantine.setLong(1, System.currentTimeMillis());
                    quarantine.setString(2, "Invalid owner, currency, cost or target level; manual recovery required.");
                    quarantine.setString(3, operationId);
                    quarantine.addBatch();
                }
                if (!invalid.isEmpty()) quarantine.executeBatch();
            }
            return pending;
        }).thenCompose(operations -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (UpgradeRecovery upgrade : operations) {
                chain = chain.thenCompose(count -> plugin.api().economy().transfer(
                        EconomyAccounts.player(upgrade.owner()), EconomyAccounts.treasury(),
                        upgrade.currency(), upgrade.cost(), upgrade.operationId(),
                        "minion upgrade recovery to level " + upgrade.targetLevel())
                        .thenCompose(result -> {
                            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                return plugin.database().transaction(connection -> {
                                    try (PreparedStatement delete = connection.prepareStatement(
                                            "DELETE FROM sourcecore_minion_upgrades WHERE operation_id=? AND state='PREPARED'")) {
                                        delete.setString(1, upgrade.operationId());
                                        delete.executeUpdate();
                                    }
                                    return count;
                                });
                            }
                            return applyUpgrade(upgrade.operationId()).thenApply(level -> count + 1);
                        }).exceptionally(failure -> {
                            plugin.getLogger().warning("Minion upgrade recovery pending for " + upgrade.operationId()
                                    + ": " + unwrap(failure).getMessage());
                            deferRecovery("sourcecore_minion_upgrades", "operation_id", upgrade.operationId(), failure)
                                    .exceptionally(deferFailure -> {
                                        plugin.getLogger().log(Level.SEVERE,
                                                "Could not defer a failed minion recovery journal row.", unwrap(deferFailure));
                                        return null;
                                    });
                            return count;
                        }));
            }
            return chain;
        });
    }

    private CompletableFuture<Integer> recoverPending() {
        long staleBefore = System.currentTimeMillis() - 300_000L;
        return plugin.database().transaction(connection -> {
            List<MinionCycle> pending = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT o.operation_id,o.minion_id,o.cycle,m.owner,m.type,m.amount_per_cycle,m.interval_seconds "
                            + "FROM sourcecore_minion_operations o LEFT JOIN sourcecore_minions m ON m.id=o.minion_id "
                            + "WHERE o.state='PREPARED' AND o.updated_at<? ORDER BY o.created_at ASC LIMIT ?")) {
                query.setLong(1, staleBefore);
                query.setInt(2, MAX_BATCH);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String operationId = rows.getString(1);
                        try {
                            String minionId = rows.getString(2);
                            long cycle = rows.getLong(3);
                            UUID.fromString(minionId);
                            UUID owner = UUID.fromString(rows.getString(4));
                            Type type = Type.parse(rows.getString(5));
                            int amount = rows.getInt(6);
                            int interval = rows.getInt(7);
                            if (type == null || cycle < 1 || !operationId.equals("minion:" + minionId + ":" + cycle)
                                    || amount < 1 || amount > 64 || interval < 30 || interval > 86_400) {
                                throw new IllegalArgumentException("Invalid minion operation payload.");
                            }
                            pending.add(new MinionCycle(operationId, minionId, cycle, owner, type, amount, interval));
                        } catch (RuntimeException corrupt) {
                            invalid.add(operationId);
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Minion operation " + operationId + " is corrupt; manual recovery required.", corrupt);
                        }
                    }
                }
            }
            try (PreparedStatement quarantine = connection.prepareStatement(
                    "UPDATE sourcecore_minion_operations SET state='MANUAL_REVIEW' WHERE operation_id=? AND state='PREPARED'")) {
                for (String operationId : invalid) {
                    quarantine.setString(1, operationId);
                    quarantine.addBatch();
                }
                if (!invalid.isEmpty()) quarantine.executeBatch();
            }
            return pending;
        }).thenCompose(pending -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (MinionCycle cycle : pending) {
                chain = chain.thenCompose(count -> {
                    if (cycle.type() == null) {
                        plugin.getLogger().severe("Minion operation " + cycle.operationId() + " has an invalid type and needs manual review.");
                        return CompletableFuture.completedFuture(count);
                    }
                    Material material = cycle.type().output();
                    return enqueueOnMain(cycle.owner(), material, cycle.amount(),
                            "minion-recovery", cycle.operationId())
                            .thenCompose(ignored -> plugin.database().transaction(connection -> {
                                try (PreparedStatement mark = connection.prepareStatement(
                                        "UPDATE sourcecore_minion_operations SET state='DELIVERED' WHERE operation_id=?")) {
                                    mark.setString(1, cycle.operationId());
                                    mark.executeUpdate();
                                }
                                try (PreparedStatement advance = connection.prepareStatement(
                                        "UPDATE sourcecore_minions SET last_processed_cycle=MAX(last_processed_cycle,?),"
                                                + "next_cycle_at=next_cycle_at+?,updated_at=? WHERE id=?")) {
                                    advance.setLong(1, cycle.cycle());
                                    advance.setLong(2, cycle.intervalSeconds() * 1000L);
                                    advance.setLong(3, System.currentTimeMillis());
                                    advance.setString(4, cycle.minionId());
                                    advance.executeUpdate();
                                }
                                return null;
                            })).thenApply(ignored -> count + 1)
                            .exceptionally(failure -> {
                                plugin.getLogger().warning("Minion operation recovery pending for "
                                        + cycle.operationId() + ": " + unwrap(failure).getMessage());
                                deferRecovery("sourcecore_minion_operations", "operation_id", cycle.operationId(), failure)
                                        .exceptionally(deferFailure -> {
                                        plugin.getLogger().log(Level.SEVERE,
                                                "Could not defer a failed minion recovery journal row.", unwrap(deferFailure));
                                        return null;
                                    });
                                return count;
                            });
                });
            }
            return chain;
        });
    }

    private CompletableFuture<Void> enqueueOnMain(UUID owner, Material material,
                                                   int amount, String source, String operationId) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        plugin.runSync(() -> {
            if (!running || !plugin.api().itemDelivery().isAvailable()) {
                result.completeExceptionally(new IllegalStateException("Minion delivery service is unavailable."));
                return;
            }
            try {
                plugin.api().itemDelivery().enqueue(owner, new org.bukkit.inventory.ItemStack(material), amount, source, operationId)
                        .whenComplete((ignored, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                            else result.complete(null);
                        });
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    public void start() {
        summaryGeneration.incrementAndGet();
        running = true;
        lastSummaryRefreshAt = 0L;
        refreshSummaryCache();
    }
    public void stop() {
        running = false;
        summaryGeneration.incrementAndGet();
        summaryCache = Map.of();
        lastSummaryRefreshAt = 0L;
    }

    private static void quarantineMinions(Connection connection, List<String> ids) throws SQLException {
        if (ids.isEmpty()) return;
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_minions SET health_state='MANUAL_REVIEW',enabled=0,"
                        + "last_error='Invalid persisted minion data; manual recovery required.',updated_at=? "
                        + "WHERE id=? AND health_state='ACTIVE'")) {
            for (String id : ids) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, id);
                update.addBatch();
            }
            update.executeBatch();
        }
    }

    private static Minion map(ResultSet row) throws SQLException {
        String id = row.getString(1);
        UUID.fromString(id);
        UUID owner = UUID.fromString(row.getString(2));
        String world = row.getString(3);
        UUID.fromString(world);
        Type type = Type.valueOf(row.getString(7));
        int level = row.getInt(8);
        int interval = row.getInt(9);
        int amount = row.getInt(10);
        long lastCycle = row.getLong(11);
        int enabled = row.getInt(12);
        long created = row.getLong(13);
        long next = row.getLong(14);
        int stored = row.getInt(15);
        int capacity = row.getInt(16);
        long fuelUntil = row.getLong(17);
        if (level < 1 || level > 10 || interval < 30 || interval > 86_400 || amount < 1 || amount > 64
                || lastCycle < 0 || (enabled != 0 && enabled != 1) || created <= 0 || next <= 0
                || stored < 0 || capacity < 64
                || capacity > 100_000 || stored > capacity || fuelUntil < 0) {
            throw new IllegalArgumentException("Minion numeric fields are outside supported bounds.");
        }
        return new Minion(id, owner, world, row.getInt(4), row.getInt(5), row.getInt(6), type,
                level, interval, amount, lastCycle, enabled == 1, created, next, stored, capacity, fuelUntil);
    }

    private record MinionCycle(String operationId, String minionId, long cycle, UUID owner, Type type, int amount, int intervalSeconds) { }
    private record Purchase(String purchaseId, String escrowId, String state) { }
    private record UpgradeRecovery(String operationId, UUID owner, String currency,
                                   java.math.BigDecimal cost, int targetLevel) { }
    private record Collection(String collectionId, UUID owner, Material material, int amount) { }
    private record FuelRecovery(String operationId, UUID owner, String currency, java.math.BigDecimal cost) { }
}
