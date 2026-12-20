package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Shared-database stock exchange.
 *
 * Sell orders reserve shares by removing them from the seller's available holding in the
 * same transaction that creates the order. Purchases, share ownership, order fills and the
 * canonical money ledger are committed together. Unfilled shares can only be returned by
 * cancelling the owning order.
 */
public final class StocksService {
    private static final String COMPANIES = "sourcecore_economy_companies";
    private static final String HOLDINGS = "sourcecore_economy_holdings";
    private static final String ORDERS = "sourcecore_economy_stock_orders";
    private static final String TRADES = "sourcecore_economy_stock_trades";
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;

    public StocksService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.ledger = java.util.Objects.requireNonNull(ledger, "ledger");
    }

    public record Company(String id, String name, String ticker, String currency, int totalShares,
                          BigDecimal price, BigDecimal previousPrice, boolean listed,
                          int ipoRemaining, BigDecimal ipoPrice, boolean active, String ceo) { }
    public record Holding(String companyId, String name, String ticker, int shares,
                          BigDecimal averageCost, BigDecimal price, String currency) { }
    public record SellOrder(long id, String companyId, String ticker, String ownerName,
                            BigDecimal price, int amount, int filled, long createdAt) {
        public int remaining() { return amount - filled; }
    }
    public record TradeResult(EconomyOperationResult result, int requested, int filled,
                              BigDecimal total, String currency, int ordersFilled) { }
    public record IpoResult(EconomyOperationResult result, int shares, BigDecimal total, String currency) { }

    public CompletableFuture<List<Company>> listed() {
        return plugin.database().supply(connection -> {
            List<Company> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,ticker,currency,total_shares,price,prev_price,listed,ipo_remaining,ipo_price,active,ceo "
                            + "FROM " + COMPANIES + " WHERE active=1 ORDER BY listed DESC,ticker COLLATE NOCASE");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(mapCompany(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Company> company(String rawId) {
        String id = companyId(rawId);
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,ticker,currency,total_shares,price,prev_price,listed,ipo_remaining,ipo_price,active,ceo "
                            + "FROM " + COMPANIES + " WHERE id=?")) {
                query.setString(1, id);
                try (ResultSet row = query.executeQuery()) { return row.next() ? mapCompany(row) : null; }
            }
        });
    }

    public CompletableFuture<List<SellOrder>> sellOrders(String rawCompany, int requestedLimit) {
        String company = companyId(rawCompany);
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return plugin.database().supply(connection -> {
            List<SellOrder> result = new ArrayList<>();
            String sql = "SELECT o.id,o.product,o.owner_name,o.price,o.amount,o.filled,o.created,c.ticker "
                    + "FROM " + ORDERS + " o JOIN " + COMPANIES + " c ON c.id=o.product "
                    + "WHERE o.product=? AND o.side='SELL' AND o.state='OPEN' AND o.amount>o.filled "
                    + "ORDER BY " + exactPriceOrder("o.price", true) + ",o.id ASC LIMIT ?";
            try (PreparedStatement query = connection.prepareStatement(sql)) {
                query.setString(1, company);
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(new SellOrder(rows.getLong(1), rows.getString(2),
                            rows.getString(8), rows.getString(3), decimal(rows.getString(4)),
                            rows.getInt(5), rows.getInt(6), rows.getLong(7)));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<SellOrder>> myOrders(UUID owner) {
        if (owner == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        return plugin.database().supply(connection -> {
            List<SellOrder> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT o.id,o.product,o.owner_name,o.price,o.amount,o.filled,o.created,c.ticker "
                            + "FROM " + ORDERS + " o JOIN " + COMPANIES + " c ON c.id=o.product "
                            + "WHERE o.owner=? AND o.side='SELL' AND o.state='OPEN' ORDER BY o.id DESC LIMIT 100")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(new SellOrder(rows.getLong(1), rows.getString(2),
                            rows.getString(8), rows.getString(3), decimal(rows.getString(4)),
                            rows.getInt(5), rows.getInt(6), rows.getLong(7)));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Holding>> portfolio(UUID owner) {
        if (owner == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        return plugin.database().supply(connection -> {
            List<Holding> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT h.company,c.name,c.ticker,h.shares,h.avg_cost,c.price,c.currency "
                            + "FROM " + HOLDINGS + " h JOIN " + COMPANIES + " c ON c.id=h.company "
                            + "WHERE h.owner=? AND h.shares>0 ORDER BY c.ticker COLLATE NOCASE")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(new Holding(rows.getString(1), rows.getString(2),
                            rows.getString(3), rows.getInt(4), decimal(rows.getString(5)),
                            decimal(rows.getString(6)), rows.getString(7)));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Reserves a player's shares in the order-creation transaction. */
    public CompletableFuture<Long> placeSell(UUID owner, String ownerName, String rawCompany,
                                              int shares, BigDecimal rawPrice) {
        String companyId = companyId(rawCompany);
        String name = safeName(ownerName);
        if (owner == null || shares <= 0 || shares > 1_000_000 || rawPrice == null
                || rawPrice.signum() <= 0 || rawPrice.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid stock sell order."));
        }
        return plugin.database().transaction(connection -> {
            Company company = requireListed(connection, companyId);
            CurrencyInfo currency = plugin.api().economy().currency(company.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Company currency is not registered."));
            BigDecimal price = normalize(currency, rawPrice);
            int maxOrders = Math.max(1, Math.min(100, plugin.configs().get("economy.yml").getInt("stocks.max-orders", 20)));
            try (PreparedStatement count = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + ORDERS + " WHERE owner=? AND state='OPEN'")) {
                count.setString(1, owner.toString());
                try (ResultSet row = count.executeQuery()) {
                    if (row.next() && row.getInt(1) >= maxOrders)
                        throw new IllegalArgumentException("You have reached the open stock order limit.");
                }
            }
            try (PreparedStatement reserve = connection.prepareStatement(
                    "UPDATE " + HOLDINGS + " SET shares=shares-? WHERE owner=? AND company=? AND shares>=?")) {
                reserve.setInt(1, shares);
                reserve.setString(2, owner.toString());
                reserve.setString(3, companyId);
                reserve.setInt(4, shares);
                if (reserve.executeUpdate() != 1) throw new IllegalArgumentException("Not enough available shares.");
            }
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + ORDERS
                            + "(product,owner,owner_name,side,price,pnum,amount,filled,state,created,updated) "
                            + "VALUES(?,?,?,'SELL',?,?,?,0,'OPEN',?,?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, companyId);
                insert.setString(2, owner.toString());
                insert.setString(3, name);
                insert.setString(4, price.toPlainString());
                insert.setDouble(5, price.doubleValue());
                insert.setInt(6, shares);
                insert.setLong(7, now);
                insert.setLong(8, now);
                insert.executeUpdate();
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    if (keys.next()) return keys.getLong(1);
                }
            }
            try (PreparedStatement query = connection.prepareStatement("SELECT last_insert_rowid()");
                 ResultSet row = query.executeQuery()) {
                if (row.next()) return row.getLong(1);
            }
            throw new SQLException("Could not obtain stock order ID.");
        });
    }

    /**
     * Executes an immediate buy against the cheapest resting sell orders. Every fill updates
     * both holdings and the ledger within the same SQLite transaction. A partial fill is valid.
     */
    public CompletableFuture<TradeResult> buy(UUID buyer, String buyerName, String rawCompany,
                                               int requestedShares, BigDecimal maximumPrice) {
        String companyId = companyId(rawCompany);
        String buyerLabel = safeName(buyerName);
        if (buyer == null || requestedShares <= 0 || requestedShares > 1_000_000
                || (maximumPrice != null && maximumPrice.signum() <= 0)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid stock purchase."));
        }
        String operationId = "stock-buy:" + UUID.randomUUID();
        return plugin.database().transaction(connection -> {
            Company company = requireListed(connection, companyId);
            CurrencyInfo currency = plugin.api().economy().currency(company.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Company currency is not registered."));
            BigDecimal cap = maximumPrice == null ? null : normalize(currency, maximumPrice);
            if (cap != null && cap.compareTo(new BigDecimal("1000000000000")) > 0)
                throw new IllegalArgumentException("Maximum share price exceeds the supported limit.");
            int remaining = requestedShares;
            int filled = 0;
            int ordersFilled = 0;
            BigDecimal total = BigDecimal.ZERO;
            long now = System.currentTimeMillis();
            String sql = "SELECT id,owner,owner_name,price,amount,filled FROM " + ORDERS
                    + " WHERE product=? AND side='SELL' AND state='OPEN' AND amount>filled AND owner<>? "
                    + "ORDER BY " + exactPriceOrder("price", true) + ",id ASC LIMIT 500";
            try (PreparedStatement query = connection.prepareStatement(sql)) {
                query.setString(1, companyId);
                query.setString(2, buyer.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next() && remaining > 0) {
                        long orderId = rows.getLong(1);
                        UUID seller = UUID.fromString(rows.getString(2));
                        BigDecimal price = decimal(rows.getString(4));
                        int orderRemaining = rows.getInt(5) - rows.getInt(6);
                        if (cap != null && price.compareTo(cap) > 0) break;
                        int quantity = Math.min(remaining, orderRemaining);
                        BigDecimal gross = normalize(currency, price.multiply(BigDecimal.valueOf(quantity)));
                        String fillOperation = operationId + ":" + orderId;
                        EconomyOperationResult paid = ledger.transferInTransaction(connection,
                                EconomyAccounts.player(buyer), EconomyAccounts.player(seller),
                                company.currency(), gross, fillOperation, "stock purchase " + company.ticker() + " x" + quantity);
                        if (paid == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                            if (filled == 0) return new TradeResult(paid, requestedShares, 0,
                                    BigDecimal.ZERO, company.currency(), 0);
                            break;
                        }
                        BigDecimal commissionPercent = commissionPercent();
                        BigDecimal fee = normalize(currency, gross.multiply(commissionPercent)
                                .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.DOWN));
                        if (fee.signum() > 0) {
                            EconomyOperationResult feePaid = ledger.transferInTransaction(connection,
                                    EconomyAccounts.player(seller), EconomyAccounts.treasury(),
                                    company.currency(), fee, fillOperation + ":fee",
                                    "stock exchange commission " + company.ticker());
                            if (feePaid == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                throw new SQLException("Seller could not pay the configured stock commission.");
                            }
                        }
                        addHolding(connection, buyer.toString(), companyId, quantity, price);
                        int newFilled = rows.getInt(6) + quantity;
                        try (PreparedStatement update = connection.prepareStatement(
                                "UPDATE " + ORDERS + " SET filled=?,state=?,updated=? WHERE id=? AND state='OPEN' AND filled=?")) {
                            update.setInt(1, newFilled);
                            update.setString(2, newFilled >= rows.getInt(5) ? "DONE" : "OPEN");
                            update.setLong(3, now);
                            update.setLong(4, orderId);
                            update.setInt(5, rows.getInt(6));
                            if (update.executeUpdate() != 1) throw new SQLException("Stock order changed during matching.");
                        }
                        try (PreparedStatement trade = connection.prepareStatement(
                                "INSERT INTO " + TRADES + "(ts,company,buyer,seller,price,qty) VALUES(?,?,?,?,?,?)")) {
                            trade.setLong(1, now);
                            trade.setString(2, companyId);
                            trade.setString(3, buyer.toString());
                            trade.setString(4, seller.toString());
                            trade.setString(5, price.toPlainString());
                            trade.setInt(6, quantity);
                            trade.executeUpdate();
                        }
                        try (PreparedStatement priceUpdate = connection.prepareStatement(
                                "UPDATE " + COMPANIES + " SET prev_price=price,price=? WHERE id=?")) {
                            priceUpdate.setString(1, price.toPlainString());
                            priceUpdate.setString(2, companyId);
                            priceUpdate.executeUpdate();
                        }
                        remaining -= quantity;
                        filled += quantity;
                        total = total.add(gross);
                        ordersFilled++;
                    }
                }
            }
            return new TradeResult(EconomyOperationResult.APPLIED, requestedShares, filled,
                    total, company.currency(), ordersFilled);
        });
    }

    public CompletableFuture<EconomyOperationResult> buyIpo(UUID buyer, String rawCompany, int shares) {
        String companyId = companyId(rawCompany);
        if (buyer == null || shares <= 0 || shares > 1_000_000)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid IPO purchase."));
        String operationId = "stock-ipo:" + UUID.randomUUID();
        return plugin.database().transaction(connection -> {
            Company company = company(connection, companyId);
            if (company == null || !company.active() || !company.listed() || company.ipoRemaining() < shares)
                throw new IllegalArgumentException("IPO shares are unavailable.");
            CurrencyInfo currency = plugin.api().economy().currency(company.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Company currency is not registered."));
            BigDecimal price = normalize(currency, company.ipoPrice());
            BigDecimal total = normalize(currency, price.multiply(BigDecimal.valueOf(shares)));
            EconomyOperationResult paid = ledger.transferInTransaction(connection,
                    EconomyAccounts.player(buyer), EconomyAccounts.company(companyId), company.currency(),
                    total, operationId, "IPO purchase " + company.ticker() + " x" + shares);
            if (paid == EconomyOperationResult.INSUFFICIENT_FUNDS) return paid;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + COMPANIES + " SET ipo_remaining=ipo_remaining-? WHERE id=? AND ipo_remaining>=?")) {
                update.setInt(1, shares); update.setString(2, companyId); update.setInt(3, shares);
                if (update.executeUpdate() != 1) throw new SQLException("IPO allocation changed during purchase.");
            }
            addHolding(connection, buyer.toString(), companyId, shares, price);
            try (PreparedStatement trade = connection.prepareStatement(
                    "INSERT INTO " + TRADES + "(ts,company,buyer,seller,price,qty) VALUES(?,? ,?,'IPO',?,?)")) {
                trade.setLong(1, System.currentTimeMillis());
                trade.setString(2, companyId);
                trade.setString(3, buyer.toString());
                trade.setString(4, price.toPlainString());
                trade.setInt(5, shares);
                trade.executeUpdate();
            }
            return paid;
        });
    }

    public CompletableFuture<Boolean> cancel(UUID actor, long orderId, boolean admin) {
        if (actor == null || orderId <= 0)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid stock order."));
        return plugin.database().transaction(connection -> {
            String owner;
            String companyId;
            int remaining;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT owner,product,amount-filled FROM " + ORDERS + " WHERE id=? AND side='SELL' AND state='OPEN'")) {
                query.setLong(1, orderId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    owner = row.getString(1);
                    companyId = row.getString(2);
                    remaining = row.getInt(3);
                }
            }
            if (!admin && !actor.toString().equals(owner))
                throw new IllegalArgumentException("You cannot cancel another player's stock order.");
            try (PreparedStatement close = connection.prepareStatement(
                    "UPDATE " + ORDERS + " SET state='CANCELLED',updated=? WHERE id=? AND state='OPEN'")) {
                close.setLong(1, System.currentTimeMillis());
                close.setLong(2, orderId);
                if (close.executeUpdate() != 1) return false;
            }
            try (PreparedStatement updateHolding = connection.prepareStatement(
                    "INSERT INTO " + HOLDINGS + "(owner,company,shares,avg_cost) VALUES(?,?,?, '0') "
                            + "ON CONFLICT(owner,company) DO UPDATE SET shares=shares+excluded.shares")) {
                updateHolding.setString(1, owner);
                updateHolding.setString(2, companyId);
                updateHolding.setInt(3, remaining);
                updateHolding.executeUpdate();
            }
            return true;
        });
    }

    public CompletableFuture<Void> configureIpo(UUID actor, String rawCompany, int shares,
                                                  BigDecimal rawPrice, boolean admin) {
        String companyId = companyId(rawCompany);
        if (actor == null || shares <= 0 || shares > 1_000_000 || rawPrice == null || rawPrice.signum() <= 0)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid IPO configuration."));
        return plugin.database().transaction(connection -> {
            Company company = company(connection, companyId);
            if (company == null || !company.active()) throw new IllegalArgumentException("Company not found.");
            boolean ceo = company.ceo().equals(actor.toString());
            if (!ceo && !admin) throw new IllegalArgumentException("Only the CEO or an administrator can configure the IPO.");
            if (ceo && !admin) {
                try (PreparedStatement member = connection.prepareStatement(
                        "SELECT role FROM sourcecore_economy_company_members WHERE company=? AND uuid=?")) {
                    member.setString(1, companyId);
                    member.setString(2, actor.toString());
                    try (ResultSet row = member.executeQuery()) {
                        if (!row.next() || !"CEO".equals(row.getString(1)))
                            throw new IllegalArgumentException("Only the company CEO can configure the IPO.");
                    }
                }
            }
            CurrencyInfo currency = plugin.api().economy().currency(company.currency())
                    .orElseThrow(() -> new IllegalArgumentException("Company currency is not registered."));
            BigDecimal price = normalize(currency, rawPrice);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + COMPANIES + " SET total_shares=total_shares+?,ipo_remaining=ipo_remaining+?,ipo_price=?,listed=1 "
                            + "WHERE id=?")) {
                update.setInt(1, shares); update.setInt(2, shares);
                update.setString(3, price.toPlainString()); update.setString(4, companyId);
                if (update.executeUpdate() != 1) throw new SQLException("IPO configuration was not saved.");
            }
            return null;
        });
    }

    /**
     * Periodic price discovery from outstanding buy/sell interest. It is deliberately
     * bounded to listed companies and uses decimal arithmetic throughout; actual fills
     * still execute only through the transactional order matcher.
     */
    public void tick() {
        BigDecimal sensitivity = configDecimal("stocks.sensitivity", new BigDecimal("0.02"),
                BigDecimal.ZERO, new BigDecimal("0.25"));
        BigDecimal maxStep = configDecimal("stocks.max-step", new BigDecimal("0.05"),
                new BigDecimal("0.001"), new BigDecimal("0.25"));
        BigDecimal maxMultiplier = configDecimal("stocks.max-price-multiplier", BigDecimal.valueOf(100),
                BigDecimal.ONE, BigDecimal.valueOf(10_000));
        plugin.database().transaction(connection -> {
            List<Company> listed = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,ticker,currency,total_shares,price,prev_price,listed,ipo_remaining,ipo_price,active,ceo "
                            + "FROM " + COMPANIES + " WHERE active=1 AND listed=1 ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) listed.add(mapCompany(rows));
            }
            for (Company company : listed) {
                long demand = openShareInterest(connection, company.id(), "BUY");
                long supply = openShareInterest(connection, company.id(), "SELL");
                if (demand + supply <= 0) continue;
                BigDecimal stabilizer = BigDecimal.valueOf(Math.max(1L, company.totalShares() / 100L));
                BigDecimal denominator = BigDecimal.valueOf(demand + supply).add(stabilizer);
                BigDecimal imbalance = BigDecimal.valueOf(demand - supply)
                        .divide(denominator, 12, RoundingMode.HALF_UP);
                BigDecimal drift = imbalance.multiply(sensitivity);
                if (drift.compareTo(maxStep) > 0) drift = maxStep;
                if (drift.compareTo(maxStep.negate()) < 0) drift = maxStep.negate();
                CurrencyInfo currency = plugin.api().economy().currency(company.currency()).orElse(null);
                if (currency == null) continue;
                BigDecimal next = normalize(currency, company.price().multiply(BigDecimal.ONE.add(drift)));
                BigDecimal unit = BigDecimal.ONE.movePointLeft(currency.decimals());
                if (next.compareTo(unit) < 0) next = unit;
                BigDecimal ceiling = company.ipoPrice().multiply(maxMultiplier);
                if (ceiling.signum() > 0 && next.compareTo(ceiling) > 0) next = normalize(currency, ceiling);
                BigDecimal floor = bestPrice(connection, company.id(), "BUY", false);
                BigDecimal ask = bestPrice(connection, company.id(), "SELL", true);
                if (drift.signum() > 0 && ask != null && next.compareTo(ask) > 0) next = ask;
                if (drift.signum() < 0 && floor != null && next.compareTo(floor) < 0) next = floor;
                if (next.signum() <= 0 || next.compareTo(company.price()) == 0) continue;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + COMPANIES + " SET prev_price=price,price=? WHERE id=? AND active=1 AND listed=1")) {
                    update.setString(1, next.toPlainString());
                    update.setString(2, company.id());
                    update.executeUpdate();
                }
            }
            return null;
        }).whenComplete((ignored, failure) -> {
            if (failure != null) plugin.getLogger().warning("Stock price-discovery tick failed: " + failure.getMessage());
        });
    }

    private long openShareInterest(Connection connection, String company, String side) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT COALESCE(SUM(amount-filled),0) FROM " + ORDERS
                        + " WHERE product=? AND side=? AND state='OPEN' AND amount>filled")) {
            query.setString(1, company);
            query.setString(2, side);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? Math.max(0L, row.getLong(1)) : 0L;
            }
        }
    }

    private BigDecimal bestPrice(Connection connection, String company, String side, boolean ascending)
            throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT price FROM " + ORDERS + " WHERE product=? AND side=? AND state='OPEN' AND amount>filled "
                        + "ORDER BY " + exactPriceOrder("price", ascending) + ",id ASC LIMIT 1")) {
            query.setString(1, company);
            query.setString(2, side);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? decimal(row.getString(1)) : null;
            }
        }
    }

    private BigDecimal configDecimal(String path, BigDecimal fallback, BigDecimal minimum, BigDecimal maximum) {
        BigDecimal value;
        try { value = new BigDecimal(plugin.configs().get("economy.yml").getString(path, fallback.toPlainString())); }
        catch (RuntimeException invalid) { value = fallback; }
        if (value.compareTo(minimum) < 0 || value.compareTo(maximum) > 0) return fallback;
        return value;
    }

    /** Persists one market-wide history point and a cap-weighted relative-price index. */
    public void snapshot() {
        plugin.database().transaction(connection -> {
            long now = System.currentTimeMillis();
            long windowStart = now - 86_400_000L;
            BigDecimal weightedRelativePrice = BigDecimal.ZERO;
            BigDecimal totalWeight = BigDecimal.ZERO;
            long totalVolume = 0L;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,total_shares,price,ipo_price FROM " + COMPANIES
                            + " WHERE active=1 AND listed=1 ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString(1);
                    int shares = Math.max(0, rows.getInt(2));
                    BigDecimal price = decimal(rows.getString(3));
                    BigDecimal ipo = decimal(rows.getString(4));
                    long volume = 0L;
                    try (PreparedStatement trades = connection.prepareStatement(
                            "SELECT COALESCE(SUM(qty),0) FROM " + TRADES + " WHERE company=? AND ts>?")) {
                        trades.setString(1, id);
                        trades.setLong(2, windowStart);
                        try (ResultSet amount = trades.executeQuery()) {
                            if (amount.next()) volume = Math.max(0L, amount.getLong(1));
                        }
                    }
                    try (PreparedStatement history = connection.prepareStatement(
                            "INSERT OR REPLACE INTO sourcecore_economy_stock_history(company,ts,price,volume) VALUES(?,?,?,?)")) {
                        history.setString(1, id);
                        history.setLong(2, now);
                        history.setString(3, price.toPlainString());
                        history.setLong(4, volume);
                        history.executeUpdate();
                    }
                    totalVolume = Math.addExact(totalVolume, volume);
                    if (shares > 0 && ipo.signum() > 0 && price.signum() > 0) {
                        BigDecimal weight = BigDecimal.valueOf(shares);
                        weightedRelativePrice = weightedRelativePrice.add(
                                price.divide(ipo, 12, RoundingMode.HALF_UP).multiply(weight));
                        totalWeight = totalWeight.add(weight);
                    }
                }
            }
            if (totalWeight.signum() > 0) {
                BigDecimal index = weightedRelativePrice.divide(totalWeight, 8, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(1000)).setScale(4, RoundingMode.HALF_UP);
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR REPLACE INTO sourcecore_economy_stock_index(ts,value,volume) VALUES(?,?,?)")) {
                    insert.setLong(1, now);
                    insert.setString(2, index.toPlainString());
                    insert.setLong(3, totalVolume);
                    insert.executeUpdate();
                }
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_stock_history WHERE ts<?")) {
                prune.setLong(1, now - 180L * 86_400_000L);
                prune.executeUpdate();
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_stock_index WHERE ts<?")) {
                prune.setLong(1, now - 180L * 86_400_000L);
                prune.executeUpdate();
            }
            return null;
        }).whenComplete((ignored, failure) -> {
            if (failure != null) plugin.getLogger().warning("Stock market snapshot failed: " + failure.getMessage());
        });
    }

    public CompletableFuture<BigDecimal> indexValue() {
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT value FROM sourcecore_economy_stock_index ORDER BY ts DESC LIMIT 1");
                 ResultSet row = query.executeQuery()) {
                return row.next() ? decimal(row.getString(1)) : BigDecimal.ZERO;
            }
        });
    }

    public CompletableFuture<List<BigDecimal>> history(String rawCompany, int requestedLimit) {
        String company = companyId(rawCompany);
        int limit = Math.max(1, Math.min(200, requestedLimit));
        return plugin.database().supply(connection -> {
            List<BigDecimal> values = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT price FROM sourcecore_economy_stock_history WHERE company=? ORDER BY ts DESC LIMIT ?")) {
                query.setString(1, company);
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) values.add(decimal(rows.getString(1)));
                }
            }
            java.util.Collections.reverse(values);
            return List.copyOf(values);
        });
    }

    public CompletableFuture<List<TradeResult>> recentTrades(String rawCompany, int requestedLimit) {
        String company = companyId(rawCompany);
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return plugin.database().supply(connection -> {
            List<TradeResult> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT t.price,t.qty,c.currency FROM " + TRADES + " t JOIN " + COMPANIES
                            + " c ON c.id=t.company WHERE t.company=? ORDER BY t.id DESC LIMIT ?")) {
                query.setString(1, company); query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        BigDecimal value = decimal(rows.getString(1)).multiply(BigDecimal.valueOf(rows.getInt(2)));
                        result.add(new TradeResult(EconomyOperationResult.ALREADY_APPLIED, rows.getInt(2),
                                rows.getInt(2), value, rows.getString(3), 1));
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    private BigDecimal commissionPercent() {
        BigDecimal configured;
        try { configured = new BigDecimal(plugin.configs().get("economy.yml").getString("stocks.commission-percent", "0.5")); }
        catch (RuntimeException invalid) { configured = new BigDecimal("0.5"); }
        if (configured.signum() < 0 || configured.compareTo(BigDecimal.valueOf(25)) > 0)
            return new BigDecimal("0.5");
        return configured;
    }

    private Company requireListed(Connection connection, String id) throws SQLException {
        Company company = company(connection, id);
        if (company == null || !company.active() || !company.listed())
            throw new IllegalArgumentException("Company is not listed on the exchange.");
        return company;
    }

    private static Company company(Connection connection, String id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,name,ticker,currency,total_shares,price,prev_price,listed,ipo_remaining,ipo_price,active,ceo "
                        + "FROM " + COMPANIES + " WHERE id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapCompany(row) : null; }
        }
    }

    private static Company mapCompany(ResultSet row) throws SQLException {
        return new Company(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                row.getInt(5), decimal(row.getString(6)), decimal(row.getString(7)),
                row.getInt(8) == 1, row.getInt(9), decimal(row.getString(10)), row.getInt(11) == 1, row.getString(12));
    }

    private static void addHolding(Connection connection, String owner, String company,
                                   int shares, BigDecimal price) throws SQLException {
        int previousShares = 0;
        BigDecimal previousCost = BigDecimal.ZERO;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT shares,avg_cost FROM " + HOLDINGS + " WHERE owner=? AND company=?")) {
            query.setString(1, owner); query.setString(2, company);
            try (ResultSet row = query.executeQuery()) {
                if (row.next()) { previousShares = row.getInt(1); previousCost = decimal(row.getString(2)); }
            }
        }
        BigDecimal average = previousShares + shares == 0 ? BigDecimal.ZERO
                : previousCost.multiply(BigDecimal.valueOf(previousShares))
                        .add(price.multiply(BigDecimal.valueOf(shares)))
                        .divide(BigDecimal.valueOf(previousShares + shares), 8, RoundingMode.HALF_UP);
        try (PreparedStatement update = connection.prepareStatement(
                "INSERT INTO " + HOLDINGS + "(owner,company,shares,avg_cost) VALUES(?,?,?,?) "
                        + "ON CONFLICT(owner,company) DO UPDATE SET shares=excluded.shares,avg_cost=excluded.avg_cost")) {
            update.setString(1, owner); update.setString(2, company);
            update.setInt(3, Math.addExact(previousShares, shares));
            update.setString(4, average.toPlainString()); update.executeUpdate();
        }
    }

    private static String exactPriceOrder(String column, boolean ascending) {
        if (column == null || !column.matches("[a-zA-Z_][a-zA-Z0-9_.]*"))
            throw new IllegalArgumentException("Unsafe stock price column.");
        String integer = "CASE WHEN instr(" + column + ",'.')>0 THEN substr(" + column
                + ",1,instr(" + column + ",'.')-1) ELSE " + column + " END";
        String fraction = "CASE WHEN instr(" + column + ",'.')>0 THEN substr(" + column
                + ",instr(" + column + ",'.')+1) ELSE '' END";
        String direction = ascending ? "ASC" : "DESC";
        return "length(" + integer + ") " + direction + "," + integer + " " + direction
                + "," + fraction + " " + direction;
    }

    private static BigDecimal normalize(CurrencyInfo currency, BigDecimal raw) {
        try { return raw.setScale(currency.decimals(), RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException("Amount exceeds currency precision.", ex); }
    }

    private static String companyId(String value) {
        String id = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
        if (!id.matches("[a-z0-9_-]{1,32}")) throw new IllegalArgumentException("Invalid company ID.");
        return id;
    }

    private static String safeName(String value) {
        String name = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isBlank()) return "Unknown";
        return name.substring(0, Math.min(32, name.length()));
    }

    private static BigDecimal decimal(String raw) {
        try { return raw == null || raw.isBlank() ? BigDecimal.ZERO : new BigDecimal(raw); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid stored stock decimal.", ex); }
    }
}
