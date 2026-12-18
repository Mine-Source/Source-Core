package dev.sourcecore.economy;

import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.storage.Database;
import org.bukkit.configuration.file.YamlConfiguration;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;

/**
 * Persistent currency registry. YAML is used only to seed a new database; once currencies exist,
 * SQLite is authoritative so GUI edits and runtime changes are not silently overwritten on restart.
 */
public final class EconomyCurrencyRegistry {
    private final Database database;
    private final Map<String, CurrencyInfo> currencies = new LinkedHashMap<>();
    private String defaultCurrency;

    public EconomyCurrencyRegistry(Database database, YamlConfiguration configuration) {
        this.database = java.util.Objects.requireNonNull(database, "database");
        try {
            load(configuration);
        } catch (SQLException | IllegalArgumentException ex) {
            throw new IllegalStateException("Could not initialize the SourceCore currency registry.", ex);
        }
    }

    private void load(YamlConfiguration configuration) throws SQLException {
        List<CurrencyInfo> persisted;
        try {
            persisted = database.supply(connection -> {
                List<CurrencyInfo> result = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT id,name,symbol,decimals,start_balance,transferable,is_default,color "
                                + "FROM sourcecore_economy_currencies ORDER BY id");
                     ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new CurrencyInfo(rows.getString(1), rows.getString(2), rows.getString(3),
                                rows.getInt(4), new BigDecimal(rows.getString(5)),
                                rows.getInt(6) != 0, rows.getInt(7) != 0, rows.getString(8)));
                    }
                }
                return result;
            }).join();
        } catch (CompletionException ex) {
            throw sqlFailure("Could not load the SourceCore currency registry", ex);
        }

        if (persisted.isEmpty()) {
            List<CurrencyInfo> configured = readConfiguration(configuration);
            if (configured.isEmpty()) {
                throw new SQLException("No economy currencies are configured and the persistent registry is empty.");
            }
            try {
                database.transaction(connection -> {
                    for (CurrencyInfo currency : configured) {
                        insert(connection, currency);
                    }
                    return null;
                }).join();
            } catch (CompletionException ex) {
                throw sqlFailure("Could not seed the SourceCore currency registry", ex);
            }
            persisted = configured;
        }
        validateRegistry(persisted);
        synchronized (currencies) {
            currencies.clear();
            for (CurrencyInfo currency : persisted) {
                currencies.put(currency.id(), currency);
                if (currency.isDefault()) defaultCurrency = currency.id();
            }
        }
    }

    private static List<CurrencyInfo> readConfiguration(YamlConfiguration configuration) throws SQLException {
        String configuredDefault = normalizeId(configuration.getString("default-currency", "coins"));
        List<Map<?, ?>> rows = configuration.getMapList("currencies");
        List<CurrencyInfo> result = new ArrayList<>();
        for (Map<?, ?> row : rows) {
            String id = normalizeId(string(row.get("id")));
            String name = string(row.get("name"));
            String symbol = string(row.get("symbol"));
            int decimals = integer(row.get("decimals"), 2);
            BigDecimal start = decimal(row.get("start-balance"), BigDecimal.ZERO);
            boolean transferable = bool(row.get("transferable"), true);
            String color = string(row.get("color"));
            if (color.isBlank()) color = "&e";
            result.add(new CurrencyInfo(id, name, symbol, decimals, start, transferable,
                    id.equals(configuredDefault), color));
        }
        if (result.isEmpty()) {
            result.add(new CurrencyInfo("coins", "Coins", "$", 2, new BigDecimal("100"), true, true, "&e"));
        }
        validateRegistry(result);
        if (result.stream().noneMatch(CurrencyInfo::isDefault)) {
            throw new SQLException("economy.yml default-currency does not match any configured currency.");
        }
        return result;
    }

    private static void validateRegistry(Collection<CurrencyInfo> entries) throws SQLException {
        if (entries == null || entries.isEmpty()) throw new SQLException("Currency registry cannot be empty.");
        Map<String, CurrencyInfo> ids = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> symbols = new LinkedHashMap<>();
        int defaults = 0;
        for (CurrencyInfo currency : entries) {
            validate(currency);
            if (ids.putIfAbsent(currency.id(), currency) != null)
                throw new SQLException("Duplicate currency id: " + currency.id());
            String nameKey = currency.name().toLowerCase(Locale.ROOT);
            String symbolKey = currency.symbol().toLowerCase(Locale.ROOT);
            if (names.putIfAbsent(nameKey, currency.id()) != null)
                throw new SQLException("Duplicate currency name: " + currency.name());
            if (symbols.putIfAbsent(symbolKey, currency.id()) != null)
                throw new SQLException("Duplicate currency symbol: " + currency.symbol());
            if (currency.isDefault()) defaults++;
        }
        if (defaults != 1) throw new SQLException("Exactly one economy currency must be the default.");
    }

    private static void validate(CurrencyInfo currency) throws SQLException {
        if (currency == null || currency.id() == null || !currency.id().matches("[a-z0-9_-]{1,24}"))
            throw new SQLException("Invalid economy currency id.");
        if (currency.name() == null || currency.name().isBlank() || currency.name().length() > 32)
            throw new SQLException("Invalid economy currency name: " + currency.id());
        if (currency.symbol() == null || currency.symbol().isBlank() || currency.symbol().length() > 6)
            throw new SQLException("Invalid economy currency symbol: " + currency.id());
        if (currency.color() == null || currency.color().isBlank() || currency.color().length() > 32)
            throw new SQLException("Invalid economy currency color: " + currency.id());
        if (currency.decimals() < 0 || currency.decimals() > 8)
            throw new SQLException("Invalid decimal precision for currency: " + currency.id());
        if (currency.startBalance() == null || currency.startBalance().signum() < 0
                || currency.startBalance().precision() - currency.startBalance().scale() > 24)
            throw new SQLException("Invalid start balance for currency: " + currency.id());
    }

    public Optional<CurrencyInfo> find(String id) {
        if (id == null) return Optional.empty();
        synchronized (currencies) {
            return Optional.ofNullable(currencies.get(id.trim().toLowerCase(Locale.ROOT)));
        }
    }

    public Collection<CurrencyInfo> all() {
        synchronized (currencies) {
            return currencies.values().stream()
                    .sorted(Comparator.comparing(CurrencyInfo::id))
                    .toList();
        }
    }

    public String defaultCurrency() {
        synchronized (currencies) {
            return defaultCurrency;
        }
    }

    public CurrencyInfo require(String id) {
        return find(id).orElseThrow(() -> new IllegalArgumentException("Unknown economy currency: " + id));
    }

    /** Fixed-width decimal key: lexical SQLite ordering is exact for non-negative balances. */
    public static String balanceSortKey(BigDecimal value) {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException("Economy balance must be non-negative.");
        }
        BigDecimal normalized;
        try {
            normalized = value.setScale(8, java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Economy balance exceeds eight decimal places.", ex);
        }
        if (normalized.precision() - normalized.scale() > 24) {
            throw new IllegalArgumentException("Economy balance exceeds supported integral precision.");
        }
        String plain = normalized.toPlainString();
        int separator = plain.indexOf('.');
        String integral = separator < 0 ? plain : plain.substring(0, separator);
        String fraction = separator < 0 ? "" : plain.substring(separator + 1);
        return "0".repeat(24 - integral.length()) + integral + fraction + "0".repeat(8 - fraction.length());
    }

    public static BigDecimal normalizeAmount(CurrencyInfo currency, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Economy amount must be positive.");
        }
        try {
            BigDecimal normalized = amount.setScale(currency.decimals(), java.math.RoundingMode.UNNECESSARY);
            if (normalized.precision() - normalized.scale() > 24) {
                throw new IllegalArgumentException("Economy amount exceeds the supported integral precision.");
            }
            return normalized.stripTrailingZeros();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Amount exceeds the decimal precision of currency " + currency.id(), ex);
        }
    }

    private static void insert(java.sql.Connection connection, CurrencyInfo currency) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_currencies"
                        + "(id,name,symbol,decimals,start_balance,transferable,is_default,updated_at,color)"
                        + " VALUES(?,?,?,?,?,?,?,?,?)")) {
            statement.setString(1, currency.id());
            statement.setString(2, currency.name());
            statement.setString(3, currency.symbol());
            statement.setInt(4, currency.decimals());
            statement.setString(5, currency.startBalance().toPlainString());
            statement.setInt(6, currency.transferable() ? 1 : 0);
            statement.setInt(7, currency.isDefault() ? 1 : 0);
            statement.setLong(8, System.currentTimeMillis());
            statement.setString(9, currency.color());
            statement.executeUpdate();
        }
    }

    private static SQLException sqlFailure(String message, CompletionException ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause instanceof SQLException sql ? sql : new SQLException(message, cause);
    }

    private static String string(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
    private static int integer(Object value, int fallback) {
        if (value == null) return fallback;
        try { return Integer.parseInt(String.valueOf(value)); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid economy currency decimals.", ex); }
    }
    private static BigDecimal decimal(Object value, BigDecimal fallback) {
        if (value == null) return fallback;
        try { return new BigDecimal(String.valueOf(value)); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid economy currency start-balance.", ex); }
    }
    private static boolean bool(Object value, boolean fallback) {
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }
    private static String normalizeId(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
