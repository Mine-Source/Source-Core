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
import java.util.concurrent.ConcurrentHashMap;

/** Player-owned public/private warps with owner checks and shared safe teleportation. */
public final class PlayerWarpsModule implements Module {
    private final SourceCorePlugin plugin;
    private final ConcurrentHashMap<UUID, Long> createCooldowns = new ConcurrentHashMap<>();

    public PlayerWarpsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "player-warps"; }
    @Override public Set<String> dependencies() { return Set.of("homes"); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new PlayerWarpCommand(), new PlayerWarpsCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        createCooldowns.clear();
    }

    private final class PlayerWarpCommand extends SimpleCommand {
        private PlayerWarpCommand() { super(plugin, "pwarp", "sourcecore.warp.playerwarp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden usar player warps.", NamedTextColor.RED));
                return;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                listOwn(player);
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "set" -> create(player, args);
                case "delete", "del" -> delete(player, args);
                case "private", "public" -> visibility(player, args, args[0].equalsIgnoreCase("public"));
                default -> visit(player, args[0]);
            }
        }

        private void create(Player player, String[] args) {
            if (!player.hasPermission("sourcecore.warp.playerwarp.create")) {
                player.sendMessage(Component.text("No tienes permiso para crear player warps.", NamedTextColor.RED));
                return;
            }
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /pwarp set <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String name = args[1].trim();
            String key = normalize(name);
            int maxLength = Math.max(3, Math.min(48, plugin.configs().get("warps.yml").getInt("player-warps.name-max-length", 32)));
            if (name.length() < 3 || name.length() > maxLength || !key.matches("[a-z0-9_-]+")) {
                player.sendMessage(Component.text("Nombre inválido: usa 3-" + maxLength + " caracteres alfanuméricos, _ o -.", NamedTextColor.RED));
                return;
            }
            long now = System.currentTimeMillis();
            createCooldowns.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
            Long last = createCooldowns.get(player.getUniqueId());
            if (last != null && now - last < 10_000L) {
                player.sendMessage(Component.text("Espera unos segundos antes de crear otro warp.", NamedTextColor.RED));
                return;
            }
            createCooldowns.put(player.getUniqueId(), now);
            Location location = player.getLocation().clone();
            UUID ownerId = player.getUniqueId();
            String ownerName = player.getName();
            String worldId = location.getWorld().getUID().toString();
            double x = location.getX(), y = location.getY(), z = location.getZ();
            float yaw = location.getYaw(), pitch = location.getPitch();
            String id = UUID.randomUUID().toString();
            int limit = Math.max(1, Math.min(100, plugin.configs().get("warps.yml").getInt("player-warps.default-limit", 3)));
            for (int tier = limit + 1; tier <= 100; tier++) {
                if (player.hasPermission("sourcecore.warp.playerwarp.limit." + tier)) limit = tier;
            }
            if (player.hasPermission("sourcecore.warp.playerwarp.unlimited")) limit = 100;
            final int max = limit;
            boolean isPublic = plugin.configs().get("warps.yml").getBoolean("player-warps.default-public", true);
            plugin.database().transaction(connection -> {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_warp_player_warps WHERE owner_uuid=?")) {
                    count.setString(1, ownerId.toString());
                    try (ResultSet rows = count.executeQuery()) {
                        if (rows.next() && rows.getInt(1) >= max) return -1;
                    }
                }
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                    exists.setString(1, key);
                    try (ResultSet rows = exists.executeQuery()) { if (rows.next()) return -2; }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_player_warps(id,owner_uuid,owner_name,name,name_key,world,x,y,z,yaw,pitch,is_public,created_at,updated_at) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    insert.setString(1, id);
                    insert.setString(2, ownerId.toString());
                    insert.setString(3, ownerName);
                    insert.setString(4, name);
                    insert.setString(5, key);
                    insert.setString(6, worldId);
                    insert.setDouble(7, x);
                    insert.setDouble(8, y);
                    insert.setDouble(9, z);
                    insert.setFloat(10, yaw);
                    insert.setFloat(11, pitch);
                    insert.setInt(12, isPublic ? 1 : 0);
                    insert.setLong(13, now);
                    insert.setLong(14, now);
                    insert.executeUpdate();
                }
                return 1;
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    createCooldowns.remove(player.getUniqueId(), now);
                    player.sendMessage(Component.text("No se pudo guardar tu warp.", NamedTextColor.RED));
                } else if (result == -1) {
                    createCooldowns.remove(player.getUniqueId(), now);
                    player.sendMessage(Component.text("Has alcanzado tu límite de player warps (" + max + ").", NamedTextColor.RED));
                } else if (result == -2) {
                    createCooldowns.remove(player.getUniqueId(), now);
                    player.sendMessage(Component.text("Ese nombre ya está ocupado por otro warp.", NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("Player warp '" + name + "' creado (" + (isPublic ? "público" : "privado") + ").", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp.create", key, "SUCCESS", "public=" + isPublic);
                }
            }));
        }

        private void visit(Player player, String rawName) {
            String key = normalize(rawName);
            UUID visitorId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                HomeService.Home found;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,owner_uuid,name,world,x,y,z,yaw,pitch,created_at,is_public "
                                + "FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        String owner = row.getString(2);
                        boolean own = owner.equals(visitorId.toString());
                        if (!own && row.getInt(11) != 1) return null;
                        found = new HomeService.Home("player-warp:" + row.getString(1), UUID.fromString(owner),
                                row.getString(3), row.getString(4), row.getDouble(5), row.getDouble(6),
                                row.getDouble(7), row.getFloat(8), row.getFloat(9), "", "ENDER_PEARL",
                                false, row.getLong(10));
                    }
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET visits=visits+1,updated_at=? WHERE id=?")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setString(2, found.id().substring("player-warp:".length()));
                    update.executeUpdate();
                }
                return found;
            }).whenComplete((warp, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo consultar el player warp.", NamedTextColor.RED));
                else if (warp == null) player.sendMessage(Component.text("Ese player warp no existe o es privado.", NamedTextColor.RED));
                else {
                    HomeService homes = plugin.services().find(HomeService.class).orElse(null);
                    if (homes == null) player.sendMessage(Component.text("El servicio de teletransporte no está disponible.", NamedTextColor.RED));
                    else homes.teleportPlayerWarp(player, warp);
                }
            }));
        }

        private void delete(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /pwarp delete <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[1]);
            UUID ownerId = player.getUniqueId();
            boolean admin = player.hasPermission("sourcecore.warp.playerwarp.admin");
            plugin.database().transaction(connection -> {
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_player_warps WHERE name_key=? AND (owner_uuid=? OR ?)")) {
                    delete.setString(1, key);
                    delete.setString(2, ownerId.toString());
                    delete.setBoolean(3, admin);
                    return delete.executeUpdate();
                }
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo eliminar el warp.", NamedTextColor.RED));
                else if (deleted == 0) player.sendMessage(Component.text("Warp inexistente o no eres su propietario.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text("Player warp eliminado.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp.delete", key, "SUCCESS", "deleted");
                }
            }));
        }

        private void visibility(Player player, String[] args, boolean makePublic) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /pwarp " + (makePublic ? "public" : "private") + " <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[1]);
            UUID ownerId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET is_public=?,updated_at=? WHERE name_key=? AND owner_uuid=?")) {
                    update.setInt(1, makePublic ? 1 : 0);
                    update.setLong(2, System.currentTimeMillis());
                    update.setString(3, key);
                    update.setString(4, ownerId.toString());
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo cambiar la visibilidad.", NamedTextColor.RED));
                else if (updated == 0) player.sendMessage(Component.text("Warp inexistente o no eres su propietario.", NamedTextColor.RED));
                else player.sendMessage(Component.text("Warp actualizado: " + (makePublic ? "público." : "privado."), NamedTextColor.GREEN));
            }));
        }

        private void listOwn(Player player) {
            UUID ownerId = player.getUniqueId();
            plugin.database().supply(connection -> {
                List<String> names = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT name,is_public,visits FROM sourcecore_warp_player_warps WHERE owner_uuid=? ORDER BY created_at DESC LIMIT 100")) {
                    query.setString(1, ownerId.toString());
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) names.add(rows.getString(1) + " [" + (rows.getInt(2) == 1 ? "público" : "privado")
                                + ", visitas=" + rows.getLong(3) + "]");
                    }
                }
                return List.copyOf(names);
            }).whenComplete((names, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo cargar tu lista de warps.", NamedTextColor.RED));
                else if (names.isEmpty()) player.sendMessage(Component.text("No tienes player warps. Usa /pwarp set <nombre>.", NamedTextColor.GRAY));
                else {
                    player.sendMessage(Component.text("Tus player warps:", NamedTextColor.GOLD));
                    names.forEach(name -> player.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("set", "delete", "private", "public", "list").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class PlayerWarpsCommand extends SimpleCommand {
        private PlayerWarpsCommand() { super(plugin, "pwarps", "sourcecore.warp.playerwarp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            plugin.database().supply(connection -> {
                List<String> names = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT name,owner_name,visits FROM sourcecore_warp_player_warps "
                                + "WHERE is_public=1 ORDER BY visits DESC,created_at DESC LIMIT 100");
                     ResultSet rows = query.executeQuery()) {
                    while (rows.next()) names.add(rows.getString(1) + " — " + rows.getString(2)
                            + " (visitas: " + rows.getLong(3) + ")");
                }
                return List.copyOf(names);
            }).whenComplete((names, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cargar el catálogo.", NamedTextColor.RED));
                else if (names.isEmpty()) sender.sendMessage(Component.text("No hay player warps públicos.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Player warps públicos:", NamedTextColor.GOLD));
                    names.forEach(name -> sender.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
                }
            }));
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
