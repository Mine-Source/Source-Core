package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.warp.HomeService;
import dev.sourcecore.warp.WarpPaymentCoordinator;
import dev.sourcecore.api.EconomyAccounts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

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
    private final Set<String> pendingVisits = ConcurrentHashMap.newKeySet();
    private volatile boolean active;

    public PlayerWarpsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "player-warps"; }
    @Override public Set<String> dependencies() { return Set.of("homes"); }

    @Override
    public void enable() {
        active = true;
        plugin.commands().register(id(), new PlayerWarpCommand(), new PlayerWarpsCommand());
    }

    @Override
    public void disable() {
        active = false;
        plugin.commands().unregisterAll(id());
        createCooldowns.clear();
        pendingVisits.clear();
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
                case "price" -> price(player, args);
                case "favorite", "fav" -> toggleFavorite(player, args);
                case "favorites" -> {
                    if (args.length == 2 && args[1].equalsIgnoreCase("gui")) openFavorites(player);
                    else if (args.length == 1) listFavorites(player);
                    else player.sendMessage(Component.text("Uso: /pwarp favorites [gui]", NamedTextColor.YELLOW));
                }
                case "gui" -> {
                    if (args.length == 1) openCatalog(player, "popular");
                    else player.sendMessage(Component.text("Uso: /pwarp gui", NamedTextColor.YELLOW));
                }
                case "rate" -> rateWarp(player, args);
                case "description", "category", "icon" -> updateMetadata(player, args, args[0].toLowerCase(Locale.ROOT));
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

        private void toggleFavorite(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /pwarp favorite <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[1]);
            UUID playerId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                String id;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id FROM sourcecore_warp_player_warps WHERE name_key=? AND is_public=1 AND active=1 AND suspended=0")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        id = row.getString(1);
                    }
                }
                boolean exists;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_player_favorites WHERE player_uuid=? AND warp_id=?")) {
                    query.setString(1, playerId.toString());
                    query.setString(2, id);
                    try (ResultSet row = query.executeQuery()) { exists = row.next(); }
                }
                if (exists) {
                    try (PreparedStatement delete = connection.prepareStatement(
                            "DELETE FROM sourcecore_warp_player_favorites WHERE player_uuid=? AND warp_id=?")) {
                        delete.setString(1, playerId.toString());
                        delete.setString(2, id);
                        delete.executeUpdate();
                    }
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_warp_player_warps SET favorites=(SELECT COUNT(*) FROM sourcecore_warp_player_favorites WHERE warp_id=?) WHERE id=?")) {
                        update.setString(1, id); update.setString(2, id); update.executeUpdate();
                    }
                    return false;
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_player_favorites(player_uuid,warp_id,created_at) VALUES(?,?,?)")) {
                    insert.setString(1, playerId.toString());
                    insert.setString(2, id);
                    insert.setLong(3, System.currentTimeMillis());
                    insert.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET favorites=(SELECT COUNT(*) FROM sourcecore_warp_player_favorites WHERE warp_id=?) WHERE id=?")) {
                    update.setString(1, id); update.setString(2, id); update.executeUpdate();
                }
                return true;
            }).whenComplete((added, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo actualizar el favorito.", NamedTextColor.RED));
                else if (added == null) player.sendMessage(Component.text("Ese warp no está disponible para favoritos.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text(Boolean.TRUE.equals(added)
                            ? "Player warp añadido a favoritos." : "Player warp eliminado de favoritos.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp.favorite", key, "SUCCESS", Boolean.TRUE.equals(added) ? "added" : "removed");
                }
            }));
        }

        private void updateMetadata(Player player, String[] args, String field) {
            int minimum = field.equals("description") ? 3 : 3;
            if (args.length < minimum || (field.equals("category") || field.equals("icon")) && args.length != 3) {
                player.sendMessage(Component.text("Uso: /pwarp " + field + " <nombre> <valor>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[1]);
            String value = field.equals("description") ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim()
                    : args[2].trim();
            if (value.length() > (field.equals("description") ? 256 : 32)
                    || value.chars().anyMatch(Character::isISOControl)) {
                player.sendMessage(Component.text("El valor supera el límite permitido o contiene caracteres de control.", NamedTextColor.RED));
                return;
            }
            if (field.equals("category") && !value.matches("[A-Za-z0-9_-]{1,24}")) {
                player.sendMessage(Component.text("Categoría inválida: usa letras, números, _ o - (máximo 24).", NamedTextColor.RED));
                return;
            }
            if (field.equals("icon")) {
                org.bukkit.Material material = org.bukkit.Material.matchMaterial(value);
                if (material == null || !material.isItem() || material.isAir()) {
                    player.sendMessage(Component.text("Material de icono inválido.", NamedTextColor.RED));
                    return;
                }
                value = material.name();
            }
            String stored = value;
            UUID ownerId = player.getUniqueId();
            String column = switch (field) {
                case "description" -> "description";
                case "category" -> "category";
                case "icon" -> "icon";
                default -> throw new IllegalArgumentException("Unsupported player-warp metadata field");
            };
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET " + column + "=?,updated_at=? "
                                + "WHERE name_key=? AND owner_uuid=?")) {
                    update.setString(1, stored);
                    update.setLong(2, System.currentTimeMillis());
                    update.setString(3, key);
                    update.setString(4, ownerId.toString());
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo actualizar el player warp.", NamedTextColor.RED));
                else if (updated == 0) player.sendMessage(Component.text("Warp inexistente o no eres su propietario.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text("Player warp actualizado: " + field + ".", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp." + field, key, "SUCCESS", "value=" + stored);
                }
            }));
        }

        private void listFavorites(Player player) {
            UUID playerId = player.getUniqueId();
            plugin.database().supply(connection -> {
                List<String> names = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT w.name,w.owner_name,w.visits,COALESCE(w.rating_sum*1.0/NULLIF(w.rating_count,0),0) "
                                + "FROM sourcecore_warp_player_favorites f JOIN sourcecore_warp_player_warps w ON w.id=f.warp_id "
                                + "WHERE f.player_uuid=? AND w.is_public=1 AND w.active=1 AND w.suspended=0 "
                                + "ORDER BY f.created_at DESC LIMIT 100")) {
                    query.setString(1, playerId.toString());
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) names.add(rows.getString(1) + " — " + rows.getString(2)
                                + " (visitas: " + rows.getLong(3) + ", valoración: "
                                + String.format(Locale.ROOT, "%.1f", rows.getDouble(4)) + "/5)");
                    }
                }
                return List.copyOf(names);
            }).whenComplete((names, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudieron cargar tus favoritos.", NamedTextColor.RED));
                else if (names.isEmpty()) player.sendMessage(Component.text("Todavía no tienes player warps favoritos.", NamedTextColor.GRAY));
                else {
                    player.sendMessage(Component.text("Tus player warps favoritos:", NamedTextColor.GOLD));
                    names.forEach(name -> player.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
                }
            }));
        }

        private void rateWarp(Player player, String[] args) {
            if (args.length != 3) {
                player.sendMessage(Component.text("Uso: /pwarp rate <nombre> <1-5>", NamedTextColor.YELLOW));
                return;
            }
            int stars;
            try { stars = Integer.parseInt(args[2]); }
            catch (NumberFormatException invalid) { stars = 0; }
            if (stars < 1 || stars > 5) {
                player.sendMessage(Component.text("La valoración debe estar entre 1 y 5 estrellas.", NamedTextColor.RED));
                return;
            }
            final int rating = stars;
            String key = normalize(args[1]);
            UUID playerId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                String id, owner;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,owner_uuid FROM sourcecore_warp_player_warps "
                                + "WHERE name_key=? AND is_public=1 AND active=1 AND suspended=0")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return 0;
                        id = row.getString(1); owner = row.getString(2);
                    }
                }
                if (playerId.toString().equals(owner)) return -1;
                Integer previous = null;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT stars FROM sourcecore_warp_player_ratings WHERE warp_id=? AND player_uuid=?")) {
                    query.setString(1, id); query.setString(2, playerId.toString());
                    try (ResultSet row = query.executeQuery()) { if (row.next()) previous = row.getInt(1); }
                }
                try (PreparedStatement upsert = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_player_ratings(warp_id,player_uuid,stars,created_at) VALUES(?,?,?,?) "
                                + "ON CONFLICT(warp_id,player_uuid) DO UPDATE SET stars=excluded.stars,created_at=excluded.created_at")) {
                    upsert.setString(1, id); upsert.setString(2, playerId.toString());
                    upsert.setInt(3, rating); upsert.setLong(4, System.currentTimeMillis());
                    upsert.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET "
                                + "rating_sum=(SELECT COALESCE(SUM(stars),0) FROM sourcecore_warp_player_ratings WHERE warp_id=?),"
                                + "rating_count=(SELECT COUNT(*) FROM sourcecore_warp_player_ratings WHERE warp_id=?) WHERE id=?")) {
                    update.setString(1, id); update.setString(2, id); update.setString(3, id);
                    update.executeUpdate();
                }
                return 1;
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo guardar tu valoración.", NamedTextColor.RED));
                else if (result == -1) player.sendMessage(Component.text("No puedes valorar tu propio player warp.", NamedTextColor.RED));
                else if (result == 0) player.sendMessage(Component.text("Ese player warp no está disponible para valorar.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text("Valoración guardada: " + rating + "/5.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp.rate", key, "SUCCESS", "stars=" + rating);
                }
            }));
        }

        private record VisitTarget(HomeService.Home home, UUID owner, boolean isPublic,
                                   boolean active, boolean suspended, java.math.BigDecimal price,
                                   String priceCurrency) { }

        private void price(Player player, String[] args) {
            if (args.length != 3) {
                player.sendMessage(Component.text("Uso: /pwarp price <nombre> <cantidad>", NamedTextColor.YELLOW));
                return;
            }
            java.math.BigDecimal amount;
            try { amount = new java.math.BigDecimal(args[2]); }
            catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                return;
            }
            if (amount.signum() < 0 || amount.compareTo(new java.math.BigDecimal("1000000000000")) > 0) {
                player.sendMessage(Component.text("El precio debe estar entre 0 y 1000000000000.", NamedTextColor.RED));
                return;
            }
            String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
            currency = currency == null ? null : currency.trim().toLowerCase(Locale.ROOT);
            var info = currency == null ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                    : plugin.api().economy().currency(currency);
            if (info.isEmpty()) {
                player.sendMessage(Component.text("La moneda de warps no está disponible.", NamedTextColor.RED));
                return;
            }
            try { amount = amount.setScale(info.get().decimals(), java.math.RoundingMode.UNNECESSARY); }
            catch (ArithmeticException invalidPrecision) {
                player.sendMessage(Component.text("El precio supera la precisión de la moneda.", NamedTextColor.RED));
                return;
            }
            final String currencyId = currency;
            String key = normalize(args[1]);
            if (pendingVisits.stream().anyMatch(value -> value.endsWith(":" + key))) {
                player.sendMessage(Component.text("Espera a que termine la visita pendiente antes de cambiar el precio.", NamedTextColor.RED));
                return;
            }
            String storedPrice = amount.toPlainString();
            UUID ownerId = player.getUniqueId();
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_player_warps SET price=?,price_currency=?,updated_at=? WHERE name_key=? AND owner_uuid=?")) {
                    update.setString(1, storedPrice);
                    update.setString(2, currencyId);
                    update.setLong(3, System.currentTimeMillis());
                    update.setString(4, key);
                    update.setString(5, ownerId.toString());
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo actualizar el precio.", NamedTextColor.RED));
                else if (updated == 0) player.sendMessage(Component.text("Warp inexistente o no eres su propietario.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text("Precio actualizado: " + storedPrice + " " + currencyId, NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "playerwarp.price", key, "SUCCESS", "price=" + storedPrice + " " + currencyId);
                }
            }));
        }

        private void visit(Player player, String rawName) {
            String key = normalize(rawName);
            UUID visitorId = player.getUniqueId();
            String pendingKey = visitorId + ":" + key;
            if (!pendingVisits.add(pendingKey)) {
                player.sendMessage(Component.text("Ya tienes una visita a este warp en proceso.", NamedTextColor.RED));
                return;
            }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,owner_uuid,name,world,x,y,z,yaw,pitch,created_at,is_public,active,suspended,price,price_currency "
                                + "FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        UUID owner = UUID.fromString(row.getString(2));
                        String rawPrice = row.getString(14);
                        java.math.BigDecimal price = rawPrice == null || rawPrice.isBlank()
                                ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(rawPrice);
                        HomeService.Home home = new HomeService.Home("player-warp:" + row.getString(1), owner,
                                row.getString(3), row.getString(4), row.getDouble(5), row.getDouble(6),
                                row.getDouble(7), row.getFloat(8), row.getFloat(9), "", "ENDER_PEARL",
                                false, row.getLong(10));
                        return new VisitTarget(home, owner, row.getInt(11) == 1, row.getInt(12) == 1,
                                row.getInt(13) == 1, price, row.getString(15));
                    }
                }
            }).whenComplete((target, failure) -> plugin.runSync(() -> {
                if (!active || !player.isOnline()) { pendingVisits.remove(pendingKey); return; }
                if (failure != null) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("No se pudo consultar el player warp.", NamedTextColor.RED));
                    return;
                }
                if (target == null || !target.active() || target.suspended()
                        || (!target.isPublic() && !target.owner().equals(visitorId))) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("Ese player warp no existe, está suspendido o es privado.", NamedTextColor.RED));
                    return;
                }
                if (target.price().signum() < 0) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("El precio del player warp es inválido; acceso bloqueado.", NamedTextColor.RED));
                    return;
                }
                HomeService homes = plugin.services().find(HomeService.class).orElse(null);
                if (homes == null) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("El servicio de teletransporte no está disponible.", NamedTextColor.RED));
                    return;
                }
                boolean ownerVisit = target.owner().equals(visitorId);
                java.math.BigDecimal price = ownerVisit ? java.math.BigDecimal.ZERO : target.price();
                if (price.signum() == 0) {
                    teleportPlayerWarp(player, target, homes, null, pendingKey);
                    return;
                }
                String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
                currency = currency == null ? null : currency.trim().toLowerCase(Locale.ROOT);
                if (currency == null || !currency.matches("[a-z0-9_-]{1,32}")) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("La moneda de warps no está configurada correctamente.", NamedTextColor.RED));
                    return;
                }
                var currencyInfo = plugin.api().economy().currency(currency);
                if (currencyInfo.isEmpty()) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("La moneda de warps no existe.", NamedTextColor.RED));
                    return;
                }
                if (!currency.equals(target.priceCurrency())) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("La moneda configurada no coincide con la moneda de este player warp; el acceso está bloqueado.", NamedTextColor.RED));
                    return;
                }
                try {
                    price = price.setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY);
                } catch (ArithmeticException invalidPrecision) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("El precio del player warp supera la precisión de la moneda.", NamedTextColor.RED));
                    return;
                }
                WarpPaymentCoordinator payments = plugin.services().find(WarpPaymentCoordinator.class).orElse(null);
                if (payments == null) {
                    pendingVisits.remove(pendingKey);
                    player.sendMessage(Component.text("El sistema de pagos de warps no está disponible.", NamedTextColor.RED));
                    return;
                }
                final String paymentCurrency = currency;
                final java.math.BigDecimal paymentAmount = price;
                payments.prepare(visitorId, key, paymentAmount, paymentCurrency, EconomyAccounts.player(target.owner()))
                        .whenComplete((operationId, prepareFailure) -> plugin.runSync(() -> {
                            if (prepareFailure != null) {
                                pendingVisits.remove(pendingKey);
                                player.sendMessage(Component.text("No se pudo reservar el pago: "
                                        + safeFailure(prepareFailure), NamedTextColor.RED));
                                return;
                            }
                            if (!active || !player.isOnline()) {
                                payments.refund(operationId, "player/module unavailable before player-warp teleport");
                                pendingVisits.remove(pendingKey);
                                return;
                            }
                            payments.markTeleporting(operationId).whenComplete((ignored, markFailure) -> plugin.runSync(() -> {
                                if (markFailure != null || !active || !player.isOnline()) {
                                    payments.refund(operationId, "could not begin player-warp teleport");
                                    pendingVisits.remove(pendingKey);
                                    player.sendMessage(Component.text("No se pudo iniciar el pago seguro.", NamedTextColor.RED));
                                    return;
                                }
                                teleportPlayerWarp(player, target, homes, operationId, pendingKey, payments);
                            }));
                        }));
            }));
        }

        private void teleportPlayerWarp(Player player, VisitTarget target, HomeService homes,
                                        String operationId, String pendingKey) {
            teleportPlayerWarp(player, target, homes, operationId, pendingKey,
                    plugin.services().find(WarpPaymentCoordinator.class).orElse(null));
        }

        private void teleportPlayerWarp(Player player, VisitTarget target, HomeService homes,
                                        String operationId, String pendingKey, WarpPaymentCoordinator payments) {
            World world = null;
            try { world = Bukkit.getWorld(UUID.fromString(target.home().world())); }
            catch (IllegalArgumentException ignored) { }
            if (world == null) world = Bukkit.getWorld(target.home().world());
            if (world == null) {
                pendingVisits.remove(pendingKey);
                if (operationId != null && payments != null) payments.refund(operationId, "player warp world unavailable");
                player.sendMessage(Component.text("El mundo de destino no está disponible.", NamedTextColor.RED));
                return;
            }
            final World destinationWorld = world;
            homes.teleportLocationAsync(player,
                    new Location(destinationWorld, target.home().x(), target.home().y(), target.home().z(),
                            target.home().yaw(), target.home().pitch()),
                    "sourcecore.warp.playerwarp.use", "playerwarp.teleport", target.home().name())
                    .whenComplete((moved, teleportFailure) -> {
                        if (Boolean.TRUE.equals(moved) && teleportFailure == null) {
                            if (operationId != null && payments != null) {
                                payments.markTeleported(operationId).thenCompose(ignored -> payments.settle(operationId))
                                        .whenComplete((ignored, settlementFailure) -> {
                                            if (settlementFailure != null) plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                                    "Player warp succeeded but owner payment is pending recovery: " + operationId,
                                                    settlementFailure);
                                        });
                            } else {
                                plugin.database().transaction(connection -> {
                                    try (PreparedStatement update = connection.prepareStatement(
                                            "UPDATE sourcecore_warp_player_warps SET visits=visits+1,updated_at=? WHERE id=?")) {
                                        update.setLong(1, System.currentTimeMillis());
                                        update.setString(2, target.home().id().substring("player-warp:".length()));
                                        update.executeUpdate();
                                    }
                                    return null;
                                }).exceptionally(statsFailure -> {
                                    plugin.getLogger().warning("Could not update player-warp visit statistics: " + statsFailure.getMessage());
                                    return null;
                                });
                            }
                        } else if (operationId != null && payments != null) {
                            payments.refund(operationId, "player warp safe teleport failed")
                                    .exceptionally(refundFailure -> {
                                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                                "Could not refund failed player warp " + operationId, refundFailure);
                                        return null;
                                    });
                        }
                        plugin.runSync(() -> pendingVisits.remove(pendingKey));
                    });
        }

        private String safeFailure(Throwable failure) {
            Throwable current = failure;
            while ((current instanceof java.util.concurrent.CompletionException
                    || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
                current = current.getCause();
            }
            String message = current.getMessage();
            return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
        }

        private void delete(Player player, String[] args) {
            if (args.length != 2) {
                player.sendMessage(Component.text("Uso: /pwarp delete <nombre>", NamedTextColor.YELLOW));
                return;
            }
            String key = normalize(args[1]);
            UUID ownerId = player.getUniqueId();
            boolean admin = player.hasPermission("sourcecore.warp.playerwarp.admin");
            if (pendingVisits.stream().anyMatch(value -> value.endsWith(":" + key))) {
                player.sendMessage(Component.text("No se puede eliminar mientras haya una visita en proceso.", NamedTextColor.RED));
                return;
            }
            plugin.database().transaction(connection -> {
                String warpId, warpOwner;
                try (PreparedStatement ownerQuery = connection.prepareStatement(
                        "SELECT id,owner_uuid FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                    ownerQuery.setString(1, key);
                    try (ResultSet row = ownerQuery.executeQuery()) {
                        if (!row.next()) return 0;
                        warpId = row.getString(1);
                        warpOwner = row.getString(2);
                    }
                }
                if (!admin && !ownerId.toString().equals(warpOwner)) return 0;
                String beneficiary = EconomyAccounts.player(warpOwner);
                try (PreparedStatement pending = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_payment_operations WHERE warp_name=? AND beneficiary_account=? "
                                + "AND (state NOT IN ('SETTLED','REFUNDED') OR (state='SETTLED' AND stats_applied=0)) LIMIT 1")) {
                    pending.setString(1, key);
                    pending.setString(2, beneficiary);
                    try (ResultSet row = pending.executeQuery()) {
                        if (row.next()) return -1;
                    }
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_player_warps WHERE id=? AND (owner_uuid=? OR ?)")) {
                    delete.setString(1, warpId);
                    delete.setString(2, ownerId.toString());
                    delete.setBoolean(3, admin);
                    int removed = delete.executeUpdate();
                    if (removed != 1) return 0;
                }
                try (PreparedStatement favorites = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_player_favorites WHERE warp_id=?")) {
                    favorites.setString(1, warpId); favorites.executeUpdate();
                }
                try (PreparedStatement ratings = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_player_ratings WHERE warp_id=?")) {
                    ratings.setString(1, warpId); ratings.executeUpdate();
                }
                return 1;
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) player.sendMessage(Component.text("No se pudo eliminar el warp.", NamedTextColor.RED));
                else if (deleted == -1) player.sendMessage(Component.text(
                        "No se puede eliminar este warp mientras existan pagos pendientes o estadísticas por recuperar.", NamedTextColor.RED));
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
            if (pendingVisits.stream().anyMatch(value -> value.endsWith(":" + key))) {
                player.sendMessage(Component.text("No se puede cambiar la visibilidad mientras hay una visita en proceso.", NamedTextColor.RED));
                return;
            }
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
            if (args.length == 1) return List.of("set", "delete", "private", "public", "price", "favorite", "favorites", "gui", "rate", "description", "category", "icon", "list").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2 && args[0].equalsIgnoreCase("favorites")
                    && "gui".startsWith(args[1].toLowerCase(Locale.ROOT))) return List.of("gui");
            return List.of();
        }
    }

    private final class PlayerWarpsCommand extends SimpleCommand {
        private PlayerWarpsCommand() { super(plugin, "pwarps", "sourcecore.warp.playerwarp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 1 && args[0].equalsIgnoreCase("gui")) {
                if (sender instanceof Player player) openCatalog(player, "popular");
                else sender.sendMessage(Component.text("El catálogo visual solo está disponible dentro del juego.", NamedTextColor.RED));
                return;
            }
            if (args.length == 1 && args[0].equalsIgnoreCase("favorites")) {
                if (sender instanceof Player player) openFavorites(player);
                else sender.sendMessage(Component.text("Los favoritos requieren un jugador.", NamedTextColor.RED));
                return;
            }
            String sort = args.length == 0 ? "popular" : args[0].toLowerCase(Locale.ROOT);
            String categoryFilter = null;
            if ("category".equals(sort) && args.length == 2) {
                categoryFilter = normalize(args[1]);
                if (!categoryFilter.matches("[a-z0-9_-]{1,24}")) {
                    sender.sendMessage(Component.text("Categoría inválida.", NamedTextColor.RED));
                    return;
                }
            } else if (args.length > 1 || !Set.of("popular", "rated", "new").contains(sort)) {
                sender.sendMessage(Component.text("Uso: /pwarps [popular|rated|new] | /pwarps category <categoría>", NamedTextColor.YELLOW));
                return;
            }
            final String selectedCategory = categoryFilter;
            String order = switch (sort) {
                case "rated" -> "rating DESC, w.rating_count DESC, w.visits DESC";
                case "new" -> "w.created_at DESC, w.name_key ASC";
                default -> "w.visits DESC, rating DESC, w.created_at DESC";
            };
            plugin.database().supply(connection -> {
                List<String> names = new ArrayList<>();
                String sql = "SELECT w.name,w.owner_name,w.visits,w.favorites,"
                        + "COALESCE(w.rating_sum*1.0/NULLIF(w.rating_count,0),0) AS rating,w.rating_count "
                        + "FROM sourcecore_warp_player_warps w WHERE w.is_public=1 AND w.active=1 AND w.suspended=0 "
                        + (selectedCategory == null ? "" : "AND lower(w.category)=? ")
                        + "ORDER BY " + order + " LIMIT 100";
                try (PreparedStatement query = connection.prepareStatement(sql)) {
                    if (selectedCategory != null) query.setString(1, selectedCategory);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) names.add(rows.getString(1) + " — " + rows.getString(2)
                                + " (visitas: " + rows.getLong(3) + ", favoritos: " + rows.getInt(4)
                                + ", valoración: " + String.format(Locale.ROOT, "%.1f", rows.getDouble(5))
                                + "/5 en " + rows.getInt(6) + " votos)");
                    }
                }
                return List.copyOf(names);
            }).whenComplete((names, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo cargar el catálogo.", NamedTextColor.RED));
                else if (names.isEmpty()) sender.sendMessage(Component.text("No hay player warps públicos.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Player warps públicos — " + sort + ":", NamedTextColor.GOLD));
                    names.forEach(name -> sender.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("gui", "favorites", "popular", "rated", "new", "category").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private void openFavorites(Player viewer) {
        UUID playerId = viewer.getUniqueId();
        plugin.database().supply(connection -> {
            List<CatalogEntry> entries = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT w.name,w.owner_name,w.description,w.category,w.icon,w.visits,w.favorites,"
                            + "COALESCE(w.rating_sum*1.0/NULLIF(w.rating_count,0),0),w.rating_count "
                            + "FROM sourcecore_warp_player_favorites f JOIN sourcecore_warp_player_warps w ON w.id=f.warp_id "
                            + "WHERE f.player_uuid=? AND w.is_public=1 AND w.active=1 AND w.suspended=0 "
                            + "ORDER BY f.created_at DESC LIMIT 200")) {
                query.setString(1, playerId.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) entries.add(new CatalogEntry(rows.getString(1), rows.getString(2),
                            rows.getString(3), rows.getString(4), rows.getString(5), rows.getLong(6),
                            rows.getInt(7), rows.getDouble(8), rows.getInt(9)));
                }
            }
            return List.copyOf(entries);
        }).whenComplete((entries, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) return;
            if (failure != null) viewer.sendMessage(Component.text("No se pudieron cargar tus favoritos.", NamedTextColor.RED));
            else if (entries.isEmpty()) viewer.sendMessage(Component.text("Todavía no tienes player warps favoritos.", NamedTextColor.GRAY));
            else new PlayerWarpCatalogMenu(viewer, entries).open();
        }));
    }

    private record CatalogEntry(String name, String owner, String description, String category, String icon,
                                long visits, int favorites, double rating, int votes) { }

    private void openCatalog(Player viewer, String sort) {
        String order = switch (sort) {
            case "rated" -> "rating DESC,w.rating_count DESC,w.visits DESC";
            case "new" -> "w.created_at DESC,w.name_key ASC";
            default -> "w.visits DESC,rating DESC,w.created_at DESC";
        };
        plugin.database().supply(connection -> {
            List<CatalogEntry> entries = new ArrayList<>();
            String sql = "SELECT w.name,w.owner_name,w.description,w.category,w.icon,w.visits,w.favorites,"
                    + "COALESCE(w.rating_sum*1.0/NULLIF(w.rating_count,0),0) AS rating,w.rating_count "
                    + "FROM sourcecore_warp_player_warps w WHERE w.is_public=1 AND w.active=1 AND w.suspended=0 "
                    + "ORDER BY " + order + " LIMIT 200";
            try (PreparedStatement query = connection.prepareStatement(sql);
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) entries.add(new CatalogEntry(rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getString(5), rows.getLong(6), rows.getInt(7),
                        rows.getDouble(8), rows.getInt(9)));
            }
            return List.copyOf(entries);
        }).whenComplete((entries, failure) -> plugin.runSync(() -> {
            if (!active || !viewer.isOnline()) return;
            if (failure != null) {
                viewer.sendMessage(Component.text("No se pudo cargar el catálogo de player warps.", NamedTextColor.RED));
                return;
            }
            new PlayerWarpCatalogMenu(viewer, entries).open();
        }));
    }

    private final class PlayerWarpCatalogMenu extends PagedMenu<CatalogEntry> {
        private final List<CatalogEntry> entries;
        private PlayerWarpCatalogMenu(Player viewer, List<CatalogEntry> entries) {
            super(plugin, viewer);
            this.entries = List.copyOf(entries);
        }

        @Override protected Component title() {
            return Component.text("SourceCore - Player Warps", NamedTextColor.DARK_AQUA);
        }

        @Override protected List<CatalogEntry> entries() { return entries; }

        @Override protected boolean searchable() { return true; }

        @Override protected String searchText(CatalogEntry entry) {
            return entry.name() + " " + entry.owner() + " " + entry.category() + " "
                    + (entry.description() == null ? "" : entry.description());
        }

        @Override protected ItemStack icon(CatalogEntry entry) {
            org.bukkit.Material material = entry.icon() == null ? null : org.bukkit.Material.matchMaterial(entry.icon());
            if (material == null || !material.isItem() || material.isAir()) material = org.bukkit.Material.ENDER_PEARL;
            return ItemBuilder.of(material)
                    .name(Component.text(entry.name(), NamedTextColor.GREEN))
                    .lore(List.of(
                            Component.text("Propietario: " + entry.owner(), NamedTextColor.GRAY),
                            Component.text("Categoría: " + entry.category(), NamedTextColor.GRAY),
                            Component.text(entry.description() == null ? "" : entry.description(), NamedTextColor.GRAY),
                            Component.text("Visitas: " + entry.visits(), NamedTextColor.GRAY),
                            Component.text("Favoritos: " + entry.favorites(), NamedTextColor.GRAY),
                            Component.text("Valoración: " + String.format(Locale.ROOT, "%.1f", entry.rating())
                                    + "/5 (" + entry.votes() + " votos)", NamedTextColor.GRAY),
                            Component.text("Clic izquierdo: visitar", NamedTextColor.YELLOW),
                            Component.text("Clic derecho: favorito", NamedTextColor.YELLOW)))
                    .build();
        }

        @Override protected void onSelect(CatalogEntry entry, MenuItem.MenuClick click) {
            if (click.isLeft()) {
                viewer.closeInventory();
                viewer.performCommand("pwarp " + entry.name());
            } else if (click.isRight()) {
                viewer.performCommand("pwarp favorite " + entry.name());
            }
        }

        @Override protected java.util.function.Supplier<Menu> parent() { return () -> null; }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
