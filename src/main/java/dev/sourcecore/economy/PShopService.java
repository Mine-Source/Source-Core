package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Transactional purchasing from existing player-shop stock. */
public final class PShopService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;
    private final NamespacedKey listingTokenKey;
    private final Set<UUID> inventoryLocks = ConcurrentHashMap.newKeySet();

    public PShopService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
        this.listingTokenKey = new NamespacedKey(plugin, "pshop-listing-token");
    }

    public boolean isInventoryLocked(UUID player) {
        return inventoryLocks.contains(player);
    }

    public record Shop(int id, String owner, String ownerName, String name, String description,
                       String icon, boolean open, String currency) { }

    public record Listing(int id, int shopId, String owner, String ownerName, String shopName,
                          String itemData, String material, String itemName, BigDecimal price,
                          int stock, int sold, String currency, boolean shopOpen) { }

    public record PurchaseResult(EconomyOperationResult result, String shopName, String itemName,
                                 String currency, int quantity, BigDecimal subtotal,
                                 BigDecimal salesTax, BigDecimal sellerTax, BigDecimal total) { }

    public CompletableFuture<List<Shop>> shops() {
        return plugin.database().supply(connection -> {
            List<Shop> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,owner_name,name,description,icon,open,currency "
                            + "FROM sourcecore_economy_pshops WHERE open=1 ORDER BY name,id LIMIT 200");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(mapShop(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Listing>> listings(int shopId) {
        if (shopId <= 0) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid shop ID."));
        return plugin.database().supply(connection -> {
            List<Listing> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT i.id,i.shop_id,s.owner,s.owner_name,s.name,i.item_data,i.material,i.item_name,"
                            + "i.price,i.stock,i.sold,s.currency,s.open "
                            + "FROM sourcecore_economy_pshop_items i JOIN sourcecore_economy_pshops s ON s.id=i.shop_id "
                            + "WHERE i.shop_id=? AND s.open=1 AND i.stock>0 ORDER BY i.item_name,i.id LIMIT 200")) {
                query.setInt(1, shopId);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        try { result.add(mapListing(rows)); }
                        catch (RuntimeException corrupt) {
                            plugin.getLogger().warning("Skipping corrupt player-shop listing " + rows.getInt(1) + ".");
                        }
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Listing> listing(int listingId) {
        if (listingId <= 0) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid listing ID."));
        return plugin.database().supply(connection -> {
            Listing listing = loadListing(connection, listingId);
            if (listing == null) throw new IllegalArgumentException("Player-shop listing not found.");
            return listing;
        });
    }

    /** Call on the server thread; legacy Java object streams are deliberately not deserialized. */
    public String prepareItemData(Listing listing) {
        ItemStack item;
        if (listing.itemData() != null && !listing.itemData().isBlank()) {
            if (listing.itemData().length() > 1_400_000) throw new IllegalArgumentException("Shop item payload is too large.");
            try {
                byte[] bytes = Base64.getDecoder().decode(listing.itemData());
                if (bytes.length > 1_048_576) throw new IllegalArgumentException("Shop item payload is too large.");
                item = ItemStack.deserializeBytes(bytes);
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("This legacy shop item needs safe migration before it can be sold.", invalid);
            }
        } else {
            Material material = listing.material() == null ? null : Material.matchMaterial(listing.material());
            if (material == null || !material.isItem() || material.isAir()) {
                throw new IllegalArgumentException("Shop listing has no valid deliverable item.");
            }
            item = new ItemStack(material);
        }
        if (item == null || item.getType().isAir() || !item.getType().isItem()) {
            throw new IllegalArgumentException("Shop listing item payload is invalid.");
        }
        Material declared = listing.material() == null ? null : Material.matchMaterial(listing.material());
        if (declared != null && declared != item.getType()) {
            throw new IllegalArgumentException("Stored item material does not match the listing.");
        }
        item.setAmount(1);
        return Base64.getEncoder().encodeToString(item.serializeAsBytes());
    }

    public CompletableFuture<PurchaseResult> buyPrepared(UUID buyer, Listing expected, int quantity,
                                                           String serializedItem, String operationId) {
        if (buyer == null || expected == null || expected.id() <= 0 || quantity < 1 || quantity > 64
                || serializedItem == null || serializedItem.isBlank() || serializedItem.length() > 1_400_000
                || operationId == null || operationId.isBlank() || operationId.length() > 80) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid player-shop purchase request."));
        }
        if (buyer.toString().equals(expected.owner())) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("You cannot buy from your own shop."));
        }
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement prior = connection.prepareStatement(
                    "SELECT player,shop_id,item_id,quantity,subtotal,tax,seller_tax,total,currency "
                            + "FROM sourcecore_economy_pshop_purchases WHERE operation_id=?")) {
                prior.setString(1, operationId);
                try (ResultSet row = prior.executeQuery()) {
                    if (row.next()) {
                        boolean same = buyer.toString().equals(row.getString(1))
                                && expected.shopId() == row.getInt(2)
                                && expected.id() == row.getInt(3)
                                && quantity == row.getInt(4);
                        if (!same) throw new SQLException("Player-shop purchase ID reused for a different request.");
                        return new PurchaseResult(EconomyOperationResult.ALREADY_APPLIED, "previous purchase",
                                expected.itemName(), row.getString(9), quantity, decimal(row.getString(5)),
                                decimal(row.getString(6)), decimal(row.getString(7)), decimal(row.getString(8)));
                    }
                }
            }
            Listing current = loadListing(connection, expected.id());
            if (current == null || !current.shopOpen() || current.stock() < quantity) {
                throw new IllegalStateException("Shop is closed or the requested stock is unavailable.");
            }
            if (!expected.owner().equals(current.owner()) || expected.shopId() != current.shopId()
                    || !Objects.equals(expected.itemData(), current.itemData())
                    || !Objects.equals(expected.material(), current.material())
                    || !expected.price().equals(current.price())
                    || !expected.currency().equals(current.currency())) {
                throw new IllegalStateException("Shop listing changed; reopen the shop.");
            }
            if (buyer.toString().equals(current.owner())) {
                throw new IllegalArgumentException("You cannot buy from your own shop.");
            }
            if (current.price().signum() <= 0) throw new IllegalStateException("Shop listing has an invalid price.");
            var currency = plugin.api().economy().currency(current.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Shop currency is not registered."));
            BigDecimal subtotal = current.price().multiply(BigDecimal.valueOf(quantity))
                    .setScale(currency.decimals(), RoundingMode.UNNECESSARY);
            BigDecimal salesTax = TreasuryService.computeTaxInTransaction(plugin, connection,
                    "SALES", current.currency(), subtotal, buyer);
            UUID sellerId;
            try { sellerId = UUID.fromString(current.owner()); }
            catch (IllegalArgumentException invalid) { throw new SQLException("Player-shop owner UUID is invalid.", invalid); }
            BigDecimal sellerTax = TreasuryService.computeTaxInTransaction(plugin, connection,
                    "INCOME", current.currency(), subtotal, sellerId);
            BigDecimal netSeller = subtotal.subtract(sellerTax)
                    .setScale(currency.decimals(), RoundingMode.UNNECESSARY);
            BigDecimal totalTax = salesTax.add(sellerTax).setScale(currency.decimals(), RoundingMode.HALF_UP);
            EconomyOperationResult settlement = ledger.transferWithTaxInTransaction(connection,
                    EconomyAccounts.player(buyer), EconomyAccounts.player(sellerId), current.currency(), netSeller,
                    operationId, "player shop purchase " + current.id(), totalTax);
            if (settlement == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                return new PurchaseResult(settlement, current.shopName(), current.itemName(),
                        current.currency(), quantity, subtotal, salesTax, sellerTax, subtotal.add(salesTax));
            }
            if (settlement == EconomyOperationResult.ALREADY_APPLIED) {
                throw new SQLException("Ledger settlement exists without player-shop receipt; manual reconciliation required.");
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_pshop_items SET stock=stock-?,sold=sold+? WHERE id=? AND stock>=?")) {
                update.setInt(1, quantity);
                update.setInt(2, quantity);
                update.setInt(3, current.id());
                update.setInt(4, quantity);
                if (update.executeUpdate() != 1) throw new SQLException("Player-shop stock changed during purchase.");
            }
            int remaining = quantity;
            int part = 0;
            while (remaining > 0) {
                int amount = Math.min(64, remaining);
                MailboxService.addWithin(connection, buyer, serializedItem, amount,
                        "pshop:" + current.shopId() + ":" + current.id(),
                        operationId + ":delivery:" + part++);
                remaining -= amount;
            }
            BigDecimal total = subtotal.add(salesTax);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_pshop_purchases(operation_id,player,shop_id,item_id,quantity,"
                            + "subtotal,tax,seller_tax,total,currency,created_at,state) VALUES(?,?,?,?,?,?,?,?,?,?,?,'COMPLETED')")) {
                insert.setString(1, operationId);
                insert.setString(2, buyer.toString());
                insert.setInt(3, current.shopId());
                insert.setInt(4, current.id());
                insert.setInt(5, quantity);
                insert.setString(6, subtotal.toPlainString());
                insert.setString(7, salesTax.toPlainString());
                insert.setString(8, sellerTax.toPlainString());
                insert.setString(9, total.toPlainString());
                insert.setString(10, current.currency());
                insert.setLong(11, now);
                insert.executeUpdate();
            }
            return new PurchaseResult(EconomyOperationResult.APPLIED, current.shopName(), current.itemName(),
                    current.currency(), quantity, subtotal, salesTax, sellerTax, subtotal.add(salesTax));
        });
    }

    private static Listing loadListing(Connection connection, int id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT i.id,i.shop_id,s.owner,s.owner_name,s.name,i.item_data,i.material,i.item_name,"
                        + "i.price,i.stock,i.sold,s.currency,s.open "
                        + "FROM sourcecore_economy_pshop_items i JOIN sourcecore_economy_pshops s ON s.id=i.shop_id "
                        + "WHERE i.id=?")) {
            query.setInt(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapListing(row) : null; }
        }
    }

    private static Shop mapShop(ResultSet row) throws SQLException {
        return new Shop(row.getInt(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), row.getInt(7) == 1, row.getString(8));
    }

    private static Listing mapListing(ResultSet row) throws SQLException {
        return new Listing(row.getInt(1), row.getInt(2), row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), row.getString(7), row.getString(8),
                decimal(row.getString(9)), row.getInt(10), row.getInt(11), row.getString(12), row.getInt(13) == 1);
    }

    private static BigDecimal decimal(String raw) {
        return raw == null || raw.isBlank() ? BigDecimal.ZERO : new BigDecimal(raw);
    }
}
