package dev.sourcecore.economy;

import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.EconomyService;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyTransaction;
import dev.sourcecore.api.SourceCoreApi.EconomyPayment;
import dev.sourcecore.api.SourceCoreApi.EconomyTopBalance;
import dev.sourcecore.api.SourceCoreApi.EconomyPlayer;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import dev.sourcecore.storage.Database;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.Comparator;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;

/** Durable exact-decimal ledger. All writes use SourceCore's serialized SQLite transaction executor. */
public final class EconomyLedger implements EconomyService {
    private static final String SYSTEM_ACCOUNT = "system:mint-burn";
    private final SourceCorePlugin plugin;
    private final Database database;
    private final EconomyCurrencyRegistry currencies;

    public EconomyLedger(SourceCorePlugin plugin, Database database, EconomyCurrencyRegistry currencies) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.database = java.util.Objects.requireNonNull(database, "database");
        this.currencies = java.util.Objects.requireNonNull(currencies, "currencies");
    }


    @Override
    public Collection<CurrencyInfo> currencies() {
        return currencies.all();
    }

    @Override
    public Optional<CurrencyInfo> currency(String currencyId) {
        return currencies.find(currencyId);
    }

    @Override
    public String defaultCurrency() {
        return currencies.defaultCurrency();
    }

    @Override
    public String format(String currencyId, BigDecimal amount) {
        CurrencyInfo currency = currencies.require(currencyId);
        if (amount == null) throw new IllegalArgumentException("Amount cannot be null.");
        return currency.symbol() + amount.setScale(currency.decimals(), RoundingMode.HALF_UP).toPlainString();
    }

    @Override
    public CompletableFuture<Optional<EconomyPlayer>> player(String rawName) {
        if (rawName == null || rawName.isBlank() || rawName.length() > 16) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String name = rawName.trim();
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return database.supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT uuid,name FROM player_data WHERE name_lower=? OR name=? COLLATE NOCASE "
                            + "ORDER BY last_seen DESC LIMIT 1")) {
                statement.setString(1, lower);
                statement.setString(2, name);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next()
                            ? Optional.of(new EconomyPlayer(UUID.fromString(result.getString(1)), result.getString(2)))
                            : Optional.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<Map<String, BigDecimal>> balances(UUID playerId) {
        if (playerId == null) throw new IllegalArgumentException("Player UUID cannot be null.");
        String account = EconomyAccounts.player(playerId);
        return database.supply(connection -> {
            Map<String, BigDecimal> result = new LinkedHashMap<>();
            for (CurrencyInfo currency : currencies.all()) {
                result.put(currency.id(), readBalance(connection, account, currency.id()));
            }
            return java.util.Collections.unmodifiableMap(result);
        });
    }

    @Override
    public CompletableFuture<Void> initializePlayer(UUID playerId) {
        if (playerId == null) throw new IllegalArgumentException("Player UUID cannot be null.");
        String account = EconomyAccounts.player(playerId);
        return database.transaction(connection -> {
            for (CurrencyInfo currency : currencies.all()) {
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
                    exists.setString(1, account);
                    exists.setString(2, currency.id());
                    try (ResultSet result = exists.executeQuery()) {
                        if (result.next()) continue;
                    }
                }
                BigDecimal start = currency.startBalance().setScale(currency.decimals(), RoundingMode.HALF_UP)
                        .stripTrailingZeros();
                if (start.signum() > 0) {
                    String operationId = "start:" + playerId + ":" + currency.id();
                    applyInTransaction(connection, SYSTEM_ACCOUNT, account, currency, start,
                            operationId, "player-start-balance", "START", BigDecimal.ZERO, BigDecimal.ZERO);
                } else {
                    writeBalance(connection, account, currency.id(), BigDecimal.ZERO);
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<BigDecimal> balance(String accountId, String currencyId) {
        String account = account(accountId);
        String currency = currencies.require(currencyId).id();
        return database.supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT balance FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
                statement.setString(1, account);
                statement.setString(2, currency);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? new BigDecimal(result.getString(1)) : BigDecimal.ZERO;
                }
            }
        });
    }

    @Override
    public CompletableFuture<EconomyOperationResult> transfer(String fromAccount, String toAccount,
            String currencyId, BigDecimal amount, String operationId, String reason) {
        String from = account(fromAccount);
        String to = account(toAccount);
        if (managedEscrowAccount(from) || managedEscrowAccount(to))
            throw new IllegalArgumentException("Escrow accounts can only be moved through settle/refund.");
        if (from.equals(to)) throw new IllegalArgumentException("Source and destination accounts must differ.");
        if (SYSTEM_ACCOUNT.equals(from) || SYSTEM_ACCOUNT.equals(to))
            throw new IllegalArgumentException("The system mint/burn account is not available to direct transfers.");
        return database.transaction(connection -> transferInTransaction(connection, from, to, currencyId,
                amount, operationId, reason));
    }

    /**
     * Economy-package transaction hook for domain services that must atomically combine a ledger
     * transfer with their own SQL state (for example, treasury budget spending).
     */
    EconomyOperationResult transferInTransaction(Connection connection, String rawFrom, String rawTo,
                                                   String currencyId, BigDecimal rawAmount,
                                                   String operationId, String rawReason) throws SQLException {
        String from = account(rawFrom);
        String to = account(rawTo);
        if (managedEscrowAccount(from) || managedEscrowAccount(to)
                || SYSTEM_ACCOUNT.equals(from) || SYSTEM_ACCOUNT.equals(to) || from.equals(to)) {
            throw new IllegalArgumentException("Invalid account transfer.");
        }
        CurrencyInfo currency = currencies.require(currencyId);
        if (!currency.transferable()) throw new IllegalArgumentException("Currency is not transferable.");
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        String op = operation(operationId);
        String safeReason = reason(rawReason);
        // A retry must replay the tax amount recorded by the original operation, even if brackets
        // or exemptions changed after the first successful commit.
        try (PreparedStatement existing = connection.prepareStatement(
                "SELECT from_account,to_account,currency_id,amount,reason,operation_type,fee,tax,legacy_id "
                        + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
            existing.setString(1, op);
            try (ResultSet row = existing.executeQuery()) {
                if (row.next()) {
                    BigDecimal recordedAmount = new BigDecimal(row.getString(4));
                    BigDecimal recordedTax = new BigDecimal(row.getString(8));
                    boolean incomeTaxTransfer = to.startsWith("player:") && !from.startsWith("player:");
                    BigDecimal recordedRequest = incomeTaxTransfer ? recordedAmount.add(recordedTax) : recordedAmount;
                    boolean same = from.equals(row.getString(1)) && to.equals(row.getString(2))
                            && currency.id().equals(row.getString(3))
                            && amount.compareTo(recordedRequest) == 0
                            && safeReason.equals(row.getString(5)) && "TRANSFER".equals(row.getString(6))
                            && BigDecimal.ZERO.compareTo(new BigDecimal(row.getString(7))) == 0
                            && row.getString(9) == null;
                    if (!same) throw new SQLException("Idempotency key reused for a different economy transfer.");
                    return EconomyOperationResult.ALREADY_APPLIED;
                }
            }
        }
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal creditedAmount = amount;
        if (from.startsWith("player:") && to.startsWith("player:")) {
            UUID subject;
            try { subject = UUID.fromString(from.substring("player:".length())); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid sender player account.", invalid); }
            tax = TreasuryService.computeTaxInTransaction(plugin, connection, "TRANSFER", currency.id(), amount, subject);
        } else if (to.startsWith("player:")) {
            UUID subject;
            try { subject = UUID.fromString(to.substring("player:".length())); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid recipient player account.", invalid); }
            tax = TreasuryService.computeTaxInTransaction(plugin, connection, "INCOME", currency.id(), amount, subject);
            creditedAmount = amount.subtract(tax).setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
        }
        return applyInTransaction(connection, from, to, currency, creditedAmount, op,
                safeReason, "TRANSFER", BigDecimal.ZERO, tax);
    }

    /**
     * Applies a domain-specific tax (for example SALES) in the same ledger transaction.
     * The caller owns the idempotency receipt for the domain operation.
     */
    EconomyOperationResult transferWithTaxInTransaction(Connection connection, String rawFrom, String rawTo,
                                                           String currencyId, BigDecimal rawAmount,
                                                           String operationId, String rawReason,
                                                           BigDecimal rawTax) throws SQLException {
        String from = account(rawFrom);
        String to = account(rawTo);
        if (managedEscrowAccount(from) || managedEscrowAccount(to)
                || SYSTEM_ACCOUNT.equals(from) || SYSTEM_ACCOUNT.equals(to) || from.equals(to)) {
            throw new IllegalArgumentException("Invalid account transfer.");
        }
        CurrencyInfo currency = currencies.require(currencyId);
        if (!currency.transferable()) throw new IllegalArgumentException("Currency is not transferable.");
        BigDecimal amount = rawAmount != null && rawAmount.signum() == 0
                ? BigDecimal.ZERO.setScale(currency.decimals())
                : EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        BigDecimal tax = rawTax == null || rawTax.signum() <= 0
                ? BigDecimal.ZERO : EconomyCurrencyRegistry.normalizeAmount(currency, rawTax);
        if (amount.signum() <= 0 && tax.signum() <= 0) {
            throw new IllegalArgumentException("A taxed transfer must move value or tax.");
        }
        return applyInTransaction(connection, from, to, currency, amount, operation(operationId),
                reason(rawReason), "TRANSFER", BigDecimal.ZERO, tax);
    }

    @Override
    public CompletableFuture<EconomyOperationResult> deposit(String accountId, String currencyId,
            BigDecimal amount, String operationId, String reason) {
        String target = account(accountId);
        if (SYSTEM_ACCOUNT.equals(target) || managedEscrowAccount(target))
            throw new IllegalArgumentException("Invalid deposit account.");
        CurrencyInfo currency = currencies.require(currencyId);
        BigDecimal gross = EconomyCurrencyRegistry.normalizeAmount(currency, amount);
        String op = operation(operationId);
        String safeReason = reason(reason);
        return database.transaction(connection -> {
            // Replay the original gross deposit without recalculating income tax after policy changes.
            try (PreparedStatement existing = connection.prepareStatement(
                    "SELECT from_account,to_account,currency_id,amount,reason,operation_type,fee,tax,legacy_id "
                            + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
                existing.setString(1, op);
                try (ResultSet row = existing.executeQuery()) {
                    if (row.next()) {
                        BigDecimal recordedGross = new BigDecimal(row.getString(4)).add(new BigDecimal(row.getString(8)));
                        boolean same = SYSTEM_ACCOUNT.equals(row.getString(1)) && target.equals(row.getString(2))
                                && currency.id().equals(row.getString(3)) && gross.compareTo(recordedGross) == 0
                                && safeReason.equals(row.getString(5)) && "DEPOSIT".equals(row.getString(6))
                                && BigDecimal.ZERO.compareTo(new BigDecimal(row.getString(7))) == 0
                                && row.getString(9) == null;
                        if (!same) throw new SQLException("Idempotency key reused for a different economy deposit.");
                        return EconomyOperationResult.ALREADY_APPLIED;
                    }
                }
            }
            BigDecimal tax = BigDecimal.ZERO;
            if (target.startsWith("player:")) {
                UUID subject;
                try { subject = UUID.fromString(target.substring("player:".length())); }
                catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid player deposit account.", invalid); }
                tax = TreasuryService.computeTaxInTransaction(plugin, connection, "INCOME", currency.id(), gross, subject);
            }
            BigDecimal net = gross.subtract(tax).setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
            return applyInTransaction(connection, SYSTEM_ACCOUNT, target, currency, net, op,
                    safeReason, "DEPOSIT", BigDecimal.ZERO, tax);
        });
    }

    @Override
    public CompletableFuture<EconomyOperationResult> withdraw(String accountId, String currencyId,
            BigDecimal amount, String operationId, String reason) {
        String source = account(accountId);
        if (SYSTEM_ACCOUNT.equals(source) || managedEscrowAccount(source))
            throw new IllegalArgumentException("Invalid withdrawal account.");
        return apply(source, SYSTEM_ACCOUNT, currencies.require(currencyId), amount,
                operation(operationId), reason(reason), "WITHDRAW");
    }

    @Override
    public CompletableFuture<List<EconomyTransaction>> history(String accountId, String currencyId,
            int requestedLimit, long beforeId) {
        String account = account(accountId);
        String currency = currencyId == null || currencyId.isBlank() ? null : currencyKey(currencyId);
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return database.supply(connection -> {
            StringBuilder sql = new StringBuilder(
                    "SELECT id,operation_id,from_account,to_account,currency_id,amount,reason,created_at,"
                            + "operation_type,fee,tax FROM sourcecore_economy_transactions "
                            + "WHERE (from_account=? OR to_account=?)");
            if (currency != null) sql.append(" AND currency_id=?");
            if (beforeId > 0) sql.append(" AND id<?");
            sql.append(" ORDER BY id DESC LIMIT ?");
            try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                int parameter = 1;
                statement.setString(parameter++, account);
                statement.setString(parameter++, account);
                if (currency != null) statement.setString(parameter++, currency);
                if (beforeId > 0) statement.setLong(parameter++, beforeId);
                statement.setInt(parameter, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<EconomyTransaction> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new EconomyTransaction(rows.getLong(1), rows.getString(2),
                                rows.getString(3), rows.getString(4), rows.getString(5),
                                new BigDecimal(rows.getString(6)), rows.getString(7), rows.getLong(8),
                                rows.getString(9), new BigDecimal(rows.getString(10)),
                                new BigDecimal(rows.getString(11))));
                    }
                    return List.copyOf(result);
                }
            }
        });
    }

    private CompletableFuture<EconomyOperationResult> apply(String from, String to, CurrencyInfo currencyInfo,
            BigDecimal rawAmount, String operationId, String reason, String operationType) {
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currencyInfo, rawAmount);
        return database.transaction(connection -> applyInTransaction(connection, from, to, currencyInfo,
                amount, operationId, reason, operationType, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Override
    public CompletableFuture<EconomyPayment> pay(String fromPlayerAccount, String toPlayerAccount,
            String currencyId, BigDecimal rawAmount, String operationId, String rawReason) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("EconomyService.pay must be called from the server thread to snapshot permissions safely.");
        }
        String from = account(fromPlayerAccount);
        String to = account(toPlayerAccount);
        if (!from.startsWith("player:") || !to.startsWith("player:") || from.equals(to)) {
            throw new IllegalArgumentException("Player payments require two different player accounts.");
        }
        UUID payerId;
        try {
            payerId = UUID.fromString(from.substring("player:".length()));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid payer account UUID.", invalid);
        }
        Player payer = Bukkit.getPlayer(payerId);
        UUID taxSubject = payer != null && payer.hasPermission("sourcecore.economy.tax.exempt") ? null : payerId;
        CurrencyInfo currency = currencies.require(currencyId);
        if (!currency.transferable()) throw new IllegalArgumentException("This currency is not transferable.");
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        if (amount.compareTo(plugin.economyMinTransfer()) < 0) {
            throw new IllegalArgumentException("Payment is below the configured minimum transfer.");
        }
        String opId = operation(operationId);
        String transactionReason = reason(rawReason);
        BigDecimal feePercent = plugin.economyTransferFeePercent();
        BigDecimal fee = amount.multiply(feePercent).divide(BigDecimal.valueOf(100),
                currency.decimals(), RoundingMode.HALF_UP).stripTrailingZeros();

        return database.transaction(connection -> {
            // A replay is resolved from the original journal entry before current tax/fee policy is read.
            try (PreparedStatement existing = connection.prepareStatement(
                    "SELECT from_account,to_account,currency_id,amount,reason,operation_type,fee,tax "
                            + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
                existing.setString(1, opId);
                try (ResultSet result = existing.executeQuery()) {
                    if (result.next()) {
                        boolean same = from.equals(result.getString(1)) && to.equals(result.getString(2))
                                && currency.id().equals(result.getString(3))
                                && amount.compareTo(new BigDecimal(result.getString(4))) == 0
                                && transactionReason.equals(result.getString(5))
                                && "PAY".equals(result.getString(6));
                        if (!same) throw new SQLException("Idempotency key reused for a different player payment.");
                        BigDecimal priorFee = new BigDecimal(result.getString(7));
                        BigDecimal priorTax = new BigDecimal(result.getString(8));
                        return new EconomyPayment(EconomyOperationResult.ALREADY_APPLIED, amount,
                                priorFee, priorTax, amount.add(priorFee).add(priorTax));
                    }
                }
            }

            BigDecimal tax = computeTransferTax(connection, currency, amount, taxSubject);
            BigDecimal cappedTax = tax.min(amount);
            BigDecimal cappedFee = fee.min(amount.subtract(cappedTax));
            EconomyOperationResult result = applyInTransaction(connection, from, to, currency, amount,
                    opId, transactionReason, "PAY", cappedFee, cappedTax);
            BigDecimal totalDebited = result == EconomyOperationResult.INSUFFICIENT_FUNDS
                    ? BigDecimal.ZERO : amount.add(cappedFee).add(cappedTax);
            return new EconomyPayment(result, amount, cappedFee, cappedTax, totalDebited);
        });
    }

    private BigDecimal computeTransferTax(java.sql.Connection connection, CurrencyInfo currency,
            BigDecimal amount, UUID subject) throws SQLException {
        if (subject == null || amount.signum() <= 0) return BigDecimal.ZERO;
        try (PreparedStatement exemption = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_economy_tax_exemptions "
                        + "WHERE subject IN (?, '*') AND kind IN ('TRANSFER', '*') LIMIT 1")) {
            exemption.setString(1, subject.toString());
            try (ResultSet result = exemption.executeQuery()) {
                if (result.next()) return BigDecimal.ZERO;
            }
        }

        record Bracket(BigDecimal minimum, BigDecimal rate) { }
        List<Bracket> brackets = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT min_amount,rate FROM sourcecore_economy_tax_brackets "
                        + "WHERE kind='TRANSFER' AND currency IN (?, '*')")) {
            statement.setString(1, currency.id());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    BigDecimal minimum = new BigDecimal(rows.getString(1));
                    BigDecimal rate = new BigDecimal(rows.getString(2));
                    if (minimum.signum() < 0 || rate.signum() < 0
                            || rate.compareTo(BigDecimal.valueOf(100)) > 0) {
                        throw new SQLException("Invalid persisted transfer tax bracket.");
                    }
                    brackets.add(new Bracket(minimum, rate));
                }
            }
        }
        brackets.sort(Comparator.comparing(Bracket::minimum));
        BigDecimal tax = BigDecimal.ZERO;
        for (int i = 0; i < brackets.size(); i++) {
            BigDecimal lower = brackets.get(i).minimum();
            if (amount.compareTo(lower) <= 0) break;
            BigDecimal upper = i + 1 < brackets.size() ? brackets.get(i + 1).minimum() : amount;
            if (upper.compareTo(lower) < 0) throw new SQLException("Transfer tax brackets are not ordered.");
            BigDecimal slice = amount.min(upper).subtract(lower);
            if (slice.signum() > 0) {
                tax = tax.add(slice.multiply(brackets.get(i).rate())
                        .divide(BigDecimal.valueOf(100), 12, RoundingMode.HALF_UP));
            }
        }
        return tax.setScale(currency.decimals(), RoundingMode.HALF_UP).stripTrailingZeros();
    }

    EconomyOperationResult transferWithin(java.sql.Connection connection, String fromAccount, String toAccount,
            String currencyId, BigDecimal rawAmount, String operationId, String reason, String operationType)
            throws SQLException {
        String from = account(fromAccount);
        String to = account(toAccount);
        if (from.equals(to)) throw new IllegalArgumentException("Source and destination accounts must differ.");
        CurrencyInfo currency = currencies.require(currencyId);
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        return applyInTransaction(connection, from, to, currency, amount, operation(operationId),
                reason(reason), operationType, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    private EconomyOperationResult applyInTransaction(java.sql.Connection connection, String from, String to,
            CurrencyInfo currencyInfo, BigDecimal amount, String operationId, String reason, String operationType,
            BigDecimal fee, BigDecimal tax) throws SQLException {
        String currency = currencyInfo.id();
        try (PreparedStatement existing = connection.prepareStatement(
                "SELECT from_account,to_account,currency_id,amount,reason,operation_type,fee,tax,legacy_id "
                        + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
            existing.setString(1, operationId);
            try (ResultSet result = existing.executeQuery()) {
                if (result.next()) {
                    boolean same = from.equals(result.getString(1)) && to.equals(result.getString(2))
                            && currency.equals(result.getString(3))
                            && amount.compareTo(new BigDecimal(result.getString(4))) == 0
                            && reason.equals(result.getString(5))
                            && operationType.equals(result.getString(6))
                            && fee.compareTo(new BigDecimal(result.getString(7))) == 0
                            && tax.compareTo(new BigDecimal(result.getString(8))) == 0
                            && result.getString(9) == null;
                    if (!same) throw new SQLException("Idempotency key reused for a different economy operation.");
                    return EconomyOperationResult.ALREADY_APPLIED;
                }
            }
        }

        BigDecimal totalFees = fee.add(tax);
        BigDecimal debit = amount.add(totalFees);
        if (!SYSTEM_ACCOUNT.equals(from)) {
            BigDecimal current = readBalance(connection, from, currency);
            if (current.compareTo(debit) < 0) return EconomyOperationResult.INSUFFICIENT_FUNDS;
            writeBalance(connection, from, currency, current.subtract(debit));
        }
        if (!SYSTEM_ACCOUNT.equals(to)) {
            BigDecimal current = readBalance(connection, to, currency);
            writeBalance(connection, to, currency, current.add(amount));
        }
        if (totalFees.signum() > 0) {
            BigDecimal current = readBalance(connection, EconomyAccounts.treasury(), currency);
            writeBalance(connection, EconomyAccounts.treasury(), currency, current.add(totalFees));
        }

        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_transactions"
                        + "(operation_id,from_account,to_account,currency_id,amount,reason,created_at,operation_type,fee,tax)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            insert.setString(1, operationId);
            insert.setString(2, from);
            insert.setString(3, to);
            insert.setString(4, currency);
            insert.setString(5, amount.toPlainString());
            insert.setString(6, reason);
            insert.setLong(7, System.currentTimeMillis());
            insert.setString(8, operationType);
            insert.setString(9, fee.toPlainString());
            insert.setString(10, tax.toPlainString());
            insert.executeUpdate();
        }
        if ((operationType.equals("DEPOSIT") || operationType.equals("WITHDRAW"))
                && reason.startsWith("admin-")) {
            int separator = reason.indexOf(':');
            String actor = separator >= 0 ? reason.substring(separator + 1) : "admin";
            String target = operationType.equals("DEPOSIT") ? to : from;
            try (PreparedStatement audit = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_audit(created_at,actor,action,target,detail) VALUES(?,?,?,?,?)")) {
                audit.setLong(1, System.currentTimeMillis());
                audit.setString(2, actor.isBlank() ? "admin" : actor);
                audit.setString(3, operationType.equals("DEPOSIT") ? "balance.give" : "balance.take");
                audit.setString(4, target);
                audit.setString(5, "currency=" + currency + " amount=" + amount.toPlainString());
                audit.executeUpdate();
            }
        }
        return EconomyOperationResult.APPLIED;
    }

    @Override
    public CompletableFuture<List<EconomyTopBalance>> topBalances(String currencyId, int requestedLimit) {
        String currency = currencies.require(currencyId).id();
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return database.supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.account_id,COALESCE(p.name,SUBSTR(a.account_id,8)),a.balance "
                            + "FROM sourcecore_economy_accounts a "
                            + "LEFT JOIN player_data p ON p.uuid=SUBSTR(a.account_id,8) "
                            + "WHERE a.currency_id=? AND a.account_id LIKE 'player:%' "
                            + "ORDER BY a.balance_sort DESC,a.account_id ASC LIMIT ?")) {
                statement.setString(1, currency);
                statement.setInt(2, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<EconomyTopBalance> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new EconomyTopBalance(rows.getString(1), rows.getString(2),
                                new BigDecimal(rows.getString(3))));
                    }
                    return List.copyOf(result);
                }
            }
        });
    }

    @Override
    public CompletableFuture<EconomyOperationResult> setBalance(String accountId, String currencyId,
            BigDecimal rawTarget, String operationId, String actor, String rawReason) {
        String account = account(accountId);
        if (managedEscrowAccount(account))
            throw new IllegalArgumentException("Escrow balances cannot be changed directly.");
        CurrencyInfo currency = currencies.require(currencyId);
        if (rawTarget == null || rawTarget.signum() < 0) {
            throw new IllegalArgumentException("Target balance must be non-negative.");
        }
        BigDecimal target;
        try {
            target = rawTarget.setScale(currency.decimals(), RoundingMode.UNNECESSARY).stripTrailingZeros();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Target balance exceeds the currency decimal precision.", ex);
        }
        if (target.precision() - target.scale() > 24) {
            throw new IllegalArgumentException("Target balance exceeds supported precision.");
        }
        String opId = operation(operationId);
        String transactionReason = reason(rawReason);
        if (actor == null || actor.isBlank() || actor.length() > 128) {
            throw new IllegalArgumentException("Economy audit actor must contain 1-128 characters.");
        }
        String auditActor = actor.trim();

        return database.transaction(connection -> {
            try (PreparedStatement existing = connection.prepareStatement(
                    "SELECT from_account,to_account,currency_id,reason,operation_type,target_balance "
                            + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
                existing.setString(1, opId);
                try (ResultSet result = existing.executeQuery()) {
                    if (result.next()) {
                        String priorTarget = result.getString(6);
                        boolean same = (account.equals(result.getString(1)) || account.equals(result.getString(2)))
                                && currency.id().equals(result.getString(3))
                                && transactionReason.equals(result.getString(4))
                                && "SET".equals(result.getString(5))
                                && priorTarget != null
                                && target.compareTo(new BigDecimal(priorTarget)) == 0;
                        if (!same) throw new SQLException("Idempotency key reused for a different balance set operation.");
                        return EconomyOperationResult.ALREADY_APPLIED;
                    }
                }
            }

            BigDecimal previous = readBalance(connection, account, currency.id());
            BigDecimal delta = target.subtract(previous);
            String from = delta.signum() < 0 ? account : SYSTEM_ACCOUNT;
            String to = delta.signum() < 0 ? SYSTEM_ACCOUNT : account;
            BigDecimal movement = delta.abs();
            writeBalance(connection, account, currency.id(), target);

            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_transactions"
                            + "(operation_id,from_account,to_account,currency_id,amount,reason,created_at,"
                            + "operation_type,fee,tax,target_balance) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                insert.setString(1, opId);
                insert.setString(2, from);
                insert.setString(3, to);
                insert.setString(4, currency.id());
                insert.setString(5, movement.toPlainString());
                insert.setString(6, transactionReason);
                insert.setLong(7, System.currentTimeMillis());
                insert.setString(8, "SET");
                insert.setString(9, "0");
                insert.setString(10, "0");
                insert.setString(11, target.toPlainString());
                insert.executeUpdate();
            }
            try (PreparedStatement audit = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_audit(created_at,actor,action,target,detail) VALUES(?,?,?,?,?)")) {
                audit.setLong(1, System.currentTimeMillis());
                audit.setString(2, auditActor);
                audit.setString(3, "balance.set");
                audit.setString(4, account);
                audit.setString(5, "currency=" + currency.id() + " previous=" + previous.toPlainString()
                        + " target=" + target.toPlainString());
                audit.executeUpdate();
            }
            return EconomyOperationResult.APPLIED;
        }).thenApply(result -> {
            if (plugin.audit() != null) {
                plugin.audit().record(null, auditActor, "economy.balance.set", account,
                        result == EconomyOperationResult.APPLIED ? "SUCCESS" : "INFO",
                        "currency=" + currency.id() + ", target=" + target.toPlainString()
                                + ", reason=" + transactionReason + ", operation=" + opId);
            }
            return result;
        });
    }


    /** Reserve an escrow from an existing domain transaction. */
    EconomyOperationResult reserveInTransaction(Connection connection, String rawEscrowId,
            String rawOwner, String currencyId, BigDecimal rawAmount, String rawReason) throws SQLException {
        String id = escrowId(rawEscrowId);
        String owner = account(rawOwner);
        if (managedEscrowAccount(owner)) throw new IllegalArgumentException("An escrow cannot own another escrow.");
        CurrencyInfo currency = currencies.require(currencyId);
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        String transactionReason = reason(rawReason);
        try (PreparedStatement existing = connection.prepareStatement(
                "SELECT owner_account,currency_id,amount,state FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
            existing.setString(1, id);
            try (ResultSet row = existing.executeQuery()) {
                if (row.next()) {
                    boolean same = owner.equals(row.getString(1)) && currency.id().equals(row.getString(2))
                            && amount.compareTo(new BigDecimal(row.getString(3))) == 0;
                    if (!same) throw new SQLException("Escrow ID reused with different reservation details.");
                    return EconomyOperationResult.ALREADY_APPLIED;
                }
            }
        }
        EconomyOperationResult transfer = transferWithin(connection, owner, "escrow:" + id, currency.id(),
                amount, "escrow-reserve:" + id, transactionReason, "ESCROW_RESERVE");
        if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS) return transfer;
        long now = System.currentTimeMillis();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_escrows(escrow_id,owner_account,beneficiary_account,"
                        + "currency_id,amount,state,reason,created_at,updated_at) VALUES(?,?,NULL,?,?, 'HELD',?,?,?)")) {
            insert.setString(1, id);
            insert.setString(2, owner);
            insert.setString(3, currency.id());
            insert.setString(4, amount.toPlainString());
            insert.setString(5, transactionReason);
            insert.setLong(6, now);
            insert.setLong(7, now);
            insert.executeUpdate();
        }
        return transfer;
    }

    /** Settle part of an order escrow without releasing the remainder. */
    EconomyOperationResult settlePartialInTransaction(Connection connection, String rawEscrowId,
            String rawBeneficiary, BigDecimal rawAmount, String rawOperationId, String rawReason) throws SQLException {
        String id = escrowId(rawEscrowId);
        String beneficiary = account(rawBeneficiary);
        if (managedEscrowAccount(beneficiary)) throw new IllegalArgumentException("Escrow funds cannot be settled into another escrow account.");
        String operationId = operation(rawOperationId);
        String transactionReason = reason(rawReason);
        String owner;
        String currencyId;
        BigDecimal remaining;
        String state;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT owner_account,currency_id,amount,state FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new SQLException("Cannot settle an unknown escrow.");
                owner = row.getString(1);
                currencyId = row.getString(2);
                remaining = new BigDecimal(row.getString(3));
                state = row.getString(4);
            }
        }
        if (!"HELD".equals(state)) {
            if (transactionExists(connection, operationId)) return EconomyOperationResult.ALREADY_APPLIED;
            throw new SQLException("Only held escrows can be partially settled.");
        }
        CurrencyInfo currency = currencies.require(currencyId);
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        if (amount.signum() <= 0 || amount.compareTo(remaining) > 0)
            throw new SQLException("Partial settlement exceeds the held escrow balance.");
        if (transactionExists(connection, operationId)) {
            return replayTransferWithin(connection, "escrow:" + id, beneficiary, currency.id(),
                    amount, operationId, transactionReason, "ESCROW_SETTLE");
        }
        EconomyOperationResult transfer;
        if (beneficiary.startsWith("player:")) {
            UUID subject;
            try { subject = UUID.fromString(beneficiary.substring("player:".length())); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid escrow beneficiary player account.", invalid); }
            BigDecimal tax = TreasuryService.computeTaxInTransaction(plugin, connection,
                    "INCOME", currency.id(), amount, subject);
            BigDecimal net = amount.subtract(tax).setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
            transfer = applyInTransaction(connection, "escrow:" + id, beneficiary, currency, net,
                    operationId, transactionReason, "ESCROW_SETTLE", BigDecimal.ZERO, tax);
        } else {
            transfer = transferWithin(connection, "escrow:" + id, beneficiary, currency.id(),
                    amount, operationId, transactionReason, "ESCROW_SETTLE");
        }
        if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS)
            throw new SQLException("Escrow account is underfunded; partial settlement was cancelled.");
        BigDecimal after = remaining.subtract(amount);
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_economy_escrows SET amount=?,beneficiary_account=?,state=?,updated_at=? "
                        + "WHERE escrow_id=? AND state='HELD' AND amount=?")) {
            update.setString(1, after.toPlainString());
            update.setString(2, after.signum() == 0 ? beneficiary : null);
            update.setString(3, after.signum() == 0 ? "SETTLED" : "HELD");
            update.setLong(4, System.currentTimeMillis());
            update.setString(5, id);
            update.setString(6, remaining.toPlainString());
            if (update.executeUpdate() != 1) throw new SQLException("Escrow balance changed during partial settlement.");
        }
        return transfer;
    }

    /** Refund part of a held escrow to its original owner. */
    EconomyOperationResult refundPartialInTransaction(Connection connection, String rawEscrowId,
            BigDecimal rawAmount, String rawOperationId, String rawReason) throws SQLException {
        String id = escrowId(rawEscrowId);
        String operationId = operation(rawOperationId);
        String transactionReason = reason(rawReason);
        String owner;
        String currency;
        BigDecimal remaining;
        String state;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT owner_account,currency_id,amount,state FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new SQLException("Cannot refund an unknown escrow.");
                owner = row.getString(1);
                currency = row.getString(2);
                remaining = new BigDecimal(row.getString(3));
                state = row.getString(4);
            }
        }
        if (!"HELD".equals(state)) {
            if (transactionExists(connection, operationId)) return EconomyOperationResult.ALREADY_APPLIED;
            throw new SQLException("Only held escrows can be partially refunded.");
        }
        CurrencyInfo info = currencies.require(currency);
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(info, rawAmount);
        if (amount.signum() <= 0 || amount.compareTo(remaining) > 0)
            throw new SQLException("Partial refund exceeds the held escrow balance.");
        if (transactionExists(connection, operationId)) {
            return replayTransferWithin(connection, "escrow:" + id, owner, currency,
                    amount, operationId, transactionReason, "ESCROW_REFUND");
        }
        EconomyOperationResult transfer = transferWithin(connection, "escrow:" + id, owner,
                currency, amount, operationId, transactionReason, "ESCROW_REFUND");
        if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS)
            throw new SQLException("Escrow account is underfunded; partial refund was cancelled.");
        BigDecimal after = remaining.subtract(amount);
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE sourcecore_economy_escrows SET amount=?,beneficiary_account=NULL,state=?,updated_at=? "
                        + "WHERE escrow_id=? AND state='HELD' AND amount=?")) {
            update.setString(1, after.toPlainString());
            update.setString(2, after.signum() == 0 ? "REFUNDED" : "HELD");
            update.setLong(3, System.currentTimeMillis());
            update.setString(4, id);
            update.setString(5, remaining.toPlainString());
            if (update.executeUpdate() != 1) throw new SQLException("Escrow balance changed during partial refund.");
        }
        return transfer;
    }

    private static boolean transactionExists(Connection connection, String operationId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_economy_transactions WHERE operation_id=?")) {
            query.setString(1, operationId);
            try (ResultSet row = query.executeQuery()) { return row.next(); }
        }
    }

    private EconomyOperationResult replayTransferWithin(Connection connection, String from, String to,
            String currency, BigDecimal amount, String operationId, String transactionReason,
            String operationType) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT from_account,to_account,currency_id,amount,reason,operation_type,fee,tax,legacy_id "
                        + "FROM sourcecore_economy_transactions WHERE operation_id=?")) {
            query.setString(1, operationId);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new SQLException("Escrow transaction replay record is missing.");
                BigDecimal recordedAmount = new BigDecimal(row.getString(4));
                BigDecimal recordedTax = new BigDecimal(row.getString(8));
                BigDecimal expectedGross = "ESCROW_SETTLE".equals(operationType)
                        && to.startsWith("player:") ? recordedAmount.add(recordedTax) : recordedAmount;
                boolean same = from.equals(row.getString(1))
                        && to.equals(row.getString(2))
                        && currency.equals(row.getString(3))
                        && amount.compareTo(expectedGross) == 0
                        && transactionReason.equals(row.getString(5))
                        && operationType.equals(row.getString(6))
                        && BigDecimal.ZERO.compareTo(new BigDecimal(row.getString(7))) == 0
                        && row.getString(9) == null;
                if (!same) throw new SQLException("Escrow operation ID was reused with a different settlement.");
                return EconomyOperationResult.ALREADY_APPLIED;
            }
        }
    }

    /**
     * Reserves funds in a dedicated account and records the escrow in the same SQLite transaction.
     * The escrow account is inaccessible through ordinary direct transfers by callers that follow
     * the EconomyService contract; only settle/refund can release it.
     */
    @Override
    public CompletableFuture<EconomyOperationResult> reserve(String rawEscrowId, String rawOwner,
            String currencyId, BigDecimal rawAmount, String rawReason) {
        String id = escrowId(rawEscrowId);
        String owner = account(rawOwner);
        if (managedEscrowAccount(owner)) throw new IllegalArgumentException("An escrow cannot own another escrow.");
        CurrencyInfo currency = currencies.require(currencyId);
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currency, rawAmount);
        String transactionReason = reason(rawReason);
        String escrowAccount = "escrow:" + id;
        return database.transaction(connection -> {
            try (PreparedStatement existing = connection.prepareStatement(
                    "SELECT owner_account,currency_id,amount,state FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
                existing.setString(1, id);
                try (ResultSet row = existing.executeQuery()) {
                    if (row.next()) {
                        boolean same = owner.equals(row.getString(1))
                                && currency.id().equals(row.getString(2))
                                && amount.compareTo(new BigDecimal(row.getString(3))) == 0;
                        if (!same) throw new SQLException("Escrow ID reused with different reservation details.");
                        return EconomyOperationResult.ALREADY_APPLIED;
                    }
                }
            }
            EconomyOperationResult transfer = transferWithin(connection, owner, escrowAccount, currency.id(),
                    amount, "escrow-reserve:" + id, transactionReason, "ESCROW_RESERVE");
            if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS) return transfer;
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_escrows(escrow_id,owner_account,beneficiary_account,"
                            + "currency_id,amount,state,reason,created_at,updated_at) VALUES(?,?,NULL,?,?, 'HELD',?,?,?)")) {
                insert.setString(1, id);
                insert.setString(2, owner);
                insert.setString(3, currency.id());
                insert.setString(4, amount.toPlainString());
                insert.setString(5, transactionReason);
                insert.setLong(6, now);
                insert.setLong(7, now);
                insert.executeUpdate();
            }
            return transfer;
        });
    }

    @Override
    public CompletableFuture<EconomyOperationResult> settle(String rawEscrowId, String rawBeneficiary,
            String rawReason) {
        String id = escrowId(rawEscrowId);
        String beneficiary = account(rawBeneficiary);
        if (managedEscrowAccount(beneficiary))
            throw new IllegalArgumentException("Escrow funds cannot be settled into another escrow account.");
        String transactionReason = reason(rawReason);
        return database.transaction(connection -> {
            String owner;
            String currency;
            BigDecimal amount;
            String state;
            String priorBeneficiary;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT owner_account,currency_id,amount,state,beneficiary_account "
                            + "FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
                query.setString(1, id);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Cannot settle an unknown escrow.");
                    owner = row.getString(1);
                    currency = row.getString(2);
                    amount = new BigDecimal(row.getString(3));
                    state = row.getString(4);
                    priorBeneficiary = row.getString(5);
                }
            }
            if ("SETTLED".equals(state)) {
                if (!beneficiary.equals(priorBeneficiary))
                    throw new SQLException("Settled escrow cannot be redirected to another beneficiary.");
                return EconomyOperationResult.ALREADY_APPLIED;
            }
            if (!"HELD".equals(state)) throw new SQLException("Only held escrows can be settled.");
            EconomyOperationResult transfer;
            if (beneficiary.startsWith("player:")) {
                UUID subject;
                try { subject = UUID.fromString(beneficiary.substring("player:".length())); }
                catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid escrow beneficiary player account.", invalid); }
                CurrencyInfo currencyInfo = currencies.require(currency);
                BigDecimal tax = TreasuryService.computeTaxInTransaction(plugin, connection,
                        "INCOME", currency, amount, subject);
                BigDecimal net = amount.subtract(tax).setScale(currencyInfo.decimals(), java.math.RoundingMode.UNNECESSARY);
                transfer = applyInTransaction(connection, "escrow:" + id, beneficiary, currencyInfo, net,
                        "escrow-settle:" + id, transactionReason, "ESCROW_SETTLE", BigDecimal.ZERO, tax);
            } else {
                transfer = transferWithin(connection, "escrow:" + id, beneficiary,
                        currency, amount, "escrow-settle:" + id, transactionReason, "ESCROW_SETTLE");
            }
            if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS)
                throw new SQLException("Escrow account is underfunded; settlement was cancelled.");
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_escrows SET beneficiary_account=?,state='SETTLED',updated_at=? "
                            + "WHERE escrow_id=? AND state='HELD'")) {
                update.setString(1, beneficiary);
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, id);
                if (update.executeUpdate() != 1) throw new SQLException("Escrow state changed during settlement.");
            }
            return transfer;
        });
    }

    @Override
    public CompletableFuture<EconomyOperationResult> refund(String rawEscrowId, String rawReason) {
        String id = escrowId(rawEscrowId);
        String transactionReason = reason(rawReason);
        return database.transaction(connection -> {
            String owner;
            String currency;
            BigDecimal amount;
            String state;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT owner_account,currency_id,amount,state FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
                query.setString(1, id);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Cannot refund an unknown escrow.");
                    owner = row.getString(1);
                    currency = row.getString(2);
                    amount = new BigDecimal(row.getString(3));
                    state = row.getString(4);
                }
            }
            if ("REFUNDED".equals(state)) return EconomyOperationResult.ALREADY_APPLIED;
            if (!"HELD".equals(state)) throw new SQLException("Only held escrows can be refunded.");
            EconomyOperationResult transfer = transferWithin(connection, "escrow:" + id, owner,
                    currency, amount, "escrow-refund:" + id, transactionReason, "ESCROW_REFUND");
            if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS)
                throw new SQLException("Escrow account is underfunded; refund was cancelled.");
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_escrows SET state='REFUNDED',updated_at=? "
                            + "WHERE escrow_id=? AND state='HELD'")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, id);
                if (update.executeUpdate() != 1) throw new SQLException("Escrow state changed during refund.");
            }
            return transfer;
        });
    }

    @Override
    public CompletableFuture<Optional<dev.sourcecore.api.SourceCoreApi.EconomyEscrow>> escrow(String rawEscrowId) {
        String id = escrowId(rawEscrowId);
        return database.supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT owner_account,beneficiary_account,currency_id,amount,state,created_at,updated_at "
                            + "FROM sourcecore_economy_escrows WHERE escrow_id=?")) {
                query.setString(1, id);
                try (ResultSet row = query.executeQuery()) {
                    return row.next()
                            ? Optional.of(new dev.sourcecore.api.SourceCoreApi.EconomyEscrow(id,row.getString(1),
                                    row.getString(2),row.getString(3),new BigDecimal(row.getString(4)),
                                    row.getString(5),row.getLong(6),row.getLong(7)))
                            : Optional.empty();
                }
            }
        });
    }

    private static String escrowId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"))
            throw new IllegalArgumentException("Invalid escrow identifier.");
        return value;
    }

    private static BigDecimal readBalance(java.sql.Connection connection, String account, String currency)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT balance FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
            statement.setString(1, account);
            statement.setString(2, currency);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new BigDecimal(result.getString(1)) : BigDecimal.ZERO;
            }
        }
    }

    private static void writeBalance(java.sql.Connection connection, String account, String currency,
            BigDecimal balance) throws SQLException {
        if (balance.signum() < 0 || balance.precision() - balance.scale() > 24) {
            throw new SQLException("Economy balance would become negative or exceed supported precision.");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_accounts(account_id,currency_id,balance,balance_sort,updated_at)"
                        + " VALUES(?,?,?,?,?) ON CONFLICT(account_id,currency_id) DO UPDATE SET"
                        + " balance=excluded.balance,balance_sort=excluded.balance_sort,updated_at=excluded.updated_at")) {
            statement.setString(1, account);
            statement.setString(2, currency);
            statement.setString(3, balance.toPlainString());
            statement.setString(4, EconomyCurrencyRegistry.balanceSortKey(balance));
            statement.setLong(5, System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    private static boolean managedEscrowAccount(String account) {
        return account.startsWith("escrow:");
    }

    private static String account(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
            throw new IllegalArgumentException("Invalid economy account identifier.");
        return value;
    }

    private static String currencyKey(String value) {
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalized.matches("[a-z0-9][a-z0-9_-]{0,23}"))
            throw new IllegalArgumentException("Invalid currency identifier.");
        return normalized;
    }

    private static String operation(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{7,127}"))
            throw new IllegalArgumentException("Invalid idempotency operation identifier.");
        return value;
    }

    private static String reason(String value) {
        if (value == null || value.isBlank() || value.length() > 256)
            throw new IllegalArgumentException("Transaction reason must contain 1-256 characters.");
        return value.trim();
    }

    private static BigDecimal amount(BigDecimal value) {
        if (value == null || value.signum() <= 0)
            throw new IllegalArgumentException("Amount must be positive and within supported precision.");
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() > 8 || normalized.precision() - normalized.scale() > 24)
            throw new IllegalArgumentException("Amount must be positive and within supported precision.");
        return normalized;
    }
}
