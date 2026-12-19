package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Optional, idempotent upkeep and inactivity sinks. Every sink is disabled by default. */
public final class EconomySinksService {
    public record Result(int shopCharges, int shopsClosed, int companyCharges, int inactivityCharges,
                         int skipped, int failures) { }
    private record Shop(long id, String owner, String name, String currency) { }
    private record Company(String id, String name, String currency) { }
    private record Inactive(UUID owner, String currency, BigDecimal balance) { }

    private final SourceCorePlugin plugin;

    public EconomySinksService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    public CompletableFuture<Result> runCycle(Set<UUID> onlinePlayers) {
        FileConfiguration config = plugin.configs().get("economy.yml");
        if (!config.getBoolean("sinks.enabled", false)) {
            return CompletableFuture.completedFuture(new Result(0, 0, 0, 0, 0, 0));
        }
        int interval = bounded(config.getInt("sinks.interval-minutes", 60), 5, 1_440);
        long intervalMillis = interval * 60_000L;
        long bucket = System.currentTimeMillis() / intervalMillis;
        BigDecimal fraction = BigDecimal.valueOf(interval).divide(BigDecimal.valueOf(1_440), 8, RoundingMode.DOWN);
        BigDecimal maximumDailyFee = new BigDecimal("1000000000000");
        BigDecimal shopPerDay = decimal(config.getString("sinks.shop-upkeep-per-day", "0"))
                .max(BigDecimal.ZERO).min(maximumDailyFee);
        BigDecimal companyPerDay = decimal(config.getString("sinks.company-upkeep-per-day", "0"))
                .max(BigDecimal.ZERO).min(maximumDailyFee);
        BigDecimal inactivityPercent = decimal(config.getString("sinks.inactivity.percent-per-day", "0"))
                .max(BigDecimal.ZERO).min(BigDecimal.valueOf(100));
        BigDecimal exemptBelow = decimal(config.getString("sinks.inactivity.exempt-below", "0"))
                .max(BigDecimal.ZERO).min(maximumDailyFee);
        int inactiveDays = bounded(config.getInt("sinks.inactivity.after-days", 30), 1, 3_650);
        int maxInactive = bounded(config.getInt("sinks.inactivity.max-accounts-per-pass", 500), 1, 5_000);
        boolean burn = "BURN".equalsIgnoreCase(config.getString("sinks.destination", "TREASURY"));
        Set<String> online = onlinePlayers == null ? Set.of()
                : onlinePlayers.stream().map(UUID::toString).map(String::toLowerCase).collect(java.util.stream.Collectors.toUnmodifiableSet());
        long cutoff = System.currentTimeMillis() - inactiveDays * 86_400_000L;

        CompletableFuture<List<Shop>> shops = shopPerDay.signum() <= 0
                ? CompletableFuture.completedFuture(List.of())
                : plugin.database().supply(connection -> {
            List<Shop> rows = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,name,currency FROM sourcecore_economy_pshops WHERE open=1 ORDER BY id")) {
                try (ResultSet result = query.executeQuery()) {
                    while (result.next()) rows.add(new Shop(result.getLong(1), result.getString(2),
                            result.getString(3), result.getString(4)));
                }
            }
            return rows;
        });
        CompletableFuture<List<Company>> companies = companyPerDay.signum() <= 0
                ? CompletableFuture.completedFuture(List.of())
                : plugin.database().supply(connection -> {
            List<Company> rows = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,currency FROM sourcecore_economy_companies WHERE kind='PLAYER' AND active=1 ORDER BY id")) {
                try (ResultSet result = query.executeQuery()) {
                    while (result.next()) rows.add(new Company(result.getString(1), result.getString(2), result.getString(3)));
                }
            }
            return rows;
        });
        CompletableFuture<List<Inactive>> inactive = inactivityPercent.signum() <= 0
                ? CompletableFuture.completedFuture(List.of())
                : plugin.database().supply(connection -> {
                    List<Inactive> rows = new ArrayList<>();
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT p.uuid,a.currency_id,a.balance FROM player_data p "
                                    + "JOIN sourcecore_economy_accounts a ON a.account_id='player:'||lower(p.uuid) "
                                    + "WHERE p.last_seen<? ORDER BY p.last_seen ASC LIMIT ?")) {
                        query.setLong(1, cutoff);
                        query.setInt(2, maxInactive);
                        try (ResultSet result = query.executeQuery()) {
                            while (result.next()) {
                                try {
                                    rows.add(new Inactive(UUID.fromString(result.getString(1)), result.getString(2),
                                            new BigDecimal(result.getString(3))));
                                } catch (RuntimeException malformed) {
                                    // A malformed legacy identity/balance is skipped, never charged.
                                }
                            }
                        }
                    }
                    return rows;
                });

        return shops.thenCombine(companies, Pair::new)
                .thenCombine(inactive, (pair, inactiveRows) -> new CycleData(pair.shops(), pair.companies(), inactiveRows))
                .thenCompose(data -> process(data.shops(), data.companies(), data.inactive(), online,
                        interval, bucket, fraction, shopPerDay, companyPerDay, inactivityPercent,
                        exemptBelow, burn));
    }

    private record Pair(List<Shop> shops, List<Company> companies) { }
    private record CycleData(List<Shop> shops, List<Company> companies, List<Inactive> inactive) { }

    private CompletableFuture<Result> process(List<Shop> shops, List<Company> companies, List<Inactive> inactive,
                                               Set<String> online, int interval, long bucket, BigDecimal fraction,
                                               BigDecimal shopPerDay, BigDecimal companyPerDay,
                                               BigDecimal inactivityPercent, BigDecimal exemptBelow, boolean burn) {
        CompletableFuture<int[]> chain = CompletableFuture.completedFuture(new int[5]);
        for (Shop shop : shops) {
            BigDecimal fee = scaledAmount(shopPerDay.multiply(fraction), shop.currency());
            if (fee.signum() <= 0) continue;
            chain = chain.thenCompose(counts -> {
                UUID ownerId = parseUuid(shop.owner());
                if (ownerId == null) { counts[4]++; return CompletableFuture.completedFuture(counts); }
                return charge(EconomyAccounts.player(ownerId), shop.currency(), fee,
                        operation("shop", String.valueOf(shop.id()), shop.currency(), interval, bucket),
                        "shop-upkeep:" + shop.name(), burn).handle((result, failure) ->
                        new Object[]{result, failure}).thenCompose(outcome -> {
                    EconomyOperationResult result = (EconomyOperationResult) outcome[0];
                    Throwable failure = (Throwable) outcome[1];
                    if (failure != null) {
                        counts[4]++;
                        plugin.getLogger().warning("Shop upkeep failed for " + shop.id() + ": " + failure.getMessage());
                        return CompletableFuture.completedFuture(counts);
                    }
                    if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                        return closeShop(shop.id()).handle((ignored, closeFailure) -> {
                            if (closeFailure == null) counts[1]++;
                            else {
                                counts[4]++;
                                plugin.getLogger().warning("Could not close shop after failed upkeep " + shop.id()
                                        + ": " + closeFailure.getMessage());
                            }
                            return counts;
                        });
                    }
                    if (result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED) counts[0]++;
                    return CompletableFuture.completedFuture(counts);
                });
            });
        }
        for (Company company : companies) {
            BigDecimal fee = scaledAmount(companyPerDay.multiply(fraction), company.currency());
            if (fee.signum() <= 0) continue;
            chain = chain.thenCompose(counts -> {
                String companyAccount;
                try { companyAccount = EconomyAccounts.company(company.id()); }
                catch (RuntimeException invalid) { counts[4]++; return CompletableFuture.completedFuture(counts); }
                return charge(companyAccount, company.currency(), fee,
                        operation("company", company.id(), company.currency(), interval, bucket),
                        "company-upkeep:" + company.name(), burn).handle((result, failure) -> {
                    if (failure != null) {
                        counts[4]++;
                        plugin.getLogger().warning("Company upkeep failed for " + company.id() + ": " + failure.getMessage());
                    } else if (result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED) {
                        counts[2]++;
                    }
                    return counts;
                });
            });
        }
        for (Inactive account : inactive) {
            if (online.contains(account.owner().toString().toLowerCase())) continue;
            BigDecimal taxable = account.balance().subtract(exemptBelow);
            if (taxable.signum() <= 0) continue;
            BigDecimal fee = scaledAmount(taxable.multiply(inactivityPercent)
                    .divide(BigDecimal.valueOf(100), 12, RoundingMode.DOWN).multiply(fraction), account.currency());
            if (fee.signum() <= 0) continue;
            chain = chain.thenCompose(counts -> charge(EconomyAccounts.player(account.owner()),
                    account.currency(), fee, operation("inactive", account.owner().toString(), account.currency(), interval, bucket),
                    "inactivity-decay", burn).handle((result, failure) -> {
                if (failure != null) {
                    counts[4]++;
                    plugin.getLogger().warning("Inactivity sink failed for " + account.owner() + ": " + failure.getMessage());
                } else if (result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED) {
                    counts[3]++;
                }
                return counts;
            }));
        }
        int skipped = (int) inactive.stream()
                .filter(row -> online.contains(row.owner().toString().toLowerCase())).count();
        return chain.thenApply(counts -> new Result(counts[0], counts[1], counts[2], counts[3], skipped, counts[4]));
    }

    private CompletableFuture<EconomyOperationResult> charge(String owner, String currency, BigDecimal amount,
                                                               String operationId, String reason, boolean burn) {
        if (owner == null || currency == null || amount.signum() <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid economy sink charge."));
        }
        try {
            if (burn) return plugin.api().economy().withdraw(owner, currency, amount, operationId, reason);
            return plugin.api().economy().transfer(owner, EconomyAccounts.treasury(), currency, amount, operationId, reason);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private CompletableFuture<Void> closeShop(long id) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_pshops SET open=0 WHERE id=? AND open=1")) {
                update.setLong(1, id);
                update.executeUpdate();
            }
            return null;
        });
    }

    private BigDecimal scaledAmount(BigDecimal amount, String currencyId) {
        CurrencyInfo currency = plugin.api().economy().currency(currencyId).orElse(null);
        if (currency == null) return BigDecimal.ZERO;
        return amount.max(BigDecimal.ZERO).setScale(currency.decimals(), RoundingMode.DOWN);
    }

    private static UUID parseUuid(String raw) {
        try { return UUID.fromString(raw); }
        catch (RuntimeException invalid) { return null; }
    }

    private static String operation(String type, String id, String currency, int interval, long bucket) {
        String identity = UUID.nameUUIDFromBytes((type + ":" + id + ":" + currency)
                .getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return "sink-" + type + "-" + identity + "-" + interval + "-" + bucket;
    }

    private static BigDecimal decimal(String raw) {
        if (raw == null || raw.isBlank()) return BigDecimal.ZERO;
        try { return new BigDecimal(raw); }
        catch (NumberFormatException invalid) { return BigDecimal.ZERO; }
    }

    private static int bounded(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
