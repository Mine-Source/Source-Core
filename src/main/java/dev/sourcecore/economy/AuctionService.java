package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-side repository for the imported Source-Economy auction domain.
 *
 * The legacy auction rows are preserved verbatim by EconomyLegacyImporter. This
 * repository deliberately exposes only safe reads until the bid/listing saga,
 * escrow reconciliation and item-delivery recovery paths are implemented.
 */
public final class AuctionService {
    public record Listing(long id, UUID seller, String sellerName, String material,
                          String itemName, int amount, String category, String currency,
                          String type, BigDecimal startPrice, BigDecimal buyNow,
                          BigDecimal currentBid, String bidder, String bidderName, int bidCount,
                          long createdAt, long endsAt, String state, String itemData,
                          String currentEscrowId) {
        static Listing map(ResultSet row) throws SQLException {
            String buyNow = row.getString("buy_now");
            String currentBid = row.getString("current_bid");
            return new Listing(row.getLong("id"), UUID.fromString(row.getString("seller")),
                    row.getString("seller_name"), row.getString("material"), row.getString("item_name"),
                    row.getInt("amount"), row.getString("category"), row.getString("currency"),
                    row.getString("type"), decimal(row.getString("start_price")),
                    buyNow == null ? null : decimal(buyNow),
                    currentBid == null ? null : decimal(currentBid), row.getString("bidder"),
                    row.getString("bidder_name"), row.getInt("bid_count"), row.getLong("created"), row.getLong("ends"),
                    row.getString("state"), row.getString("item_data"), row.getString("current_escrow_id"));
        }
    }

    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;
    private final ItemCustodyService custody;

    public AuctionService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.ledger = plugin.api().economyLedger();
        this.custody = plugin.services().require(ItemCustodyService.class);
    }

    /** Lists the item in the player's main hand using durable inventory custody. */
    public CompletableFuture<Long> create(Player seller, int amount, String type, String category,
                                           BigDecimal startPrice, BigDecimal buyNow, long durationMillis) {
        if (seller == null || !seller.isOnline())
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player must be online."));
        ItemStack hand = seller.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || amount <= 0 || amount > 127 || hand.getAmount() < amount)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Not enough items in the main hand."));
        String normalizedType = type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
        if (!"AUCTION".equals(normalizedType) && !"BIN".equals(normalizedType))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Auction type must be AUCTION or BIN."));
        if (startPrice == null || startPrice.signum() <= 0
                || startPrice.compareTo(new BigDecimal("1000000000000")) > 0
                || (buyNow != null && (buyNow.compareTo(startPrice) < 0
                || buyNow.compareTo(new BigDecimal("1000000000000")) > 0))
                || ("BIN".equals(normalizedType) && buyNow == null)
                || durationMillis < 60_000L || durationMillis > 14L * 86_400_000L) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid auction price or duration."));
        }
        CurrencyInfo currency = plugin.api().economy().currency(plugin.api().economy().defaultCurrency())
                .orElseThrow(() -> new IllegalStateException("Default economy currency is unavailable."));
        BigDecimal normalizedStart;
        BigDecimal normalizedBuyNow = null;
        try {
            normalizedStart = startPrice.setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
            if (buyNow != null) normalizedBuyNow = buyNow.setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalid) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Auction price exceeds currency precision.", invalid));
        }
        final BigDecimal finalStart = normalizedStart;
        final BigDecimal finalBuyNow = normalizedBuyNow;
        final ItemStack template = hand.clone();
        template.setAmount(1);
        final ItemOperation operation;
        try {
            ItemStack reserveTemplate = hand.clone();
            reserveTemplate.setAmount(1);
            operation = custody.prepareRemoval(seller, reserveTemplate, amount, "auction-listing");
        } catch (RuntimeException | LinkageError failure) {
            return CompletableFuture.failedFuture(failure);
        }
        String itemName = template.getItemMeta() != null && template.getItemMeta().hasDisplayName()
                ? net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(template.getItemMeta().displayName())
                : pretty(template.getType());
        String material = template.getType().name();
        String categoryId = normalizeCategory(category, template.getType());
        UUID sellerId = seller.getUniqueId();
        String sellerName = seller.getName();
        long now = System.currentTimeMillis();
        long ends = Math.addExact(now, durationMillis);
        CompletableFuture<Long> created = plugin.database().transaction(connection -> {
            int max = Math.max(1, Math.min(100, plugin.configs().get("economy.yml")
                    .getInt("auction-house.max-active-per-player", 10)));
            try (PreparedStatement count = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sourcecore_economy_auctions WHERE seller=? AND state='ACTIVE' AND ends>?")) {
                count.setString(1, sellerId.toString());
                count.setLong(2, now);
                try (ResultSet row = count.executeQuery()) {
                    if (row.next() && row.getInt(1) >= max)
                        throw new IllegalStateException("Has alcanzado el límite de publicaciones activas.");
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_auctions(seller,seller_name,item_data,material,item_name,amount,"
                            + "category,currency,type,start_price,buy_now,current_bid,bidder,bidder_name,bid_count,"
                            + "created,ends,extensions,state,current_escrow_id) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,NULL,NULL,NULL,0,?,?,0,'ACTIVE',NULL)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                int i = 1;
                insert.setString(i++, sellerId.toString());
                insert.setString(i++, sellerName);
                insert.setString(i++, operation.itemData());
                insert.setString(i++, material);
                insert.setString(i++, itemName);
                insert.setInt(i++, amount);
                insert.setString(i++, categoryId);
                insert.setString(i++, currency.id());
                insert.setString(i++, normalizedType);
                insert.setString(i++, finalStart.toPlainString());
                insert.setString(i++, finalBuyNow == null ? null : finalBuyNow.toPlainString());
                insert.setLong(i++, now);
                insert.setLong(i, ends);
                insert.executeUpdate();
                long id;
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    if (keys.next()) id = keys.getLong(1);
                    else try (PreparedStatement identity = connection.prepareStatement("SELECT last_insert_rowid()");
                               ResultSet row = identity.executeQuery()) {
                        if (!row.next()) throw new SQLException("Could not obtain auction listing ID.");
                        id = row.getLong(1);
                    }
                }
                custody.commitWithin(connection, operation);
                return id;
            }
        });
        created.whenComplete((id, failure) -> {
            if (failure != null) custody.refund(operation);
            else custody.complete(seller, operation).whenComplete((ignored, cleanupFailure) -> {
                if (cleanupFailure != null) plugin.getLogger().severe(
                        "Committed auction listing item-marker cleanup remains pending for " + operation.operationId());
            });
        });
        return created;
    }

    /** Buy-now settlement, previous-bid refund and item delivery commit atomically. */
    public CompletableFuture<Boolean> buyNow(Player buyer, long auctionId) {
        if (buyer == null || !buyer.isOnline() || auctionId <= 0)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid buy-now request."));
        UUID buyerId = buyer.getUniqueId();
        String buyerName = buyer.getName();
        return plugin.database().transaction(connection -> {
            Listing listing = load(connection, auctionId);
            if (listing == null) throw new IllegalArgumentException("La publicación no existe.");
            if ("SOLD".equals(listing.state()) && buyerId.toString().equals(listing.bidder())) return true;
            if (!"ACTIVE".equals(listing.state()) || listing.endsAt() <= System.currentTimeMillis())
                throw new IllegalStateException("La publicación ya no está disponible.");
            if (listing.seller().equals(buyerId)) throw new IllegalArgumentException("No puedes comprar tu propia publicación.");
            if (listing.buyNow() == null || listing.buyNow().signum() <= 0)
                throw new IllegalStateException("Esta publicación no ofrece compra directa.");
            refundPreviousBid(connection, listing, "auction-bin:" + auctionId);
            String escrowId = "auction-bin-" + auctionId;
            EconomyOperationResult reserved = ledger.reserveInTransaction(connection, escrowId,
                    EconomyAccounts.player(buyerId), listing.currency(), listing.buyNow(),
                    "auction buy-now #" + auctionId);
            if (reserved == EconomyOperationResult.INSUFFICIENT_FUNDS)
                throw new IllegalArgumentException("Saldo insuficiente para la compra directa.");
            settleSale(connection, escrowId, listing.seller(), listing.currency(), listing.buyNow(),
                    "auction-bin:" + auctionId, "auction buy-now #" + auctionId);
            MailboxService.addWithin(connection, buyerId, listing.itemData(), listing.amount(),
                    "auction-buy-now", "auction-buy-now-delivery:" + auctionId);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auctions SET state='SOLD',bidder=?,bidder_name=?,"
                            + "current_bid=buy_now,current_escrow_id=NULL WHERE id=? AND state='ACTIVE'")) {
                update.setString(1, buyerId.toString());
                update.setString(2, buyerName);
                update.setLong(3, auctionId);
                if (update.executeUpdate() != 1) throw new SQLException("Auction changed during buy-now settlement.");
            }
            return true;
        });
    }

    /** Seller cancellation is allowed only before the first bid; staff may cancel and refund a held bid. */
    public CompletableFuture<Boolean> cancel(Player actor, long auctionId, boolean admin) {
        if (actor == null || auctionId <= 0)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid auction cancellation."));
        UUID actorId = actor.getUniqueId();
        return plugin.database().transaction(connection -> {
            Listing listing = load(connection, auctionId);
            if (listing == null || !"ACTIVE".equals(listing.state())) return false;
            if (!admin && !listing.seller().equals(actorId))
                throw new IllegalArgumentException("No puedes cancelar una publicación ajena.");
            if (!admin && listing.bidCount() > 0)
                throw new IllegalStateException("No puedes cancelar una subasta que ya tiene pujas.");
            if (admin) refundPreviousBid(connection, listing, "auction-admin-cancel:" + auctionId);
            MailboxService.addWithin(connection, listing.seller(), listing.itemData(), listing.amount(),
                    "auction-cancel", "auction-cancel-delivery:" + auctionId);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_auctions SET state='CANCELLED',current_escrow_id=NULL "
                            + "WHERE id=? AND state='ACTIVE'")) {
                update.setLong(1, auctionId);
                return update.executeUpdate() == 1;
            }
        });
    }

    /** Processes at most 100 expiries per call; each listing is settled in its own transaction. */
    public CompletableFuture<Integer> expireDue() {
        return plugin.database().supply(connection -> {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id FROM sourcecore_economy_auctions WHERE state='ACTIVE' AND ends<=? ORDER BY ends,id LIMIT 100")) {
                query.setLong(1, System.currentTimeMillis());
                try (ResultSet rows = query.executeQuery()) { while (rows.next()) ids.add(rows.getLong(1)); }
            }
            return List.copyOf(ids);
        }).thenCompose(ids -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (long id : ids) chain = chain.thenCompose(done ->
                    plugin.database().transaction(connection -> expireOne(connection, id))
                            .handle((settled, failure) -> {
                                if (failure != null) {
                                    plugin.getLogger().warning("Auction expiry remains pending for #" + id + ": " + failure.getMessage());
                                    return done;
                                }
                                return done + (Boolean.TRUE.equals(settled) ? 1 : 0);
                            }));
            return chain;
        });
    }

    private boolean expireOne(java.sql.Connection connection, long id) throws SQLException {
        Listing listing = load(connection, id);
        long now = System.currentTimeMillis();
        if (listing == null || !"ACTIVE".equals(listing.state()) || listing.endsAt() > now) return false;
        if (listing.bidder() != null && !listing.bidder().isBlank()) {
            if (listing.currentEscrowId() == null || listing.currentBid() == null)
                throw new SQLException("Expired auction has a bidder but no matching escrow; manual reconciliation is required.");
            String escrowId = listing.currentEscrowId();
            settleSale(connection, escrowId, listing.seller(), listing.currency(), listing.currentBid(),
                    "auction-expire:" + id, "auction sale #" + id);
            MailboxService.addWithin(connection, UUID.fromString(listing.bidder()), listing.itemData(),
                    listing.amount(), "auction-won", "auction-expire-delivery:" + id);
        } else {
            MailboxService.addWithin(connection, listing.seller(), listing.itemData(), listing.amount(),
                    "auction-expired", "auction-expire-return:" + id);
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_economy_auctions SET state=?,current_escrow_id=NULL WHERE id=? AND state='ACTIVE' AND ends<=?")) {
            update.setString(1, listing.bidder() == null ? "EXPIRED" : "SOLD");
            update.setLong(2, id);
            update.setLong(3, now);
            return update.executeUpdate() == 1;
        }
    }

    private void refundPreviousBid(java.sql.Connection connection, Listing listing, String key) throws SQLException {
        if (listing.currentEscrowId() == null || listing.currentEscrowId().isBlank()) {
            if (listing.bidder() != null || listing.currentBid() != null)
                throw new SQLException("Auction has previous bid fields without a recoverable escrow.");
            return;
        }
        BigDecimal held;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT amount FROM sourcecore_economy_escrows WHERE escrow_id=? AND state='HELD'")) {
            query.setString(1, listing.currentEscrowId());
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new SQLException("Previous bid escrow is missing or already settled.");
                held = new BigDecimal(row.getString(1));
            }
        }
        ledger.refundPartialInTransaction(connection, listing.currentEscrowId(), held,
                key + ":previous-bid-refund", "auction previous bid refund");
    }

    private void settleSale(java.sql.Connection connection, String escrowId, UUID seller,
                            String currencyId, BigDecimal gross, String key, String reason) throws SQLException {
        CurrencyInfo currency = plugin.api().economy().currency(currencyId)
                .orElseThrow(() -> new SQLException("Auction currency is no longer registered."));
        BigDecimal commission = gross.multiply(commissionPercent())
                .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.DOWN);
        BigDecimal sellerGross = gross.subtract(commission).setScale(currency.decimals(), RoundingMode.UNNECESSARY);
        if (sellerGross.signum() > 0) ledger.settlePartialInTransaction(connection, escrowId,
                EconomyAccounts.player(seller), sellerGross, key + ":seller", reason);
        if (commission.signum() > 0) ledger.settlePartialInTransaction(connection, escrowId,
                EconomyAccounts.treasury(), commission, key + ":commission", "auction commission");
        BigDecimal remaining = escrowAmount(connection, escrowId);
        if (remaining.signum() > 0) ledger.refundPartialInTransaction(connection, escrowId,
                remaining, key + ":remainder", "auction escrow remainder refund");
    }

    private BigDecimal commissionPercent() {
        BigDecimal percent;
        try { percent = new BigDecimal(plugin.configs().get("economy.yml")
                .getString("auction-house.commission-percent", "2")); }
        catch (RuntimeException invalid) { percent = new BigDecimal("2"); }
        return percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(25)) > 0
                ? new BigDecimal("2") : percent;
    }

    private static BigDecimal escrowAmount(java.sql.Connection connection, String escrowId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT amount FROM sourcecore_economy_escrows WHERE escrow_id=? AND state='HELD'")) {
            query.setString(1, escrowId);
            try (ResultSet row = query.executeQuery()) { return row.next() ? new BigDecimal(row.getString(1)) : BigDecimal.ZERO; }
        }
    }

    private static Listing load(java.sql.Connection connection, long id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT * FROM sourcecore_economy_auctions WHERE id=?")) {
            query.setLong(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? Listing.map(row) : null; }
        }
    }

    private static String normalizeCategory(String category, Material material) {
        String normalized = category == null ? "" : category.trim().toLowerCase(java.util.Locale.ROOT);
        if (List.of("blocks", "weapons", "armor", "tools", "food", "misc").contains(normalized)) return normalized;
        String name = material.name();
        if (material.isBlock()) return "blocks";
        if (name.contains("SWORD") || name.contains("BOW") || name.contains("CROSSBOW") || name.contains("TRIDENT")) return "weapons";
        if (name.contains("HELMET") || name.contains("CHESTPLATE") || name.contains("LEGGINGS") || name.contains("BOOTS")) return "armor";
        if (name.contains("PICKAXE") || name.contains("AXE") || name.contains("SHOVEL") || name.contains("HOE")) return "tools";
        if (List.of("APPLE","BREAD","CARROT","POTATO","COOKED_BEEF","COOKED_PORKCHOP").contains(name)) return "food";
        return "misc";
    }

    private static String pretty(Material material) {
        StringBuilder text = new StringBuilder();
        for (String part : material.name().toLowerCase(java.util.Locale.ROOT).split("_")) {
            if (text.length() > 0) text.append(' ');
            text.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return text.toString();
    }

    public CompletableFuture<List<Listing>> browse(String category, String sort, int requestedLimit) {
        int limit = Math.max(1, Math.min(50, requestedLimit));
        String order = switch (sort == null ? "ending" : sort.toLowerCase(java.util.Locale.ROOT)) {
            case "newest" -> "id DESC";
            case "price_asc" -> "CAST(COALESCE(current_bid,start_price) AS REAL) ASC, id ASC";
            case "price_desc" -> "CAST(COALESCE(current_bid,start_price) AS REAL) DESC, id ASC";
            default -> "ends ASC, id ASC";
        };
        String normalizedCategory = category == null || category.isBlank()
                || category.equalsIgnoreCase("all") ? null
                : category.toLowerCase(java.util.Locale.ROOT);
        if (normalizedCategory != null && !List.of("blocks", "weapons", "armor", "tools", "food", "misc")
                .contains(normalizedCategory)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Categoría de subasta inválida."));
        }
        return plugin.database().supply(connection -> {
            String sql = "SELECT * FROM sourcecore_economy_auctions WHERE state='ACTIVE' AND ends>? "
                    + (normalizedCategory == null ? "" : "AND category=? ")
                    + "ORDER BY " + order + " LIMIT ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, System.currentTimeMillis());
                int index = 2;
                if (normalizedCategory != null) statement.setString(index++, normalizedCategory);
                statement.setInt(index, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Listing> result = new ArrayList<>();
                    while (rows.next()) result.add(Listing.map(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    public CompletableFuture<Listing> find(long id) {
        if (id <= 0) return CompletableFuture.completedFuture(null);
        return plugin.database().supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT * FROM sourcecore_economy_auctions WHERE id=?")) {
                statement.setLong(1, id);
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? Listing.map(row) : null;
                }
            }
        });
    }

    public CompletableFuture<Boolean> toggleFavorite(UUID player, long auctionId) {
        if (player == null || auctionId <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador o subasta inválidos."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement exists = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_economy_auctions WHERE id=?")) {
                exists.setLong(1, auctionId);
                try (ResultSet row = exists.executeQuery()) {
                    if (!row.next()) throw new SQLException("La subasta no existe.");
                }
            }
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_auction_favorites WHERE player=? AND auction_id=?")) {
                delete.setString(1, player.toString());
                delete.setLong(2, auctionId);
                if (delete.executeUpdate() > 0) return false;
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_auction_favorites(player,auction_id) VALUES(?,?)")) {
                insert.setString(1, player.toString());
                insert.setLong(2, auctionId);
                insert.executeUpdate();
            }
            return true;
        });
    }

    public CompletableFuture<List<Listing>> favorites(UUID player, int requestedLimit) {
        int limit = Math.max(1, Math.min(50, requestedLimit));
        return plugin.database().supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.* FROM sourcecore_economy_auctions a "
                            + "JOIN sourcecore_economy_auction_favorites f ON f.auction_id=a.id "
                            + "WHERE f.player=? AND a.state='ACTIVE' AND a.ends>? "
                            + "ORDER BY a.ends ASC LIMIT ?")) {
                statement.setString(1, player.toString());
                statement.setLong(2, System.currentTimeMillis());
                statement.setInt(3, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Listing> result = new ArrayList<>();
                    while (rows.next()) result.add(Listing.map(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    private static BigDecimal decimal(String value) {
        return value == null || value.isBlank() ? BigDecimal.ZERO : new BigDecimal(value);
    }
}
