package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-side repository for the imported Source-Economy auction domain.
 *
 * The legacy auction rows are preserved verbatim by EconomyLegacyImporter. This
 * repository deliberately exposes only safe reads until the bid/listing saga,
 * escrow reconciliation and item-delivery recovery paths are implemented.
 */
public final class AuctionService {
    public record Listing(long id, UUID seller, String sellerName, String material,
                          String itemName, int amount, String category, String currency,
                          String type, BigDecimal startPrice, BigDecimal buyNow,
                          BigDecimal currentBid, String bidderName, int bidCount,
                          long createdAt, long endsAt, String state) {
        static Listing map(ResultSet row) throws SQLException {
            String buyNow = row.getString("buy_now");
            String currentBid = row.getString("current_bid");
            return new Listing(row.getLong("id"), UUID.fromString(row.getString("seller")),
                    row.getString("seller_name"), row.getString("material"), row.getString("item_name"),
                    row.getInt("amount"), row.getString("category"), row.getString("currency"),
                    row.getString("type"), decimal(row.getString("start_price")),
                    buyNow == null ? null : decimal(buyNow),
                    currentBid == null ? null : decimal(currentBid), row.getString("bidder_name"),
                    row.getInt("bid_count"), row.getLong("created"), row.getLong("ends"),
                    row.getString("state"));
        }
    }

    private final SourceCorePlugin plugin;

    public AuctionService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    public CompletableFuture<List<Listing>> browse(String category, String sort, int requestedLimit) {
        int limit = Math.max(1, Math.min(50, requestedLimit));
        String order = switch (sort == null ? "ending" : sort.toLowerCase(java.util.Locale.ROOT)) {
            case "newest" -> "id DESC";
            case "price_asc" -> "CAST(COALESCE(current_bid,start_price) AS REAL) ASC, id ASC";
            case "price_desc" -> "CAST(COALESCE(current_bid,start_price) AS REAL) DESC, id ASC";
            default -> "ends ASC, id ASC";
        };
        String normalizedCategory = category == null || category.isBlank()
                || category.equalsIgnoreCase("all") ? null
                : category.toLowerCase(java.util.Locale.ROOT);
        if (normalizedCategory != null && !List.of("blocks", "weapons", "armor", "tools", "food", "misc")
                .contains(normalizedCategory)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Categoría de subasta inválida."));
        }
        return plugin.database().supply(connection -> {
            String sql = "SELECT * FROM sourcecore_economy_auctions WHERE state='ACTIVE' AND ends>? "
                    + (normalizedCategory == null ? "" : "AND category=? ")
                    + "ORDER BY " + order + " LIMIT ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, System.currentTimeMillis());
                int index = 2;
                if (normalizedCategory != null) statement.setString(index++, normalizedCategory);
                statement.setInt(index, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Listing> result = new ArrayList<>();
                    while (rows.next()) result.add(Listing.map(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    public CompletableFuture<Listing> find(long id) {
        if (id <= 0) return CompletableFuture.completedFuture(null);
        return plugin.database().supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT * FROM sourcecore_economy_auctions WHERE id=?")) {
                statement.setLong(1, id);
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? Listing.map(row) : null;
                }
            }
        });
    }

    public CompletableFuture<Boolean> toggleFavorite(UUID player, long auctionId) {
        if (player == null || auctionId <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Jugador o subasta inválidos."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement exists = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_economy_auctions WHERE id=?")) {
                exists.setLong(1, auctionId);
                try (ResultSet row = exists.executeQuery()) {
                    if (!row.next()) throw new SQLException("La subasta no existe.");
                }
            }
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_auction_favorites WHERE player=? AND auction_id=?")) {
                delete.setString(1, player.toString());
                delete.setLong(2, auctionId);
                if (delete.executeUpdate() > 0) return false;
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_auction_favorites(player,auction_id) VALUES(?,?)")) {
                insert.setString(1, player.toString());
                insert.setLong(2, auctionId);
                insert.executeUpdate();
            }
            return true;
        });
    }

    public CompletableFuture<List<Listing>> favorites(UUID player, int requestedLimit) {
        int limit = Math.max(1, Math.min(50, requestedLimit));
        return plugin.database().supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.* FROM sourcecore_economy_auctions a "
                            + "JOIN sourcecore_economy_auction_favorites f ON f.auction_id=a.id "
                            + "WHERE f.player=? AND a.state='ACTIVE' AND a.ends>? "
                            + "ORDER BY a.ends ASC LIMIT ?")) {
                statement.setString(1, player.toString());
                statement.setLong(2, System.currentTimeMillis());
                statement.setInt(3, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Listing> result = new ArrayList<>();
                    while (rows.next()) result.add(Listing.map(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    private static BigDecimal decimal(String value) {
        return value == null || value.isBlank() ? BigDecimal.ZERO : new BigDecimal(value);
    }
}
