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

    /**
     * Lists the entire main-hand stack using a persistent token/journal handshake. Inventory
     * movement is locked while the operation is in flight; an interrupted operation is resumed
     * on the owner's next join.
     */
    public CompletableFuture<Integer> createListing(Player owner, BigDecimal rawPrice, String currencyId) {
        if (owner == null || !org.bukkit.Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Create shop listings from the server thread."));
        }
        UUID ownerId = owner.getUniqueId();
        String ownerName = owner.getName();
        if (currencyId == null || currencyId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Shop currency is required."));
        }
        if (!inventoryLocks.add(ownerId)) {
            return CompletableFuture.failedFuture(new IllegalStateException("A shop inventory operation is already running."));
        }
        ItemStack hand = owner.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || hand.getAmount() <= 0 || hasListingToken(hand)) {
            inventoryLocks.remove(ownerId);
            return CompletableFuture.failedFuture(new IllegalArgumentException("Hold a valid, unreserved item stack in your main hand."));
        }
        var currency = plugin.api().economy().currency(currencyId)
                .orElse(null);
        if (currency == null || rawPrice == null || rawPrice.signum() <= 0) {
            inventoryLocks.remove(ownerId);
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid listing price or currency."));
        }
        final BigDecimal price;
        try {
            price = EconomyCurrencyRegistry.normalizeAmount(currency, rawPrice);
        } catch (RuntimeException invalid) {
            inventoryLocks.remove(ownerId);
            return CompletableFuture.failedFuture(invalid);
        }
        String token = UUID.randomUUID().toString();
        String operationId = "pshop-list:" + UUID.randomUUID();
        int quantity = hand.getAmount();
        String material = hand.getType().name();
        String itemData;
        String itemName;
        try {
            ItemStack clean = hand.clone();
            clean.setAmount(1);
            removeListingToken(clean);
            byte[] serialized = clean.serializeAsBytes();
            if (serialized.length == 0 || serialized.length > 1_048_576) {
                throw new IllegalArgumentException("Shop item metadata exceeds the 1 MiB safe limit.");
            }
            itemData = Base64.getEncoder().encodeToString(serialized);
            itemName = clean.hasItemMeta() && clean.getItemMeta().hasDisplayName()
                    ? PlainTextComponentSerializer.plainText().serialize(clean.getItemMeta().displayName())
                    : material;
            itemName = safeText(itemName, 64);
            if (itemName.isBlank()) itemName = material;
            ItemStack tagged = hand.clone();
            setListingToken(tagged, token);
            owner.getInventory().setItemInMainHand(tagged);
        } catch (RuntimeException invalidItem) {
            inventoryLocks.remove(ownerId);
            return CompletableFuture.failedFuture(invalidItem);
        }
        long now = System.currentTimeMillis();
        String finalItemName = itemName;
        CompletableFuture<Integer> journal;
        try {
            journal = plugin.database().transaction(connection -> {
            int shopId;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,currency FROM sourcecore_economy_pshops WHERE owner=? AND open=1 ORDER BY id LIMIT 1")) {
                query.setString(1, ownerId.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) {
                        shopId = row.getInt(1);
                        if (!currency.id().equals(row.getString(2))) {
                            throw new IllegalStateException("Your open shop uses another currency; close it before changing currency.");
                        }
                    } else {
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO sourcecore_economy_pshops(owner,owner_name,name,description,icon,open,currency,created) "
                                        + "VALUES(?,?,?,'','CHEST',1,?,?)")) {
                            insert.setString(1, ownerId.toString());
                            insert.setString(2, ownerName);
                            insert.setString(3, safeText("Tienda de " + ownerName, 48));
                            insert.setString(4, currency.id());
                            insert.setLong(5, now);
                            insert.executeUpdate();
                        }
                        try (Statement last = connection.createStatement();
                             ResultSet row = last.executeQuery("SELECT last_insert_rowid()")) {
                            if (!row.next()) throw new SQLException("Could not create player shop.");
                            shopId = row.getInt(1);
                        }
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_pshop_listing_ops(operation_id,token,owner,shop_id,item_data,material,"
                            + "item_name,price,quantity,currency,state,created_at,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,'PREPARED',?,?)")) {
                insert.setString(1, operationId);
                insert.setString(2, token);
                insert.setString(3, ownerId.toString());
                insert.setInt(4, shopId);
                insert.setString(5, itemData);
                insert.setString(6, material);
                insert.setString(7, finalItemName);
                insert.setString(8, price.toPlainString());
                insert.setInt(9, quantity);
                insert.setString(10, currency.id());
                insert.setLong(11, now);
                insert.setLong(12, now);
                insert.executeUpdate();
            }
            return shopId;
            });
        } catch (RuntimeException schedulingFailure) {
            plugin.runSync(() -> {
                if (owner.isOnline()) stripListingTokenFromInventory(owner, token);
                inventoryLocks.remove(ownerId);
            });
            return CompletableFuture.failedFuture(schedulingFailure);
        }
        return journal.thenCompose(shopId -> {
            CompletableFuture<Integer> completion = new CompletableFuture<>();
            plugin.runSync(() -> {
                if (!owner.isOnline()) {
                    inventoryLocks.remove(ownerId);
                    completion.completeExceptionally(new IllegalStateException(
                            "Listing journal saved; the listing will finish recovery when you rejoin."));
                    return;
                }
                removeTokenFromInventory(owner, token);
                finalizeListing(operationId).whenComplete((listingId, failure) -> plugin.runSync(() -> {
                    inventoryLocks.remove(ownerId);
                    if (failure != null) completion.completeExceptionally(failure);
                    else completion.complete(listingId);
                }));
            });
            return completion;
        }).exceptionallyCompose(failure -> {
            plugin.runSync(() -> {
                if (owner.isOnline()) stripListingTokenFromInventory(owner, token);
                inventoryLocks.remove(ownerId);
            });
            return CompletableFuture.failedFuture(failure);
        });
    }

    public void recoverPlayer(Player player) {
        if (player == null || !player.isOnline() || !inventoryLocks.add(player.getUniqueId())) return;
        UUID owner = player.getUniqueId();
        plugin.database().supply(connection -> {
            List<ListingRecovery> pending = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,token FROM sourcecore_economy_pshop_listing_ops "
                            + "WHERE owner=? AND state='PREPARED' ORDER BY created_at LIMIT 100")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) pending.add(new ListingRecovery(rows.getString(1), rows.getString(2)));
                }
            }
            return pending;
        }).whenComplete((pending, failure) -> plugin.runSync(() -> {
            if (failure != null || !player.isOnline()) {
                inventoryLocks.remove(owner);
                if (failure != null) plugin.getLogger().warning("Could not load pending player-shop listings for "
                        + owner + ": " + failure.getMessage());
                return;
            }
            for (ListingRecovery operation : pending) removeTokenFromInventory(player, operation.token());
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (ListingRecovery operation : pending) {
                chain = chain.thenCompose(ignored -> finalizeListing(operation.operationId()).thenApply(id -> null));
            }
            chain.whenComplete((ignored, finalizeFailure) -> plugin.database().supply(connection -> {
                Set<String> unresolved = new HashSet<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT token FROM sourcecore_economy_pshop_listing_ops WHERE owner=? AND state='PREPARED'")) {
                    query.setString(1, owner.toString());
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) unresolved.add(rows.getString(1));
                    }
                }
                return unresolved;
            }).whenComplete((unresolved, queryFailure) -> plugin.runSync(() -> {
                if (queryFailure == null && player.isOnline()) stripOrphanListingTokens(player, unresolved);
                else if (queryFailure != null) plugin.getLogger().warning("Could not reconcile orphan player-shop listing tokens: "
                        + queryFailure.getMessage());
                if (finalizeFailure != null) plugin.getLogger().warning("Some player-shop listing operations remain pending for "
                        + owner + ": " + finalizeFailure.getMessage());
                boolean continueBatch = queryFailure == null && finalizeFailure == null
                        && player.isOnline() && !unresolved.isEmpty();
                inventoryLocks.remove(owner);
                if (continueBatch) recoverPlayer(player);
            })));
        }));
    }

    private CompletableFuture<Integer> finalizeListing(String operationId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT shop_id,item_data,material,item_name,price,quantity,state,listing_id "
                            + "FROM sourcecore_economy_pshop_listing_ops WHERE operation_id=?")) {
                query.setString(1, operationId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Player-shop listing journal not found.");
                    if ("COMPLETED".equalsIgnoreCase(row.getString(7))) return row.getInt(8);
                    if (!"PREPARED".equalsIgnoreCase(row.getString(7))) {
                        throw new SQLException("Player-shop listing is not in a recoverable state.");
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO sourcecore_economy_pshop_items(shop_id,item_data,material,item_name,price,stock,sold) "
                                    + "VALUES(?,?,?,?,?,?,0)")) {
                        insert.setInt(1, row.getInt(1));
                        insert.setString(2, row.getString(2));
                        insert.setString(3, row.getString(3));
                        insert.setString(4, row.getString(4));
                        insert.setString(5, row.getString(5));
                        insert.setInt(6, row.getInt(6));
                        insert.executeUpdate();
                    }
                    int listingId;
                    try (Statement last = connection.createStatement();
                         ResultSet id = last.executeQuery("SELECT last_insert_rowid()")) {
                        if (!id.next()) throw new SQLException("Could not obtain player-shop listing ID.");
                        listingId = id.getInt(1);
                    }
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_economy_pshop_listing_ops SET state='COMPLETED',listing_id=?,updated_at=? "
                                    + "WHERE operation_id=? AND state='PREPARED'")) {
                        update.setInt(1, listingId);
                        update.setLong(2, System.currentTimeMillis());
                        update.setString(3, operationId);
                        if (update.executeUpdate() != 1) throw new SQLException("Could not complete player-shop listing journal.");
                    }
                    return listingId;
                }
            }
        });
    }

    private boolean hasListingToken(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(listingTokenKey, PersistentDataType.STRING);
    }

    private void setListingToken(ItemStack item, String token) {
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(listingTokenKey, PersistentDataType.STRING, token);
        item.setItemMeta(meta);
    }

    private void removeListingToken(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return;
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().remove(listingTokenKey);
        item.setItemMeta(meta);
    }

    private boolean removeTokenFromInventory(Player player, String token) {
        boolean removed = false;
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (int slot = 0; slot < storage.length; slot++) {
            if (token.equals(readListingToken(storage[slot]))) {
                storage[slot] = null;
                removed = true;
            }
        }
        player.getInventory().setStorageContents(storage);
        ItemStack[] armor = player.getInventory().getArmorContents();
        for (int slot = 0; slot < armor.length; slot++) {
            if (token.equals(readListingToken(armor[slot]))) { armor[slot] = null; removed = true; }
        }
        player.getInventory().setArmorContents(armor);
        ItemStack[] extra = player.getInventory().getExtraContents();
        for (int slot = 0; slot < extra.length; slot++) {
            if (token.equals(readListingToken(extra[slot]))) { extra[slot] = null; removed = true; }
        }
        player.getInventory().setExtraContents(extra);
        ItemStack cursor = player.getItemOnCursor();
        if (token.equals(readListingToken(cursor))) {
            player.setItemOnCursor(new ItemStack(Material.AIR));
            removed = true;
        }
        ItemStack[] ender = player.getEnderChest().getContents();
        for (int slot = 0; slot < ender.length; slot++) {
            if (token.equals(readListingToken(ender[slot]))) {
                ender[slot] = null;
                removed = true;
            }
        }
        if (removed) player.getEnderChest().setContents(ender);
        return removed;
    }

    private void stripListingTokenFromInventory(Player player, String token) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (ItemStack item : storage) if (token.equals(readListingToken(item))) removeListingToken(item);
        player.getInventory().setStorageContents(storage);
        ItemStack[] armor = player.getInventory().getArmorContents();
        for (ItemStack item : armor) if (token.equals(readListingToken(item))) removeListingToken(item);
        player.getInventory().setArmorContents(armor);
        ItemStack[] extra = player.getInventory().getExtraContents();
        for (ItemStack item : extra) if (token.equals(readListingToken(item))) removeListingToken(item);
        player.getInventory().setExtraContents(extra);
        ItemStack cursor = player.getItemOnCursor();
        if (token.equals(readListingToken(cursor))) { removeListingToken(cursor); player.setItemOnCursor(cursor); }
        ItemStack[] ender = player.getEnderChest().getContents();
        for (ItemStack item : ender) if (token.equals(readListingToken(item))) removeListingToken(item);
        player.getEnderChest().setContents(ender);
    }

    private void stripOrphanListingTokens(Player player, Set<String> unresolved) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (ItemStack item : storage) {
            String token = readListingToken(item);
            if (token != null && !unresolved.contains(token)) removeListingToken(item);
        }
        player.getInventory().setStorageContents(storage);
        ItemStack[] armor = player.getInventory().getArmorContents();
        for (ItemStack item : armor) {
            String token = readListingToken(item);
            if (token != null && !unresolved.contains(token)) removeListingToken(item);
        }
        player.getInventory().setArmorContents(armor);
        ItemStack[] extra = player.getInventory().getExtraContents();
        for (ItemStack item : extra) {
            String token = readListingToken(item);
            if (token != null && !unresolved.contains(token)) removeListingToken(item);
        }
        player.getInventory().setExtraContents(extra);
        ItemStack cursor = player.getItemOnCursor();
        String cursorToken = readListingToken(cursor);
        if (cursorToken != null && !unresolved.contains(cursorToken)) { removeListingToken(cursor); player.setItemOnCursor(cursor); }
        ItemStack[] ender = player.getEnderChest().getContents();
        for (ItemStack item : ender) {
            String token = readListingToken(item);
            if (token != null && !unresolved.contains(token)) removeListingToken(item);
        }
        player.getEnderChest().setContents(ender);
    }

    private String readListingToken(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(listingTokenKey, PersistentDataType.STRING);
    }

    private record ListingRecovery(String operationId, String token) { }

    public CompletableFuture<Boolean> updateOwnerShop(UUID owner, String rawName, String rawDescription, Boolean open) {
        if (owner == null) return CompletableFuture.completedFuture(false);
        final String name;
        final String description;
        try {
            name = rawName == null ? null : safeText(rawName, 48);
            description = rawDescription == null ? null : safeText(rawDescription, 128);
            if (name != null && (name.isBlank() || name.equals("-"))) {
                throw new IllegalArgumentException("Shop name must contain visible text.");
            }
        } catch (RuntimeException invalid) {
            return CompletableFuture.failedFuture(invalid);
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_pshops SET name=COALESCE(?,name),description=COALESCE(?,description),open=COALESCE(?,open) "
                            + "WHERE id=(SELECT id FROM sourcecore_economy_pshops WHERE owner=? ORDER BY id DESC LIMIT 1)")) {
                update.setString(1, name);
                update.setString(2, description);
                if (open == null) update.setNull(3, java.sql.Types.INTEGER);
                else update.setInt(3, open ? 1 : 0);
                update.setString(4, owner.toString());
                return update.executeUpdate() > 0;
            }
        });
    }

    public CompletableFuture<Boolean> closeOwnerShop(UUID owner) {
        if (owner == null) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_pshops SET open=0 WHERE owner=? AND open=1")) {
                update.setString(1, owner.toString());
                return update.executeUpdate() > 0;
            }
        });
    }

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

    private static String safeText(String value, int maximum) {
        if (value == null) return "";
        String normalized = value.replaceAll("\\p{Cntrl}", "").trim();
        return normalized.length() > maximum ? normalized.substring(0, maximum) : normalized;
    }

    private static BigDecimal decimal(String raw) {
        return raw == null || raw.isBlank() ? BigDecimal.ZERO : new BigDecimal(raw);
    }
}
