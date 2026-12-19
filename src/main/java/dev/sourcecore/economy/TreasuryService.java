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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Treasury balances, deposits, budget controls and atomic budget-backed payouts. */
public final class TreasuryService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;
    private final AtomicBoolean rewardRefreshInFlight = new AtomicBoolean();
    private final Set<String> rewardOperationsInFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> rewardCooldownCache = new ConcurrentHashMap<>();
    private volatile Map<String, List<Reward>> rewardCache = Map.of();
    private volatile long rewardCacheUpdatedAt;
    private volatile CompletableFuture<Void> rewardRefreshFuture = CompletableFuture.completedFuture(null);

    public TreasuryService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
    }

    public record Budget(long id, String name, String currency, BigDecimal allocated,
                         BigDecimal spent, long createdAt) {
        public BigDecimal remaining() { return allocated.subtract(spent); }
    }

    public record Subsidy(long id, String name, String targetType, String targetId, String currency,
                          BigDecimal amount, int intervalMinutes, long lastPaid, boolean active,
                          long budgetId, long nextAttemptAt, String lastError) { }

    public record Reward(long id, String name, String triggerType, String triggerKey, String currency,
                         BigDecimal amount, String source, int cooldownSeconds, boolean active) { }

    public record Project(long id, String name, String description, String currency, BigDecimal cost,
                          String payeeType, String payeeId, String creator, long createdAt, long votingEnds,
                          String status, int yesVotes, int noVotes) { }

    public record TaxBracket(long id, String kind, String currency, BigDecimal minimum, BigDecimal ratePercent) { }
    public record TaxExemption(long id, String subject, String kind, String note) { }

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
                EconomyOperationResult result = ledger.transferInTransaction(connection,
                        EconomyAccounts.treasury(), targetAccount, currency, amount, op,
                        "treasury payout by " + actor + ": " + reason);
                if (result == EconomyOperationResult.APPLIED && budgetId > 0) {
                    Budget budget;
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
                    BigDecimal spent = budget.spent().add(normalized);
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
                    while (rows.next()) {
                        try { total = total.add(decimal(rows.getString(1))); }
                        catch (NumberFormatException corrupt) {
                            plugin.getLogger().warning("Skipping corrupt treasury ledger amount while calculating collection totals.");
                        }
                    }
                }
            }
            return total;
        });
    }

    public CompletableFuture<Subsidy> createSubsidy(String name, String targetType, String targetId,
                                                         String currency, BigDecimal amount,
                                                         int intervalMinutes, long budgetId) {
        String normalizedName = safeText(name, 48);
        String type = targetType == null ? "" : targetType.trim().toUpperCase(Locale.ROOT);
        String destination = targetId == null ? "" : targetId.trim();
        if (normalizedName.isBlank() || !List.of("PLAYER", "COMPANY").contains(type)
                || destination.isBlank() || destination.length() > 64
                || intervalMinutes < 60 || intervalMinutes > 43_200 || budgetId < 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid treasury subsidy configuration."));
        }
        if ("PLAYER".equals(type)) {
            try { destination = UUID.fromString(destination).toString(); }
            catch (IllegalArgumentException invalid) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Player subsidy target must be a UUID."));
            }
        } else if (!destination.matches("[A-Za-z0-9._:-]{1,64}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company subsidy target."));
        }
        final String target = destination;
        final BigDecimal normalizedAmount;
        try { normalizedAmount = normalize(currency, amount); }
        catch (RuntimeException invalid) { return CompletableFuture.failedFuture(invalid); }
        if (normalizedAmount.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Subsidy amount exceeds the allowed maximum."));
        }
        return plugin.database().transaction(connection -> {
            if (budgetId > 0) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT currency,allocated,spent FROM sourcecore_economy_treasury_budgets WHERE id=?")) {
                    query.setLong(1, budgetId);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) throw new IllegalArgumentException("Subsidy budget not found.");
                        if (!currency.equals(row.getString(1))) throw new IllegalArgumentException("Subsidy budget currency mismatch.");
                        BigDecimal remaining = decimal(row.getString(2)).subtract(decimal(row.getString(3)));
                        if (remaining.compareTo(normalizedAmount) < 0) {
                            throw new IllegalArgumentException("Budget does not have enough remaining allocation for one subsidy cycle.");
                        }
                    }
                }
            }
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_subsidies(name,target_type,target_id,currency,amount,interval_min,last_paid,active,budget_id,next_attempt_at) "
                            + "VALUES(?,?,?,?,?,?,0,1,?,0)")) {
                insert.setString(1, normalizedName);
                insert.setString(2, type);
                insert.setString(3, target);
                insert.setString(4, currency);
                insert.setString(5, normalizedAmount.toPlainString());
                insert.setInt(6, intervalMinutes);
                insert.setLong(7, budgetId);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain subsidy ID.");
                return new Subsidy(row.getLong(1), normalizedName, type, target, currency,
                        normalizedAmount, intervalMinutes, 0L, true, budgetId, 0L, null);
            }
        });
    }

    public CompletableFuture<List<Subsidy>> subsidies() {
        return plugin.database().supply(connection -> {
            List<Subsidy> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,target_type,target_id,currency,amount,interval_min,last_paid,active,budget_id,next_attempt_at,last_error "
                            + "FROM sourcecore_economy_subsidies ORDER BY id DESC LIMIT 100");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try { result.add(mapSubsidy(rows)); }
                    catch (RuntimeException corrupt) {
                        plugin.getLogger().warning("Skipping corrupt treasury subsidy row " + rows.getLong(1) + ".");
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Boolean> setSubsidyActive(long id, boolean active) {
        if (id <= 0) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_subsidies SET active=?,next_attempt_at=0 WHERE id=?")) {
                update.setInt(1, active ? 1 : 0);
                update.setLong(2, id);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Integer> processDueSubsidies() {
        long now = System.currentTimeMillis();
        return plugin.database().supply(connection -> {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id FROM sourcecore_economy_subsidies WHERE active=1 AND next_attempt_at<=? "
                            + "AND (last_paid=0 OR last_paid<=?-(interval_min*60000)) ORDER BY last_paid ASC LIMIT 20")) {
                query.setLong(1, now);
                query.setLong(2, now);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) ids.add(rows.getLong(1));
                }
            }
            return ids;
        }).thenCompose(ids -> {
            CompletableFuture<Integer> processed = CompletableFuture.completedFuture(0);
            for (long id : ids) {
                processed = processed.thenCompose(count -> processSubsidy(id).handle((paid, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Treasury subsidy " + id + " could not be processed; it remains due for retry.", failure);
                        return count;
                    }
                    return Boolean.TRUE.equals(paid) ? count + 1 : count;
                }));
            }
            return processed;
        });
    }

    private CompletableFuture<Boolean> processSubsidy(long id) {
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            Subsidy subsidy;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,target_type,target_id,currency,amount,interval_min,last_paid,active,budget_id,next_attempt_at,last_error "
                            + "FROM sourcecore_economy_subsidies WHERE id=?")) {
                query.setLong(1, id);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    try {
                        subsidy = mapSubsidy(row);
                    } catch (RuntimeException corrupt) {
                        try (PreparedStatement quarantine = connection.prepareStatement(
                                "UPDATE sourcecore_economy_subsidies SET active=0,next_attempt_at=0,last_error=? WHERE id=?")) {
                            quarantine.setString(1, "Corrupt subsidy data; disabled for manual repair.");
                            quarantine.setLong(2, id);
                            quarantine.executeUpdate();
                        }
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Disabled corrupt treasury subsidy " + id + "; source data is preserved.", corrupt);
                        return false;
                    }
                }
            }
            if (!subsidy.active() || subsidy.intervalMinutes() < 60 || subsidy.intervalMinutes() > 43_200
                    || subsidy.nextAttemptAt() > now
                    || subsidy.lastPaid() > 0 && subsidy.lastPaid() > now - subsidy.intervalMinutes() * 60_000L) return false;
            String targetAccount;
            try {
                targetAccount = switch (subsidy.targetType()) {
                    case "PLAYER" -> EconomyAccounts.player(subsidy.targetId());
                    case "COMPANY" -> EconomyAccounts.company(subsidy.targetId());
                    default -> throw new IllegalArgumentException("Unknown subsidy target type.");
                };
                normalize(subsidy.currency(), subsidy.amount());
            } catch (RuntimeException invalid) {
                deferSubsidy(connection, id, now, "Invalid target/currency/amount: " + safeText(invalid.getMessage(), 160));
                return false;
            }
            Budget budget = null;
            if (subsidy.budgetId() > 0) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,name,currency,allocated,spent,created FROM sourcecore_economy_treasury_budgets WHERE id=?")) {
                    query.setLong(1, subsidy.budgetId());
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) {
                            deferSubsidy(connection, id, now, "Configured treasury budget no longer exists.");
                            return false;
                        }
                        try {
                            budget = map(row);
                        } catch (RuntimeException corruptBudget) {
                            deferSubsidy(connection, id, now, "Configured treasury budget contains invalid data.");
                            return false;
                        }
                    }
                }
                if (!subsidy.currency().equals(budget.currency())
                        || budget.remaining().compareTo(subsidy.amount()) < 0) {
                    deferSubsidy(connection, id, now, "Treasury budget has insufficient remaining allocation.");
                    return false;
                }
            }
            long period = Math.max(0L, now / (subsidy.intervalMinutes() * 60_000L));
            String operationId = "treasury-subsidy:" + id + ":" + period;
            EconomyOperationResult result = ledger.transferInTransaction(connection, EconomyAccounts.treasury(),
                    targetAccount, subsidy.currency(), subsidy.amount(), operationId, "treasury subsidy " + subsidy.name());
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                deferSubsidy(connection, id, now, "Treasury balance is insufficient.");
                return false;
            }
            if (result == EconomyOperationResult.APPLIED && budget != null) {
                BigDecimal spent = budget.spent().add(subsidy.amount());
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_treasury_budgets SET spent=? WHERE id=?")) {
                    update.setString(1, spent.toPlainString());
                    update.setLong(2, budget.id());
                    if (update.executeUpdate() != 1) throw new SQLException("Could not update subsidy budget.");
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_subsidies SET last_paid=?,next_attempt_at=0,last_error=NULL WHERE id=?")) {
                update.setLong(1, now);
                update.setLong(2, id);
                update.executeUpdate();
            }
            return result == EconomyOperationResult.APPLIED;
        }).thenApply(paid -> {
            if (paid && plugin.audit() != null) plugin.audit().record(null, "SourceCore",
                    "treasury.subsidy", Long.toString(id), "SUCCESS", "recurring subsidy processed");
            return paid;
        });
    }

    private static void deferSubsidy(java.sql.Connection connection, long id, long now, String error) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_economy_subsidies SET next_attempt_at=?,last_error=? WHERE id=?")) {
            update.setLong(1, now + 3_600_000L);
            update.setString(2, safeText(error, 200));
            update.setLong(3, id);
            update.executeUpdate();
        }
    }

    private static Subsidy mapSubsidy(ResultSet row) throws SQLException {
        return new Subsidy(row.getLong(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), decimal(row.getString(6)), row.getInt(7), row.getLong(8),
                row.getInt(9) == 1, row.getLong(10), row.getLong(11), row.getString(12));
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

    public CompletableFuture<BigDecimal> computeTax(String kind, String currency, BigDecimal amount, UUID subject) {
        if (subject == null || amount == null || amount.signum() <= 0) return CompletableFuture.completedFuture(BigDecimal.ZERO);
        String normalizedKind = normalizeTaxKind(kind);
        if (currency == null || plugin.api().economy().currency(currency).isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown tax currency."));
        }
        return plugin.database().supply(connection -> computeTaxInTransaction(plugin, connection, normalizedKind, currency, amount, subject));
    }

    public CompletableFuture<List<TaxBracket>> taxBrackets(String kind, String currency) {
        String normalizedKind = normalizeTaxKind(kind);
        if (currency == null || (!"*".equals(currency) && plugin.api().economy().currency(currency).isEmpty())) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown tax currency."));
        }
        return plugin.database().supply(connection -> {
            List<TaxBracket> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,kind,currency,min_amount,rate FROM sourcecore_economy_tax_brackets "
                            + "WHERE kind=? AND currency IN (?, '*') ORDER BY id")) {
                query.setString(1, normalizedKind);
                query.setString(2, currency);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(new TaxBracket(rows.getLong(1), rows.getString(2), rows.getString(3),
                            decimal(rows.getString(4)), decimal(rows.getString(5))));
                }
            }
            result.sort(java.util.Comparator.comparing(TaxBracket::minimum));
            return List.copyOf(result);
        });
    }

    public CompletableFuture<TaxBracket> createTaxBracket(String kind, String currency, BigDecimal minimum,
                                                           BigDecimal ratePercent) {
        String normalizedKind = normalizeTaxKind(kind);
        if (currency == null || (!"*".equals(currency) && plugin.api().economy().currency(currency).isEmpty())
                || minimum == null || minimum.signum() < 0 || ratePercent == null
                || ratePercent.signum() < 0 || ratePercent.compareTo(BigDecimal.valueOf(100)) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid progressive tax bracket."));
        }
        BigDecimal min = minimum.stripTrailingZeros();
        BigDecimal rate = ratePercent.stripTrailingZeros();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement duplicate = connection.prepareStatement(
                    "SELECT min_amount FROM sourcecore_economy_tax_brackets WHERE kind=? AND currency=?")) {
                duplicate.setString(1, normalizedKind);
                duplicate.setString(2, currency);
                try (ResultSet rows = duplicate.executeQuery()) {
                    while (rows.next()) {
                        if (decimal(rows.getString(1)).compareTo(min) == 0) {
                            throw new IllegalArgumentException("A bracket already exists at this threshold.");
                        }
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_tax_brackets(kind,currency,min_amount,rate) VALUES(?,?,?,?)")) {
                insert.setString(1, normalizedKind);
                insert.setString(2, currency);
                insert.setString(3, min.toPlainString());
                insert.setString(4, rate.toPlainString());
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain tax bracket ID.");
                return new TaxBracket(row.getLong(1), normalizedKind, currency, min, rate);
            }
        });
    }

    public CompletableFuture<Boolean> deleteTaxBracket(long id) {
        if (id <= 0) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_tax_brackets WHERE id=?")) {
                delete.setLong(1, id);
                return delete.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<TaxExemption> createTaxExemption(String subject, String kind, String note) {
        String normalizedSubject = subject == null ? "" : subject.trim();
        String normalizedKind = "*".equals(kind) ? "*" : normalizeTaxKind(kind);
        String normalizedNote = safeText(note, 200);
        if (!"*".equals(normalizedSubject)) {
            try { normalizedSubject = UUID.fromString(normalizedSubject).toString(); }
            catch (IllegalArgumentException invalid) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Exemption subject must be a player UUID or *."));
            }
        }
        if (normalizedNote.isBlank()) normalizedNote = "staff exemption";
        final String subjectKey = normalizedSubject;
        final String kindKey = normalizedKind;
        final String noteValue = normalizedNote;
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_tax_exemptions(subject,kind,note) VALUES(?,?,?)")) {
                insert.setString(1, subjectKey);
                insert.setString(2, kindKey);
                insert.setString(3, noteValue);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain tax exemption ID.");
                return new TaxExemption(row.getLong(1), subjectKey, kindKey, noteValue);
            }
        });
    }

    public CompletableFuture<List<TaxExemption>> taxExemptions() {
        return plugin.database().supply(connection -> {
            List<TaxExemption> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,subject,kind,note FROM sourcecore_economy_tax_exemptions ORDER BY id DESC LIMIT 200");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(new TaxExemption(rows.getLong(1), rows.getString(2),
                        rows.getString(3), rows.getString(4)));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Boolean> deleteTaxExemption(long id) {
        if (id <= 0) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_tax_exemptions WHERE id=?")) {
                delete.setLong(1, id);
                return delete.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Integer> processWealthTax(String currency, BigDecimal minimumBalance,
                                                        int intervalHours, int batchSize) {
        if (currency == null || plugin.api().economy().currency(currency).isEmpty() || minimumBalance == null
                || minimumBalance.signum() < 0 || intervalHours < 1 || intervalHours > 720) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid wealth tax settings."));
        }
        int limit = Math.max(1, Math.min(500, batchSize));
        long now = System.currentTimeMillis();
        long interval = intervalHours * 3_600_000L;
        return plugin.database().supply(connection -> {
            List<UUID> due = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT substr(a.account_id,8) FROM sourcecore_economy_accounts a "
                            + "LEFT JOIN sourcecore_economy_wealth_tax_runs r "
                            + "ON r.player_uuid=substr(a.account_id,8) AND r.currency_id=a.currency_id "
                            + "WHERE a.currency_id=? AND a.account_id LIKE 'player:%' "
                            + "AND (r.last_assessed IS NULL OR r.last_assessed<=?) "
                            + "ORDER BY a.account_id LIMIT ?")) {
                query.setString(1, currency);
                query.setLong(2, now - interval);
                query.setInt(3, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        try { due.add(UUID.fromString(rows.getString(1))); }
                        catch (IllegalArgumentException invalid) {
                            plugin.getLogger().warning("Skipping economy player account with invalid UUID during wealth tax.");
                        }
                    }
                }
            }
            return due;
        }).thenCompose(due -> {
            CompletableFuture<Integer> assessed = CompletableFuture.completedFuture(0);
            for (UUID player : due) {
                assessed = assessed.thenCompose(count -> assessWealthTax(player, currency, minimumBalance, interval)
                        .handle((charged, failure) -> {
                            if (failure != null) {
                                plugin.getLogger().log(java.util.logging.Level.WARNING,
                                        "Wealth tax assessment failed for " + player + ".", failure);
                                return count;
                            }
                            return Boolean.TRUE.equals(charged) ? count + 1 : count;
                        }));
            }
            return assessed;
        });
    }

    private CompletableFuture<Boolean> assessWealthTax(UUID player, String currency,
                                                        BigDecimal minimumBalance, long intervalMillis) {
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            long lastAssessed = 0L;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT last_assessed FROM sourcecore_economy_wealth_tax_runs WHERE player_uuid=? AND currency_id=?")) {
                query.setString(1, player.toString());
                query.setString(2, currency);
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) lastAssessed = row.getLong(1);
                }
            }
            if (lastAssessed > now - intervalMillis) return false;
            BigDecimal balance;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT balance FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
                query.setString(1, EconomyAccounts.player(player));
                query.setString(2, currency);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    balance = decimal(row.getString(1));
                }
            }
            BigDecimal tax = BigDecimal.ZERO;
            if (balance.compareTo(minimumBalance) >= 0) {
                tax = computeTaxInTransaction(plugin, connection, "WEALTH", currency, balance, player);
            }
            if (tax.signum() > 0) {
                String operationId = "wealth-tax:" + player + ":" + currency + ":" + now;
                EconomyOperationResult result = ledger.transferInTransaction(connection, EconomyAccounts.player(player),
                        EconomyAccounts.treasury(), currency, tax, operationId, "periodic progressive wealth tax");
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) return false;
            }
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_wealth_tax_runs(player_uuid,currency_id,last_assessed,assessed_balance,tax_amount,operation_id) "
                            + "VALUES(?,?,?,?,?,?) ON CONFLICT(player_uuid,currency_id) DO UPDATE SET "
                            + "last_assessed=excluded.last_assessed,assessed_balance=excluded.assessed_balance,"
                            + "tax_amount=excluded.tax_amount,operation_id=excluded.operation_id")) {
                upsert.setString(1, player.toString());
                upsert.setString(2, currency);
                upsert.setLong(3, now);
                upsert.setString(4, balance.toPlainString());
                upsert.setString(5, tax.toPlainString());
                upsert.setString(6, tax.signum() > 0 ? "wealth-tax:" + player + ":" + currency + ":" + now : null);
                upsert.executeUpdate();
            }
            if (tax.signum() > 0 && plugin.audit() != null) plugin.audit().record(null, "SourceCore",
                    "treasury.wealth-tax", player.toString(), "SUCCESS", tax.toPlainString() + " " + currency);
            return tax.signum() > 0;
        });
    }

    static boolean isTaxExemptInTransaction(java.sql.Connection connection, String kind, UUID subject)
            throws SQLException {
        if (subject == null) return false;
        try (PreparedStatement exemption = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_economy_tax_exemptions WHERE subject IN (?, '*') AND kind IN (?, '*') LIMIT 1")) {
            exemption.setString(1, subject.toString());
            exemption.setString(2, kind);
            try (ResultSet row = exemption.executeQuery()) {
                return row.next();
            }
        }
    }

    static BigDecimal computeTaxInTransaction(SourceCorePlugin plugin, java.sql.Connection connection,
                                              String kind, String currency, BigDecimal amount, UUID subject) throws SQLException {
        if (subject == null || amount.signum() <= 0) return BigDecimal.ZERO;
        if (isTaxExemptInTransaction(connection, kind, subject)) return BigDecimal.ZERO;
        Map<BigDecimal, TaxBracket> byThreshold = new java.util.TreeMap<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,kind,currency,min_amount,rate FROM sourcecore_economy_tax_brackets "
                        + "WHERE kind=? AND currency IN (?, '*')")) {
            query.setString(1, kind);
            query.setString(2, currency);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    BigDecimal minimum = decimal(rows.getString(4));
                    BigDecimal rate = decimal(rows.getString(5));
                    if (minimum.signum() < 0 || rate.signum() < 0 || rate.compareTo(BigDecimal.valueOf(100)) > 0) {
                        throw new IllegalArgumentException("Invalid progressive tax bracket.");
                    }
                    TaxBracket bracket = new TaxBracket(rows.getLong(1), rows.getString(2), rows.getString(3), minimum, rate);
                    TaxBracket existing = byThreshold.get(minimum);
                    if (existing == null || currency.equals(bracket.currency())) byThreshold.put(minimum, bracket);
                }
            }
        }
        List<TaxBracket> brackets = new ArrayList<>(byThreshold.values());
        BigDecimal tax = BigDecimal.ZERO;
        for (int i = 0; i < brackets.size(); i++) {
            BigDecimal lower = brackets.get(i).minimum();
            if (amount.compareTo(lower) <= 0) break;
            BigDecimal upper = i + 1 < brackets.size() ? brackets.get(i + 1).minimum() : amount;
            BigDecimal slice = amount.min(upper).subtract(lower);
            if (slice.signum() > 0) tax = tax.add(slice.multiply(brackets.get(i).ratePercent())
                    .divide(BigDecimal.valueOf(100), 12, java.math.RoundingMode.HALF_UP));
        }
        CurrencyInfo info = plugin.api().economy().currency(currency).orElseThrow();
        return tax.setScale(info.decimals(), java.math.RoundingMode.HALF_UP);
    }

    private static String normalizeTaxKind(String kind) {
        String normalized = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        if (!List.of("SALES", "INCOME", "TRANSFER", "WEALTH").contains(normalized)) {
            throw new IllegalArgumentException("Unknown tax kind.");
        }
        return normalized;
    }

    public CompletableFuture<List<Project>> projects() {
        return plugin.database().supply(connection -> {
            List<Project> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,description,currency,cost,payee_type,payee_id,creator,created,voting_ends,status,yes_votes,no_votes "
                            + "FROM sourcecore_economy_treasury_projects "
                            + "ORDER BY CASE status WHEN 'VOTING' THEN 0 WHEN 'APPROVED' THEN 1 ELSE 2 END,id DESC LIMIT 100");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try { result.add(mapProject(rows)); }
                    catch (RuntimeException corrupt) {
                        plugin.getLogger().warning("Skipping corrupt treasury project row " + rows.getLong(1) + ".");
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Project> createProject(UUID creator, String creatorName, boolean admin,
                                                     String name, String description, String currency,
                                                     BigDecimal cost, String payeeName, int votingHours,
                                                     int maxOpenProposals) {
        if (creator == null || creatorName == null || creatorName.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Project creator is required."));
        }
        String normalizedName = safeText(name, 48);
        String normalizedDescription = safeText(description, 300);
        if (normalizedName.isBlank() || normalizedDescription.isBlank()
                || votingHours < 1 || votingHours > 720 || maxOpenProposals < 1 || maxOpenProposals > 20) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid treasury project details."));
        }
        BigDecimal normalizedCost;
        try { normalizedCost = normalize(currency, cost); }
        catch (RuntimeException invalid) { return CompletableFuture.failedFuture(invalid); }
        if (normalizedCost.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Project cost exceeds the allowed maximum."));
        }
        CompletableFuture<UUID> payeeFuture;
        if (admin && payeeName != null && !payeeName.isBlank()) {
            payeeFuture = plugin.api().economy().player(payeeName).thenCompose(player -> player
                    .map(value -> CompletableFuture.completedFuture(value.uuid()))
                    .orElseGet(() -> CompletableFuture.failedFuture(
                            new IllegalArgumentException("Project payee has not joined this server."))));
        } else {
            payeeFuture = CompletableFuture.completedFuture(creator);
        }
        return payeeFuture.thenCompose(payee -> plugin.database().transaction(connection -> {
            if (!admin) {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_economy_treasury_projects WHERE creator=? AND status='VOTING'")) {
                    count.setString(1, creator.toString());
                    try (ResultSet row = count.executeQuery()) {
                        if (row.next() && row.getInt(1) >= maxOpenProposals) {
                            throw new IllegalArgumentException("You have reached the open treasury proposal limit.");
                        }
                    }
                }
            }
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_treasury_projects(name,description,currency,cost,payee_type,payee_id,creator,created,voting_ends,status,yes_votes,no_votes) "
                            + "VALUES(?,?,?,?, 'PLAYER',?,?,?,?, 'VOTING',0,0)")) {
                insert.setString(1, normalizedName);
                insert.setString(2, normalizedDescription);
                insert.setString(3, currency);
                insert.setString(4, normalizedCost.toPlainString());
                insert.setString(5, payee.toString());
                insert.setString(6, creator.toString());
                insert.setLong(7, now);
                insert.setLong(8, now + votingHours * 3_600_000L);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain treasury project ID.");
                return new Project(row.getLong(1), normalizedName, normalizedDescription, currency,
                        normalizedCost, "PLAYER", payee.toString(), creator.toString(), now,
                        now + votingHours * 3_600_000L, "VOTING", 0, 0);
            }
        }));
    }

    public CompletableFuture<Boolean> voteProject(UUID voter, long projectId, boolean yes) {
        if (voter == null || projectId <= 0) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT status,voting_ends FROM sourcecore_economy_treasury_projects WHERE id=?")) {
                query.setLong(1, projectId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next() || !"VOTING".equals(row.getString(1))
                            || row.getLong(2) <= System.currentTimeMillis()) return false;
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_treasury_votes(project_id,voter,vote,ts) VALUES(?,?,?,?) "
                            + "ON CONFLICT(project_id,voter) DO UPDATE SET vote=excluded.vote,ts=excluded.ts")) {
                insert.setLong(1, projectId);
                insert.setString(2, voter.toString());
                insert.setInt(3, yes ? 1 : 0);
                insert.setLong(4, System.currentTimeMillis());
                insert.executeUpdate();
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_treasury_projects SET "
                            + "yes_votes=(SELECT COUNT(*) FROM sourcecore_economy_treasury_votes WHERE project_id=? AND vote=1),"
                            + "no_votes=(SELECT COUNT(*) FROM sourcecore_economy_treasury_votes WHERE project_id=? AND vote=0) "
                            + "WHERE id=?")) {
                update.setLong(1, projectId);
                update.setLong(2, projectId);
                update.setLong(3, projectId);
                update.executeUpdate();
            }
            return true;
        });
    }

    public CompletableFuture<Boolean> decideProject(long projectId, boolean approve, UUID actor, String actorName) {
        if (projectId <= 0 || actorName == null || actorName.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid project decision."));
        }
        return plugin.database().transaction(connection -> {
            Project project;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,description,currency,cost,payee_type,payee_id,creator,created,voting_ends,status,yes_votes,no_votes "
                            + "FROM sourcecore_economy_treasury_projects WHERE id=?")) {
                query.setLong(1, projectId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    project = mapProject(row);
                }
            }
            if (List.of("FUNDED", "REJECTED").contains(project.status())) return false;
            if (!approve) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_treasury_projects SET status='REJECTED' WHERE id=?")) {
                    update.setLong(1, projectId);
                    update.executeUpdate();
                }
            } else {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_treasury_projects SET status='APPROVED' WHERE id=?")) {
                    update.setLong(1, projectId);
                    update.executeUpdate();
                }
                fundProject(connection, project);
            }
            if (plugin.audit() != null) plugin.audit().record(actor, actorName,
                    approve ? "treasury.project.approve" : "treasury.project.reject",
                    Long.toString(projectId), "SUCCESS", project.name());
            return true;
        });
    }

    public CompletableFuture<Integer> processDueProjects(int minimumVotes) {
        int requiredVotes = Math.max(1, Math.min(100_000, minimumVotes));
        long now = System.currentTimeMillis();
        return plugin.database().supply(connection -> {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id FROM sourcecore_economy_treasury_projects WHERE status='APPROVED' "
                            + "OR (status='VOTING' AND voting_ends<=?) ORDER BY voting_ends,id LIMIT 20")) {
                query.setLong(1, now);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) ids.add(rows.getLong(1));
                }
            }
            return ids;
        }).thenCompose(ids -> {
            CompletableFuture<Integer> processed = CompletableFuture.completedFuture(0);
            for (long id : ids) {
                processed = processed.thenCompose(count -> resolveProject(id, requiredVotes).handle((changed, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Treasury project " + id + " resolution failed; it remains recoverable.", failure);
                        return count;
                    }
                    return Boolean.TRUE.equals(changed) ? count + 1 : count;
                }));
            }
            return processed;
        });
    }

    private CompletableFuture<Boolean> resolveProject(long id, int minimumVotes) {
        return plugin.database().transaction(connection -> {
            Project project;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,description,currency,cost,payee_type,payee_id,creator,created,voting_ends,status,yes_votes,no_votes "
                            + "FROM sourcecore_economy_treasury_projects WHERE id=?")) {
                query.setLong(1, id);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    try {
                        project = mapProject(row);
                    } catch (RuntimeException corrupt) {
                        try (PreparedStatement quarantine = connection.prepareStatement(
                                "UPDATE sourcecore_economy_treasury_projects SET status='MANUAL_REVIEW' WHERE id=?")) {
                            quarantine.setLong(1, id);
                            quarantine.executeUpdate();
                        }
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Treasury project " + id + " contains corrupt data; preserved for manual review.", corrupt);
                        return false;
                    }
                }
            }
            if ("FUNDED".equals(project.status()) || "REJECTED".equals(project.status())
                    || "MANUAL_REVIEW".equals(project.status())) return false;
            if ("VOTING".equals(project.status())) {
                if (project.votingEnds() > System.currentTimeMillis()) return false;
                int yes = 0, no = 0;
                try (PreparedStatement tally = connection.prepareStatement(
                        "SELECT COALESCE(SUM(CASE WHEN vote=1 THEN 1 ELSE 0 END),0),"
                                + "COALESCE(SUM(CASE WHEN vote=0 THEN 1 ELSE 0 END),0) "
                                + "FROM sourcecore_economy_treasury_votes WHERE project_id=?")) {
                    tally.setLong(1, id);
                    try (ResultSet row = tally.executeQuery()) {
                        if (row.next()) { yes = row.getInt(1); no = row.getInt(2); }
                    }
                }
                if (yes <= no || yes + no < minimumVotes) {
                    try (PreparedStatement reject = connection.prepareStatement(
                            "UPDATE sourcecore_economy_treasury_projects SET status='REJECTED',yes_votes=?,no_votes=? WHERE id=?")) {
                        reject.setInt(1, yes); reject.setInt(2, no); reject.setLong(3, id);
                        reject.executeUpdate();
                    }
                    return true;
                }
                try (PreparedStatement approve = connection.prepareStatement(
                        "UPDATE sourcecore_economy_treasury_projects SET status='APPROVED',yes_votes=?,no_votes=? WHERE id=?")) {
                    approve.setInt(1, yes); approve.setInt(2, no); approve.setLong(3, id);
                    approve.executeUpdate();
                }
            }
            return fundProject(connection, project);
        });
    }

    private boolean fundProject(java.sql.Connection connection, Project project) throws SQLException {
        String target;
        try {
            target = switch (project.payeeType()) {
                case "PLAYER" -> EconomyAccounts.player(project.payeeId());
                case "COMPANY" -> EconomyAccounts.company(project.payeeId());
                default -> throw new IllegalArgumentException("Unknown project payee type.");
            };
        } catch (RuntimeException invalid) {
            try (PreparedStatement review = connection.prepareStatement(
                    "UPDATE sourcecore_economy_treasury_projects SET status='MANUAL_REVIEW' WHERE id=?")) {
                review.setLong(1, project.id());
                review.executeUpdate();
            }
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Treasury project " + project.id() + " has an invalid payee; preserved for manual review.", invalid);
            return false;
        }
        EconomyOperationResult result;
        try {
            result = ledger.transferInTransaction(connection, EconomyAccounts.treasury(),
                    target, project.currency(), project.cost(), "treasury-project:" + project.id(),
                    "treasury project: " + project.name());
        } catch (RuntimeException invalidTransfer) {
            try (PreparedStatement review = connection.prepareStatement(
                    "UPDATE sourcecore_economy_treasury_projects SET status='MANUAL_REVIEW' WHERE id=?")) {
                review.setLong(1, project.id());
                review.executeUpdate();
            }
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Treasury project " + project.id() + " has invalid currency/cost data; preserved for manual review.", invalidTransfer);
            return false;
        }
        if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
            return false;
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_economy_treasury_projects SET status='FUNDED' WHERE id=?")) {
            update.setLong(1, project.id());
            update.executeUpdate();
        }
        if (plugin.audit() != null) plugin.audit().record(null, "SourceCore",
                "treasury.project.funded", Long.toString(project.id()), "SUCCESS", project.name());
        return true;
    }

    private static Project mapProject(ResultSet row) throws SQLException {
        return new Project(row.getLong(1), row.getString(2), row.getString(3), row.getString(4),
                decimal(row.getString(5)), row.getString(6), row.getString(7), row.getString(8),
                row.getLong(9), row.getLong(10), row.getString(11), row.getInt(12), row.getInt(13));
    }

    public CompletableFuture<Reward> createReward(String name, String triggerType, String triggerKey,
                                                       String currency, BigDecimal amount, String source,
                                                       int cooldownSeconds) {
        String normalizedName = safeText(name, 48);
        String type = triggerType == null ? "" : triggerType.trim().toUpperCase(Locale.ROOT);
        String key = triggerKey == null ? "*" : triggerKey.trim().toUpperCase(Locale.ROOT);
        String origin = safeText(source, 100);
        if (normalizedName.isBlank() || !List.of("JOIN", "BLOCK_BREAK", "MOB_KILL").contains(type)
                || key.isBlank() || key.length() > 64 || !key.matches("[A-Z0-9_*:-]{1,64}")
                || cooldownSeconds < 60 || cooldownSeconds > 2_592_000) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid treasury reward configuration."));
        }
        final BigDecimal normalizedAmount;
        try { normalizedAmount = normalize(currency, amount); }
        catch (RuntimeException invalid) { return CompletableFuture.failedFuture(invalid); }
        if (normalizedAmount.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Reward amount exceeds the allowed maximum."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_rewards(name,trigger_type,trigger_key,currency,amount,source,cooldown_sec,active) "
                            + "VALUES(?,?,?,?,?,?,?,1)")) {
                insert.setString(1, normalizedName);
                insert.setString(2, type);
                insert.setString(3, key);
                insert.setString(4, currency);
                insert.setString(5, normalizedAmount.toPlainString());
                insert.setString(6, origin);
                insert.setInt(7, cooldownSeconds);
                insert.executeUpdate();
            }
            try (Statement query = connection.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                if (!row.next()) throw new SQLException("Could not obtain reward ID.");
                return new Reward(row.getLong(1), normalizedName, type, key, currency,
                        normalizedAmount, origin, cooldownSeconds, true);
            }
        }).thenApply(reward -> {
            refreshRewards();
            return reward;
        });
    }

    public CompletableFuture<List<Reward>> rewards() {
        return plugin.database().supply(connection -> {
            List<Reward> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,trigger_type,trigger_key,currency,amount,source,cooldown_sec,active "
                            + "FROM sourcecore_economy_rewards ORDER BY id DESC LIMIT 100");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try { result.add(mapReward(rows)); }
                    catch (RuntimeException corrupt) {
                        plugin.getLogger().warning("Skipping corrupt treasury reward row " + rows.getLong(1) + ".");
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Boolean> setRewardActive(long id, boolean active) {
        if (id <= 0) return CompletableFuture.completedFuture(false);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_rewards SET active=? WHERE id=?")) {
                update.setInt(1, active ? 1 : 0);
                update.setLong(2, id);
                return update.executeUpdate() == 1;
            }
        }).thenApply(changed -> {
            if (changed) refreshRewards();
            return changed;
        });
    }

    public synchronized CompletableFuture<Void> refreshRewards() {
        if (!rewardRefreshInFlight.compareAndSet(false, true)) return rewardRefreshFuture;
        CompletableFuture<Void> refresh = plugin.database().supply(connection -> {
            Map<String, List<Reward>> grouped = new java.util.HashMap<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,trigger_type,trigger_key,currency,amount,source,cooldown_sec,active "
                            + "FROM sourcecore_economy_rewards WHERE active=1 ORDER BY id LIMIT 500");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        Reward reward = mapReward(rows);
                        if (plugin.api().economy().currency(reward.currency()).isEmpty()) {
                            plugin.getLogger().warning("Skipping treasury reward " + reward.id()
                                    + " because its currency is not registered.");
                            continue;
                        }
                        grouped.computeIfAbsent(reward.triggerType(), ignored -> new ArrayList<>()).add(reward);
                    } catch (RuntimeException corrupt) {
                        plugin.getLogger().warning("Skipping corrupt automatic treasury reward row.");
                    }
                }
            }
            Map<String, List<Reward>> immutable = new java.util.HashMap<>();
            grouped.forEach((key, values) -> immutable.put(key, List.copyOf(values)));
            return Map.copyOf(immutable);
        }).thenAccept(next -> {
            rewardCache = next;
            rewardCacheUpdatedAt = System.currentTimeMillis();
        });
        rewardRefreshFuture = refresh.whenComplete((ignored, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Treasury reward cache refresh failed.", failure);
                rewardCacheUpdatedAt = System.currentTimeMillis();
            }
            rewardRefreshInFlight.set(false);
        });
        return rewardRefreshFuture;
    }

    public CompletableFuture<Integer> triggerRewards(UUID player, String triggerType, String triggerKey) {
        if (player == null) return CompletableFuture.completedFuture(0);
        CompletableFuture<Void> ready = System.currentTimeMillis() - rewardCacheUpdatedAt > 30_000L
                ? refreshRewards() : CompletableFuture.completedFuture(null);
        String type = triggerType == null ? "" : triggerType.toUpperCase(Locale.ROOT);
        String key = triggerKey == null ? "*" : triggerKey.toUpperCase(Locale.ROOT);
        return ready.thenCompose(ignored -> {
            List<Reward> matching = rewardCache.getOrDefault(type, List.of()).stream()
                    .filter(reward -> "*".equals(reward.triggerKey()) || reward.triggerKey().equals(key))
                    .limit(50).toList();
            CompletableFuture<Integer> processed = CompletableFuture.completedFuture(0);
            for (Reward reward : matching) {
                processed = processed.thenCompose(count -> processReward(reward, player).handle((paid, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(java.util.logging.Level.WARNING,
                                "Treasury reward " + reward.id() + " could not be processed.", failure);
                        return count;
                    }
                    return Boolean.TRUE.equals(paid) ? count + 1 : count;
                }));
            }
            return processed;
        });
    }

    private CompletableFuture<Boolean> processReward(Reward cachedReward, UUID player) {
        long id = cachedReward.id();
        String inFlightKey = id + ":" + player;
        if (!rewardOperationsInFlight.add(inFlightKey)) return CompletableFuture.completedFuture(false);
        long now = System.currentTimeMillis();
        long cooldownMillis = Math.max(60, cachedReward.cooldownSeconds()) * 1000L;
        Long cachedLast = rewardCooldownCache.get(inFlightKey);
        if (cachedLast != null && cachedLast > now - cooldownMillis) {
            rewardOperationsInFlight.remove(inFlightKey);
            return CompletableFuture.completedFuture(false);
        }
        return plugin.database().transaction(connection -> {
            Reward reward;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,trigger_type,trigger_key,currency,amount,source,cooldown_sec,active "
                            + "FROM sourcecore_economy_rewards WHERE id=?")) {
                query.setLong(1, id);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return false;
                    reward = mapReward(row);
                }
            }
            if (!reward.active()) return false;
            if (cooldownMillis > 0) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT last FROM sourcecore_economy_reward_cooldowns WHERE reward_id=? AND player=?")) {
                    query.setLong(1, id);
                    query.setString(2, player.toString());
                    try (ResultSet row = query.executeQuery()) {
                        if (row.next() && row.getLong(1) > now - cooldownMillis) return false;
                    }
                }
            }
            String operationId = "treasury-reward:" + id + ":" + player + ":" + (now / cooldownMillis);
            EconomyOperationResult result = ledger.transferInTransaction(connection, EconomyAccounts.treasury(),
                    EconomyAccounts.player(player), reward.currency(), reward.amount(), operationId,
                    "treasury reward " + reward.name() + ": " + reward.source());
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) return false;
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_reward_cooldowns(reward_id,player,last) VALUES(?,?,?) "
                            + "ON CONFLICT(reward_id,player) DO UPDATE SET last=excluded.last")) {
                update.setLong(1, id);
                update.setString(2, player.toString());
                update.setLong(3, now);
                update.executeUpdate();
            }
            return result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED;
        }).thenApply(paid -> {
            if (paid) {
                rewardCooldownCache.put(inFlightKey, now);
                if (plugin.audit() != null) plugin.audit().record(null, "SourceCore",
                        "treasury.reward", Long.toString(id), "SUCCESS", "player=" + player);
            }
            return paid;
        }).whenComplete((ignored, failure) -> rewardOperationsInFlight.remove(inFlightKey));
    }

    private static Reward mapReward(ResultSet row) throws SQLException {
        return new Reward(row.getLong(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), decimal(row.getString(6)), row.getString(7), row.getInt(8), row.getInt(9) == 1);
    }

    private static BigDecimal decimal(String raw) {
        return raw == null || raw.isBlank() ? BigDecimal.ZERO : new BigDecimal(raw);
    }

    private static Budget map(ResultSet row) throws SQLException {
        return new Budget(row.getLong(1), row.getString(2), row.getString(3),
                decimal(row.getString(4)), decimal(row.getString(5)), row.getLong(6));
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
