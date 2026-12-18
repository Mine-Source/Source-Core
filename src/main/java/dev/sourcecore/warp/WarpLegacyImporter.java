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

    private record LegacyServerWarp(String name, String displayName, String description, String icon,
                                    String category, String world, double x, double y, double z,
                                    float yaw, float pitch, String cost, String permission, String visibility,
                                    boolean featured, int cooldown, int maxUses, long visits, long createdAt,
                                    boolean insecure) { }
    private record LegacyPlayerWarp(String id, UUID owner, String ownerName, String name, String nameKey,
                                    String description, String icon, String category, String world,
                                    double x, double y, double z, float yaw, float pitch, String price,
                                    boolean isPublic, boolean active, boolean suspended, long visits,
                                    String earnings, long createdAt, int ratingSum, int ratingCount,
                                    int favorites) { }
    private record LegacyHome(UUID owner, String name, String nameKey, String description, String icon,
                              String world, double x, double y, double z, float yaw, float pitch,
                              boolean favorite, long createdAt) { }
    private record LegacySpawn(String key, String world, double x, double y, double z, float yaw, float pitch) { }

    private WarpLegacyImporter() { }

    public static void importIfPresent(SourceCorePlugin plugin) {
        try {
            importHomes(plugin);
        } catch (Exception failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "SourceWarp data import failed. SourceCore will continue; the legacy database was not modified.", failure);
        }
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
            plugin.getLogger().warning("SourceWarp changed after the previous homes import. The expanded warp import was skipped "
                    + "to avoid restoring deleted or superseded records; reconcile legacy changes manually.");
            return;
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
                            + "display_name,description,icon,category,cost,permission,visibility,featured,cooldown,max_uses,visits,insecure) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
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
                    insert.setString(16, warp.cost()); insert.setString(17, warp.permission());
                    insert.setString(18, warp.visibility()); insert.setInt(19, warp.featured() ? 1 : 0);
                    insert.setInt(20, warp.cooldown()); insert.setInt(21, warp.maxUses());
                    insert.setLong(22, warp.visits()); insert.setInt(23, warp.insecure() ? 1 : 0);
                    insertedServerWarps += insert.executeUpdate();
                }
            }
            int insertedPlayerWarps = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_warp_player_warps(id,owner_uuid,owner_name,name,name_key,world,x,y,z,yaw,pitch,"
                            + "is_public,visits,created_at,updated_at,description,icon,category,price,active,suspended,earnings,rating_sum,rating_count,favorites) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (LegacyPlayerWarp warp : playerWarps) {
                    insert.setString(1, warp.id()); insert.setString(2, warp.owner().toString());
                    insert.setString(3, warp.ownerName()); insert.setString(4, warp.name()); insert.setString(5, warp.nameKey());
                    insert.setString(6, warp.world()); insert.setDouble(7, warp.x()); insert.setDouble(8, warp.y());
                    insert.setDouble(9, warp.z()); insert.setFloat(10, warp.yaw()); insert.setFloat(11, warp.pitch());
                    insert.setInt(12, warp.isPublic() ? 1 : 0); insert.setLong(13, warp.visits());
                    insert.setLong(14, warp.createdAt()); insert.setLong(15, warp.createdAt());
                    insert.setString(16, warp.description()); insert.setString(17, warp.icon()); insert.setString(18, warp.category());
                    insert.setString(19, warp.price()); insert.setInt(20, warp.active() ? 1 : 0);
                    insert.setInt(21, warp.suspended() ? 1 : 0); insert.setString(22, warp.earnings());
                    insert.setInt(23, warp.ratingSum()); insert.setInt(24, warp.ratingCount()); insert.setInt(25, warp.favorites());
                    insertedPlayerWarps += insert.executeUpdate();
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
            int importedRows = insertedHomes + insertedSpawns + insertedServerWarps + insertedPlayerWarps;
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
                            || visibility == null || !List.of("PUBLIC", "PRIVATE", "HIDDEN").contains(visibility.toUpperCase(Locale.ROOT))
                            || !validLocation(x, y, z, yaw, pitch) || !Double.isFinite(cost) || cost < 0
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
                            maxUses, visits, created, insecure == 1));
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
                            || name == null || !name.matches("[\\p{L}\\p{N}_-]{1,48}")
                            || nameKey == null || !nameKey.equals(name.toLowerCase(Locale.ROOT))
                            || description == null || description.length() > 256
                            || category == null || category.isBlank() || category.length() > 32
                            || world == null || world.isBlank() || world.length() > 64
                            || !validLocation(x, y, z, yaw, pitch) || !Double.isFinite(price) || price < 0
                            || !Double.isFinite(earnings) || earnings < 0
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
                            created, ratingSum, ratingCount, favorites));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().log(Level.WARNING,
                            "Skipping corrupt SourceWarp player warp row " + rows.getRow() + "; legacy data preserved.", invalid);
                }
            }
        }
        return result;
    }

    private static boolean validLocation(double x, double y, double z, float yaw, float pitch) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000
                && Double.isFinite(yaw) && Double.isFinite(pitch);
    }

    private static Connection openReadOnly(Path source) throws Exception {
        Class<?> type = Class.forName("org.sqlite.JDBC", true, WarpLegacyImporter.class.getClassLoader());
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
