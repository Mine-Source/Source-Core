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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Shared-ledger, price/time-priority item bazaar. */
public final class BazaarService {
    private static final String PRODUCTS = "sourcecore_economy_bazaar_products";
    private static final String ORDERS = "sourcecore_economy_bazaar_orders";
    private static final String TRADES = "sourcecore_economy_bazaar_trades";

    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;
    private final ItemCustodyService custody;

    public record Product(String id, String name, String material, String category,
                          String currency, boolean active) { }
    public record Level(BigDecimal price, int quantity) { }
    public record Order(long id, String product, String owner, String ownerName, String side,
                        BigDecimal price, int amount, int filled, String state, long created,
                        String escrowId) {
        public int remaining() { return Math.max(0, amount - filled); }
    }
    public record Info(Product product, BigDecimal bestAsk, int askQuantity,
                       BigDecimal bestBid, int bidQuantity, BigDecimal lastPrice) { }
    public record Book(List<Level> asks, List<Level> bids, BigDecimal lastPrice) { }
    public record PlaceResult(long orderId, int filled, int remaining, BigDecimal total) { }

    public BazaarService(SourceCorePlugin plugin, EconomyLedger ledger, ItemCustodyService custody) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.ledger = java.util.Objects.requireNonNull(ledger, "ledger");
        this.custody = java.util.Objects.requireNonNull(custody, "custody");
    }

    public CompletableFuture<List<Product>> products() {
        return plugin.database().supply(connection -> {
            List<Product> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,material,category,currency,active FROM " + PRODUCTS
                            + " WHERE active=1 ORDER BY category,name COLLATE NOCASE,id")) {
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapProduct(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Info>> infos() {
        return plugin.database().supply(connection -> {
            List<Info> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,material,category,currency,active FROM " + PRODUCTS
                            + " WHERE active=1 ORDER BY category,name COLLATE NOCASE,id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    Product product = mapProduct(rows);
                    List<Level> asks = levels(connection, product.id(), "SELL", 1);
                    List<Level> bids = levels(connection, product.id(), "BUY", 1);
                    BigDecimal last = lastPrice(connection, product.id());
                    result.add(new Info(product,
                            asks.isEmpty() ? null : asks.get(0).price(),
                            asks.isEmpty() ? 0 : asks.get(0).quantity(),
                            bids.isEmpty() ? null : bids.get(0).price(),
                            bids.isEmpty() ? 0 : bids.get(0).quantity(), last));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Book> book(String rawProduct) {
        String product = productId(rawProduct);
        return plugin.database().supply(connection -> new Book(
                levels(connection, product, "SELL", 8), levels(connection, product, "BUY", 8),
                lastPrice(connection, product)));
    }

    public CompletableFuture<List<Order>> myOrders(UUID owner) {
        if (owner == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        return plugin.database().supply(connection -> {
            List<Order> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,product,owner,owner_name,side,price,amount,filled,state,created,escrow_id "
                            + "FROM " + ORDERS + " WHERE owner=? AND state='OPEN' ORDER BY id DESC LIMIT 100")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapOrder(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Order>> openOrders(String rawProduct, String side, int limit) {
        String product = productId(rawProduct);
        if (!"BUY".equals(side) && !"SELL".equals(side))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid order side."));
        int max = Math.max(1, Math.min(100, limit));
        return plugin.database().supply(connection -> {
            List<Order> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,product,owner,owner_name,side,price,amount,filled,state,created,escrow_id "
                            + "FROM " + ORDERS + " WHERE product=? AND side=? AND state='OPEN' "
                            + "ORDER BY " + exactPriceOrder("price", side.equals("SELL")) + ",id ASC LIMIT ?")) {
                query.setString(1, product);
                query.setString(2, side);
                query.setInt(3, max);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapOrder(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<PlaceResult> place(Player player, String rawProduct, String side,
                                                 int amount, BigDecimal rawPrice) {
        return place(player, rawProduct, side, amount, rawPrice, false);
    }

    /** Immediate-or-cancel order. Only available liquidity is traded; all unmatched assets are returned. */
    public CompletableFuture<PlaceResult> placeMarket(Player player, String rawProduct, String side, int amount) {
        String product = productId(rawProduct);
        if (player == null || amount <= 0 || amount > 1_000_000
                || (!"BUY".equals(side) && !"SELL".equals(side))) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Bazaar market order."));
        }
        return marketLimitPrice(product, side, amount)
                .thenCompose(price -> runOnMain(() -> place(player, product, side, amount, price, true)));
    }

    private <T> CompletableFuture<T> runOnMain(java.util.function.Supplier<CompletableFuture<T>> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        plugin.runSync(() -> {
            try {
                CompletableFuture<T> work = action.get();
                if (work == null) {
                    result.completeExceptionally(new IllegalStateException("Bazaar operation returned no future."));
                    return;
                }
                work.whenComplete((value, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                    else result.complete(value);
                });
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private CompletableFuture<BigDecimal> marketLimitPrice(String product, String side, int amount) {
        String restingSide = "BUY".equals(side) ? "SELL" : "BUY";
        boolean ascending = "SELL".equals(restingSide);
        return plugin.database().supply(connection -> {
            BigDecimal lastPrice = null;
            long available = 0;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT price,amount-filled,amount FROM " + ORDERS
                            + " WHERE product=? AND side=? AND state='OPEN' AND amount>filled "
                            + "ORDER BY " + exactPriceOrder("price", ascending) + ",id ASC LIMIT 500")) {
                query.setString(1, product);
                query.setString(2, restingSide);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        lastPrice = decimal(rows.getString(1));
                        int remaining = Math.max(0, rows.getInt(3) - rows.getInt(2));
                        available += remaining;
                        if (available >= amount) break;
                    }
                }
            }
            if (lastPrice == null) throw new IllegalStateException("No hay liquidez disponible para esa orden.");
            return lastPrice;
        });
    }

    private CompletableFuture<PlaceResult> place(Player player, String rawProduct, String side,
                                                   int amount, BigDecimal rawPrice, boolean immediate) {
        String productId = productId(rawProduct);
        if (player == null || !player.isOnline() || amount <= 0 || amount > 1_000_000
                || (!"BUY".equals(side) && !"SELL".equals(side))
                || rawPrice == null || rawPrice.signum() <= 0
                || rawPrice.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid bazaar order."));
        }
        UUID owner = player.getUniqueId();
        String ownerName = player.getName();
        String escrowId = "bazaar-order-" + UUID.randomUUID();
        final ItemOperation itemOperation;
        if ("SELL".equals(side)) {
            Material material = material(productId);
            try {
                itemOperation = custody.prepareRemoval(player, new ItemStack(material), amount, "bazaar-order");
            } catch (RuntimeException failure) {
                return CompletableFuture.failedFuture(failure);
            }
        } else {
            itemOperation = null;
        }
        CompletableFuture<PlaceResult> operation = plugin.database().transaction(connection -> {
            Product product = product(connection, productId);
            if (product == null || !product.active()) throw new IllegalArgumentException("Bazaar product is unavailable.");
            CurrencyInfo selected = plugin.api().economy().currency(product.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Bazaar currency is not registered."));
            BigDecimal price = normalize(selected, rawPrice);
            int orderLimit = Math.max(1, Math.min(100,
                    plugin.configs().get("economy.yml").getInt("bazaar.max-orders", 28)));
            try (PreparedStatement count = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + ORDERS + " WHERE owner=? AND state='OPEN'")) {
                count.setString(1, owner.toString());
                try (ResultSet row = count.executeQuery()) {
                    if (!immediate && row.next() && row.getInt(1) >= orderLimit)
                        throw new IllegalArgumentException("You have reached the open Bazaar order limit.");
                }
            }
            if ("BUY".equals(side)) {
                BigDecimal reserve = normalize(selected, price.multiply(BigDecimal.valueOf(amount)));
                EconomyOperationResult result = ledger.reserveInTransaction(connection, escrowId,
                        EconomyAccounts.player(owner), product.currency(), reserve,
                        "bazaar buy order " + product.id());
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS)
                    throw new IllegalArgumentException("Insufficient funds for the buy order.");
            }
            long now = System.currentTimeMillis();
            long id = insertOrder(connection, productId, owner, ownerName, side, price,
                    amount, now, "BUY".equals(side) ? escrowId : null);
            if (itemOperation != null) custody.commitWithin(connection, itemOperation);
            return matchOrder(connection, id, product, side, price, amount, immediate);
        });
        if (itemOperation != null) {
            operation.whenComplete((result, failure) -> {
                if (failure != null) custody.refund(itemOperation);
                else custody.complete(player, itemOperation);
            });
        }
        return operation;
    }

    public CompletableFuture<Boolean> cancel(Player actor, long orderId, boolean admin) {
        if (actor == null || orderId <= 0) return CompletableFuture.failedFuture(
                new IllegalArgumentException("Invalid bazaar order."));
        UUID owner = actor.getUniqueId();
        return plugin.database().transaction(connection -> {
            Order order = order(connection, orderId);
            if (order == null || !"OPEN".equals(order.state())) return false;
            if (!admin && !owner.toString().equals(order.owner()))
                throw new IllegalArgumentException("You cannot cancel another player's order.");
            int remaining = order.remaining();
            if (remaining <= 0) return false;
            if ("BUY".equals(order.side())) {
                BigDecimal amount = escrowAmount(connection, order.escrowId());
                if (amount.signum() > 0) ledger.refundPartialInTransaction(connection, order.escrowId(),
                        amount, "bazaar-cancel:" + order.id(), "bazaar order cancellation");
            } else {
                String itemData = encodeMaterial(material(order.product()));
                MailboxService.addWithin(connection, UUID.fromString(order.owner()), itemData, remaining,
                        "bazaar-order-cancel", "bazaar-cancel-delivery:" + order.id());
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + ORDERS + " SET state='CANCELLED',updated=? WHERE id=? AND state='OPEN'")) {
                update.setLong(1, System.currentTimeMillis());
                update.setLong(2, orderId);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Void> addProduct(String rawMaterial, String name, String category, String currency) {
        Material material = Material.matchMaterial(rawMaterial == null ? "" : rawMaterial.trim());
        String title = safeText(name, 48);
        String cat = category == null ? "misc" : category.trim().toLowerCase(Locale.ROOT);
        String selectedCurrency = currency == null ? "" : currency.trim().toLowerCase(Locale.ROOT);
        if (material == null || !material.isItem() || material.isAir() || title.isBlank()
                || !cat.matches("[a-z0-9_-]{1,32}")
                || plugin.api().economy().currency(selectedCurrency).isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid bazaar product."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + PRODUCTS + "(id,name,material,category,currency,active) VALUES(?,?,?,?,?,1) "
                            + "ON CONFLICT(id) DO UPDATE SET name=excluded.name,category=excluded.category,"
                            + "currency=excluded.currency,active=1")) {
                insert.setString(1, material.name());
                insert.setString(2, title);
                insert.setString(3, material.name());
                insert.setString(4, cat);
                insert.setString(5, selectedCurrency);
                insert.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Boolean> removeProduct(String rawProduct) {
        String product = productId(rawProduct);
        return plugin.database().transaction(connection -> {
            if (count(connection, "SELECT COUNT(*) FROM " + ORDERS + " WHERE product=? AND state='OPEN'", product) > 0)
                throw new IllegalStateException("Cancel all open bazaar orders before removing this product.");
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + PRODUCTS + " SET active=0 WHERE id=? AND active=1")) {
                update.setString(1, product);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Integer> seedDefaults() {
        return plugin.database().transaction(connection -> {
            if (count(connection, "SELECT COUNT(*) FROM " + PRODUCTS) > 0) return 0;
            String currency = plugin.api().economy().defaultCurrency();
            int added = 0;
            for (String id : new String[]{"COBBLESTONE","COAL","IRON_INGOT","GOLD_INGOT","DIAMOND",
                    "EMERALD","REDSTONE","LAPIS_LAZULI","OAK_LOG","WHEAT","CARROT","POTATO",
                    "BONE","STRING","GUNPOWDER","ENDER_PEARL","BLAZE_ROD","COPPER_INGOT","QUARTZ","SUGAR_CANE"}) {
                Material material = Material.matchMaterial(id);
                if (material == null || !material.isItem()) continue;
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO " + PRODUCTS
                                + "(id,name,material,category,currency,active) VALUES(?,?,?,?,?,1)")) {
                    insert.setString(1, material.name());
                    insert.setString(2, pretty(material));
                    insert.setString(3, material.name());
                    insert.setString(4, category(material));
                    insert.setString(5, currency);
                    added += insert.executeUpdate();
                }
            }
            return added;
        });
    }

    private PlaceResult matchOrder(Connection connection, long newOrderId, Product product,
                                   String side, BigDecimal limitPrice, int amount, boolean immediate) throws SQLException {
        Order placed = order(connection, newOrderId);
        if (placed == null) throw new SQLException("Bazaar order was not created.");
        boolean buy = "BUY".equals(side);
        String restingSide = buy ? "SELL" : "BUY";
        String orderSql = "SELECT id,product,owner,owner_name,side,price,amount,filled,state,created,escrow_id "
                + "FROM " + ORDERS + " WHERE product=? AND side=? AND state='OPEN' AND owner<>? AND id<>? "
                + "ORDER BY " + exactPriceOrder("price", buy) + ",id ASC LIMIT 500";
        int remaining = amount;
        int filled = 0;
        int matches = 0;
        BigDecimal total = BigDecimal.ZERO;
        CurrencyInfo currency = plugin.api().economy().currency(product.currency())
                .orElseThrow(() -> new SQLException("Bazaar currency is missing."));
        String itemData = MailboxService.encode(new ItemStack(material(product.material())));
        try (PreparedStatement query = connection.prepareStatement(orderSql)) {
            query.setString(1, product.id());
            query.setString(2, restingSide);
            query.setString(3, placed.owner());
            query.setLong(4, newOrderId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next() && remaining > 0) {
                    Order resting = mapOrder(rows);
                    if (buy ? resting.price().compareTo(limitPrice) > 0
                            : resting.price().compareTo(limitPrice) < 0) break;
                    int quantity = Math.min(remaining, resting.remaining());
                    BigDecimal fillPrice = resting.price();
                    BigDecimal gross = normalize(currency, fillPrice.multiply(BigDecimal.valueOf(quantity)));
                    UUID buyer = buy ? UUID.fromString(placed.owner()) : UUID.fromString(resting.owner());
                    UUID seller = buy ? UUID.fromString(resting.owner()) : UUID.fromString(placed.owner());
                    String escrow = buy ? placed.escrowId() : resting.escrowId();
                    if (escrow == null || escrow.isBlank()) throw new SQLException("A BUY order is missing its escrow reference.");
                    BigDecimal fee = normalize(currency, gross.multiply(commissionPercent())
                            .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.DOWN));
                    BigDecimal sellerNet = gross.subtract(fee).setScale(currency.decimals(), RoundingMode.UNNECESSARY);
                    String op = "bazaar-fill:" + newOrderId + ":" + resting.id();
                    if (sellerNet.signum() > 0) ledger.settlePartialInTransaction(connection, escrow,
                            EconomyAccounts.player(seller), sellerNet, op + ":seller", "bazaar " + product.id() + " sale");
                    if (fee.signum() > 0) ledger.settlePartialInTransaction(connection, escrow,
                            EconomyAccounts.treasury(), fee, op + ":fee", "bazaar commission " + product.id());
                    if (buy) {
                        BigDecimal improvement = normalize(currency,
                                limitPrice.subtract(fillPrice).multiply(BigDecimal.valueOf(quantity)));
                        if (improvement.signum() > 0) ledger.refundPartialInTransaction(connection,
                                escrow, improvement, op + ":change", "bazaar price improvement");
                    }
                    MailboxService.addWithin(connection, buyer, itemData, quantity,
                            "bazaar-purchase", "bazaar-delivery:" + op);
                    try (PreparedStatement trade = connection.prepareStatement(
                            "INSERT INTO " + TRADES + "(ts,product,buyer,seller,price,qty) VALUES(?,?,?,?,?,?)")) {
                        trade.setLong(1, System.currentTimeMillis());
                        trade.setString(2, product.id());
                        trade.setString(3, buyer.toString());
                        trade.setString(4, seller.toString());
                        trade.setString(5, fillPrice.toPlainString());
                        trade.setInt(6, quantity);
                        trade.executeUpdate();
                    }
                    int restingFilled = resting.filled() + quantity;
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE " + ORDERS + " SET filled=?,state=?,updated=? WHERE id=? AND state='OPEN' AND filled=?")) {
                        update.setInt(1, restingFilled);
                        update.setString(2, restingFilled >= resting.amount() ? "DONE" : "OPEN");
                        update.setLong(3, System.currentTimeMillis());
                        update.setLong(4, resting.id());
                        update.setInt(5, resting.filled());
                        if (update.executeUpdate() != 1) throw new SQLException("Resting bazaar order changed during matching.");
                    }
                    remaining -= quantity;
                    filled += quantity;
                    total = total.add(gross);
                    matches++;
                }
            }
        }
        if (immediate && !buy && remaining > 0) {
            MailboxService.addWithin(connection, UUID.fromString(placed.owner()), itemData, remaining,
                    "bazaar-market-unfilled", "bazaar-market-return:" + newOrderId);
        }
        String newState = remaining == 0 ? "DONE" : immediate ? "CANCELLED" : "OPEN";
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE " + ORDERS + " SET filled=?,state=?,updated=? WHERE id=? AND state='OPEN'")) {
            update.setInt(1, filled);
            update.setString(2, newState);
            update.setLong(3, System.currentTimeMillis());
            update.setLong(4, newOrderId);
            if (update.executeUpdate() != 1) throw new SQLException("New bazaar order changed during matching.");
        }
        if (buy && (remaining == 0 || immediate)) {
            BigDecimal escrowRemaining = escrowAmount(connection, placed.escrowId());
            if (escrowRemaining.signum() > 0) ledger.refundPartialInTransaction(connection, placed.escrowId(),
                    escrowRemaining, "bazaar-close:" + newOrderId, "release unused bazaar reserve");
        }
        return new PlaceResult(newOrderId, filled, remaining, total);
    }

    private List<Level> levels(Connection connection, String product, String side, int limit) throws SQLException {
        String sql = "SELECT price,SUM(amount-filled) AS quantity FROM " + ORDERS
                + " WHERE product=? AND side=? AND state='OPEN' AND amount>filled "
                + "GROUP BY price ORDER BY " + exactPriceOrder("price", "SELL".equals(side)) + " LIMIT ?";
        List<Level> result = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, product);
            query.setString(2, side);
            query.setInt(3, Math.max(1, Math.min(20, limit)));
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(new Level(decimal(rows.getString(1)), rows.getInt(2)));
            }
        }
        return List.copyOf(result);
    }

    private BigDecimal lastPrice(Connection connection, String product) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT price FROM " + TRADES + " WHERE product=? ORDER BY id DESC LIMIT 1")) {
            query.setString(1, product);
            try (ResultSet row = query.executeQuery()) { return row.next() ? decimal(row.getString(1)) : null; }
        }
    }

    private static long insertOrder(Connection connection, String product, UUID owner, String name,
                                    String side, BigDecimal price, int amount, long now, String escrow)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + ORDERS
                        + "(product,owner,owner_name,side,price,pnum,amount,filled,state,created,updated,escrow_id) "
                        + "VALUES(?,?,?,?,?,?,?,0,'OPEN',?,?,?)",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            insert.setString(1, product);
            insert.setString(2, owner.toString());
            insert.setString(3, name);
            insert.setString(4, side);
            insert.setString(5, price.toPlainString());
            insert.setDouble(6, price.doubleValue());
            insert.setInt(7, amount);
            insert.setLong(8, now);
            insert.setLong(9, now);
            insert.setString(10, escrow);
            insert.executeUpdate();
            try (ResultSet keys = insert.getGeneratedKeys()) {
                if (keys.next()) return keys.getLong(1);
            }
        }
        try (PreparedStatement query = connection.prepareStatement("SELECT last_insert_rowid()");
             ResultSet row = query.executeQuery()) {
            if (row.next()) return row.getLong(1);
        }
        throw new SQLException("Could not obtain bazaar order identity.");
    }

    private static Order order(Connection connection, long id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,product,owner,owner_name,side,price,amount,filled,state,created,escrow_id "
                        + "FROM " + ORDERS + " WHERE id=?")) {
            query.setLong(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapOrder(row) : null; }
        }
    }

    private static Order mapOrder(ResultSet row) throws SQLException {
        return new Order(row.getLong(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), decimal(row.getString(6)), row.getInt(7), row.getInt(8),
                row.getString(9), row.getLong(10), row.getString(11));
    }

    private static Product product(Connection connection, String id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,name,material,category,currency,active FROM " + PRODUCTS + " WHERE id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapProduct(row) : null; }
        }
    }

    private static Product mapProduct(ResultSet row) throws SQLException {
        return new Product(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), row.getInt(6) == 1);
    }

    private static BigDecimal escrowAmount(Connection connection, String escrowId) throws SQLException {
        if (escrowId == null) return BigDecimal.ZERO;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT amount FROM sourcecore_economy_escrows WHERE escrow_id=? AND state='HELD'")) {
            query.setString(1, escrowId);
            try (ResultSet row = query.executeQuery()) { return row.next() ? decimal(row.getString(1)) : BigDecimal.ZERO; }
        }
    }

    private BigDecimal commissionPercent() {
        BigDecimal configured;
        try { configured = new BigDecimal(plugin.configs().get("economy.yml").getString("bazaar.commission-percent", "1.25")); }
        catch (RuntimeException invalid) { configured = new BigDecimal("1.25"); }
        return configured.signum() < 0 || configured.compareTo(BigDecimal.valueOf(25)) > 0
                ? new BigDecimal("1.25") : configured;
    }

    private static BigDecimal normalize(CurrencyInfo currency, BigDecimal value) {
        return EconomyCurrencyRegistry.normalizeAmount(currency, value);
    }

    private static String exactPriceOrder(String column, boolean ascending) {
        if (column == null || !column.matches("[a-zA-Z_][a-zA-Z0-9_]*"))
            throw new IllegalArgumentException("Unsafe bazaar price column.");
        String direction = ascending ? "ASC" : "DESC";
        String integer = "CASE WHEN instr(" + column + ",'.')>0 THEN substr(" + column
                + ",1,instr(" + column + ",'.')-1) ELSE " + column + " END";
        String fraction = "CASE WHEN instr(" + column + ",'.')>0 THEN substr(" + column
                + ",instr(" + column + ",'.')+1) ELSE '' END";
        return "length(" + integer + ") " + direction + "," + integer + " " + direction
                + "," + fraction + " " + direction;
    }

    private static String encodeMaterial(Material material) {
        byte[] bytes = new ItemStack(material).serializeAsBytes();
        if (bytes.length == 0 || bytes.length > 1_048_576)
            throw new IllegalArgumentException("Bazaar item payload exceeds one MiB.");
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    private static long count(Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) query.setObject(i + 1, args[i]);
            try (ResultSet row = query.executeQuery()) { return row.next() ? row.getLong(1) : 0L; }
        }
    }

    private static String productId(String raw) {
        String id = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        Material material = Material.matchMaterial(id);
        if (material == null || !material.isItem() || material.isAir()) throw new IllegalArgumentException("Unknown bazaar product.");
        return material.name();
    }

    private static Material material(String id) {
        Material material = Material.matchMaterial(id);
        if (material == null || !material.isItem() || material.isAir()) throw new IllegalArgumentException("Invalid bazaar item material.");
        return material;
    }

    private static String category(Material m) {
        String id = m.name();
        if (id.endsWith("_LOG") || id.endsWith("_PLANKS") || id.endsWith("_WOOD")) return "woods";
        if (id.endsWith("_INGOT") || id.endsWith("_ORE") || id.equals("COBBLESTONE") || id.equals("COAL")) return "mining";
        if (id.equals("WHEAT") || id.equals("CARROT") || id.equals("POTATO") || id.equals("SUGAR_CANE")) return "farming";
        if (id.equals("BONE") || id.equals("STRING") || id.equals("GUNPOWDER") || id.equals("ENDER_PEARL")) return "combat";
        return "misc";
    }

    private static String pretty(Material m) {
        String[] words = m.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder value = new StringBuilder();
        for (String word : words) {
            if (value.length() > 0) value.append(' ');
            value.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return value.toString();
    }

    private static String safeText(String raw, int max) {
        if (raw == null) return "";
        String value = raw.replaceAll("[\\p{Cntrl}]", "").trim();
        return value.substring(0, Math.min(max, value.length()));
    }
}
