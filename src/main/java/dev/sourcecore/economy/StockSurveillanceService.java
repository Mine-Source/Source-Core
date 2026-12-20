package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-only stock-market integrity surveillance migrated from Source-Economy.
 * It detects repeated two-party wash trades and price movements dominated by one account.
 */
public final class StockSurveillanceService {
    private record Trade(String company, String buyer, String seller, BigDecimal price, long quantity, long timestamp) { }
    private static final class PairVolume {
        long trades;
        long quantity;
        int directions;
    }

    private final SourceCorePlugin plugin;

    public StockSurveillanceService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    public CompletableFuture<Integer> scan() {
        FileConfiguration config = plugin.configs().get("economy.yml");
        if (!config.getBoolean("analytics.manipulation.enabled", true)) {
            return CompletableFuture.completedFuture(0);
        }
        int windowMinutes = bounded(config.getInt("analytics.manipulation.window-minutes", 60), 5, 1_440);
        int washMinimum = bounded(config.getInt("analytics.manipulation.wash-min-trades", 6), 2, 500);
        int minimumTrades = bounded(config.getInt("analytics.manipulation.min-trades", 5), 3, 2_000);
        BigDecimal movementLimit = decimal(config.getString("analytics.manipulation.price-move-percent", "15"),
                new BigDecimal("15")).max(BigDecimal.ONE).min(new BigDecimal("500"));
        BigDecimal dominanceLimit = decimal(config.getString("analytics.manipulation.dominance-percent", "60"),
                new BigDecimal("60")).max(BigDecimal.ONE).min(new BigDecimal("100"));
        long now = System.currentTimeMillis();
        long since = now - windowMinutes * 60_000L;

        return plugin.database().transaction(connection -> {
            List<Trade> trades = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT company,buyer,seller,price,qty,ts FROM sourcecore_economy_stock_trades "
                            + "WHERE ts>? AND seller<>'IPO' AND buyer<>'IPO' AND qty>0 "
                            + "ORDER BY ts ASC LIMIT 20000")) {
                query.setLong(1, since);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String rawPrice = rows.getString(4);
                        BigDecimal price;
                        try {
                            price = new BigDecimal(rawPrice);
                        } catch (RuntimeException invalid) {
                            continue;
                        }
                        long quantity = rows.getLong(5);
                        if (price.signum() <= 0 || quantity <= 0) continue;
                        trades.add(new Trade(rows.getString(1), rows.getString(2), rows.getString(3),
                                price, quantity, rows.getLong(6)));
                    }
                }
            }

            Map<String, List<Trade>> byCompany = new HashMap<>();
            for (Trade trade : trades) {
                if (trade.company() == null || trade.buyer() == null || trade.seller() == null) continue;
                byCompany.computeIfAbsent(trade.company(), ignored -> new ArrayList<>()).add(trade);
            }

            List<String> raised = new ArrayList<>();
            for (Map.Entry<String, List<Trade>> entry : byCompany.entrySet()) {
                String ticker = ticker(connection, entry.getKey());
                List<Trade> companyTrades = entry.getValue();
                detectWashTrading(connection, ticker, companyTrades, washMinimum, now, raised);
                detectDominantPriceMovement(connection, ticker, companyTrades, minimumTrades,
                        movementLimit, dominanceLimit, now, raised);
            }
            return List.copyOf(raised);
        }).thenApply(raised -> {
            if (!raised.isEmpty()) {
                plugin.runSync(() -> {
                    for (Player player : Bukkit.getOnlinePlayers()) {
                        if (!player.hasPermission("sourcecore.economy.analytics")) continue;
                        for (String message : raised) {
                            player.sendMessage("§c[SourceCore Economy] §e" + message);
                        }
                    }
                });
            }
            return raised.size();
        });
    }

    private static void detectWashTrading(java.sql.Connection connection, String ticker, List<Trade> trades,
                                          int minimum, long now, List<String> raised) throws SQLException {
        Map<String, PairVolume> pairs = new HashMap<>();
        Map<String, String[]> participants = new HashMap<>();
        for (Trade trade : trades) {
            boolean forward = trade.buyer().compareTo(trade.seller()) < 0;
            String first = forward ? trade.buyer() : trade.seller();
            String second = forward ? trade.seller() : trade.buyer();
            String key = first + "|" + second;
            PairVolume volume = pairs.computeIfAbsent(key, ignored -> new PairVolume());
            volume.trades++;
            volume.quantity = saturatingAdd(volume.quantity, trade.quantity());
            volume.directions |= forward ? 1 : 2;
            participants.putIfAbsent(key, new String[]{first, second});
        }
        for (Map.Entry<String, PairVolume> entry : pairs.entrySet()) {
            PairVolume volume = entry.getValue();
            boolean roundTrip = volume.directions == 3;
            if (volume.trades < minimum || (!roundTrip && volume.trades < (long) minimum * 2L)) continue;
            String[] pair = participants.get(entry.getKey());
            String kind = "stock-manip-wash-" + ticker + "-" + shortId(pair[0]) + "-" + shortId(pair[1]);
            if (recent(connection, kind, now)) continue;
            String message = "Posible wash trading en " + ticker + ": " + shortId(pair[0]) + " ↔ "
                    + shortId(pair[1]) + " (" + volume.trades + " operaciones, " + volume.quantity
                    + " acciones" + (roundTrip ? ", ambos sentidos" : "") + ").";
            insertAlert(connection, kind, message, now);
            raised.add(message);
        }
    }

    private static void detectDominantPriceMovement(java.sql.Connection connection, String ticker,
                                                     List<Trade> trades, int minimumTrades,
                                                     BigDecimal movementLimit, BigDecimal dominanceLimit,
                                                     long now, List<String> raised) throws SQLException {
        if (trades.size() < minimumTrades) return;
        BigDecimal first = trades.get(0).price();
        BigDecimal last = trades.get(trades.size() - 1).price();
        if (first.signum() <= 0) return;
        BigDecimal movement = last.subtract(first).multiply(BigDecimal.valueOf(100))
                .divide(first, 2, RoundingMode.HALF_UP);
        if (movement.abs().compareTo(movementLimit) < 0) return;

        Map<String, Long> volumeByParticipant = new HashMap<>();
        long totalVolume = 0;
        for (Trade trade : trades) {
            volumeByParticipant.merge(trade.buyer(), trade.quantity(), StockSurveillanceService::saturatingAdd);
            volumeByParticipant.merge(trade.seller(), trade.quantity(), StockSurveillanceService::saturatingAdd);
            totalVolume = saturatingAdd(totalVolume, trade.quantity());
        }
        if (totalVolume <= 0) return;
        for (Map.Entry<String, Long> participant : volumeByParticipant.entrySet()) {
            BigDecimal share = BigDecimal.valueOf(participant.getValue()).multiply(BigDecimal.valueOf(100))
                    .divide(BigDecimal.valueOf(totalVolume), 2, RoundingMode.HALF_UP);
            if (share.compareTo(dominanceLimit) < 0) continue;
            String kind = "stock-manip-price-" + ticker + "-" + shortId(participant.getKey());
            if (recent(connection, kind, now)) continue;
            String sign = movement.signum() > 0 ? "+" : "";
            String message = "Posible manipulación de precio en " + ticker + ": "
                    + shortId(participant.getKey()) + " concentra " + share
                    + "% del volumen y el precio se movió " + sign + movement + "%.";
            insertAlert(connection, kind, message, now);
            raised.add(message);
        }
    }

    private static String ticker(java.sql.Connection connection, String company) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT ticker FROM sourcecore_economy_companies WHERE id=?")) {
            query.setString(1, company);
            try (ResultSet rows = query.executeQuery()) {
                if (rows.next()) {
                    String value = rows.getString(1);
                    if (value != null && !value.isBlank()) return value.toUpperCase(Locale.ROOT);
                }
            }
        }
        return company.length() > 12 ? company.substring(0, 12) : company.toUpperCase(Locale.ROOT);
    }

    private static boolean recent(java.sql.Connection connection, String kind, long now) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_economy_alerts WHERE kind=? AND ts>? LIMIT 1")) {
            query.setString(1, kind);
            query.setLong(2, now - 6L * 3_600_000L);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void insertAlert(java.sql.Connection connection, String kind, String message, long now)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_alerts(ts,level,kind,message,ack) VALUES(?,?,?,?,0)")) {
            insert.setLong(1, now);
            insert.setString(2, "WARN");
            insert.setString(3, kind);
            insert.setString(4, message.length() > 500 ? message.substring(0, 500) : message);
            insert.executeUpdate();
        }
    }

    private static String shortId(String value) {
        if (value == null || value.isBlank()) return "unknown";
        return value.length() > 8 ? value.substring(0, 8) : value;
    }

    private static long saturatingAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        return left + right;
    }

    private static int bounded(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static BigDecimal decimal(String raw, BigDecimal fallback) {
        try {
            BigDecimal value = new BigDecimal(raw == null ? "" : raw.trim());
            return value.abs().compareTo(new BigDecimal("1000000")) <= 0 ? value : fallback;
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }
}
