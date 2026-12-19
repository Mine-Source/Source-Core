package dev.sourcecore.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.util.Platform;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Durable personal-home storage and safe, non-blocking destination teleportation. */
public final class HomeService {
    public record Home(String id, UUID owner, String name, String world, double x, double y, double z,
                       float yaw, float pitch, String description, String icon, boolean favorite, long createdAt) { }
    private record BackLocation(String world, double x, double y, double z, float yaw, float pitch) { }
    private record BackEntry(BackLocation location, String reason, long createdAt) { }

    private static final Map<Integer, List<int[]>> SAFE_OFFSETS = new ConcurrentHashMap<>();

    private final SourceCorePlugin plugin;
    private final Map<UUID, List<Home>> cache = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> teleporting = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> internalTeleports = ConcurrentHashMap.newKeySet();

    public HomeService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public List<String> cachedNames(UUID owner) {
        return cache.getOrDefault(owner, List.of()).stream().map(Home::name).toList();
    }

    public CompletableFuture<List<Home>> list(UUID owner) {
        return plugin.database().supply(connection -> {
            List<Home> homes = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,name,world,x,y,z,yaw,pitch,description,icon,favorite,created_at "
                            + "FROM sourcecore_warp_homes WHERE owner=? ORDER BY favorite DESC,created_at ASC LIMIT 1000")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        try {
                            homes.add(map(rows));
                        } catch (SQLException | RuntimeException invalid) {
                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                    "Home record " + id + " is corrupt and was skipped without deleting its data.", invalid);
                        }
                    }
                }
            }
            return List.copyOf(homes);
        }).thenApply(homes -> {
            cache.put(owner, homes);
            return homes;
        });
    }

    public CompletableFuture<Home> find(UUID owner, String rawName) {
        String key = nameKey(rawName);
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,owner,name,world,x,y,z,yaw,pitch,description,icon,favorite,created_at "
                            + "FROM sourcecore_warp_homes WHERE owner=? AND name_key=?")) {
                query.setString(1, owner.toString());
                query.setString(2, key);
                try (ResultSet rows = query.executeQuery()) {
                    if (!rows.next()) return null;
                    try {
                        return map(rows);
                    } catch (SQLException | RuntimeException invalid) {
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Requested home record is corrupt and was preserved.", invalid);
                        return null;
                    }
                }
            }
        });
    }

    public CompletableFuture<Home> create(Player player, String rawName) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Home creation must be requested by an online player on the server thread."));
        }
        String name = cleanName(rawName);
        String key = nameKey(name);
        String worldName = player.getWorld().getName();
        var config = plugin.configs().get("warps.yml");
        if (config.getStringList("homes.denied-worlds").stream().anyMatch(value -> value.equalsIgnoreCase(worldName))) {
            return CompletableFuture.failedFuture(new IllegalStateException("Homes are disabled in this world."));
        }
        UUID owner = player.getUniqueId();
        String id = UUID.randomUUID().toString();
        Location location = player.getLocation().clone();
        int limit = Math.max(1, Math.min(1_000, config.getInt("homes.default-limit", 5)));
        for (int tier = limit + 1; tier <= 1_000; tier++) {
            if (player.hasPermission("sourcecore.warp.home.limit." + tier)) limit = tier;
        }
        if (player.hasPermission("sourcecore.warp.home.unlimited")) limit = 1_000;
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement count = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sourcecore_warp_homes WHERE owner=?")) {
                count.setString(1, owner.toString());
                try (ResultSet rows = count.executeQuery()) {
                    if (rows.next() && rows.getInt(1) >= limit) {
                        throw new SQLException("Home limit reached (" + limit + ").");
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_homes(id,owner,name,name_key,world,x,y,z,yaw,pitch,description,icon,favorite,created_at,updated_at)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,?,'','RED_BED',0,?,?)")) {
                insert.setString(1, id);
                insert.setString(2, owner.toString());
                insert.setString(3, name);
                insert.setString(4, key);
                insert.setString(5, location.getWorld().getUID().toString());
                insert.setDouble(6, location.getX());
                insert.setDouble(7, location.getY());
                insert.setDouble(8, location.getZ());
                insert.setFloat(9, location.getYaw());
                insert.setFloat(10, location.getPitch());
                insert.setLong(11, now);
                insert.setLong(12, now);
                insert.executeUpdate();
            }
            return new Home(id, owner, name, location.getWorld().getUID().toString(),
                    location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(),
                    "", "RED_BED", false, now);
        }).thenApply(home -> {
            cache.remove(owner);
            return home;
        });
    }

    public CompletableFuture<Boolean> delete(UUID owner, String rawName) {
        String key = nameKey(rawName);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_warp_homes WHERE owner=? AND name_key=?")) {
                delete.setString(1, owner.toString());
                delete.setString(2, key);
                return delete.executeUpdate() == 1;
            }
        }).thenApply(changed -> {
            if (changed) cache.remove(owner);
            return changed;
        });
    }

    public CompletableFuture<Boolean> rename(UUID owner, String rawOldName, String rawNewName) {
        String name = cleanName(rawNewName);
        String key = nameKey(name);
        String oldKey = nameKey(rawOldName);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_homes SET name=?,name_key=?,updated_at=? WHERE owner=? AND name_key=?")) {
                update.setString(1, name);
                update.setString(2, key);
                update.setLong(3, System.currentTimeMillis());
                update.setString(4, owner.toString());
                update.setString(5, oldKey);
                return update.executeUpdate() == 1;
            }
        }).thenApply(changed -> {
            if (changed) cache.remove(owner);
            return changed;
        });
    }

    public CompletableFuture<Boolean> toggleFavorite(UUID owner, String rawName) {
        String key = nameKey(rawName);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_homes SET favorite=CASE WHEN favorite=1 THEN 0 ELSE 1 END,updated_at=? "
                            + "WHERE owner=? AND name_key=?")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, owner.toString());
                update.setString(3, key);
                return update.executeUpdate() == 1;
            }
        }).thenApply(changed -> {
            if (changed) cache.remove(owner);
            return changed;
        });
    }

    public Home defaultHome(List<Home> homes) {
        if (homes == null || homes.isEmpty()) return null;
        if (homes.size() == 1) return homes.get(0);
        for (Home home : homes) if (home.name().equalsIgnoreCase("home")) return home;
        return homes.stream().filter(Home::favorite).findFirst().orElse(null);
    }

    public boolean isInternalTeleport(UUID playerId) {
        return internalTeleports.contains(playerId);
    }

    public boolean isTeleportPending(UUID playerId) {
        return teleporting.contains(playerId);
    }

    /** An unrelated teleport invalidates a pending home/back destination. */
    public void cancelPendingTeleport(UUID playerId) {
        if (!teleporting.remove(playerId)) return;
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) plugin.messenger().error(player, "homes.teleport-cancelled");
    }

    public CompletableFuture<Boolean> setSpawn(Player player) {
        return setSpawn(player, null);
    }

    public CompletableFuture<Boolean> setSpawn(Player player, String requestedKey) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Spawn must be set by an online player on the server thread."));
        }
        Location location = player.getLocation().clone();
        String worldId = location.getWorld().getUID().toString();
        String worldName = location.getWorld().getName();
        String key = requestedKey == null || requestedKey.isBlank() ? "world:" + worldId
                : requestedKey.trim().toLowerCase(Locale.ROOT);
        if (key.equals("world")) key = "world:" + worldId;
        if (key.startsWith("world:")) {
            String requestedWorld = key.substring("world:".length());
            if (!requestedWorld.equals(worldId.toLowerCase(Locale.ROOT))
                    && !requestedWorld.equals(worldName.toLowerCase(Locale.ROOT))) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Only the current world's spawn can be set here."));
            }
            key = "world:" + worldId;
        } else if (key.startsWith("group:")) {
            String group = key.substring("group:".length());
            if (group.isBlank() || group.length() > 64 || !group.matches("[a-z0-9_.-]+")) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid spawn group key."));
            }
            key = "group:" + group;
        } else if (!key.equals("global")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid spawn key."));
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_spawns(spawn_key,world,x,y,z,yaw,pitch,set_by,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(spawn_key) DO UPDATE SET "
                            + "world=excluded.world,x=excluded.x,y=excluded.y,z=excluded.z,yaw=excluded.yaw,"
                            + "pitch=excluded.pitch,set_by=excluded.set_by,updated_at=excluded.updated_at")) {
                upsert.setString(1, key);
                upsert.setString(2, worldId);
                upsert.setDouble(3, location.getX());
                upsert.setDouble(4, location.getY());
                upsert.setDouble(5, location.getZ());
                upsert.setFloat(6, location.getYaw());
                upsert.setFloat(7, location.getPitch());
                upsert.setString(8, player.getUniqueId().toString());
                upsert.setLong(9, System.currentTimeMillis());
                upsert.executeUpdate();
            }
            return true;
        });
    }

    public void spawn(Player player) {
        if (player == null || !player.isOnline()) return;
        if (!player.hasPermission("sourcecore.warp.spawn.use")) {
            plugin.messenger().error(player, "errors.no-permission");
            return;
        }
        String worldId = player.getWorld().getUID().toString();
        List<String> keys = new ArrayList<>();
        for (String group : plugin.configs().get("warps.yml").getStringList("spawn.group-priority")) {
            String normalized = group == null ? "" : group.trim().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty() && player.hasPermission("sourcecore.warp.spawn.group." + normalized)) {
                keys.add("group:" + normalized);
            }
        }
        keys.add("world:" + worldId);
        keys.add("world:" + player.getWorld().getName());
        keys.add("global");
        plugin.database().supply(connection -> {
            for (String key : keys) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT world,x,y,z,yaw,pitch FROM sourcecore_warp_spawns WHERE spawn_key=?")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) continue;
                        BackLocation saved = new BackLocation(row.getString(1), row.getDouble(2), row.getDouble(3),
                                row.getDouble(4), row.getFloat(5), row.getFloat(6));
                        if (!validBack(saved)) {
                            plugin.getLogger().severe("Spawn data for key " + key
                                    + " is corrupt; the row is preserved for manual review.");
                            continue;
                        }
                        return saved;
                    }
                }
            }
            return null;
        }).whenComplete((saved, failure) -> plugin.runSync(() -> {
            if (!player.isOnline() || !plugin.modules().isActive("homes")) return;
            if (failure != null) {
                plugin.messenger().error(player, "homes.operation-failed");
                return;
            }
            BackLocation destination = saved;
            if (destination == null) {
                Location fallback = player.getWorld().getSpawnLocation().clone().add(0.5, 0, 0.5);
                destination = new BackLocation(player.getWorld().getUID().toString(), fallback.getX(),
                        fallback.getY(), fallback.getZ(), fallback.getYaw(), fallback.getPitch());
            }
            Home spawn = new Home("spawn", player.getUniqueId(), "spawn", destination.world(),
                    destination.x(), destination.y(), destination.z(), destination.yaw(), destination.pitch(),
                    "", "COMPASS", false, System.currentTimeMillis());
            teleport(player, spawn);
        }));
    }

    public void back(Player player) {
        back(player, 1);
    }

    /** History index is one-based: 1 is the most recent saved location. */
    public void back(Player player, int historyIndex) {
        if (player == null || !player.isOnline()) return;
        if (!player.hasPermission("sourcecore.warp.back.use")) {
            plugin.messenger().error(player, "errors.no-permission");
            return;
        }
        if (historyIndex < 1 || historyIndex > 50) {
            plugin.messenger().error(player, "homes.back-invalid-index");
            return;
        }
        UUID owner = player.getUniqueId();
        CompletableFuture<BackLocation> locationFuture = plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT world,x,y,z,yaw,pitch FROM sourcecore_warp_back_history WHERE owner=? AND idx=?")) {
                query.setString(1, owner.toString());
                query.setInt(2, historyIndex - 1);
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) {
                        BackLocation location = new BackLocation(row.getString(1), row.getDouble(2), row.getDouble(3),
                                row.getDouble(4), row.getFloat(5), row.getFloat(6));
                        if (validBack(location)) return location;
                        plugin.getLogger().severe("Stored back history entry " + historyIndex + " for " + owner
                                + " is corrupt; the row is preserved for manual review.");
                        return null;
                    }
                }
            }
            if (historyIndex != 1) return null;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT world,x,y,z,yaw,pitch FROM sourcecore_warp_back WHERE owner=?")) {
                query.setString(1, owner.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    BackLocation location = new BackLocation(row.getString(1), row.getDouble(2), row.getDouble(3),
                            row.getDouble(4), row.getFloat(5), row.getFloat(6));
                    if (!validBack(location)) {
                        plugin.getLogger().severe("Stored back location for " + owner
                                + " is corrupt; the row is preserved for manual review.");
                        return null;
                    }
                    return location;
                }
            }
        });
        locationFuture.whenComplete((location, failure) -> plugin.runSync(() -> {
            if (!player.isOnline() || !plugin.modules().isActive("homes")) return;
            if (failure != null) {
                plugin.messenger().error(player, "homes.operation-failed");
                return;
            }
            if (location == null) {
                plugin.messenger().error(player, "homes.back-none");
                return;
            }
            Home back = new Home("back", owner, "back", location.world(), location.x(), location.y(),
                    location.z(), location.yaw(), location.pitch(), "", "COMPASS", false, System.currentTimeMillis());
            teleport(player, back);
        }));
    }

    public void clearTransient(UUID playerId) {
        if (playerId == null) return;
        cache.remove(playerId);
        teleporting.remove(playerId);
        internalTeleports.remove(playerId);
    }

    public void recordBack(UUID owner, Location location) {
        recordBack(owner, location, "TELEPORT");
    }

    public void recordBack(UUID owner, Location location, String reason) {
        if (owner == null || location == null || location.getWorld() == null) return;
        String normalizedReason = reason == null || reason.isBlank() ? "TELEPORT"
                : reason.trim().toUpperCase(Locale.ROOT).substring(0, Math.min(32, reason.trim().length()));
        var config = plugin.configs().get("warps.yml");
        if ("DEATH".equals(normalizedReason) && !config.getBoolean("back.save-on-death", true)) return;
        if (!"DEATH".equals(normalizedReason) && !config.getBoolean("back.save-on-teleport", true)) return;
        BackLocation current = new BackLocation(location.getWorld().getUID().toString(), location.getX(),
                location.getY(), location.getZ(), location.getYaw(), location.getPitch());
        int maxHistory = Math.max(1, Math.min(50, config.getInt("back.history-size", 10)));
        long now = System.currentTimeMillis();
        plugin.database().transaction(connection -> {
            List<BackEntry> history = new ArrayList<>();
            boolean corruptHistory = false;
            int historyRows = 0;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT world,x,y,z,yaw,pitch,reason,created_at FROM sourcecore_warp_back_history "
                            + "WHERE owner=? ORDER BY idx ASC LIMIT 51")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        historyRows++;
                        BackLocation saved = new BackLocation(rows.getString(1), rows.getDouble(2), rows.getDouble(3),
                                rows.getDouble(4), rows.getFloat(5), rows.getFloat(6));
                        if (validBack(saved)) {
                            String savedReason = rows.getString(7);
                            history.add(new BackEntry(saved, savedReason == null || savedReason.isBlank()
                                    ? "UNKNOWN" : savedReason, rows.getLong(8)));
                        } else {
                            corruptHistory = true;
                        }
                    }
                }
            }
            if (historyRows > 50 || corruptHistory) {
                plugin.getLogger().severe("Back history for " + owner
                        + " contains invalid or excessive rows; it was preserved and not rewritten.");
                return null;
            }
            if (history.isEmpty()) {
                try (PreparedStatement legacy = connection.prepareStatement(
                        "SELECT world,x,y,z,yaw,pitch,updated_at FROM sourcecore_warp_back WHERE owner=?")) {
                    legacy.setString(1, owner.toString());
                    try (ResultSet row = legacy.executeQuery()) {
                        if (row.next()) {
                            BackLocation saved = new BackLocation(row.getString(1), row.getDouble(2), row.getDouble(3),
                                    row.getDouble(4), row.getFloat(5), row.getFloat(6));
                            if (!validBack(saved)) {
                                plugin.getLogger().severe("Legacy back location for " + owner
                                        + " is corrupt; history was preserved and not rewritten.");
                                return null;
                            }
                            history.add(new BackEntry(saved, "LEGACY", row.getLong(7)));
                        }
                    }
                }
            }
            if (!history.isEmpty()) {
                BackEntry latest = history.get(0);
                BackLocation previous = latest.location();
                boolean sameLocation = previous.world().equals(current.world())
                        && Math.abs(previous.x() - current.x()) < 0.01
                        && Math.abs(previous.y() - current.y()) < 0.01
                        && Math.abs(previous.z() - current.z()) < 0.01;
                if (sameLocation && now - latest.createdAt() < 1_000L) return null;
            }
            history.add(0, new BackEntry(current, normalizedReason, now));
            if (history.size() > maxHistory) history = new ArrayList<>(history.subList(0, maxHistory));
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_warp_back_history WHERE owner=?")) {
                delete.setString(1, owner.toString());
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_back_history(owner,idx,world,x,y,z,yaw,pitch,reason,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                for (int index = 0; index < history.size(); index++) {
                    BackEntry entry = history.get(index);
                    BackLocation saved = entry.location();
                    insert.setString(1, owner.toString());
                    insert.setInt(2, index);
                    insert.setString(3, saved.world());
                    insert.setDouble(4, saved.x());
                    insert.setDouble(5, saved.y());
                    insert.setDouble(6, saved.z());
                    insert.setFloat(7, saved.yaw());
                    insert.setFloat(8, saved.pitch());
                    insert.setString(9, entry.reason());
                    insert.setLong(10, entry.createdAt());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_back(owner,world,x,y,z,yaw,pitch,updated_at) VALUES(?,?,?,?,?,?,?,?) "
                            + "ON CONFLICT(owner) DO UPDATE SET world=excluded.world,x=excluded.x,y=excluded.y,z=excluded.z,"
                            + "yaw=excluded.yaw,pitch=excluded.pitch,updated_at=excluded.updated_at")) {
                upsert.setString(1, owner.toString());
                upsert.setString(2, current.world());
                upsert.setDouble(3, current.x());
                upsert.setDouble(4, current.y());
                upsert.setDouble(5, current.z());
                upsert.setFloat(6, current.yaw());
                upsert.setFloat(7, current.pitch());
                upsert.setLong(8, now);
                upsert.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().warning("Could not persist back history for " + owner + ": "
                    + failure.getClass().getSimpleName());
            return null;
        });
    }

    public void teleport(Player player, Home home) {
        String permission = home == null ? "sourcecore.warp.home.use" : switch (home.id()) {
            case "back" -> "sourcecore.warp.back.use";
            case "spawn" -> "sourcecore.warp.spawn.use";
            case "tpa" -> "sourcecore.warp.tpa.use";
            case "tpa-here" -> "sourcecore.warp.tpa.accept";
            default -> "sourcecore.warp.home.use";
        };
        teleportWithPermission(player, home, permission);
    }

    /** Uses the same safe chunk-loading and landing checks as homes with the public-warp permission. */
    public void teleportServerWarp(Player player, Home warp) {
        teleportWithPermission(player, warp, "sourcecore.warp.warp.use");
    }

    public void teleportPlayerWarp(Player player, Home warp) {
        teleportWithPermission(player, warp, "sourcecore.warp.playerwarp.use");
    }

    private void teleportWithPermission(Player player, Home home, String permission) {
        if (player == null || home == null || !player.isOnline() || !plugin.modules().isActive("homes")) return;
        if (!player.hasPermission(permission)) {
            plugin.messenger().error(player, "errors.no-permission");
            return;
        }
        World world = null;
        try {
            try {
                world = Bukkit.getWorld(UUID.fromString(home.world()));
            } catch (IllegalArgumentException legacyWorldName) {
                // Legacy Source-Warp records stored Bukkit world names.
            }
            if (world == null) world = Bukkit.getWorld(home.world());
        } catch (RuntimeException invalidWorld) {
            world = null;
        }
        if (world == null) {
            plugin.messenger().error(player, "homes.world-unavailable");
            return;
        }
        Location target = new Location(world, home.x(), home.y(), home.z(), home.yaw(), home.pitch());
        String action = home.id().equals("back") ? "back.teleport"
                : home.id().equals("spawn") ? "spawn.teleport"
                : (home.id().equals("tpa") || home.id().equals("tpa-here")) ? "tpa.teleport"
                : home.id().startsWith("server-warp:") ? "warp.teleport"
                : home.id().startsWith("player-warp:") ? "playerwarp.teleport" : "home.teleport";
        teleportLocation(player, target, permission, action, home.name());
    }

    /**
     * Shared safe teleport entry point for other SourceCore modules. Destination chunks are loaded asynchronously,
     * and the same bounded landing search/teleport lock is used for homes, warps and random teleport.
     */
    public boolean teleportLocation(Player player, Location target, String permission, String auditAction, String label) {
        return beginTeleport(player, target, permission, auditAction, label, null);
    }

    /** Completes only after the landing check and Bukkit teleport have actually succeeded or failed. */
    public CompletableFuture<Boolean> teleportLocationAsync(Player player, Location target, String permission,
                                                              String auditAction, String label) {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        if (!beginTeleport(player, target, permission, auditAction, label, completion)) {
            completion.complete(false);
        }
        return completion;
    }

    private boolean beginTeleport(Player player, Location target, String permission, String auditAction,
                                  String label, CompletableFuture<Boolean> completion) {
        if (player == null || target == null || target.getWorld() == null || !player.isOnline()
                || !plugin.modules().isActive("homes")) return false;
        if (!player.hasPermission(permission)) {
            plugin.messenger().error(player, "errors.no-permission");
            return false;
        }
        World world = target.getWorld();
        boolean allowCrossWorld = plugin.configs().get("warps.yml").getBoolean("homes.teleport.allow-cross-world", true);
        if (!allowCrossWorld && !player.getWorld().equals(world)) {
            plugin.messenger().error(player, "homes.cross-world-disabled");
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (!teleporting.add(playerId)) {
            plugin.messenger().error(player, "homes.teleport-pending");
            return false;
        }
        Location destination = target.clone();
        int chunkX = destination.getBlockX() >> 4;
        int chunkZ = destination.getBlockZ() >> 4;
        try {
            Platform.loadChunkAsync(world, chunkX, chunkZ).whenComplete((loaded, failure) -> plugin.runSync(() -> {
                if (!teleporting.remove(playerId)) {
                    if (completion != null) completion.complete(false);
                    return;
                }
                if (!player.isOnline() || !plugin.modules().isActive("homes")) {
                    if (completion != null) completion.complete(false);
                    return;
                }
                if (failure != null || !Boolean.TRUE.equals(loaded)) {
                    plugin.messenger().error(player, "homes.chunk-unavailable");
                    if (completion != null) completion.complete(false);
                    return;
                }
                Location safe = safeLocation(destination);
                if (safe == null) {
                    plugin.messenger().error(player, "homes.no-safe-location");
                    if (completion != null) completion.complete(false);
                    return;
                }
                boolean moved;
                internalTeleports.add(playerId);
                try {
                    moved = player.teleport(safe);
                } finally {
                    internalTeleports.remove(playerId);
                }
                if (moved) {
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            auditAction, label, "SUCCESS", "world=" + world.getName());
                    plugin.messenger().ok(player, "homes.teleported", dev.sourcecore.lang.Messenger.p("name", label));
                } else {
                    plugin.messenger().error(player, "homes.teleport-failed");
                }
                if (completion != null) completion.complete(moved);
            }));
        } catch (RuntimeException schedulingFailure) {
            teleporting.remove(playerId);
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not schedule safe teleport.", schedulingFailure);
            if (completion != null) completion.complete(false);
            return false;
        }
        return true;
    }

    /** Returns a safe landing spot only when its chunk is already loaded; never loads terrain. */
    public Location findSafeLanding(Location target) {
        return safeLocation(target);
    }

    private Location safeLocation(Location target) {
        World world = target.getWorld();
        if (world == null) return null;
        int baseX = target.getBlockX();
        int baseY = target.getBlockY();
        int baseZ = target.getBlockZ();
        int radius = Math.max(0, Math.min(8,
                plugin.configs().get("warps.yml").getInt("homes.teleport.safe-search-radius", 3)));
        for (int[] offset : SAFE_OFFSETS.computeIfAbsent(radius, value -> {
            List<int[]> offsets = new ArrayList<>();
            for (int dy = -value; dy <= value; dy++) {
                for (int dx = -value; dx <= value; dx++) {
                    for (int dz = -value; dz <= value; dz++) offsets.add(new int[]{dx, dy, dz});
                }
            }
            offsets.sort(Comparator.comparingInt(candidate ->
                    Math.abs(candidate[0]) + Math.abs(candidate[1]) + Math.abs(candidate[2])));
            return List.copyOf(offsets);
        })) {
            int x = baseX + offset[0];
            int y = baseY + offset[1];
            int z = baseZ + offset[2];
            if (y < world.getMinHeight() || y + 1 >= world.getMaxHeight()) continue;
            if (world.hasCeiling() && y >= world.getLogicalHeight() - 1) continue;
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
            Block feet = world.getBlockAt(x, y, z);
            Block head = world.getBlockAt(x, y + 1, z);
            Block floor = world.getBlockAt(x, y - 1, z);
            if (!feet.isPassable() || !head.isPassable() || feet.isLiquid() || head.isLiquid()) continue;
            if (!floor.getType().isSolid() || dangerous(floor.getType())
                    || dangerous(feet.getType()) || dangerous(head.getType())) continue;
            return new Location(world, x + 0.5, y, z + 0.5, target.getYaw(), target.getPitch());
        }
        return null;
    }

    private static boolean dangerous(Material material) {
        return switch (material) {
            case LAVA, FIRE, SOUL_FIRE, MAGMA_BLOCK, CACTUS, CAMPFIRE, SOUL_CAMPFIRE,
                    SWEET_BERRY_BUSH, POWDER_SNOW, WITHER_ROSE, POINTED_DRIPSTONE -> true;
            default -> false;
        };
    }

    private String cleanName(String raw) {
        if (raw == null) throw new IllegalArgumentException("Home name is required.");
        String name = raw.trim();
        int max = Math.max(3, Math.min(32, plugin.configs().get("warps.yml").getInt("homes.name-max-length", 32)));
        if (name.length() < 1 || name.length() > max || !name.matches("[\\p{L}\\p{N}_-]+")) {
            throw new IllegalArgumentException("Home names may contain letters, numbers, underscores and hyphens (max " + max + ").");
        }
        return name;
    }

    private static String nameKey(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Home name is required.");
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean validBack(BackLocation location) {
        if (location == null || location.world() == null || location.world().isBlank()
                || location.world().length() > 64 || location.world().chars().anyMatch(Character::isISOControl)) return false;
        return Double.isFinite(location.x()) && Double.isFinite(location.y()) && Double.isFinite(location.z())
                && Math.abs(location.x()) <= 30_000_000 && Math.abs(location.z()) <= 30_000_000
                && Float.isFinite(location.yaw()) && Float.isFinite(location.pitch());
    }

    private static Home map(ResultSet row) throws SQLException {
        String id = row.getString(1);
        UUID.fromString(id);
        UUID idOwner = UUID.fromString(row.getString(2));
        String name = row.getString(3);
        String world = row.getString(4);
        if (world == null || world.isBlank() || world.length() > 64
                || world.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Home world identifier is invalid.");
        }
        double x = row.getDouble(5);
        double y = row.getDouble(6);
        double z = row.getDouble(7);
        float yaw = row.getFloat(8);
        float pitch = row.getFloat(9);
        int favorite = row.getInt(12);
        long createdAt = row.getLong(13);
        if (name == null || name.isBlank() || name.length() > 32
                || !name.matches("[\\p{L}\\p{N}_-]+")
                || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                || (favorite != 0 && favorite != 1) || createdAt <= 0) {
            throw new IllegalArgumentException("Home fields are outside supported bounds.");
        }
        return new Home(id, idOwner, name, world, x, y, z, yaw, pitch,
                row.getString(10), row.getString(11), favorite == 1, createdAt);
    }
}
