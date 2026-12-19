package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Treasury balances, deposits, budget controls and atomic budget-backed payouts. */
public final class TreasuryService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;

    public TreasuryService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
    }

    public record Budget(long id, String name, String currency, BigDecimal allocated,
                         BigDecimal spent, long createdAt) {
        public BigDecimal remaining() { return allocated.subtract(spent); }
    }

    public CompletableFuture<Map<String, BigDecimal>> balances() {
        List<CurrencyInfo> currencies = new ArrayList<>(plugin.api().economy().currencies());
        List<CompletableFuture<BigDecimal>> reads = currencies.stream()
                .map(currency -> plugin.api().economy().balance(EconomyAccounts.treasury(), currency.id()))
                .toList();
        return CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            Map<String, BigDecimal> result = new LinkedHashMap<>();
            for (int i = 0; i < currencies.size(); i++) result.put(currencies.get(i).id(), reads.get(i).join());
            return Map.copyOf(result);
        });
    }

    public CompletableFuture<EconomyOperationResult> deposit(UUID player, String currency, BigDecimal amount,
                                                              String operationId) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        String op = operationId(operationId);
        return plugin.database().transaction(connection -> ledger.transferInTransaction(connection,
                EconomyAccounts.player(player), EconomyAccounts.treasury(), currency, amount, op,
                "treasury deposit"));
    }

    public CompletableFuture<EconomyOperationResult> payout(UUID actor, String targetName, String currency,
                                                             BigDecimal amount, long budgetId, String note,
                                                             String operationId) {
        if (actor == null || targetName == null || targetName.isBlank() || targetName.length() > 32 || budgetId < 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid payout target."));
        }
        String op = operationId(operationId);
        String reason = safeText(note, 200);
        return plugin.api().economy().player(targetName).thenCompose(target -> {
            if (target.isEmpty()) return CompletableFuture.failedFuture(new IllegalArgumentException("Player has not joined this server."));
            String targetAccount = EconomyAccounts.player(target.get().uuid());
            return plugin.database().transaction(connection -> {
                Budget budget = null;
                if (budgetId > 0) {
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT id,name,currency,allocated,spent,created FROM sourcecore_economy_treasury_budgets WHERE id=?")) {
                        query.setLong(1, budgetId);
                        try (ResultSet row = query.executeQuery()) {
                            if (!row.next()) throw new IllegalArgumentException("Treasury budget not found.");
                            budget = map(row);
                        }
                    }
                    if (!currency.equals(budget.currency())) throw new IllegalArgumentException("Budget currency does not match payout currency.");
                    BigDecimal normalized = normalize(currency, amount);
                    if (budget.remaining().compareTo(normalized) < 0) {
                        throw new IllegalArgumentException("Treasury budget has insufficient remaining allocation.");
                    }
                }
                EconomyOperationResult result = ledger.transferInTransaction(connection,
                        EconomyAccounts.treasury(), targetAccount, currency, amount, op,
                        "treasury payout by " + actor + ": " + reason);
                if (result == EconomyOperationResult.APPLIED && budget != null) {
                    BigDecimal spent = budget.spent().add(normalize(currency, amount));
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_economy_treasury_budgets SET spent=? WHERE id=?")) {
                        update.setString(1, spent.toPlainString());
                        update.setLong(2, budget.id());
                        if (update.executeUpdate() != 1) throw new SQLException("Could not update treasury budget.");
                    }
                }
                return result;
            });
        });
    }

    public CompletableFuture<Budget> createBudget(String name, String currency, BigDecimal allocation) {
        String normalizedName = safeText(name, 48);
        if (normalizedName.isBlank()) return CompletableFuture.failedFuture(new IllegalArgumentException("Budget name is required."));
        BigDecimal amount = normalize(currency, allocation);
        if (amount.signum() <= 0 || amount.compareTo(new BigDecimal("1000000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Budget allocation is outside the allowed range."));
        }
        return plugin.database().transaction(connection -> {
            long createdAt = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_treasury_budgets(name,currency,allocated,spent,created) "
                            + "VALUES(?,?,?,'0',?)")) {
                insert.setString(1, normalizedName);
                insert.setString(2, currency);
                insert.setString(3, amount.toPlainString());
                insert.setLong(4, createdAt);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain treasury budget ID.");
                return new Budget(row.getLong(1), normalizedName, currency, amount, BigDecimal.ZERO, createdAt);
            }
        });
    }

    public CompletableFuture<List<Budget>> budgets() {
        return plugin.database().supply(connection -> {
            List<Budget> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,currency,allocated,spent,created FROM sourcecore_economy_treasury_budgets ORDER BY created DESC LIMIT 100");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(map(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<BigDecimal> collected(String currency, long since) {
        if (currency == null || plugin.api().economy().currency(currency).isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown treasury currency."));
        }
        return plugin.database().supply(connection -> {
            BigDecimal total = BigDecimal.ZERO;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT amount FROM sourcecore_economy_transactions "
                            + "WHERE currency_id=? AND to_account=? AND created_at>=?")) {
                query.setString(1, currency);
                query.setString(2, EconomyAccounts.treasury());
                query.setLong(3, Math.max(0L, since));
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) total = total.add(new BigDecimal(rows.getString(1)));
                }
            }
            return total;
        });
    }

    private BigDecimal normalize(String currencyId, BigDecimal amount) {
        if (currencyId == null || !currencyId.matches("[a-z0-9_-]{1,32}") || amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Invalid treasury amount or currency.");
        }
        CurrencyInfo currency = plugin.api().economy().currency(currencyId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown currency."));
        try {
            return amount.setScale(currency.decimals(), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidPrecision) {
            throw new IllegalArgumentException("Amount exceeds currency precision.", invalidPrecision);
        }
    }

    private static Budget map(ResultSet row) throws SQLException {
        return new Budget(row.getLong(1), row.getString(2), row.getString(3),
                new BigDecimal(row.getString(4)), new BigDecimal(row.getString(5)), row.getLong(6));
    }

    private static String operationId(String value) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException("A stable treasury operation ID is required.");
        }
        return value.trim();
    }

    private static String safeText(String value, int maximum) {
        if (value == null) return "";
        String normalized = value.replaceAll("\\p{Cntrl}", "").trim();
        return normalized.length() > maximum ? normalized.substring(0, maximum) : normalized;
    }
}
