package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDeathEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Spawn, back and top travel utilities migrated from the SourceWarp domain. */
public final class SpawnBackModule extends AbstractModule implements Listener {
    private final Map<UUID, Location> backLocations = new ConcurrentHashMap<>();
    private volatile boolean active;

    public SpawnBackModule(SourceCorePlugin plugin) {
        super(plugin, "spawn-back");
    }

    @Override
    protected void start() {
        active = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        commands(new SpawnCommand(), new SetSpawnCommand(), new BackCommand(), new TopCommand());
    }

    @Override
    protected void stop() {
        active = false;
        org.bukkit.event.HandlerList.unregisterAll(this);
        backLocations.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!active || event.getTo() == null || event.getFrom().getWorld() == null) return;
        Player player = event.getPlayer();
        Location previous = event.getFrom().clone();
        backLocations.put(player.getUniqueId(), previous);
        persistBack(player.getUniqueId(), previous);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        Location previous = player.getLocation().clone();
        backLocations.put(player.getUniqueId(), previous);
        persistBack(player.getUniqueId(), previous);
    }

    private void persistBack(UUID player, Location location) {
        if (location.getWorld() == null) return;
        plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_back(player_uuid,world_uuid,x,y,z,yaw,pitch,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(player_uuid) DO UPDATE SET "
                            + "world_uuid=excluded.world_uuid,x=excluded.x,y=excluded.y,z=excluded.z,"
                            + "yaw=excluded.yaw,pitch=excluded.pitch,updated_at=excluded.updated_at")) {
                update.setString(1, player.toString());
                update.setString(2, location.getWorld().getUID().toString());
                update.setDouble(3, location.getX());
                update.setDouble(4, location.getY());
                update.setDouble(5, location.getZ());
                update.setFloat(6, location.getYaw());
                update.setFloat(7, location.getPitch());
                update.setLong(8, System.currentTimeMillis());
                update.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().warning("Could not persist /back location for " + player + ": " + failure.getMessage());
            return null;
        });
    }

    private Location readBack(UUID player) {
        Location cached = backLocations.get(player);
        if (cached != null && cached.getWorld() != null) return cached.clone();
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT world_uuid,x,y,z,yaw,pitch FROM sourcecore_warp_back WHERE player_uuid=?")) {
                query.setString(1, player.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    World world = Bukkit.getWorld(UUID.fromString(row.getString(1)));
                    if (world == null) return null;
                    return new Location(world, row.getDouble(2), row.getDouble(3), row.getDouble(4),
                            row.getFloat(5), row.getFloat(6));
                }
            }
        }).join();
    }

    private final class SpawnCommand extends SimpleCommand {
        SpawnCommand() { super(plugin, "spawn", "sourcecore.spawn"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Este comando solo puede usarlo un jugador."); return; }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT world_uuid,x,y,z,yaw,pitch FROM sourcecore_warps_spawn WHERE world_uuid=?")) {
                    query.setString(1, player.getWorld().getUID().toString());
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return player.getWorld().getSpawnLocation();
                        World world = Bukkit.getWorld(UUID.fromString(row.getString(1)));
                        return world == null ? null : new Location(world, row.getDouble(2), row.getDouble(3),
                                row.getDouble(4), row.getFloat(5), row.getFloat(6));
                    }
                }
            }).whenComplete((destination, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null || destination == null) {
                    player.sendMessage("§cNo hay un spawn configurado para este mundo.");
                    return;
                }
                player.teleport(destination);
                player.sendMessage("§aTeletransportado al spawn.");
            }));
        }
    }

    private final class SetSpawnCommand extends SimpleCommand {
        SetSpawnCommand() { super(plugin, "setspawn", "sourcecore.spawn.set"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Este comando solo puede usarlo un jugador."); return; }
            Location location = player.getLocation().clone();
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "INSERT INTO sourcecore_warps_spawn(world_uuid,x,y,z,yaw,pitch,updated_by,updated_at) "
                                + "VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(world_uuid) DO UPDATE SET "
                                + "x=excluded.x,y=excluded.y,z=excluded.z,yaw=excluded.yaw,pitch=excluded.pitch,"
                                + "updated_by=excluded.updated_by,updated_at=excluded.updated_at")) {
                    update.setString(1, location.getWorld().getUID().toString());
                    update.setDouble(2, location.getX()); update.setDouble(3, location.getY()); update.setDouble(4, location.getZ());
                    update.setFloat(5, location.getYaw()); update.setFloat(6, location.getPitch());
                    update.setString(7, player.getUniqueId().toString()); update.setLong(8, System.currentTimeMillis());
                    update.executeUpdate();
                }
                return null;
            }).whenComplete((ignored, failure) -> plugin.runSync(() -> player.sendMessage(failure == null
                    ? "§aSpawn del mundo guardado." : "§cNo se pudo guardar el spawn: " + failure.getMessage())));
        }
    }

    private final class BackCommand extends SimpleCommand {
        BackCommand() { super(plugin, "back", "sourcecore.back"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Este comando solo puede usarlo un jugador."); return; }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT world_uuid,x,y,z,yaw,pitch FROM sourcecore_warp_back WHERE player_uuid=?")) {
                    query.setString(1, player.getUniqueId().toString());
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        World world = Bukkit.getWorld(UUID.fromString(row.getString(1)));
                        return world == null ? null : new Location(world, row.getDouble(2), row.getDouble(3),
                                row.getDouble(4), row.getFloat(5), row.getFloat(6));
                    }
                }
            }).whenComplete((destination, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null || destination == null) { player.sendMessage("§cNo tienes una ubicación anterior disponible."); return; }
                player.teleport(destination);
                player.sendMessage("§aRegresaste a tu ubicación anterior.");
            }));
        }
    }

    private final class TopCommand extends SimpleCommand {
        TopCommand() { super(plugin, "top", "sourcecore.top"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Este comando solo puede usarlo un jugador."); return; }
            Location current = player.getLocation();
            World world = current.getWorld();
            if (world == null || !world.isChunkLoaded(current.getBlockX() >> 4, current.getBlockZ() >> 4)) {
                player.sendMessage("§cNo se pudo determinar una superficie segura.");
                return;
            }
            int x = current.getBlockX(), z = current.getBlockZ();
            int y = world.getHighestBlockYAt(x, z) + 1;
            Location destination = new Location(world, x + 0.5, y, z + 0.5, current.getYaw(), current.getPitch());
            if (!destination.getBlock().isPassable() || !destination.clone().add(0, 1, 0).getBlock().isPassable()
                    || !destination.clone().subtract(0, 1, 0).getBlock().getType().isSolid()) {
                player.sendMessage("§cNo se encontró una superficie segura.");
                return;
            }
            player.teleport(destination);
            player.sendMessage("§aSubiste a la superficie.");
        }
    }
}
