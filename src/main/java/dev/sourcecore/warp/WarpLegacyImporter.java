package dev.sourcecore.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.storage.Database;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.logging.Level;

/** One-time, read-only import of Source-Warp homes, spawns, server warps and player warps. The legacy database is never modified. */
public final class WarpLegacyImporter {
    private static final int MAX_HOMES = 100_000;
    private static final int MAX_SPAWNS = 10_000;
    private static final int MAX_WARPS = 50_000;
    private static final int MAX_AUX_ROWS = 100_000;

    private record LegacyServerWarp(String name, String displayName, String description, String icon,
                                    String category, String world, double x, double y, double z,
                                    float yaw, float pitch, String cost, String permission, String visibility,
                                    boolean featured, int cooldown, int maxUses, long visits, long createdAt,
                                    boolean insecure, String costCurrency) { }
    private record LegacyPlayerWarp(String id, UUID owner, String ownerName, String name, String nameKey,
                                    String description, String icon, String category, String world,
                                    double x, double y, double z, float yaw, float pitch, String price,
                                    boolean isPublic, boolean active, boolean suspended, long visits,
                                    String earnings, long createdAt, int ratingSum, int ratingCount,
                                    int favorites, String priceCurrency, String earningsCurrency) { }
    private record LegacyServerFavorite(UUID player, String warpName) { }
    private record LegacyPlayerFavorite(UUID player, String warpId, long createdAt) { }
    private record LegacyRating(String warpId, UUID player, int stars, long createdAt) { }
    private record LegacyDailyVisit(String warpId, int day, int visits) { }
    private record LegacyPlayerPreference(UUID player, String name, String language, boolean tpEnabled, long lastSeen) { }
    private record LegacyIgnore(UUID player, UUID ignored) { }
    private record LegacyActivity(long id, long timestamp, UUID actor, String actorName, String action, String detail) { }
    private record LegacyPortal(String name, String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                String destinationType, String destinationRef, String destinationWorld,
                                Double destinationX, Double destinationY, Double destinationZ,
                                Float destinationYaw, Float destinationPitch, boolean enabled, int cooldown,
                                String permission, String cost, boolean particles, String fillType, String fillMaterial,
                                String particle, String particleMode, int particleCount, String soundEnter,
                                String soundArrive, float soundVolume, float soundPitch, String commands,
                                boolean insecure, String costCurrency) { }
    private record LegacyWarpUse(String warpName, UUID player, int uses) { }
    private record LegacyBack(UUID player, int index, String world, double x, double y, double z,
                              float yaw, float pitch, String reason, long timestamp) { }
    private record LegacyHome(UUID owner, String name, String nameKey, String description, String icon,
                              String world, double x, double y, double z, float yaw, float pitch,
                              boolean favorite, long createdAt) { }
    private record LegacySpawn(String key, String world, double x, double y, double z, float yaw, float pitch) { }

    private WarpLegacyImporter() { }

    public static void importIfPresent(SourceCorePlugin plugin) throws Exception {
        importHomes(plugin);
    }

    private static void importHomes(SourceCorePlugin plugin) throws Exception {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) return;
        Path legacyDirectory = plugins.resolve("SourceWarp").normalize();
        if (!legacyDirectory.startsWith(plugins) || Files.isSymbolicLink(legacyDirectory)
                || !Files.isDirectory(legacyDirectory, LinkOption.NOFOLLOW_LINKS)) return;

        Path configPath = legacyDirectory.resolve("config.yml");
        String databaseName = "sourcewarp.db";
        if (Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(configPath)) {
            YamlConfiguration legacyConfig = new YamlConfiguration();
            legacyConfig.load(configPath.toFile());
            databaseName = legacyConfig.getString("database.sqlite-file", "sourcewarp.db");
        }
        if (databaseName == null || databaseName.isBlank()) return;
        Path configuredName;
        try {
            configuredName = Path.of(databaseName);
        } catch (InvalidPathException invalidPath) {
            plugin.getLogger().warning("SourceWarp legacy import skipped: invalid database filename.");
            return;
        }
        if (configuredName.isAbsolute() || configuredName.getNameCount() != 1
                || !configuredName.getFileName().toString().equals(databaseName)
                || !databaseName.toLowerCase(Locale.ROOT).endsWith(".db")
                || databaseName.contains("/") || databaseName.contains("\\")) {
            plugin.getLogger().warning("SourceWarp legacy import skipped: unsafe database.sqlite-file path.");
            return;
        }

        Path databaseDirectory = legacyDirectory.resolve("database").normalize();
        if (!databaseDirectory.startsWith(legacyDirectory) || Files.isSymbolicLink(databaseDirectory)
                || !Files.isDirectory(databaseDirectory, LinkOption.NOFOLLOW_LINKS)) return;
        Path source = databaseDirectory.resolve(databaseName).normalize();
        if (!source.startsWith(databaseDirectory) || Files.isSymbolicLink(source)
                || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return;

        Path realSource = source.toRealPath(LinkOption.NOFOLLOW_LINKS);
        String sourcePath = realSource.toString();
        String sourceKey = "sourcewarp:full:v2:" + sourcePath;
        String fingerprintBefore = fingerprint(realSource);
        Database target = plugin.database();

        String previousHomesFingerprint = target.supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT source_fingerprint FROM sourcecore_legacy_imports WHERE source_key=?")) {
                query.setString(1, "sourcewarp:homes:v1:" + sourcePath);
                try (ResultSet row = query.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        }).join();
        if (previousHomesFingerprint != null && !previousHomesFingerprint.equals(fingerprintBefore)) {
            throw new SQLException("SourceWarp changed after the previous homes-only import. The expanded warp import cannot "
                    + "safely determine which legacy records were intentionally changed or deleted. Reconcile the source "
                    + "database and existing SourceCore data manually before starting this version.");
        }
        String existing = target.supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT source_fingerprint FROM sourcecore_legacy_imports WHERE source_key=?")) {
                query.setString(1, sourceKey);
                try (ResultSet row = query.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        }).join();
        if (existing != null) {
            if (!existing.equals(fingerprintBefore)) {
                plugin.getLogger().warning("SourceWarp database changed after its one-time full warp import. "
                        + "The source file remains untouched; no automatic re-import will be attempted.");
            } else {
                plugin.getLogger().info("SourceWarp full data import already recorded; skipping duplicate import.");
            }
            return;
        }

        List<LegacyHome> homes;
        List<LegacySpawn> spawns;
        List<LegacyServerWarp> serverWarps;
        List<LegacyPlayerWarp> playerWarps;
        List<LegacyServerFavorite> serverFavorites;
        List<LegacyPlayerFavorite> playerFavorites;
        List<LegacyRating> ratings;
        List<LegacyDailyVisit> dailyVisits;
        List<LegacyPlayerPreference> playerPreferences;
        List<LegacyIgnore> ignores;
        List<LegacyActivity> activities;
        List<LegacyPortal> portals;
        List<LegacyWarpUse> warpUses;
        List<LegacyBack> backHistory;
        try (Connection legacy = openReadOnly(realSource)) {
            legacy.setAutoCommit(false);
            if (!tableExists(legacy, "sw_homes")) {
                legacy.rollback();
                return;
            }
            long count;
            try (Statement statement = legacy.createStatement();
                 ResultSet row = statement.executeQuery("SELECT COUNT(*) FROM sw_homes")) {
                count = row.next() ? row.getLong(1) : 0L;
            }
            if (count > MAX_HOMES) {
                throw new SQLException("SourceWarp homes table exceeds the safe import cap of " + MAX_HOMES
                        + "; the legacy database was not modified.");
            }
            homes = new ArrayList<>((int) count);
            int invalid = 0;
            try (Statement statement = legacy.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT owner,name,description,icon,world,x,y,z,yaw,pitch,favorite,created_at "
                                 + "FROM sw_homes ORDER BY created_at ASC")) {
                while (rows.next()) {
                    try {
                        UUID owner = UUID.fromString(rows.getString(1));
                        String name = rows.getString(2);
                        if (name == null || name.isBlank() || name.length() > 32
                                || !name.matches("[\\p{L}\\p{N}_-]+")) {
                            throw new IllegalArgumentException("Invalid home name.");
                        }
                        String world = rows.getString(5);
                        if (world == null || world.isBlank() || world.length() > 64
                                || world.chars().anyMatch(Character::isISOControl)) {
                            throw new IllegalArgumentException("Invalid home world identifier.");
                        }
                        double x = rows.getDouble(6);
                        double y = rows.getDouble(7);
                        double z = rows.getDouble(8);
                        float yaw = rows.getFloat(9);
                        float pitch = rows.getFloat(10);
                        int favorite = rows.getInt(11);
                        long created = rows.getLong(12);
                        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                                || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                                || (favorite != 0 && favorite != 1) || created <= 0) {
                            throw new IllegalArgumentException("Invalid home location or metadata.");
                        }
                        Material material = Material.matchMaterial(rows.getString(4));
                        String icon = material != null && material.isItem() && !material.isAir()
                                ? material.name() : "RED_BED";
                        String description = rows.getString(3);
                        if (description == null) description = "";
                        if (description.length() > 128) description = description.substring(0, 128);
                        homes.add(new LegacyHome(owner, name, name.toLowerCase(Locale.ROOT), description, icon,
                                world, x, y, z, yaw, pitch, favorite == 1, created));
                    } catch (RuntimeException invalidRow) {
                        invalid++;
                        plugin.getLogger().log(Level.WARNING,
                                "Skipping corrupt SourceWarp home row " + rows.getRow() + "; legacy data preserved.", invalidRow);
                    }
                }
            }
            serverWarps = readServerWarps(plugin, legacy);
            playerWarps = readPlayerWarps(plugin, legacy);
            serverFavorites = readServerFavorites(plugin, legacy);
            playerFavorites = readPlayerFavorites(plugin, legacy);
            ratings = readRatings(plugin, legacy);
            dailyVisits = readDailyVisits(plugin, legacy);
            playerPreferences = readPlayerPreferences(plugin, legacy);
            ignores = readIgnores(plugin, legacy);
            activities = readActivities(plugin, legacy);
            portals = readPortals(plugin, legacy);
            warpUses = readWarpUses(plugin, legacy);
            backHistory = readBackHistory(plugin, legacy);
            spawns = new ArrayList<>();
            if (tableExists(legacy, "sw_spawns")) {
                try (Statement countStatement = legacy.createStatement();
                     ResultSet countRow = countStatement.executeQuery("SELECT COUNT(*) FROM sw_spawns")) {
                    if (countRow.next() && countRow.getInt(1) > MAX_SPAWNS) {
                        throw new SQLException("SourceWarp spawn table exceeds the safe import cap of " + MAX_SPAWNS + ".");
                    }
                }
                try (Statement statement = legacy.createStatement();
                     ResultSet rows = statement.executeQuery("SELECT skey,world,x,y,z,yaw,pitch FROM sw_spawns")) {
                    while (rows.next()) {
                        try {
                            String key = rows.getString(1);
                            String world = rows.getString(2);
                            double x = rows.getDouble(3);
                            double y = rows.getDouble(4);
                            double z = rows.getDouble(5);
                            float yaw = rows.getFloat(6);
                            float pitch = rows.getFloat(7);
                            if (key == null || key.isBlank() || key.length() > 80
                                    || !(key.equals("global") || key.startsWith("world:") || key.startsWith("group:"))
                                    || key.chars().anyMatch(Character::isISOControl)
                                    || world == null || world.isBlank() || world.length() > 64
                                    || world.chars().anyMatch(Character::isISOControl)
                                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                                    || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                                    || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                                throw new IllegalArgumentException("Invalid spawn data.");
                            }
                            spawns.add(new LegacySpawn(key, world, x, y, z, yaw, pitch));
                        } catch (RuntimeException invalidRow) {
                            plugin.getLogger().log(Level.WARNING,
                                    "Skipping corrupt SourceWarp spawn row " + rows.getRow() + "; legacy data preserved.", invalidRow);
                        }
                    }
                }
            }
            legacy.rollback();
            String fingerprintAfter = fingerprint(realSource);
            if (!fingerprintBefore.equals(fingerprintAfter)) {
                throw new SQLException("SourceWarp database changed during the homes import snapshot; retry after SourceWarp is stopped.");
            }
            if (invalid > 0) {
                plugin.getLogger().warning("SourceWarp homes import found " + invalid
                        + " invalid row(s); they remain untouched in the legacy database.");
            }
        }

        int imported = target.transaction(connection -> {
            int insertedHomes = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_homes(id,owner,name,name_key,world,x,y,z,yaw,pitch,"
                            + "description,icon,favorite,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (LegacyHome home : homes) {
                    insert.setString(1, UUID.randomUUID().toString());
                    insert.setString(2, home.owner().toString());
                    insert.setString(3, home.name());
                    insert.setString(4, home.nameKey());
                    insert.setString(5, home.world());
                    insert.setDouble(6, home.x());
                    insert.setDouble(7, home.y());
                    insert.setDouble(8, home.z());
                    insert.setFloat(9, home.yaw());
                    insert.setFloat(10, home.pitch());
                    insert.setString(11, home.description());
                    insert.setString(12, home.icon());
                    insert.setInt(13, home.favorite() ? 1 : 0);
                    insert.setLong(14, home.createdAt());
                    insert.setLong(15, home.createdAt());
                    insertedHomes += insert.executeUpdate();
                }
            }
            int insertedServerWarps = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_server_warps(id,name,name_key,world,x,y,z,yaw,pitch,created_by,created_at,"
                            + "display_name,description,icon,category,cost,cost_currency,permission,visibility,featured,cooldown,max_uses,visits,insecure) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (LegacyServerWarp warp : serverWarps) {
                    insert.setString(1, "legacy-server-warp:" + warp.name().toLowerCase(Locale.ROOT));
                    insert.setString(2, warp.name());
                    insert.setString(3, warp.name().toLowerCase(Locale.ROOT));
                    insert.setString(4, warp.world());
                    insert.setDouble(5, warp.x()); insert.setDouble(6, warp.y()); insert.setDouble(7, warp.z());
                    insert.setFloat(8, warp.yaw()); insert.setFloat(9, warp.pitch());
                    insert.setString(10, "legacy-import"); insert.setLong(11, warp.createdAt());
                    insert.setString(12, warp.displayName()); insert.setString(13, warp.description());
                    insert.setString(14, warp.icon()); insert.setString(15, warp.category());
                    insert.setString(16, warp.cost()); insert.setString(17, warp.costCurrency());
                    insert.setString(18, warp.permission()); insert.setString(19, warp.visibility());
                    insert.setInt(20, warp.featured() ? 1 : 0); insert.setInt(21, warp.cooldown());
                    insert.setInt(22, warp.maxUses()); insert.setLong(23, warp.visits());
                    insert.setInt(24, warp.insecure() ? 1 : 0);
                    insertedServerWarps += insert.executeUpdate();
                }
            }
            int insertedPlayerWarps = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_player_warps(id,owner_uuid,owner_name,name,name_key,world,x,y,z,yaw,pitch,"
                            + "is_public,visits,created_at,updated_at,description,icon,category,price,price_currency,active,suspended,earnings,earnings_currency,rating_sum,rating_count,favorites) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (LegacyPlayerWarp warp : playerWarps) {
                    insert.setString(1, warp.id()); insert.setString(2, warp.owner().toString());
                    insert.setString(3, warp.ownerName()); insert.setString(4, warp.name()); insert.setString(5, warp.nameKey());
                    insert.setString(6, warp.world()); insert.setDouble(7, warp.x()); insert.setDouble(8, warp.y());
                    insert.setDouble(9, warp.z()); insert.setFloat(10, warp.yaw()); insert.setFloat(11, warp.pitch());
                    insert.setInt(12, warp.isPublic() ? 1 : 0); insert.setLong(13, warp.visits());
                    insert.setLong(14, warp.createdAt()); insert.setLong(15, warp.createdAt());
                    insert.setString(16, warp.description()); insert.setString(17, warp.icon()); insert.setString(18, warp.category());
                    insert.setString(19, warp.price()); insert.setString(20, warp.priceCurrency());
                    insert.setInt(21, warp.active() ? 1 : 0); insert.setInt(22, warp.suspended() ? 1 : 0);
                    insert.setString(23, warp.earnings()); insert.setString(24, warp.earningsCurrency());
                    insert.setInt(25, warp.ratingSum()); insert.setInt(26, warp.ratingCount());
                    insert.setInt(27, warp.favorites());
                    insertedPlayerWarps += insert.executeUpdate();
                }
            }
            try (PreparedStatement earnings = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_player_earnings(warp_id,currency,amount) VALUES(?,?,?)")) {
                for (LegacyPlayerWarp warp : playerWarps) {
                    earnings.setString(1, warp.id());
                    earnings.setString(2, warp.earningsCurrency());
                    earnings.setString(3, warp.earnings());
                    earnings.executeUpdate();
                }
            }
            int insertedSpawns = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_spawns(spawn_key,world,x,y,z,yaw,pitch,set_by,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)")) {
                for (LegacySpawn spawn : spawns) {
                    insert.setString(1, spawn.key());
                    insert.setString(2, spawn.world());
                    insert.setDouble(3, spawn.x());
                    insert.setDouble(4, spawn.y());
                    insert.setDouble(5, spawn.z());
                    insert.setFloat(6, spawn.yaw());
                    insert.setFloat(7, spawn.pitch());
                    insert.setString(8, "legacy-import");
                    insert.setLong(9, System.currentTimeMillis());
                    insertedSpawns += insert.executeUpdate();
                }
            }
            int insertedAuxiliary = insertAuxiliary(connection, serverFavorites, playerFavorites, ratings,
                    dailyVisits, playerPreferences, ignores, activities);
            int insertedPortals = insertPortals(connection, portals);
            int insertedUses = insertWarpUses(connection, warpUses);
            int insertedBack = insertBackHistory(connection, backHistory);
            int importedRows = insertedHomes + insertedSpawns + insertedServerWarps + insertedPlayerWarps
                    + insertedAuxiliary + insertedPortals + insertedUses + insertedBack;
            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_legacy_imports(source_key,imported_at,imported_rows,source_path,source_fingerprint) "
                            + "VALUES(?,?,?,?,?)")) {
                marker.setString(1, sourceKey);
                marker.setLong(2, System.currentTimeMillis());
                marker.setInt(3, importedRows);
                marker.setString(4, sourcePath);
                marker.setString(5, fingerprintBefore);
                marker.executeUpdate();
            }
            return importedRows;
        }).join();
        plugin.getLogger().info("Imported " + imported + " SourceWarp home, spawn, server-warp and player-warp record(s) into SourceCore. "
                + "The legacy database was opened read-only and left unchanged.");
    }

    private static List<LegacyServerWarp> readServerWarps(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyServerWarp> result = new ArrayList<>();
        String currency = warpCurrency(plugin);
        if (!tableExists(legacy, "sw_server_warps")) return result;
        try (Statement count = legacy.createStatement();
             ResultSet row = count.executeQuery("SELECT COUNT(*) FROM sw_server_warps")) {
            if (row.next() && row.getLong(1) > MAX_WARPS) {
                throw new SQLException("SourceWarp server-warps table exceeds the safe import cap.");
            }
        }
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT name,display_name,description,icon,category,world,x,y,z,yaw,pitch,"
                     + "cost,permission,visibility,featured,cooldown,max_uses,visits,created_at,insecure "
                     + "FROM sw_server_warps ORDER BY created_at ASC")) {
            while (rows.next()) {
                try {
                    String name = rows.getString(1);
                    String display = rows.getString(2);
                    String description = rows.getString(3);
                    String category = rows.getString(5);
                    String world = rows.getString(6);
                    String permission = rows.getString(13);
                    String visibility = rows.getString(14);
                    double x = rows.getDouble(7), y = rows.getDouble(8), z = rows.getDouble(9);
                    float yaw = rows.getFloat(10), pitch = rows.getFloat(11);
                    double cost = rows.getDouble(12);
                    int featured = rows.getInt(15), cooldown = rows.getInt(16), maxUses = rows.getInt(17);
                    long visits = rows.getLong(18), created = rows.getLong(19);
                    int insecure = rows.getInt(20);
                    if (name == null || !name.matches("[\\p{L}\\p{N}_-]{1,48}")
                            || display == null || display.isBlank() || display.length() > 64
                            || description == null || description.length() > 256
                            || category == null || category.isBlank() || category.length() > 32
                            || world == null || world.isBlank() || world.length() > 64
                            || permission == null || permission.length() > 128
                            || visibility == null || !List.of("PUBLIC", "PRIVATE", "RESTRICTED").contains(visibility.toUpperCase(Locale.ROOT))
                            || !validLocation(x, y, z, yaw, pitch) || !Double.isFinite(cost) || cost < 0 || cost > 1_000_000_000_000d
                            || (featured != 0 && featured != 1) || cooldown < 0 || maxUses < 0
                            || visits < 0 || created <= 0 || (insecure != 0 && insecure != 1)) {
                        throw new IllegalArgumentException("Invalid server warp fields.");
                    }
                    Material material = Material.matchMaterial(rows.getString(4));
                    String icon = material != null && material.isItem() && !material.isAir()
                            ? material.name() : "ENDER_PEARL";
                    result.add(new LegacyServerWarp(name, display, description, icon, category, world,
                            x, y, z, yaw, pitch, java.math.BigDecimal.valueOf(cost).stripTrailingZeros().toPlainString(),
                            permission, visibility.toUpperCase(Locale.ROOT), featured == 1, cooldown,
                            maxUses, visits, created, insecure == 1, currency));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING,
                            "Skipping corrupt SourceWarp server warp row " + rows.getRow() + "; legacy data preserved.", invalid);
                }
            }
        }
        return result;
    }

    private static List<LegacyPlayerWarp> readPlayerWarps(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyPlayerWarp> result = new ArrayList<>();
        String currency = warpCurrency(plugin);
        if (!tableExists(legacy, "sw_player_warps")) return result;
        try (Statement count = legacy.createStatement();
             ResultSet row = count.executeQuery("SELECT COUNT(*) FROM sw_player_warps")) {
            if (row.next() && row.getLong(1) > MAX_WARPS) {
                throw new SQLException("SourceWarp player-warps table exceeds the safe import cap.");
            }
        }
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,owner,owner_name,name,name_key,description,icon,category,world,"
                     + "x,y,z,yaw,pitch,price,is_public,active,suspended,visits,earnings,created_at,rating_sum,rating_count,favorites "
                     + "FROM sw_player_warps ORDER BY created_at ASC")) {
            while (rows.next()) {
                try {
                    String rawId = rows.getString(1);
                    UUID owner = UUID.fromString(rows.getString(2));
                    String ownerName = rows.getString(3), name = rows.getString(4), nameKey = rows.getString(5);
                    String description = rows.getString(6), category = rows.getString(8), world = rows.getString(9);
                    double x = rows.getDouble(10), y = rows.getDouble(11), z = rows.getDouble(12);
                    float yaw = rows.getFloat(13), pitch = rows.getFloat(14);
                    double price = rows.getDouble(15);
                    int isPublic = rows.getInt(16), active = rows.getInt(17), suspended = rows.getInt(18);
                    long visits = rows.getLong(19);
                    double earnings = rows.getDouble(20);
                    long created = rows.getLong(21);
                    int ratingSum = rows.getInt(22), ratingCount = rows.getInt(23), favorites = rows.getInt(24);
                    if (rawId == null || rawId.isBlank() || rawId.length() > 32
                            || ownerName == null || ownerName.isBlank() || ownerName.length() > 32
                            || ownerName.chars().anyMatch(Character::isISOControl)
                            || name == null || !name.matches("[\\p{L}\\p{N}_-]{1,48}")
                            || nameKey == null || !nameKey.equals(name.toLowerCase(Locale.ROOT))
                            || description == null || description.length() > 256
                            || category == null || category.isBlank() || category.length() > 32
                            || world == null || world.isBlank() || world.length() > 64
                            || !validLocation(x, y, z, yaw, pitch) || !Double.isFinite(price) || price < 0 || price > 1_000_000_000_000d
                            || !Double.isFinite(earnings) || earnings < 0 || earnings > 1_000_000_000_000_000d
                            || (isPublic != 0 && isPublic != 1) || (active != 0 && active != 1)
                            || (suspended != 0 && suspended != 1) || visits < 0 || created <= 0
                            || ratingSum < 0 || ratingCount < 0 || (long) ratingSum > (long) ratingCount * 5L
                            || favorites < 0) {
                        throw new IllegalArgumentException("Invalid player warp fields.");
                    }
                    Material material = Material.matchMaterial(rows.getString(7));
                    String icon = material != null && material.isItem() && !material.isAir()
                            ? material.name() : "ENDER_PEARL";
                    result.add(new LegacyPlayerWarp("legacy-player-warp:" + rawId, owner, ownerName, name,
                            nameKey, description, icon, category, world, x, y, z, yaw, pitch,
                            java.math.BigDecimal.valueOf(price).stripTrailingZeros().toPlainString(),
                            isPublic == 1, active == 1, suspended == 1, visits,
                            java.math.BigDecimal.valueOf(earnings).stripTrailingZeros().toPlainString(),
                            created, ratingSum, ratingCount, favorites, currency, currency));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING,
                            "Skipping corrupt SourceWarp player warp row " + rows.getRow() + "; legacy data preserved.", invalid);
                }
            }
        }
        return result;
    }

    private static String warpCurrency(SourceCorePlugin plugin) throws SQLException {
        String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
        if (currency == null) throw new SQLException("warps.yml economy.currency is missing.");
        String normalized = currency.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9_-]{1,32}")) {
            throw new SQLException("warps.yml economy.currency is invalid.");
        }
        return normalized;
    }

    private static void ensureRowCap(Connection connection, String table, int maximum) throws SQLException {
        if (!table.matches("sw_[a-z0-9_]+")) throw new SQLException("Unsafe legacy table identifier.");
        try (Statement count = connection.createStatement();
             ResultSet row = count.executeQuery("SELECT COUNT(*) FROM " + table)) {
            if (row.next() && row.getLong(1) > maximum) {
                throw new SQLException("Legacy table " + table + " exceeds the safe import cap of " + maximum
                        + "; the source database was preserved without changes.");
            }
        }
    }

    private static List<LegacyServerFavorite> readServerFavorites(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyServerFavorite> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_server_favorites")) return values;
        ensureRowCap(legacy, "sw_server_favorites", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT player,warp_name FROM sw_server_favorites")) {
            while (rows.next()) {
                try {
                    UUID player = UUID.fromString(rows.getString(1));
                    String warp = rows.getString(2);
                    if (warp == null || !warp.matches("[\\p{L}\\p{N}_-]{1,48}")) throw new IllegalArgumentException("Invalid warp name.");
                    values.add(new LegacyServerFavorite(player, warp));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp server favorite row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyPlayerFavorite> readPlayerFavorites(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyPlayerFavorite> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_favorites")) return values;
        ensureRowCap(legacy, "sw_favorites", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT player,warp_id,created_at FROM sw_favorites")) {
            while (rows.next()) {
                try {
                    UUID player = UUID.fromString(rows.getString(1));
                    String warpId = rows.getString(2);
                    long created = rows.getLong(3);
                    if (warpId == null || warpId.isBlank() || warpId.length() > 32 || created <= 0)
                        throw new IllegalArgumentException("Invalid player favorite.");
                    values.add(new LegacyPlayerFavorite(player, "legacy-player-warp:" + warpId, created));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp player favorite row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyRating> readRatings(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyRating> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_ratings")) return values;
        ensureRowCap(legacy, "sw_ratings", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT warp_id,player,stars,created_at FROM sw_ratings")) {
            while (rows.next()) {
                try {
                    String warpId = rows.getString(1);
                    UUID player = UUID.fromString(rows.getString(2));
                    int stars = rows.getInt(3);
                    long created = rows.getLong(4);
                    if (warpId == null || warpId.isBlank() || warpId.length() > 32
                            || stars < 1 || stars > 5 || created <= 0) throw new IllegalArgumentException("Invalid rating.");
                    values.add(new LegacyRating("legacy-player-warp:" + warpId, player, stars, created));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp rating row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyDailyVisit> readDailyVisits(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyDailyVisit> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_visit_daily")) return values;
        ensureRowCap(legacy, "sw_visit_daily", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT warp_id,day,visits FROM sw_visit_daily")) {
            while (rows.next()) {
                String id = rows.getString(1);
                int day = rows.getInt(2), visits = rows.getInt(3);
                if (id != null && !id.isBlank() && id.length() <= 32 && day >= 0 && visits >= 0)
                    values.add(new LegacyDailyVisit("legacy-player-warp:" + id, day, visits));
                else plugin.getLogger().warning("Skipping invalid SourceWarp daily-visit row " + rows.getRow() + ".");
            }
        }
        return values;
    }

    private static List<LegacyPlayerPreference> readPlayerPreferences(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyPlayerPreference> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_players")) return values;
        ensureRowCap(legacy, "sw_players", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT uuid,name,language,tp_enabled,last_seen FROM sw_players")) {
            while (rows.next()) {
                try {
                    UUID player = UUID.fromString(rows.getString(1));
                    String name = rows.getString(2), language = rows.getString(3);
                    int enabled = rows.getInt(4); long seen = rows.getLong(5);
                    if (name == null || name.isBlank() || name.length() > 32 || (enabled != 0 && enabled != 1) || seen < 0
                            || (language != null && language.length() > 8)) throw new IllegalArgumentException("Invalid player preferences.");
                    values.add(new LegacyPlayerPreference(player, name, language, enabled == 1, seen));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp player preference row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyIgnore> readIgnores(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyIgnore> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_tp_ignore")) return values;
        ensureRowCap(legacy, "sw_tp_ignore", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT player,ignored FROM sw_tp_ignore")) {
            while (rows.next()) {
                try {
                    UUID player = UUID.fromString(rows.getString(1)), ignored = UUID.fromString(rows.getString(2));
                    if (player.equals(ignored)) throw new IllegalArgumentException("Self-ignore is invalid.");
                    values.add(new LegacyIgnore(player, ignored));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp ignore row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyActivity> readActivities(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyActivity> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_activity")) return values;
        ensureRowCap(legacy, "sw_activity", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,ts,actor,actor_name,action,detail FROM sw_activity ORDER BY id")) {
            while (rows.next()) {
                try {
                    String actorText = rows.getString(3);
                    UUID actor = actorText == null || actorText.isBlank() ? null : UUID.fromString(actorText);
                    String actorName = rows.getString(4), action = rows.getString(5), detail = rows.getString(6);
                    long id = rows.getLong(1), ts = rows.getLong(2);
                    if (id <= 0 || ts <= 0 || (actorName != null && actorName.length() > 32)
                            || action == null || action.isBlank() || action.length() > 32
                            || detail == null || detail.length() > 256) throw new IllegalArgumentException("Invalid activity row.");
                    values.add(new LegacyActivity(id, ts, actor, actorName, action, detail));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp activity row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyWarpUse> readWarpUses(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyWarpUse> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_warp_uses")) return values;
        ensureRowCap(legacy, "sw_warp_uses", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT warp,player,uses FROM sw_warp_uses")) {
            while (rows.next()) {
                try {
                    String warp = rows.getString(1);
                    UUID player = UUID.fromString(rows.getString(2));
                    int uses = rows.getInt(3);
                    if (warp == null || !warp.matches("[\\p{L}\\p{N}_-]{1,48}") || uses < 0)
                        throw new IllegalArgumentException("Invalid warp use counter.");
                    values.add(new LegacyWarpUse(warp.toLowerCase(Locale.ROOT), player, uses));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp usage row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static List<LegacyBack> readBackHistory(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyBack> values = new ArrayList<>();
        if (!tableExists(legacy, "sw_back")) return values;
        ensureRowCap(legacy, "sw_back", MAX_AUX_ROWS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT player,idx,world,x,y,z,yaw,pitch,reason,ts FROM sw_back ORDER BY player,idx")) {
            while (rows.next()) {
                try {
                    UUID player = UUID.fromString(rows.getString(1));
                    int index = rows.getInt(2);
                    String world = rows.getString(3);
                    double x = rows.getDouble(4), y = rows.getDouble(5), z = rows.getDouble(6);
                    float yaw = rows.getFloat(7), pitch = rows.getFloat(8);
                    String reason = rows.getString(9);
                    long timestamp = rows.getLong(10);
                    if (index < 0 || index > 1000 || world == null || world.isBlank() || world.length() > 64
                            || !validLocation(x, y, z, yaw, pitch) || reason == null || reason.length() > 16
                            || timestamp <= 0) throw new IllegalArgumentException("Invalid back-history row.");
                    values.add(new LegacyBack(player, index, world, x, y, z, yaw, pitch, reason, timestamp));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp back-history row " + rows.getRow(), invalid);
                }
            }
        }
        return values;
    }

    private static int insertWarpUses(Connection connection, List<LegacyWarpUse> uses) throws SQLException {
        int inserted = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_server_uses(warp_name,player_uuid,uses) VALUES(?,?,?)")) {
            for (LegacyWarpUse value : uses) {
                ps.setString(1, value.warpName()); ps.setString(2, value.player().toString());
                ps.setInt(3, value.uses()); inserted += ps.executeUpdate();
            }
        }
        return inserted;
    }

    private static int insertBackHistory(Connection connection, List<LegacyBack> history) throws SQLException {
        int inserted = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_back_history(owner,idx,world,x,y,z,yaw,pitch,reason,created_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            for (LegacyBack value : history) {
                ps.setString(1, value.player().toString()); ps.setInt(2, value.index());
                ps.setString(3, value.world()); ps.setDouble(4, value.x()); ps.setDouble(5, value.y());
                ps.setDouble(6, value.z()); ps.setFloat(7, value.yaw()); ps.setFloat(8, value.pitch());
                ps.setString(9, value.reason()); ps.setLong(10, value.timestamp());
                inserted += ps.executeUpdate();
            }
        }
        return inserted;
    }

    private static List<LegacyPortal> readPortals(SourceCorePlugin plugin, Connection legacy) throws SQLException {
        List<LegacyPortal> values = new ArrayList<>();
        String currency = warpCurrency(plugin);
        if (!tableExists(legacy, "sw_portals")) return values;
        ensureRowCap(legacy, "sw_portals", MAX_WARPS);
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT name,world,min_x,min_y,min_z,max_x,max_y,max_z,dest_type,dest_ref,"
                     + "dest_world,dest_x,dest_y,dest_z,dest_yaw,dest_pitch,enabled,cooldown,permission,cost,particles,"
                     + "fill_type,fill_material,particle,particle_mode,particle_count,sound_enter,sound_arrive,sound_volume,"
                     + "sound_pitch,commands,insecure FROM sw_portals")) {
            while (rows.next()) {
                try {
                    String name = rows.getString(1), world = rows.getString(2);
                    int minX = rows.getInt(3), minY = rows.getInt(4), minZ = rows.getInt(5);
                    int maxX = rows.getInt(6), maxY = rows.getInt(7), maxZ = rows.getInt(8);
                    String destType = rows.getString(9), destRef = rows.getString(10), destWorld = rows.getString(11);
                    Double dx = nullableDouble(rows, 12), dy = nullableDouble(rows, 13), dz = nullableDouble(rows, 14);
                    Float dyaw = nullableFloat(rows, 15), dpitch = nullableFloat(rows, 16);
                    int enabled = rows.getInt(17), cooldown = rows.getInt(18);
                    String permission = rows.getString(19);
                    double cost = rows.getDouble(20);
                    int particles = rows.getInt(21);
                    String fillType = rows.getString(22), fillMaterial = rows.getString(23);
                    String particle = rows.getString(24), particleMode = rows.getString(25);
                    int particleCount = rows.getInt(26);
                    String soundEnter = rows.getString(27), soundArrive = rows.getString(28);
                    float soundVolume = rows.getFloat(29), soundPitch = rows.getFloat(30);
                    String commands = rows.getString(31);
                    int insecure = rows.getInt(32);
                    long volume;
                    try {
                        volume = Math.multiplyExact(Math.multiplyExact((long) maxX - minX + 1L,
                                (long) maxY - minY + 1L), (long) maxZ - minZ + 1L);
                    } catch (ArithmeticException overflow) {
                        volume = Long.MAX_VALUE;
                    }
                    if (volume <= 0 || volume > 100_000_000L
                            || name == null || !name.matches("[\\p{L}\\p{N}_-]{1,48}")
                            || world == null || world.isBlank() || world.length() > 64
                            || minX > maxX || minY > maxY || minZ > maxZ
                            || minY < -4096 || maxY > 4096
                            || Math.abs((long) minX) > 30_000_000L || Math.abs((long) maxX) > 30_000_000L
                            || Math.abs((long) minZ) > 30_000_000L || Math.abs((long) maxZ) > 30_000_000L
                            || destType == null || !List.of("WARP", "PLAYER_WARP", "SPAWN", "WORLD_SPAWN", "LOCATION", "NONE")
                                    .contains(destType.toUpperCase(Locale.ROOT))
                            || destRef == null || destRef.length() > 128
                            || (destWorld != null && (destWorld.isBlank() || destWorld.length() > 64))
                            || !validOptionalLocation(destWorld, dx, dy, dz, dyaw, dpitch)
                            || (enabled != 0 && enabled != 1) || cooldown < 0 || cooldown > 86_400
                            || permission == null || permission.length() > 128
                            || !Double.isFinite(cost) || cost < 0 || cost > 1_000_000_000_000d || (particles != 0 && particles != 1)
                            || !List.of("NONE", "WATER", "LAVA", "NETHER_PORTAL", "END_PORTAL", "END_GATEWAY", "COBWEB")
                                    .contains(fillType.toUpperCase(Locale.ROOT))
                            || fillMaterial == null || fillMaterial.length() > 64
                            || particle == null || particle.length() > 64
                            || !List.of("EDGES", "FILL").contains(particleMode.toUpperCase(Locale.ROOT))
                            || particleCount < 1 || particleCount > 50
                            || soundEnter == null || soundEnter.length() > 100
                            || soundArrive == null || soundArrive.length() > 100
                            || !Float.isFinite(soundVolume) || soundVolume < 0 || soundVolume > 10
                            || !Float.isFinite(soundPitch) || soundPitch < 0 || soundPitch > 10
                            || commands == null || commands.length() > 4000
                            || (insecure != 0 && insecure != 1)) {
                        throw new IllegalArgumentException("Invalid portal fields.");
                    }
                    name = name.toLowerCase(Locale.ROOT);
                    values.add(new LegacyPortal(name, world, minX, minY, minZ, maxX, maxY, maxZ,
                            destType.toUpperCase(Locale.ROOT), destRef, destWorld, dx, dy, dz, dyaw, dpitch,
                            enabled == 1, cooldown, permission,
                            java.math.BigDecimal.valueOf(cost).stripTrailingZeros().toPlainString(), particles == 1,
                            fillType.toUpperCase(Locale.ROOT), fillMaterial, particle, particleMode.toUpperCase(Locale.ROOT),
                            particleCount, soundEnter, soundArrive, soundVolume, soundPitch, commands, insecure == 1, currency));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt SourceWarp portal row " + rows.getRow()
                            + "; legacy data preserved.", invalid);
                }
            }
        }
        return values;
    }

    private static Double nullableDouble(ResultSet rows, int index) throws SQLException {
        double value = rows.getDouble(index);
        return rows.wasNull() ? null : value;
    }

    private static Float nullableFloat(ResultSet rows, int index) throws SQLException {
        float value = rows.getFloat(index);
        return rows.wasNull() ? null : value;
    }

    private static boolean validOptionalLocation(String world, Double x, Double y, Double z, Float yaw, Float pitch) {
        if (world == null) return x == null && y == null && z == null && yaw == null && pitch == null;
        return x != null && y != null && z != null && yaw != null && pitch != null
                && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000
                && y >= -4096 && y <= 4096
                && Float.isFinite(yaw) && Float.isFinite(pitch);
    }

    private static int insertPortals(Connection connection, List<LegacyPortal> portals) throws SQLException {
        int inserted = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_portals(name,world,min_x,min_y,min_z,max_x,max_y,max_z,dest_type,dest_ref,"
                        + "dest_world,dest_x,dest_y,dest_z,dest_yaw,dest_pitch,enabled,cooldown,permission,cost,cost_currency,particles,insecure,"
                        + "fill_type,fill_material,particle,particle_mode,particle_count,sound_enter,sound_arrive,sound_volume,sound_pitch,commands) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (LegacyPortal portal : portals) {
                ps.setString(1, portal.name()); ps.setString(2, portal.world());
                ps.setInt(3, portal.minX()); ps.setInt(4, portal.minY()); ps.setInt(5, portal.minZ());
                ps.setInt(6, portal.maxX()); ps.setInt(7, portal.maxY()); ps.setInt(8, portal.maxZ());
                ps.setString(9, portal.destinationType()); ps.setString(10, portal.destinationRef());
                if (portal.destinationWorld() == null) {
                    ps.setNull(11, java.sql.Types.VARCHAR); ps.setNull(12, java.sql.Types.REAL);
                    ps.setNull(13, java.sql.Types.REAL); ps.setNull(14, java.sql.Types.REAL);
                    ps.setNull(15, java.sql.Types.REAL); ps.setNull(16, java.sql.Types.REAL);
                } else {
                    ps.setString(11, portal.destinationWorld()); ps.setDouble(12, portal.destinationX());
                    ps.setDouble(13, portal.destinationY()); ps.setDouble(14, portal.destinationZ());
                    ps.setFloat(15, portal.destinationYaw()); ps.setFloat(16, portal.destinationPitch());
                }
                ps.setInt(17, portal.enabled() ? 1 : 0); ps.setInt(18, portal.cooldown());
                ps.setString(19, portal.permission()); ps.setString(20, portal.cost());
                ps.setString(21, portal.costCurrency());
                ps.setInt(22, portal.particles() ? 1 : 0); ps.setInt(23, portal.insecure() ? 1 : 0);
                ps.setString(24, portal.fillType()); ps.setString(25, portal.fillMaterial());
                ps.setString(26, portal.particle()); ps.setString(27, portal.particleMode());
                ps.setInt(28, portal.particleCount()); ps.setString(29, portal.soundEnter());
                ps.setString(30, portal.soundArrive()); ps.setFloat(31, portal.soundVolume());
                ps.setFloat(32, portal.soundPitch()); ps.setString(33, portal.commands());
                inserted += ps.executeUpdate();
            }
        }
        return inserted;
    }

    private static int insertAuxiliary(Connection connection, List<LegacyServerFavorite> serverFavorites,
                                        List<LegacyPlayerFavorite> playerFavorites, List<LegacyRating> ratings,
                                        List<LegacyDailyVisit> dailyVisits, List<LegacyPlayerPreference> preferences,
                                        List<LegacyIgnore> ignores, List<LegacyActivity> activities) throws SQLException {
        int count = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_server_favorites(player_uuid,warp_name) VALUES(?,?)")) {
            for (LegacyServerFavorite value : serverFavorites) {
                ps.setString(1, value.player().toString()); ps.setString(2, value.warpName().toLowerCase(Locale.ROOT));
                count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_player_favorites(player_uuid,warp_id,created_at) VALUES(?,?,?)")) {
            for (LegacyPlayerFavorite value : playerFavorites) {
                ps.setString(1, value.player().toString()); ps.setString(2, value.warpId()); ps.setLong(3, value.createdAt());
                count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_player_ratings(warp_id,player_uuid,stars,created_at) VALUES(?,?,?,?)")) {
            for (LegacyRating value : ratings) {
                ps.setString(1, value.warpId()); ps.setString(2, value.player().toString());
                ps.setInt(3, value.stars()); ps.setLong(4, value.createdAt()); count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_visit_daily(warp_id,day,visits) VALUES(?,?,?)")) {
            for (LegacyDailyVisit value : dailyVisits) {
                ps.setString(1, value.warpId()); ps.setInt(2, value.day()); ps.setInt(3, value.visits());
                count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_player_preferences(player_uuid,language,tp_enabled,last_seen) VALUES(?,?,?,?)")) {
            for (LegacyPlayerPreference value : preferences) {
                ps.setString(1, value.player().toString()); ps.setString(2, value.language());
                ps.setInt(3, value.tpEnabled() ? 1 : 0); ps.setLong(4, value.lastSeen()); count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_tp_ignores(player_uuid,ignored_uuid) VALUES(?,?)")) {
            for (LegacyIgnore value : ignores) {
                ps.setString(1, value.player().toString()); ps.setString(2, value.ignored().toString()); count += ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO sourcecore_warp_activity(id,created_at,actor_uuid,actor_name,action,detail) VALUES(?,?,?,?,?,?)")) {
            for (LegacyActivity value : activities) {
                ps.setLong(1, value.id()); ps.setLong(2, value.timestamp());
                if (value.actor() == null) ps.setNull(3, java.sql.Types.VARCHAR); else ps.setString(3, value.actor().toString());
                ps.setString(4, value.actorName()); ps.setString(5, value.action()); ps.setString(6, value.detail());
                count += ps.executeUpdate();
            }
        }
        return count;
    }

    private static boolean validLocation(double x, double y, double z, float yaw, float pitch) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000
                && Double.isFinite(yaw) && Double.isFinite(pitch);
    }

    private static Connection openReadOnly(Path source) throws Exception {
        Class<?> type = Class.forName("dev.sourcecore.lib.sqlite.JDBC", true, WarpLegacyImporter.class.getClassLoader());
        Driver driver = (Driver) type.getDeclaredConstructor().newInstance();
        Properties properties = new Properties();
        properties.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        Connection connection = driver.connect("jdbc:sqlite:" + source.toAbsolutePath(), properties);
        if (connection == null) throw new SQLException("SQLite JDBC refused the SourceWarp database URL.");
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA query_only=ON");
            statement.execute("PRAGMA busy_timeout=5000");
        } catch (SQLException failure) {
            try { connection.close(); } catch (SQLException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
        return connection;
    }

    private static boolean tableExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static String fingerprint(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, file);
            Path wal = file.resolveSibling(file.getFileName() + "-wal");
            if (Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(wal)) {
                updateDigest(digest, wal);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }

    private static void updateDigest(MessageDigest digest, Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) if (read > 0) digest.update(buffer, 0, read);
        }
    }
}
