package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Periodic, exact-decimal economy snapshots and read-only circulation analytics. */
public final class EconomyAnalyticsService {
    public record Overview(String currency, long timestamp, BigDecimal supply, BigDecimal players,
                           BigDecimal banks, BigDecimal companies, BigDecimal treasury, BigDecimal escrow,
                           long transactionCount, BigDecimal transactionVolume, BigDecimal inflationPercent,
                           BigDecimal velocity, BigDecimal topSharePercent) { }

    private final SourceCorePlugin plugin;

    public EconomyAnalyticsService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    public CompletableFuture<Integer> snapshot() {
        FileConfiguration config = plugin.configs().get("economy.yml");
        long now = System.currentTimeMillis();
        long window = boundedMinutes(config.getLong("analytics.snapshot-minutes", 10)) * 60_000L;
        BigDecimal growthLimit = decimal(config.getString("analytics.alerts.supply-growth-percent", "10"), new BigDecimal("10"));
        BigDecimal treasuryLow = decimal(config.getString("analytics.alerts.treasury-low", "0"), BigDecimal.ZERO);
        BigDecimal concentrationLimit = decimal(config.getString("analytics.alerts.concentration-percent", "50"), new BigDecimal("50"));

        return plugin.database().transaction(connection -> {
            List<String> currencies = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id FROM sourcecore_economy_currencies ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) currencies.add(rows.getString(1));
            }
            int written = 0;
            for (String currency : currencies) {
                BigDecimal players = BigDecimal.ZERO, banks = BigDecimal.ZERO, companies = BigDecimal.ZERO;
                BigDecimal treasury = BigDecimal.ZERO, escrow = BigDecimal.ZERO, supply = BigDecimal.ZERO;
                BigDecimal topPlayer = BigDecimal.ZERO;
                int playerAccounts = 0;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT account_id,balance FROM sourcecore_economy_accounts WHERE currency_id=?")) {
                    query.setString(1, currency);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) {
                            String account = rows.getString(1);
                            BigDecimal balance = decimal(rows.getString(2), BigDecimal.ZERO);
                            supply = supply.add(balance);
                            if (account.startsWith("player:")) {
                                players = players.add(balance);
                                playerAccounts++;
                                if (balance.compareTo(topPlayer) > 0) topPlayer = balance;
                            } else if (account.startsWith("bank:")) banks = banks.add(balance);
                            else if (account.startsWith("company:")) companies = companies.add(balance);
                            else if (account.startsWith("treasury:")) treasury = treasury.add(balance);
                            else if (account.startsWith("escrow:")) escrow = escrow.add(balance);
                        }
                    }
                }
                BigDecimal volume = BigDecimal.ZERO;
                long transactionCount = 0;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT amount FROM sourcecore_economy_transactions WHERE currency_id=? AND created_at>? AND reason<>'START'")) {
                    query.setString(1, currency);
                    query.setLong(2, now - window);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) {
                            volume = volume.add(decimal(rows.getString(1), BigDecimal.ZERO));
                            transactionCount++;
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR REPLACE INTO sourcecore_economy_analytics"
                                + "(ts,currency,supply,players,banks,companies,treasury,escrow,tx_count,tx_volume,accounts)"
                                + " VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                    insert.setLong(1, now);
                    insert.setString(2, currency);
                    insert.setString(3, supply.toPlainString());
                    insert.setString(4, players.toPlainString());
                    insert.setString(5, banks.toPlainString());
                    insert.setString(6, companies.toPlainString());
                    insert.setString(7, treasury.toPlainString());
                    insert.setString(8, escrow.toPlainString());
                    insert.setLong(9, transactionCount);
                    insert.setString(10, volume.toPlainString());
                    insert.setInt(11, playerAccounts);
                    insert.executeUpdate();
                }
                raiseAlerts(connection, currency, now, supply, treasury, topPlayer,
                        growthLimit, treasuryLow, concentrationLimit);
                written++;
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_analytics WHERE ts<?")) {
                prune.setLong(1, now - 90L * 86_400_000L);
                prune.executeUpdate();
            }
            return written;
        });
    }

    public CompletableFuture<Overview> overview(String currency) {
        if (currency == null || !currency.matches("[a-z0-9_-]{1,24}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Moneda inválida."));
        }
        return plugin.database().supply(connection -> {
            Snapshot latest = readLatest(connection, currency, null);
            if (latest == null) {
                return new Overview(currency, 0L, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0L, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
            }
            Snapshot previous = readLatest(connection, currency, latest.timestamp() - 86_400_000L);
            BigDecimal inflation = BigDecimal.ZERO;
            if (previous != null && previous.supply().signum() > 0) {
                inflation = latest.supply().subtract(previous.supply()).multiply(BigDecimal.valueOf(100))
                        .divide(previous.supply(), 2, RoundingMode.HALF_UP);
            }
            BigDecimal volume24h = BigDecimal.ZERO;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT tx_volume FROM sourcecore_economy_analytics WHERE currency=? AND ts>? AND ts<=?")) {
                query.setString(1, currency);
                query.setLong(2, latest.timestamp() - 86_400_000L);
                query.setLong(3, latest.timestamp());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) volume24h = volume24h.add(decimal(rows.getString(1), BigDecimal.ZERO));
                }
            }
            BigDecimal velocity = latest.supply().signum() > 0
                    ? volume24h.divide(latest.supply(), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            BigDecimal top = BigDecimal.ZERO;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT balance FROM sourcecore_economy_accounts WHERE currency_id=? AND account_id LIKE 'player:%'")) {
                query.setString(1, currency);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) top = top.max(decimal(rows.getString(1), BigDecimal.ZERO));
                }
            }
            BigDecimal share = latest.supply().signum() > 0
                    ? top.multiply(BigDecimal.valueOf(100)).divide(latest.supply(), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            return new Overview(currency, latest.timestamp(), latest.supply(), latest.players(), latest.banks(),
                    latest.companies(), latest.treasury(), latest.escrow(), latest.transactionCount(),
                    latest.transactionVolume(), inflation, velocity, share);
        });
    }

    private static void raiseAlerts(java.sql.Connection connection, String currency, long now,
                                    BigDecimal supply, BigDecimal treasury, BigDecimal topPlayer,
                                    BigDecimal growthLimit, BigDecimal treasuryLow,
                                    BigDecimal concentrationLimit) throws SQLException {
        Snapshot previous = readLatest(connection, currency, now - 86_400_000L);
        if (growthLimit.signum() > 0 && previous != null && previous.supply().signum() > 0) {
            BigDecimal growth = supply.subtract(previous.supply()).multiply(BigDecimal.valueOf(100))
                    .divide(previous.supply(), 2, RoundingMode.HALF_UP);
            if (growth.compareTo(growthLimit) > 0) {
                alert(connection, "inflation-" + currency, "WARN",
                        "La masa monetaria de " + currency + " creció " + growth.toPlainString() + "% en 24 horas.", now);
            }
        }
        if (treasuryLow.signum() > 0 && treasury.compareTo(treasuryLow) < 0) {
            alert(connection, "treasury-low-" + currency, "WARN",
                    "La tesorería de " + currency + " está por debajo del umbral configurado.", now);
        }
        if (concentrationLimit.signum() > 0 && supply.signum() > 0
                && topPlayer.multiply(BigDecimal.valueOf(100)).divide(supply, 2, RoundingMode.HALF_UP)
                .compareTo(concentrationLimit) > 0) {
            alert(connection, "concentration-" + currency, "INFO",
                    "Un jugador concentra más del " + concentrationLimit.toPlainString() + "% de " + currency + ".", now);
        }
    }

    private static void alert(java.sql.Connection connection, String kind, String level,
                              String message, long now) throws SQLException {
        try (PreparedStatement recent = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_economy_alerts WHERE kind=? AND ts>? LIMIT 1")) {
            recent.setString(1, kind);
            recent.setLong(2, now - 6L * 3_600_000L);
            try (ResultSet rows = recent.executeQuery()) {
                if (rows.next()) return;
            }
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_alerts(ts,level,kind,message,ack) VALUES(?,?,?,?,0)")) {
            insert.setLong(1, now);
            insert.setString(2, level);
            insert.setString(3, kind);
            insert.setString(4, message.length() > 500 ? message.substring(0, 500) : message);
            insert.executeUpdate();
        }
    }

    private record Snapshot(long timestamp, BigDecimal supply, BigDecimal players, BigDecimal banks,
                            BigDecimal companies, BigDecimal treasury, BigDecimal escrow,
                            long transactionCount, BigDecimal transactionVolume) { }

    private static Snapshot readLatest(java.sql.Connection connection, String currency, Long atOrBefore)
            throws SQLException {
        String sql = "SELECT ts,supply,players,banks,companies,treasury,escrow,tx_count,tx_volume "
                + "FROM sourcecore_economy_analytics WHERE currency=? "
                + (atOrBefore == null ? "" : "AND ts<=? ") + "ORDER BY ts DESC LIMIT 1";
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, currency);
            if (atOrBefore != null) query.setLong(2, atOrBefore);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) return null;
                return new Snapshot(row.getLong(1), decimal(row.getString(2), BigDecimal.ZERO),
                        decimal(row.getString(3), BigDecimal.ZERO), decimal(row.getString(4), BigDecimal.ZERO),
                        decimal(row.getString(5), BigDecimal.ZERO), decimal(row.getString(6), BigDecimal.ZERO),
                        decimal(row.getString(7), BigDecimal.ZERO), row.getLong(8),
                        decimal(row.getString(9), BigDecimal.ZERO));
            }
        }
    }

    private static BigDecimal decimal(String raw, BigDecimal fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static long boundedMinutes(long raw) {
        return Math.max(1L, Math.min(1_440L, raw));
    }
}
