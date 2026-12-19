package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.economy.AuctionService.Listing;
import dev.sourcecore.economy.MarketService.Market;
import dev.sourcecore.economy.MarketService.Product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Shared SQLite configuration and candidate catalogues for physical auction/shop showcases. */
public final class ShowcaseService {
    public static final String AUCTION = "AUCTION";
    public static final String SHOP = "SHOP";
    private static final String TABLE = "sourcecore_economy_showcases";
    private static final Set<String> COLUMNS = Set.of(
            "name", "source", "market", "product_ids", "category",
            "auction_type", "rotate_sec", "label", "enabled");

    private final SourceCorePlugin plugin;

    public record Showcase(long id, String name, String world, int x, int y, int z,
                           String source, String market, String productIds, String category,
                           String auctionType, int rotateSec, boolean label, boolean enabled) {
        public Set<Long> productSet() {
            Set<Long> result = new HashSet<>();
            if (productIds == null) return result;
            for (String part : productIds.split(",")) {
                try { if (!part.isBlank()) result.add(Long.parseLong(part.trim())); }
                catch (NumberFormatException ignored) { }
            }
            return result;
        }
    }

    /** refs are globally unique across domains: A:<auction-id>, P:<market-product-id>. */
    public record Candidate(String ref, String kind, long id, String itemData, String material,
                            String name, int amount, String currency, BigDecimal price,
                            long endsAt, boolean buyNow, String market) { }

    public ShowcaseService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    public CompletableFuture<List<Showcase>> all() {
        return plugin.database().supply(connection -> {
            List<Showcase> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT * FROM " + TABLE + " ORDER BY id");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(map(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Showcase> get(long id) {
        if (id <= 0) return CompletableFuture.completedFuture(null);
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT * FROM " + TABLE + " WHERE id=?")) {
                query.setLong(1, id);
                try (ResultSet row = query.executeQuery()) { return row.next() ? map(row) : null; }
            }
        });
    }

    public CompletableFuture<Showcase> find(String idOrName) {
        String value = idOrName == null ? "" : idOrName.trim();
        if (value.isBlank()) return CompletableFuture.completedFuture(null);
        return plugin.database().supply(connection -> {
            try {
                long id = Long.parseLong(value);
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT * FROM " + TABLE + " WHERE id=?")) {
                    query.setLong(1, id);
                    try (ResultSet row = query.executeQuery()) { return row.next() ? map(row) : null; }
                }
            } catch (NumberFormatException ignored) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT * FROM " + TABLE + " WHERE name=? COLLATE NOCASE")) {
                    query.setString(1, value);
                    try (ResultSet row = query.executeQuery()) { return row.next() ? map(row) : null; }
                }
            }
        });
    }

    public CompletableFuture<Long> create(String actor, String world, int x, int y, int z,
                                           String source, String market, int rotateSeconds) {
        String kind = source == null ? "" : source.trim().toUpperCase(Locale.ROOT);
        String marketId = market == null || market.isBlank() ? null : market.trim().toLowerCase(Locale.ROOT);
        if (actor == null || world == null || world.isBlank()
                || (!AUCTION.equals(kind) && !SHOP.equals(kind))
                || (SHOP.equals(kind) && (marketId == null || !marketId.matches("[a-z0-9_-]{1,32}")))) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid showcase configuration."));
        }
        CompletableFuture<Boolean> marketAvailable = SHOP.equals(kind)
                ? plugin.services().find(MarketService.class).map(svc -> svc.markets()
                    .thenApply(list -> list.stream().anyMatch(m -> m.id().equals(marketId))))
                    .orElseGet(() -> CompletableFuture.completedFuture(false))
                : CompletableFuture.completedFuture(true);
        return marketAvailable.thenCompose(available -> {
            if (!available) return CompletableFuture.failedFuture(new IllegalArgumentException("Market is not available."));
            return plugin.database().transaction(connection -> {
                int max = Math.max(1, Math.min(500, plugin.configs().get("economy.yml").getInt("showcases.max", 50)));
                if (count(connection, "SELECT COUNT(*) FROM " + TABLE) >= max)
                    throw new IllegalStateException("Showcase limit reached (" + max + ").");
                if (count(connection, "SELECT COUNT(*) FROM " + TABLE + " WHERE world=? AND x=? AND y=? AND z=?",
                        world, x, y, z) > 0) throw new IllegalStateException("A showcase already exists at this position.");
                long now = System.currentTimeMillis();
                long id;
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO " + TABLE + "(world,x,y,z,source,market,rotate_sec,created,creator) "
                                + "VALUES(?,?,?,?,?,?,?,?,?)", PreparedStatement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, world);
                    insert.setInt(2, x);
                    insert.setInt(3, y);
                    insert.setInt(4, z);
                    insert.setString(5, kind);
                    insert.setString(6, marketId);
                    insert.setInt(7, Math.max(10, Math.min(86_400, rotateSeconds)));
                    insert.setLong(8, now);
                    insert.setString(9, actor);
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new SQLException("Could not obtain showcase ID.");
                        id = keys.getLong(1);
                    }
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + TABLE + " SET name=? WHERE id=?")) {
                    update.setString(1, "showcase-" + id);
                    update.setLong(2, id);
                    update.executeUpdate();
                }
                return id;
            });
        });
    }

    public CompletableFuture<Boolean> delete(long id) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + TABLE + " WHERE id=?")) {
                delete.setLong(1, id);
                return delete.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Void> set(long id, String column, String rawValue) {
        if (id <= 0 || !COLUMNS.contains(column))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid showcase field."));
        Object value = rawValue;
        switch (column) {
            case "name" -> {
                String name = rawValue == null ? "" : rawValue.trim();
                if (!name.matches("[A-Za-z0-9_-]{1,24}"))
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Name must be 1-24 letters, digits, _ or -."));
                value = name;
            }
            case "source" -> {
                String source = rawValue == null ? "" : rawValue.trim().toUpperCase(Locale.ROOT);
                if (!AUCTION.equals(source) && !SHOP.equals(source))
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Source must be AUCTION or SHOP."));
                value = source;
            }
            case "market" -> {
                String market = rawValue == null ? "" : rawValue.trim().toLowerCase(Locale.ROOT);
                if (!market.matches("[a-z0-9_-]{1,32}"))
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid market ID."));
                value = market;
            }
            case "product_ids" -> {
                LinkedHashSet<Long> ids = new LinkedHashSet<>();
                if (rawValue != null) for (String part : rawValue.split("[,\\s]+")) {
                    if (part.isBlank()) continue;
                    try {
                        long itemId = Long.parseLong(part);
                        if (itemId <= 0) throw new NumberFormatException();
                        ids.add(itemId);
                    } catch (NumberFormatException invalid) {
                        return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid product ID."));
                    }
                    if (ids.size() > 100) return CompletableFuture.failedFuture(
                            new IllegalArgumentException("A showcase can filter at most 100 products."));
                }
                value = ids.isEmpty() ? null : String.join(",", ids.stream().map(String::valueOf).toList());
            }
            case "category" -> value = rawValue == null || rawValue.isBlank() ? null : rawValue.trim().toLowerCase(Locale.ROOT);
            case "auction_type" -> {
                String type = rawValue == null ? "" : rawValue.trim().toUpperCase(Locale.ROOT);
                if (!Set.of("ALL", "BIN", "AUCTION").contains(type))
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Auction type must be ALL, BIN or AUCTION."));
                value = type;
            }
            case "rotate_sec" -> {
                try { value = Math.max(10, Math.min(86_400, Integer.parseInt(rawValue.trim()))); }
                catch (RuntimeException invalid) { return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid rotation interval.")); }
            }
            case "label", "enabled" -> value = Boolean.parseBoolean(rawValue) ? 1 : 0;
            default -> { }
        }
        final Object newValue = value;
        return plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement("SELECT 1 FROM " + TABLE + " WHERE id=?")) {
                check.setLong(1, id);
                try (ResultSet row = check.executeQuery()) {
                    if (!row.next()) throw new IllegalArgumentException("Showcase not found.");
                }
            }
            if ("name".equals(column)) {
                try (PreparedStatement duplicate = connection.prepareStatement(
                        "SELECT 1 FROM " + TABLE + " WHERE name=? COLLATE NOCASE AND id<>?")) {
                    duplicate.setString(1, (String) newValue);
                    duplicate.setLong(2, id);
                    try (ResultSet row = duplicate.executeQuery()) {
                        if (row.next()) throw new IllegalArgumentException("Showcase name is already in use.");
                    }
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + TABLE + " SET " + column + "=? WHERE id=?")) {
                update.setObject(1, newValue);
                update.setLong(2, id);
                update.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Void> toggleProduct(long showcaseId, long productId) {
        if (showcaseId <= 0 || productId <= 0)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid showcase or product ID."));
        return plugin.database().transaction(connection -> {
            String current;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT product_ids FROM " + TABLE + " WHERE id=?")) {
                query.setLong(1, showcaseId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new IllegalArgumentException("Showcase not found.");
                    current = row.getString(1);
                }
            }
            LinkedHashSet<Long> ids = new LinkedHashSet<>();
            if (current != null) for (String part : current.split(",")) {
                try { ids.add(Long.parseLong(part)); } catch (NumberFormatException ignored) { }
            }
            if (!ids.remove(productId)) ids.add(productId);
            String serialized = ids.isEmpty() ? null : String.join(",", ids.stream().map(String::valueOf).toList());
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + TABLE + " SET product_ids=? WHERE id=?")) {
                update.setString(1, serialized);
                update.setLong(2, showcaseId);
                update.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<List<Candidate>> pool(Showcase showcase) {
        if (AUCTION.equals(showcase.source())) return auctionPool(showcase);
        return shopPool(showcase);
    }

    private CompletableFuture<List<Candidate>> auctionPool(Showcase showcase) {
        AuctionService auctions = plugin.services().find(AuctionService.class).orElse(null);
        if (auctions == null) return CompletableFuture.completedFuture(List.of());
        return auctions.browse(showcase.category(), "ending", 50).thenApply(listings -> {
            List<Candidate> result = new ArrayList<>();
            for (Listing listing : listings) {
                boolean bin = "BIN".equalsIgnoreCase(listing.type());
                if (!"ALL".equals(showcase.auctionType())
                        && !showcase.auctionType().equalsIgnoreCase(listing.type())) continue;
                BigDecimal price = bin ? listing.buyNow()
                        : listing.currentBid() == null ? listing.startPrice() : listing.currentBid();
                if (price == null || listing.endsAt() <= System.currentTimeMillis()) continue;
                String ref = "A:" + listing.id();
                String itemData = listing.itemData();
                result.add(new Candidate(ref, AUCTION, listing.id(), itemData, listing.material(),
                        listing.itemName(), Math.max(1, listing.amount()), listing.currency(),
                        price, listing.endsAt(), bin, null));
            }
            return List.copyOf(result);
        });
    }

    private CompletableFuture<List<Candidate>> shopPool(Showcase showcase) {
        if (showcase.market() == null) return CompletableFuture.completedFuture(List.of());
        MarketService markets = plugin.services().find(MarketService.class).orElse(null);
        if (markets == null) return CompletableFuture.completedFuture(List.of());
        Set<Long> included = showcase.productSet();
        return markets.products(showcase.market()).thenApply(products -> {
            List<Candidate> result = new ArrayList<>();
            for (Product product : products) {
                if (!included.isEmpty() && !included.contains((long) product.id())) continue;
                if (!product.active() || product.stock() == 0 || product.buyPrice() == null
                        || product.buyPrice().signum() <= 0) continue;
                BigDecimal discount = product.discountPercent().add(product.marketDiscountPercent());
                if (discount.signum() < 0 || discount.compareTo(BigDecimal.valueOf(100)) > 0) continue;
                CurrencyInfo currency = plugin.api().economy().currency(product.marketCurrency()).orElse(null);
                if (currency == null) continue;
                BigDecimal price = product.buyPrice().multiply(BigDecimal.valueOf(100).subtract(discount))
                        .divide(BigDecimal.valueOf(100), currency.decimals(), RoundingMode.HALF_UP);
                if (price.signum() <= 0) continue;
                result.add(new Candidate("P:" + product.id(), SHOP, product.id(),
                        product.itemData(), product.material(), product.name(), 1,
                        product.marketCurrency(), price, 0L, false, product.marketId()));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Set<String>> invalid(Set<String> refs) {
        List<CompletableFuture<String>> checks = new ArrayList<>();
        for (String ref : refs) {
            if (ref == null || ref.length() < 3 || ref.charAt(1) != ':') continue;
            String idText = ref.substring(2);
            long id;
            try { id = Long.parseLong(idText); } catch (NumberFormatException invalid) { checks.add(CompletableFuture.completedFuture(ref)); continue; }
            if (ref.startsWith("A:")) {
                AuctionService service = plugin.services().find(AuctionService.class).orElse(null);
                if (service == null) { checks.add(CompletableFuture.completedFuture(ref)); continue; }
                checks.add(service.find(id).thenApply(listing -> listing == null || !"ACTIVE".equals(listing.state())
                        || listing.endsAt() <= System.currentTimeMillis() ? ref : null));
            } else if (ref.startsWith("P:")) {
                MarketService service = plugin.services().find(MarketService.class).orElse(null);
                if (service == null) { checks.add(CompletableFuture.completedFuture(ref)); continue; }
                checks.add(service.product((int) id).thenApply(product -> product == null || !product.active()
                        || product.stock() == 0 ? ref : null).exceptionally(failure -> ref));
            }
        }
        return CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            Set<String> result = new HashSet<>();
            for (CompletableFuture<String> check : checks) {
                String invalid = check.join();
                if (invalid != null) result.add(invalid);
            }
            return result;
        });
    }

    private static Showcase map(ResultSet row) throws SQLException {
        return new Showcase(row.getLong("id"), row.getString("name"), row.getString("world"),
                row.getInt("x"), row.getInt("y"), row.getInt("z"),
                row.getString("source") == null ? AUCTION : row.getString("source"),
                row.getString("market"), row.getString("product_ids"), row.getString("category"),
                row.getString("auction_type") == null ? "ALL" : row.getString("auction_type"),
                Math.max(10, row.getInt("rotate_sec")), row.getInt("label") == 1,
                row.getInt("enabled") == 1);
    }

    private static long count(java.sql.Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) query.setObject(i + 1, args[i]);
            try (ResultSet row = query.executeQuery()) { return row.next() ? row.getLong(1) : 0L; }
        }
    }
}
