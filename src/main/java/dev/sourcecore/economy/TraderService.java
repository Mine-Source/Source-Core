package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Safe money-only trader offers; item/command offers remain disabled until their inventory journal exists. */
public final class TraderService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;

    public TraderService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
    }

    public record Trader(String id, String name, String permission, boolean enabled, String icon, String ui) { }
    public record Offer(int id, String traderId, String costItem, int costItemAmount, BigDecimal costMoney,
                        String costCurrency, String resultItem, int resultItemAmount, BigDecimal resultMoney,
                        String resultCurrency, int maxUses, int globalStock, boolean enabled, int sort,
                        String costItem2, int costItem2Amount, int cooldownSeconds, String permission, String command) { }
    public record TradeResult(EconomyOperationResult result, int offerId, BigDecimal cost,
                              String costCurrency, BigDecimal reward, String rewardCurrency) { }

    public CompletableFuture<List<Trader>> traders() {
        return plugin.database().supply(connection -> {
            List<Trader> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,permission,enabled,icon,ui FROM sourcecore_economy_traders "
                            + "WHERE enabled=1 ORDER BY name,id LIMIT 200");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(mapTrader(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Offer>> offers(String traderId) {
        if (traderId == null || traderId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Trader ID is required."));
        }
        return plugin.database().supply(connection -> {
            List<Offer> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,trader,cost_item,cost_item_amt,cost_money,cost_currency,res_item,res_item_amt,"
                            + "res_money,res_currency,max_uses,global_stock,enabled,sort,cost_item2,cost_item2_amt,cooldown_sec,permission,command "
                            + "FROM sourcecore_economy_trader_offers WHERE trader=? AND enabled=1 ORDER BY sort,id LIMIT 100")) {
                query.setString(1, traderId);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        try { result.add(mapOffer(rows)); }
                        catch (RuntimeException corrupt) {
                            plugin.getLogger().warning("Skipping corrupt trader offer " + rows.getInt(1) + ".");
                        }
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Offer> offer(int offerId) {
        if (offerId <= 0) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid offer ID."));
        return plugin.database().supply(connection -> {
            Offer offer = loadOffer(connection, offerId);
            if (offer == null) throw new IllegalArgumentException("Trader offer not found.");
            return offer;
        });
    }

    public static boolean isMoneyOnly(Offer offer) {
        return offer != null && !hasItemOrCommandPayload(offer)
                && offer.costMoney().signum() >= 0 && offer.resultMoney().signum() >= 0
                && offer.costMoney().compareTo(new BigDecimal("1000000000000")) <= 0
                && offer.resultMoney().compareTo(new BigDecimal("1000000000000")) <= 0
                && offer.costMoney().add(offer.resultMoney()).signum() > 0
                && offer.maxUses() >= 0 && offer.globalStock() >= -1
                && offer.cooldownSeconds() >= 0 && offer.cooldownSeconds() <= 2_592_000
                && (offer.costMoney().signum() == 0 || offer.costCurrency() != null && !offer.costCurrency().isBlank())
                && (offer.resultMoney().signum() == 0 || offer.resultCurrency() != null && !offer.resultCurrency().isBlank());
    }

    public CompletableFuture<Trader> trader(String id) {
        if (id == null || id.isBlank()) return CompletableFuture.failedFuture(new IllegalArgumentException("Trader ID is required."));
        return plugin.database().supply(connection -> {
            Trader trader = loadTrader(connection, id);
            if (trader == null) throw new IllegalArgumentException("Trader not found.");
            return trader;
        });
    }

    public CompletableFuture<Integer> createTrader(String id, String name, String permission) {
        String key = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        String title = safeText(name, 48);
        String perm = permission == null ? "" : permission.trim();
        if (!key.matches("[a-z0-9_-]{1,32}") || title.isBlank() || perm.length() > 128) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid trader configuration."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_traders(id,name,permission,enabled,icon,ui) VALUES(?,?,?,1,'EMERALD','AUTO')")) {
                insert.setString(1, key);
                insert.setString(2, title);
                insert.setString(3, perm);
                insert.executeUpdate();
            }
            return 1;
        });
    }

    public CompletableFuture<Boolean> bindNpc(String npcKey, String traderId) {
        String key = npcKey == null ? "" : npcKey.trim();
        String trader = traderId == null ? "" : traderId.trim().toLowerCase(Locale.ROOT);
        if (key.isBlank() || key.length() > 128 || key.chars().anyMatch(Character::isISOControl)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid NPC binding key."));
        }
        return plugin.database().transaction(connection -> {
            if (loadTrader(connection, trader) == null) throw new IllegalArgumentException("Trader not found.");
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_trader_bindings(npc_key,trader) VALUES(?,?) "
                            + "ON CONFLICT(npc_key) DO UPDATE SET trader=excluded.trader")) {
                upsert.setString(1, key);
                upsert.setString(2, trader);
                return upsert.executeUpdate() > 0;
            }
        });
    }

    public CompletableFuture<Boolean> unbindNpc(String npcKey) {
        if (npcKey == null || npcKey.isBlank()) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_trader_bindings WHERE npc_key=?")) {
                delete.setString(1, npcKey.trim());
                return delete.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<java.util.Optional<String>> traderForNpc(String npcKey) {
        if (npcKey == null || npcKey.isBlank()) return CompletableFuture.completedFuture(java.util.Optional.empty());
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT b.trader FROM sourcecore_economy_trader_bindings b "
                            + "JOIN sourcecore_economy_traders t ON t.id=b.trader "
                            + "WHERE b.npc_key=? AND t.enabled=1")) {
                query.setString(1, npcKey.trim());
                try (ResultSet row = query.executeQuery()) {
                    return row.next() ? java.util.Optional.ofNullable(row.getString(1)) : java.util.Optional.empty();
                }
            }
        });
    }

    public CompletableFuture<Integer> createMoneyOffer(String traderId, BigDecimal cost, String costCurrency,
                                                        BigDecimal reward, String rewardCurrency,
                                                        int maxUses, int globalStock, int cooldownSeconds) {
        String trader = traderId == null ? "" : traderId.trim().toLowerCase(Locale.ROOT);
        if (trader.isBlank() || cost == null || reward == null || cost.signum() < 0 || reward.signum() < 0
                || cost.add(reward).signum() <= 0
                || cost.compareTo(new BigDecimal("1000000000000")) > 0
                || reward.compareTo(new BigDecimal("1000000000000")) > 0
                || maxUses < 0 || globalStock < -1 || cooldownSeconds < 0 || cooldownSeconds > 2_592_000) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid money trader offer."));
        }
        if (cost.signum() > 0 && (costCurrency == null || plugin.api().economy().currency(costCurrency).isEmpty())
                || reward.signum() > 0 && (rewardCurrency == null || plugin.api().economy().currency(rewardCurrency).isEmpty())) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Trader currency is not registered."));
        }
        return plugin.database().transaction(connection -> {
            if (loadTrader(connection, trader) == null) throw new IllegalArgumentException("Trader not found.");
            BigDecimal normalizedCost = cost.signum() == 0 ? BigDecimal.ZERO
                    : EconomyCurrencyRegistry.normalizeAmount(plugin.api().economy().currency(costCurrency).orElseThrow(), cost);
            BigDecimal normalizedReward = reward.signum() == 0 ? BigDecimal.ZERO
                    : EconomyCurrencyRegistry.normalizeAmount(plugin.api().economy().currency(rewardCurrency).orElseThrow(), reward);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_trader_offers(trader,cost_item,cost_item_amt,cost_money,cost_currency,"
                            + "res_item,res_item_amt,res_money,res_currency,max_uses,global_stock,enabled,sort,cost_item2,"
                            + "cost_item2_amt,cooldown_sec,permission,command) "
                            + "VALUES(?,'',0,?,?,'',0,?,?,?, ?,1,0,'',0,?,'','')")) {
                insert.setString(1, trader);
                insert.setString(2, normalizedCost.toPlainString());
                insert.setString(3, normalizedCost.signum() > 0 ? costCurrency : "");
                insert.setString(4, normalizedReward.toPlainString());
                insert.setString(5, normalizedReward.signum() > 0 ? rewardCurrency : "");
                insert.setInt(6, maxUses);
                insert.setInt(7, globalStock);
                insert.setInt(8, cooldownSeconds);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain trader offer ID.");
                return row.getInt(1);
            }
        });
    }

    public CompletableFuture<Boolean> setTraderEnabled(String traderId, boolean enabled) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_traders SET enabled=? WHERE id=?")) {
                update.setInt(1, enabled ? 1 : 0);
                update.setString(2, traderId);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Boolean> setOfferEnabled(int offerId, boolean enabled) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_trader_offers SET enabled=? WHERE id=?")) {
                update.setInt(1, enabled ? 1 : 0);
                update.setInt(2, offerId);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<TradeResult> trade(UUID player, int offerId, String operationId,
                                                boolean permissionAllowed) {
        if (player == null || offerId <= 0 || operationId == null || operationId.isBlank()
                || operationId.length() > 80) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid trader operation."));
        }
        if (!permissionAllowed) return CompletableFuture.failedFuture(new IllegalArgumentException("You do not have permission to use this offer."));
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement prior = connection.prepareStatement(
                    "SELECT player,offer_id,cost,cost_currency,reward,reward_currency "
                            + "FROM sourcecore_economy_trader_receipts WHERE operation_id=?")) {
                prior.setString(1, operationId);
                try (ResultSet row = prior.executeQuery()) {
                    if (row.next()) {
                        if (!player.toString().equals(row.getString(1)) || offerId != row.getInt(2)) {
                            throw new SQLException("Trader operation ID reused for a different request.");
                        }
                        return new TradeResult(EconomyOperationResult.ALREADY_APPLIED, offerId,
                                decimal(row.getString(3)), row.getString(4), decimal(row.getString(5)), row.getString(6));
                    }
                }
            }
            Offer offer = loadOffer(connection, offerId);
            if (offer == null || !offer.enabled()) throw new IllegalArgumentException("Trader offer is unavailable.");
            Trader trader = loadTrader(connection, offer.traderId());
            if (trader == null || !trader.enabled()) throw new IllegalArgumentException("Trader is disabled.");
            if (hasItemOrCommandPayload(offer)) {
                throw new IllegalStateException("This offer requires item/command handling that is not enabled in the safe money-only trader.");
            }
            if (offer.costMoney().signum() < 0 || offer.resultMoney().signum() < 0
                    || offer.costMoney().compareTo(new BigDecimal("1000000000000")) > 0
                    || offer.resultMoney().compareTo(new BigDecimal("1000000000000")) > 0
                    || offer.maxUses() < 0 || offer.globalStock() < -1
                    || offer.cooldownSeconds() < 0 || offer.cooldownSeconds() > 2_592_000) {
                throw new IllegalStateException("Offer has invalid money/stock/limit configuration.");
            }
            if (offer.costMoney().signum() <= 0 && offer.resultMoney().signum() <= 0) {
                throw new IllegalStateException("Offer has no supported money exchange.");
            }
            if (offer.costMoney().signum() > 0 && (offer.costCurrency() == null || plugin.api().economy().currency(offer.costCurrency()).isEmpty())
                    || offer.resultMoney().signum() > 0 && (offer.resultCurrency() == null || plugin.api().economy().currency(offer.resultCurrency()).isEmpty())) {
                throw new IllegalStateException("Offer currency is not registered.");
            }
            int uses = 0;
            long lastUse = 0L;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT uses,last_use FROM sourcecore_economy_trader_uses WHERE offer_id=? AND player=?")) {
                query.setInt(1, offerId);
                query.setString(2, player.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) { uses = Math.max(0, row.getInt(1)); lastUse = row.getLong(2); }
                }
            }
            if (offer.maxUses() > 0 && uses >= offer.maxUses()) throw new IllegalStateException("Offer use limit reached.");
            if (offer.cooldownSeconds() > 0 && lastUse > now - offer.cooldownSeconds() * 1000L) {
                throw new IllegalStateException("Offer is on cooldown.");
            }
            if (offer.globalStock() == 0) throw new IllegalStateException("Offer has no global stock.");
            if (offer.costMoney().signum() > 0) {
                EconomyOperationResult costResult = ledger.transferInTransaction(connection,
                        EconomyAccounts.player(player), EconomyAccounts.treasury(), offer.costCurrency(),
                        offer.costMoney(), "trader-cost:" + operationId, "trader offer " + offerId + " cost");
                if (costResult == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                    return new TradeResult(costResult, offerId, offer.costMoney(), offer.costCurrency(),
                            offer.resultMoney(), offer.resultCurrency());
                }
                if (costResult == EconomyOperationResult.ALREADY_APPLIED) {
                    throw new SQLException("Trader cost exists without a trader receipt; manual review required.");
                }
            }
            BigDecimal netReward = offer.resultMoney();
            if (offer.resultMoney().signum() > 0) {
                BigDecimal incomeTax = TreasuryService.computeTaxInTransaction(plugin, connection,
                        "INCOME", offer.resultCurrency(), offer.resultMoney(), player);
                netReward = offer.resultMoney().subtract(incomeTax)
                        .setScale(plugin.api().economy().currency(offer.resultCurrency()).orElseThrow().decimals(),
                                java.math.RoundingMode.UNNECESSARY);
                EconomyOperationResult rewardResult = ledger.transferInTransaction(connection,
                        EconomyAccounts.treasury(), EconomyAccounts.player(player), offer.resultCurrency(),
                        offer.resultMoney(), "trader-reward:" + operationId, "trader offer " + offerId + " reward");
                if (rewardResult == EconomyOperationResult.INSUFFICIENT_FUNDS
                        || rewardResult == EconomyOperationResult.ALREADY_APPLIED) {
                    throw new SQLException("Trader reward settlement failed; operation rolled back.");
                }
            }
            if (offer.globalStock() > 0) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_trader_offers SET global_stock=global_stock-1 "
                                + "WHERE id=? AND global_stock>0")) {
                    update.setInt(1, offerId);
                    if (update.executeUpdate() != 1) throw new IllegalStateException("Offer stock changed.");
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_trader_uses(offer_id,player,uses,last_use) VALUES(?,?,?,?) "
                            + "ON CONFLICT(offer_id,player) DO UPDATE SET uses=excluded.uses,last_use=excluded.last_use")) {
                update.setInt(1, offerId);
                update.setString(2, player.toString());
                update.setInt(3, uses + 1);
                update.setLong(4, now);
                update.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_trader_receipts(operation_id,player,offer_id,cost,cost_currency,"
                            + "reward,reward_currency,created_at,state) VALUES(?,?,?,?,?,?,?,?, 'COMPLETED')")) {
                insert.setString(1, operationId);
                insert.setString(2, player.toString());
                insert.setInt(3, offerId);
                insert.setString(4, offer.costMoney().toPlainString());
                insert.setString(5, offer.costCurrency() == null ? "" : offer.costCurrency());
                insert.setString(6, netReward.toPlainString());
                insert.setString(7, offer.resultCurrency() == null ? "" : offer.resultCurrency());
                insert.setLong(8, now);
                insert.executeUpdate();
            }
            return new TradeResult(EconomyOperationResult.APPLIED, offerId, offer.costMoney(),
                    offer.costCurrency(), netReward, offer.resultCurrency());
        });
    }

    private static boolean hasItemOrCommandPayload(Offer offer) {
        return (offer.costItem() != null && !offer.costItem().isBlank())
                || offer.costItemAmount() > 0
                || (offer.resultItem() != null && !offer.resultItem().isBlank())
                || offer.resultItemAmount() > 0
                || (offer.costItem2() != null && !offer.costItem2().isBlank())
                || offer.costItem2Amount() > 0
                || offer.command() != null && !offer.command().isBlank();
    }

    private static Trader loadTrader(Connection connection, String id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,name,permission,enabled,icon,ui FROM sourcecore_economy_traders WHERE id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapTrader(row) : null; }
        }
    }

    private static Offer loadOffer(Connection connection, int id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,trader,cost_item,cost_item_amt,cost_money,cost_currency,res_item,res_item_amt,"
                        + "res_money,res_currency,max_uses,global_stock,enabled,sort,cost_item2,cost_item2_amt,cooldown_sec,permission,command "
                        + "FROM sourcecore_economy_trader_offers WHERE id=?")) {
            query.setInt(1, id);
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapOffer(row) : null; }
        }
    }

    private static Trader mapTrader(ResultSet row) throws SQLException {
        return new Trader(row.getString(1), row.getString(2), row.getString(3),
                row.getInt(4) == 1, row.getString(5), row.getString(6));
    }

    private static Offer mapOffer(ResultSet row) throws SQLException {
        return new Offer(row.getInt(1), row.getString(2), row.getString(3), row.getInt(4),
                decimal(row.getString(5)), row.getString(6), row.getString(7), row.getInt(8),
                decimal(row.getString(9)), row.getString(10), row.getInt(11), row.getInt(12),
                row.getInt(13) == 1, row.getInt(14), row.getString(15), row.getInt(16),
                row.getInt(17), row.getString(18), row.getString(19));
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
