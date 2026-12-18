package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.warp.HomeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Staff-managed public warps using the same safe, non-blocking teleport pipeline as homes. */
public final class ServerWarpsModule implements Module {
    private final SourceCorePlugin plugin;
    private volatile List<String> cachedNames = List.of();
    private volatile boolean active;

    public ServerWarpsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    private void refreshNames() {
        plugin.database().supply(connection -> {
            List<String> names = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT name FROM sourcecore_warp_server_warps ORDER BY name_key LIMIT 200");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) names.add(rows.getString(1));
            }
            return List.copyOf(names);
        }).whenComplete((names, failure) -> {
            if (active && failure == null && names != null) cachedNames = names;
            else plugin.getLogger().warning("Could not refresh the public warp name cache.");
        });
    }

    @Override public String id() { return "warps"; }
    @Override public Set<String> dependencies() { return Set.of("homes"); }

    @Override
    public void enable() {
        active = true;
        refreshNames();
        plugin.commands().register(id(), new WarpCommand(), new WarpsCommand(),
                new SetWarpCommand(), new DeleteWarpCommand());
    }

    @Override
    public void disable() {
        active = false;
        cachedNames = List.of();
        plugin.commands().unregisterAll(id());
    }

    private final class WarpCommand extends SimpleCommand {
        private WarpCommand() { super(plugin, "warp", "sourcecore.warp.warp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden teletransportarse.", NamedTextColor.RED));
                return;
            }
            if (args.length != 1) {
                sender.sendMessage(Component.text("Uso: /warp <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[0]);
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,name,world,x,y,z,yaw,pitch,created_at FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        return new HomeService.Home("server-warp:" + row.getString(1), null, row.getString(2), row.getString(3),
                                row.getDouble(4), row.getDouble(5), row.getDouble(6),
                                row.getFloat(7), row.getFloat(8), "", "ENDER_PEARL", false, row.getLong(9));
                    }
                }
            }).whenComplete((warp, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo consultar el destino.", NamedTextColor.RED));
                else if (warp == null) player.sendMessage(Component.text("Ese warp no existe.", NamedTextColor.RED));
                else {
                    HomeService homes = plugin.services().find(HomeService.class).orElse(null);
                    if (homes == null) player.sendMessage(Component.text("El servicio de teletransporte no está disponible.", NamedTextColor.RED));
                    else homes.teleportServerWarp(player, warp);
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) return List.of();
            return cachedNames.stream().filter(name -> name.toLowerCase(Locale.ROOT)
                    .startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
    }

    private final class WarpsCommand extends SimpleCommand {
        private WarpsCommand() { super(plugin, "warps", "sourcecore.warp.warp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            plugin.database().supply(connection -> {
                List<String> names = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT name FROM sourcecore_warp_server_warps ORDER BY name_key LIMIT 200");
                     ResultSet rows = query.executeQuery()) {
                    while (rows.next()) names.add(rows.getString(1));
                }
                return List.copyOf(names);
            }).whenComplete((names, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cargar la lista de warps.", NamedTextColor.RED));
                else if (names.isEmpty()) sender.sendMessage(Component.text("Todavía no hay warps públicos.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Warps disponibles (" + names.size() + "):", NamedTextColor.GOLD));
                    sender.sendMessage(Component.text(String.join(", ", names), NamedTextColor.YELLOW));
                }
            }));
        }
    }

    private final class SetWarpCommand extends SimpleCommand {
        private SetWarpCommand() { super(plugin, "setwarp", "sourcecore.warp.warp.admin"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden establecer un warp.", NamedTextColor.RED));
                return;
            }
            if (args.length != 1) {
                sender.sendMessage(Component.text("Uso: /setwarp <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String name = args[0].trim();
            String key = normalize(name);
            if (!key.matches("[a-z0-9_-]{2,32}")) {
                sender.sendMessage(Component.text("El nombre debe tener 2-32 caracteres: letras, números, _ o -.", NamedTextColor.RED));
                return;
            }
            Location location = player.getLocation().clone();
            String id = UUID.randomUUID().toString();
            String createdBy = player.getUniqueId().toString();
            String worldId = location.getWorld().getUID().toString();
            double x = location.getX(), y = location.getY(), z = location.getZ();
            float yaw = location.getYaw(), pitch = location.getPitch();
            long now = System.currentTimeMillis();
            plugin.database().transaction(connection -> {
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    exists.setString(1, key);
                    try (ResultSet rows = exists.executeQuery()) { if (rows.next()) return false; }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_server_warps(id,name,name_key,world,x,y,z,yaw,pitch,created_by,created_at) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                    insert.setString(1, id);
                    insert.setString(2, name);
                    insert.setString(3, key);
                    insert.setString(4, worldId);
                    insert.setDouble(5, x);
                    insert.setDouble(6, y);
                    insert.setDouble(7, z);
                    insert.setFloat(8, yaw);
                    insert.setFloat(9, pitch);
                    insert.setString(10, createdBy);
                    insert.setLong(11, now);
                    insert.executeUpdate();
                }
                return true;
            }).whenComplete((created, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo guardar el warp.", NamedTextColor.RED));
                else if (!Boolean.TRUE.equals(created)) player.sendMessage(Component.text("Ya existe un warp con ese nombre.", NamedTextColor.RED));
                else {
                    refreshNames();
                    player.sendMessage(Component.text("Warp '" + name + "' creado.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "warp.create", key, "SUCCESS", "world=" + location.getWorld().getName());
                }
            }));
        }
    }

    private final class DeleteWarpCommand extends SimpleCommand {
        private DeleteWarpCommand() { super(plugin, "delwarp", "sourcecore.warp.warp.admin"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length != 1) {
                sender.sendMessage(Component.text("Uso: /delwarp <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[0]);
            plugin.database().transaction(connection -> {
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    delete.setString(1, key);
                    return delete.executeUpdate();
                }
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo eliminar el warp.", NamedTextColor.RED));
                else if (deleted == 0) sender.sendMessage(Component.text("Ese warp no existe.", NamedTextColor.RED));
                else {
                    refreshNames();
                    sender.sendMessage(Component.text("Warp eliminado.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player ? player.getUniqueId() : null,
                            sender.getName(), "warp.delete", key, "SUCCESS", "deleted");
                }
            }));
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
