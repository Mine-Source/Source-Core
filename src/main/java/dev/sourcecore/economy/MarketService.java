package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Server-market catalogue and transactional purchases with mailbox delivery. */
public final class MarketService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;

    public MarketService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
    }

    public record Market(String id, String name, String currency, BigDecimal taxPercent,
                         BigDecimal discountPercent, String permission, int openMinute,
                         int closeMinute, String days, boolean enabled) { }

    public record Product(int id, String marketId, String category, String material, String itemData,
                          String name, BigDecimal buyPrice, int stock, int maxStock, int restockPerHour,
                          long lastRestock, BigDecimal discountPercent, int limitPerPlayer, int limitHours,
                          String permission, boolean active, String marketPermission, String marketCurrency,
                          BigDecimal marketTaxPercent, BigDecimal marketDiscountPercent) { }

    public record PurchaseResult(EconomyOperationResult result, String productName, String currency,
                                 int quantity, BigDecimal subtotal, BigDecimal tax, BigDecimal total) { }

    public CompletableFuture<List<Market>> markets() {
        return plugin.database().supply(connection -> {
            List<Market> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,currency,tax_pct,discount_pct,permission,open_min,close_min,days,enabled "
                            + "FROM sourcecore_economy_markets WHERE enabled=1 ORDER BY name,id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try { result.add(mapMarket(rows)); }
                    catch (RuntimeException corrupt) {
                        plugin.getLogger().warning("Skipping market row with invalid numeric/configuration data.");
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Product>> products(String marketId) {
        if (marketId == null || !marketId.matches("[a-zA-Z0-9_-]{1,32}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid market ID."));
        }
        return plugin.database().supply(connection -> {
            List<Product> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT p.id,p.market,p.category,p.material,p.item_data,p.name,p.buy_price,p.stock,p.max_stock,"
                            + "p.restock_per_hour,p.last_restock,p.discount_pct,p.limit_per_player,p.limit_hours,"
                            + "p.permission,p.active,m.permission,m.currency,m.tax_pct,m.discount_pct "
                            + "FROM sourcecore_economy_market_products p JOIN sourcecore_economy_markets m ON m.id=p.market "
                            + "WHERE p.market=? AND p.active=1 AND m.enabled=1 ORDER BY p.category,p.name,p.id LIMIT 200")) {
                query.setString(1, marketId);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        try { result.add(mapProduct(rows)); }
                        catch (RuntimeException corrupt) {
                            plugin.getLogger().warning("Skipping corrupt market product row " + rows.getInt(1) + ".");
                        }
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Product> product(int productId) {
        if (productId <= 0) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid product ID."));
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT p.id,p.market,p.category,p.material,p.item_data,p.name,p.buy_price,p.stock,p.max_stock,"
                            + "p.restock_per_hour,p.last_restock,p.discount_pct,p.limit_per_player,p.limit_hours,"
                            + "p.permission,p.active,m.permission,m.currency,m.tax_pct,m.discount_pct "
                            + "FROM sourcecore_economy_market_products p JOIN sourcecore_economy_markets m ON m.id=p.market "
                            + "WHERE p.id=?")) {
                query.setInt(1, productId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new IllegalArgumentException("Market product not found.");
                    return mapProduct(row);
                }
            }
        });
    }

    public CompletableFuture<Market> createMarket(String id, String name, String currency) {
        String key = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        String title = safeText(name, 48);
        String currencyId = currency == null ? "" : currency.trim().toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z0-9_-]{1,32}") || title.isBlank()
                || plugin.api().economy().currency(currencyId).isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid market configuration."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_markets(id,name,icon,currency,tax_pct,commission_pct,permission,"
                            + "open_min,close_min,days,rot_enabled,rot_size,rot_interval_min,last_rot,enabled,discount_pct,is_shop) "
                            + "VALUES(?,?,'CHEST',?,'0','0','',-1,-1,'',0,10,60,0,1,'0',0)")) {
                insert.setString(1, key);
                insert.setString(2, title);
                insert.setString(3, currencyId);
                insert.executeUpdate();
            }
            return new Market(key, title, currencyId, BigDecimal.ZERO, BigDecimal.ZERO, "", -1, -1, "", true);
        });
    }

    public CompletableFuture<Integer> createProduct(String marketId, String materialName, String name,
                                                     BigDecimal buyPrice, int stock) {
        String market = marketId == null ? "" : marketId.trim().toLowerCase(Locale.ROOT);
        String material = materialName == null ? "" : materialName.trim().toUpperCase(Locale.ROOT);
        String title = safeText(name, 64);
        Material parsed = Material.matchMaterial(material);
        if (!market.matches("[a-z0-9_-]{1,32}") || parsed == null || !parsed.isItem() || parsed.isAir()
                || title.isBlank() || buyPrice == null || buyPrice.signum() <= 0
                || buyPrice.compareTo(new BigDecimal("1000000000000")) > 0 || stock < -1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid market product."));
        }
        return plugin.database().transaction(connection -> {
            Market info = loadMarket(connection, market);
            if (info == null) throw new IllegalArgumentException("Market not found.");
            CurrencyInfo currency = plugin.api().economy().currency(info.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Market currency is not registered."));
            BigDecimal price = buyPrice.setScale(currency.decimals(), RoundingMode.UNNECESSARY);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_market_products(market,category,material,item_data,name,buy_price,sell_price,"
                            + "stock,max_stock,restock_per_hour,last_restock,discount_pct,limit_per_player,limit_hours,permission,active,in_rotation) "
                            + "VALUES(?,'general',?,'',?,?,'0',?,-1,0,?,'0',0,24,'',1,1)")) {
                insert.setString(1, market);
                insert.setString(2, material);
                insert.setString(3, title);
                insert.setString(4, price.toPlainString());
                insert.setInt(5, stock);
                insert.setLong(6, System.currentTimeMillis());
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain market product ID.");
                return row.getInt(1);
            }
        });
    }

    public CompletableFuture<Boolean> deactivateProduct(int productId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_market_products SET active=0 WHERE id=?")) {
                update.setInt(1, productId);
                return update.executeUpdate() == 1;
            }
        });
    }

    /** Call on the server thread; returns a safe version-aware serialized item payload. */
    public String prepareItemData(Product product) {
        ItemStack item;
        if (product.itemData() != null && !product.itemData().isBlank()) {
            if (product.itemData().length() > 1_400_000) {
                throw new IllegalArgumentException("Product item payload is too large for safe delivery.");
            }
            try {
                byte[] bytes = Base64.getDecoder().decode(product.itemData());
                if (bytes.length > 1_048_576) throw new IllegalArgumentException("Product item payload is too large.");
                item = ItemStack.deserializeBytes(bytes);
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("This legacy custom item needs a safe migration before it can be sold.", invalid);
            }
        } else {
            Material material = Material.matchMaterial(product.material());
            if (material == null || !material.isItem() || material.isAir()) {
                throw new IllegalArgumentException("Product material is not a deliverable item.");
            }
            item = new ItemStack(material);
        }
        if (item == null || item.getType().isAir() || !item.getType().isItem()) {
            throw new IllegalArgumentException("Product item payload is invalid.");
        }
        Material declared = Material.matchMaterial(product.material());
        if (declared != null && item.getType() != declared) {
            throw new IllegalArgumentException("Stored item material does not match the product definition.");
        }
        item.setAmount(1);
        return Base64.getEncoder().encodeToString(item.serializeAsBytes());
    }

    public CompletableFuture<PurchaseResult> buyPrepared(UUID player, Product expectedProduct, int quantity,
                                                           String serializedItem, String operationId,
                                                           boolean permissionAllowed) {
        int productId = expectedProduct == null ? 0 : expectedProduct.id();
        if (player == null || expectedProduct == null || productId <= 0 || quantity < 1 || quantity > 64
                || serializedItem == null || serializedItem.isBlank() || serializedItem.length() > 1_400_000
                || operationId == null || operationId.isBlank() || operationId.length() > 80) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid market purchase request."));
        }
        if (!permissionAllowed) return CompletableFuture.failedFuture(new IllegalArgumentException("You do not have permission to buy this product."));
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement prior = connection.prepareStatement(
                    "SELECT player,product_id,quantity,subtotal,tax,total,currency FROM sourcecore_economy_market_purchases WHERE operation_id=?")) {
                prior.setString(1, operationId);
                try (ResultSet row = prior.executeQuery()) {
                    if (row.next()) {
                        boolean same = player.toString().equals(row.getString(1))
                                && productId == row.getInt(2) && quantity == row.getInt(3);
                        if (!same) throw new SQLException("Market purchase ID reused for a different request.");
                        return new PurchaseResult(EconomyOperationResult.ALREADY_APPLIED, "previous purchase",
                                row.getString(7), quantity, decimal(row.getString(4)),
                                decimal(row.getString(5)), decimal(row.getString(6)));
                    }
                }
            }
            Product expected = loadProduct(connection, productId);
            if (expected == null || !expected.active()) throw new IllegalArgumentException("Product is not available.");
            if (!expected.marketId().equals(expectedProduct.marketId())
                    || !expected.material().equalsIgnoreCase(expectedProduct.material())
                    || !java.util.Objects.equals(expected.itemData(), expectedProduct.itemData())
                    || !expected.buyPrice().equals(expectedProduct.buyPrice())
                    || !expected.discountPercent().equals(expectedProduct.discountPercent())
                    || !java.util.Objects.equals(expected.permission(), expectedProduct.permission())
                    || !java.util.Objects.equals(expected.marketPermission(), expectedProduct.marketPermission())
                    || !java.util.Objects.equals(expected.marketCurrency(), expectedProduct.marketCurrency())
                    || expected.marketTaxPercent().compareTo(expectedProduct.marketTaxPercent()) != 0
                    || expected.marketDiscountPercent().compareTo(expectedProduct.marketDiscountPercent()) != 0) {
                throw new IllegalStateException("Product definition changed; reopen the market.");
            }
            Market market = loadMarket(connection, expected.marketId());
            if (market == null || !market.enabled()) throw new IllegalArgumentException("Market is closed or disabled.");
            if (!isOpen(market, now)) throw new IllegalStateException("Market is currently closed.");
            if (expected.buyPrice().signum() <= 0) throw new IllegalStateException("Product is not for sale.");
            if (expected.stock() < -1 || expected.maxStock() < -1 || expected.restockPerHour() < 0
                    || expected.limitPerPlayer() < 0 || expected.limitHours() < 0) {
                throw new IllegalStateException("Product stock/limit configuration is invalid.");
            }
            CurrencyInfo currency = plugin.api().economy().currency(market.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Market currency is not registered."));
            BigDecimal discount = expected.discountPercent().add(market.discountPercent());
            if (discount.signum() < 0 || discount.compareTo(BigDecimal.valueOf(100)) > 0
                    || market.taxPercent().signum() < 0 || market.taxPercent().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new IllegalArgumentException("Market discount/tax configuration is invalid.");
            }
            BigDecimal subtotal = expected.buyPrice().multiply(BigDecimal.valueOf(quantity))
                    .multiply(BigDecimal.valueOf(100).subtract(discount))
                    .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.HALF_UP);
            boolean salesExempt = TreasuryService.isTaxExemptInTransaction(connection, "SALES", player);
            BigDecimal marketTax = salesExempt ? BigDecimal.ZERO : subtotal.multiply(market.taxPercent())
                    .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.HALF_UP);
            BigDecimal progressiveTax = TreasuryService.computeTaxInTransaction(plugin, connection,
                    "SALES", market.currency(), subtotal, player);
            BigDecimal tax = marketTax.add(progressiveTax).setScale(currency.decimals(), RoundingMode.HALF_UP);
            if (subtotal.signum() <= 0) throw new IllegalArgumentException("Final market price must be positive.");
            if (tax.compareTo(subtotal) > 0) {
                throw new IllegalArgumentException("Combined market and progressive sales tax exceeds the purchase subtotal.");
            }
            EconomyOperationResult result = ledger.transferWithTaxInTransaction(connection,
                    EconomyAccounts.player(player), EconomyAccounts.treasury(), market.currency(), subtotal,
                    operationId, "market purchase " + productId, tax);
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                return new PurchaseResult(result, expected.name(), market.currency(), quantity, subtotal, tax, subtotal.add(tax));
            }
            if (result == EconomyOperationResult.ALREADY_APPLIED) {
                throw new SQLException("Ledger transfer exists without a market purchase receipt; manual reconciliation required.");
            }
            int stockAfter = expected.stock();
            long restockedAt = expected.lastRestock();
            if (expected.stock() >= 0) {
                if (expected.restockPerHour() > 0 && expected.maxStock() >= 0) {
                    long elapsedHours = Math.max(0L, (now - expected.lastRestock()) / 3_600_000L);
                    long replenished = Math.min(Integer.MAX_VALUE,
                            elapsedHours * (long) expected.restockPerHour());
                    if (expected.stock() < expected.maxStock()) {
                        stockAfter = (int) Math.min(expected.maxStock(), expected.stock() + replenished);
                    }
                    if (elapsedHours > 0) restockedAt = expected.lastRestock() + elapsedHours * 3_600_000L;
                }
                if (stockAfter < quantity) throw new IllegalStateException("Insufficient product stock.");
                stockAfter -= quantity;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_market_products SET stock=?,last_restock=? WHERE id=? AND active=1")) {
                    update.setInt(1, stockAfter);
                    update.setLong(2, restockedAt);
                    update.setInt(3, productId);
                    if (update.executeUpdate() != 1) throw new SQLException("Product stock changed during purchase.");
                }
            }
            applyPlayerLimit(connection, expected, player, quantity, now);
            int remaining = quantity;
            int part = 0;
            while (remaining > 0) {
                int amount = Math.min(64, remaining);
                MailboxService.addWithin(connection, player, serializedItem, amount,
                        "market:" + market.id() + ":" + productId,
                        operationId + ":delivery:" + part++);
                remaining -= amount;
            }
            BigDecimal total = subtotal.add(tax);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_market_purchases(operation_id,player,product_id,quantity,subtotal,tax,total,currency,created_at,state) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,'COMPLETED')")) {
                insert.setString(1, operationId);
                insert.setString(2, player.toString());
                insert.setInt(3, productId);
                insert.setInt(4, quantity);
                insert.setString(5, subtotal.toPlainString());
                insert.setString(6, tax.toPlainString());
                insert.setString(7, total.toPlainString());
                insert.setString(8, market.currency());
                insert.setLong(9, now);
                insert.executeUpdate();
            }
            return new PurchaseResult(EconomyOperationResult.APPLIED, expected.name(), market.currency(),
                    quantity, subtotal, tax, total);
        });
    }

    private static void applyPlayerLimit(Connection connection, Product product, UUID player,
                                         int quantity, long now) throws SQLException {
        if (product.limitPerPlayer() <= 0) return;
        int hours = Math.max(1, Math.min(720, product.limitHours()));
        long windowMillis = hours * 3_600_000L;
        long start = now;
        int count = 0;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT window_start,count FROM sourcecore_economy_market_limits WHERE product_id=? AND player=?")) {
            query.setInt(1, product.id());
            query.setString(2, player.toString());
            try (ResultSet row = query.executeQuery()) {
                if (row.next() && row.getLong(1) > now - windowMillis) {
                    start = row.getLong(1);
                    count = Math.max(0, row.getInt(2));
                }
            }
        }
        if (count > product.limitPerPlayer() - quantity) {
            throw new IllegalStateException("Player purchase limit reached for this product.");
        }
        try (PreparedStatement update = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_market_limits(product_id,player,window_start,count) VALUES(?,?,?,?) "
                        + "ON CONFLICT(product_id,player) DO UPDATE SET window_start=excluded.window_start,count=excluded.count")) {
            update.setInt(1, product.id());
            update.setString(2, player.toString());
            update.setLong(3, start);
            update.setInt(4, count + quantity);
            update.executeUpdate();
        }
    }

    private static boolean isOpen(Market market, long timestamp) {
        LocalDateTime now = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(timestamp),
                java.time.ZoneId.systemDefault());
        if (!dayAllowed(market.days(), now.getDayOfWeek())) return false;
        int open = market.openMinute(), close = market.closeMinute();
        if (open < 0 || close < 0 || open == close) return true;
        int minute = now.getHour() * 60 + now.getMinute();
        return open < close ? minute >= open && minute < close : minute >= open || minute < close;
    }

    private static boolean dayAllowed(String days, DayOfWeek day) {
        if (days == null || days.isBlank() || "*".equals(days.trim())) return true;
        String expected = day.name();
        for (String token : days.toUpperCase(Locale.ROOT).split("[,; ]+")) {
            if (token.equals("*") || token.equals(Integer.toString(day.getValue()))
                    || token.equals(expected) || token.equals(expected.substring(0, 3))) return true;
        }
        return false;
    }

    private static Market loadMarket(Connection connection, String id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,name,currency,tax_pct,discount_pct,permission,open_min,close_min,days,enabled "
                        + "FROM sourcecore_economy_markets WHERE id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapMarket(row) : null; }
        }
    }

    private static Product loadProduct(Connection connection, int id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT p.id,p.market,p.category,p.material,p.item_data,p.name,p.buy_price,p.stock,p.max_stock,"
                        + "p.restock_per_hour,p.last_restock,p.discount_pct,p.limit_per_player,p.limit_hours,"
                        + "p.permission,p.active,m.permission,m.currency,m.tax_pct,m.discount_pct "
                        + "FROM sourcecore_economy_market_products p JOIN sourcecore_economy_markets m ON m.id=p.market "
                        + "WHERE p.id=?")) {
            query.setInt(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapProduct(row) : null; }
        }
    }

    private static Market mapMarket(ResultSet row) throws SQLException {
        return new Market(row.getString(1), row.getString(2), row.getString(3),
                decimal(row.getString(4)), decimal(row.getString(5)), row.getString(6),
                row.getInt(7), row.getInt(8), row.getString(9), row.getInt(10) == 1);
    }

    private static Product mapProduct(ResultSet row) throws SQLException {
        return new Product(row.getInt(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), decimal(row.getString(7)), row.getInt(8),
                row.getInt(9), row.getInt(10), row.getLong(11), decimal(row.getString(12)),
                row.getInt(13), row.getInt(14), row.getString(15), row.getInt(16) == 1, row.getString(17),
                row.getString(18), decimal(row.getString(19)), decimal(row.getString(20)));
    }

    private static BigDecimal decimal(String raw) {
        return raw == null || raw.isBlank() ? BigDecimal.ZERO : new BigDecimal(raw);
    }

    private static String safeText(String value, int maximum) {
        if (value == null) return "";
        String normalized = value.replaceAll("\\p{Cntrl}", "").trim();
        return normalized.length() > maximum ? normalized.substring(0, maximum) : normalized;
    }
}
