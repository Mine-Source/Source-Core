package dev.sourcecore.economy;

import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.EconomyService;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.storage.Database;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Optional;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;

/** Durable exact-decimal ledger. All writes use SourceCore's serialized SQLite transaction executor. */
public final class EconomyLedger implements EconomyService {
    private static final String SYSTEM_ACCOUNT = "system:mint-burn";
    private final Database database;
    private final EconomyCurrencyRegistry currencies;

    public EconomyLedger(Database database, EconomyCurrencyRegistry currencies) {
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
        if (from.equals(to)) throw new IllegalArgumentException("Source and destination accounts must differ.");
        if (SYSTEM_ACCOUNT.equals(from) || SYSTEM_ACCOUNT.equals(to))
            throw new IllegalArgumentException("The system mint/burn account is not available to direct transfers.");
        CurrencyInfo currency = currencies.require(currencyId);
        if (!currency.transferable()) throw new IllegalArgumentException("This currency is not transferable.");
        return apply(from, to, currency, amount, operation(operationId), reason(reason));
    }

    @Override
    public CompletableFuture<EconomyOperationResult> deposit(String accountId, String currencyId,
            BigDecimal amount, String operationId, String reason) {
        String target = account(accountId);
        if (SYSTEM_ACCOUNT.equals(target)) throw new IllegalArgumentException("Invalid deposit account.");
        return apply(SYSTEM_ACCOUNT, target, currencies.require(currencyId), amount,
                operation(operationId), reason(reason));
    }

    @Override
    public CompletableFuture<EconomyOperationResult> withdraw(String accountId, String currencyId,
            BigDecimal amount, String operationId, String reason) {
        String source = account(accountId);
        if (SYSTEM_ACCOUNT.equals(source)) throw new IllegalArgumentException("Invalid withdrawal account.");
        return apply(source, SYSTEM_ACCOUNT, currencies.require(currencyId), amount,
                operation(operationId), reason(reason));
    }

    private CompletableFuture<EconomyOperationResult> apply(String from, String to, CurrencyInfo currencyInfo,
            BigDecimal rawAmount, String operationId, String reason) {
        String currency = currencyInfo.id();
        BigDecimal amount = EconomyCurrencyRegistry.normalizeAmount(currencyInfo, rawAmount);
        return database.transaction(connection -> {
            try (PreparedStatement existing = connection.prepareStatement(
                    "SELECT from_account,to_account,currency_id,amount,reason FROM sourcecore_economy_transactions WHERE operation_id=?")) {
                existing.setString(1, operationId);
                try (ResultSet result = existing.executeQuery()) {
                    if (result.next()) {
                        boolean same = from.equals(result.getString(1)) && to.equals(result.getString(2))
                                && currency.equals(result.getString(3))
                                && amount.compareTo(new BigDecimal(result.getString(4))) == 0
                                && reason.equals(result.getString(5));
                        if (!same) throw new SQLException("Idempotency key reused for a different economy operation.");
                        return EconomyOperationResult.ALREADY_APPLIED;
                    }
                }
            }

            if (!SYSTEM_ACCOUNT.equals(from)) {
                BigDecimal current = readBalance(connection, from, currency);
                if (current.compareTo(amount) < 0) return EconomyOperationResult.INSUFFICIENT_FUNDS;
                writeBalance(connection, from, currency, current.subtract(amount));
            }
            if (!SYSTEM_ACCOUNT.equals(to)) {
                BigDecimal current = readBalance(connection, to, currency);
                writeBalance(connection, to, currency, current.add(amount));
            }

            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_transactions"
                            + "(operation_id,from_account,to_account,currency_id,amount,reason,created_at)"
                            + " VALUES(?,?,?,?,?,?,?)")) {
                insert.setString(1, operationId);
                insert.setString(2, from);
                insert.setString(3, to);
                insert.setString(4, currency);
                insert.setString(5, amount.toPlainString());
                insert.setString(6, reason);
                insert.setLong(7, System.currentTimeMillis());
                insert.executeUpdate();
            }
            return EconomyOperationResult.APPLIED;
        });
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
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_accounts(account_id,currency_id,balance,updated_at)"
                        + " VALUES(?,?,?,?) ON CONFLICT(account_id,currency_id) DO UPDATE SET"
                        + " balance=excluded.balance,updated_at=excluded.updated_at")) {
            statement.setString(1, account);
            statement.setString(2, currency);
            statement.setString(3, balance.toPlainString());
            statement.setLong(4, System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    private static String account(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
            throw new IllegalArgumentException("Invalid economy account identifier.");
        return value;
    }

    private static String currency(String value) {
        if (value == null || !value.matches("[a-z0-9][a-z0-9_-]{0,23}"))
            throw new IllegalArgumentException("Invalid currency identifier.");
        return value;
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
