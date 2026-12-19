package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.warp.HomeService;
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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.UUID;

/** Staff-managed public warps using the same safe, non-blocking teleport pipeline as homes. */
public final class ServerWarpsModule implements Module {
    private record WarpAccess(HomeService.Home home, String key, String permission, String visibility,
                               int cooldownSeconds, int maxUses, String cost, String costCurrency) { }
    private record WarpName(String name, String key, String permission, String visibility) { }

    private final SourceCorePlugin plugin;
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final Set<String> pendingUses = ConcurrentHashMap.newKeySet();
    private dev.sourcecore.warp.WarpPaymentCoordinator payments;
    private volatile List<WarpName> cachedNames = List.of();
    private volatile boolean active;

    public ServerWarpsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    private void refreshNames() {
        plugin.database().supply(connection -> {
            List<WarpName> names = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT name,name_key,permission,visibility FROM sourcecore_warp_server_warps ORDER BY name_key LIMIT 200");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) names.add(new WarpName(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4)));
            }
            return List.copyOf(names);
        }).whenComplete((names, failure) -> {
            if (active && failure == null && names != null) cachedNames = names;
            else plugin.getLogger().warning("Could not refresh the warp name cache.");
        });
    }

    private static boolean visibleTo(CommandSender sender, WarpName warp) {
        if (sender.hasPermission("sourcecore.warp.warp.admin")) return true;
        String permission = warp.permission() == null ? "" : warp.permission().trim();
        String visibility = warp.visibility() == null ? "PUBLIC" : warp.visibility().toUpperCase(Locale.ROOT);
        return switch (visibility) {
            case "PUBLIC" -> permission.isBlank() || sender.hasPermission(permission);
            case "RESTRICTED" -> !permission.isBlank() && sender.hasPermission(permission);
            case "PRIVATE" -> sender.hasPermission("sourcecore.warp.warp." + warp.key());
            default -> false;
        };
    }

    @Override public String id() { return "warps"; }
    @Override public Set<String> dependencies() { return Set.of("homes"); }

    @Override
    public void enable() {
        active = true;
        payments = plugin.services().find(dev.sourcecore.warp.WarpPaymentCoordinator.class).orElse(null);
        refreshNames();
        plugin.commands().register(id(), new WarpCommand(), new WarpsCommand(),
                new SetWarpCommand(), new DeleteWarpCommand());
    }

    @Override
    public void disable() {
        active = false;
        cachedNames = List.of();
        cooldowns.clear();
        pendingUses.clear();
        payments = null;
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
            String useKey = player.getUniqueId() + ":" + key;
            long now = System.currentTimeMillis();
            if (cooldowns.size() > 4096) cooldowns.entrySet().removeIf(entry -> entry.getValue() <= now);
            Long cooldownUntil = cooldowns.get(useKey);
            if (cooldownUntil != null && cooldownUntil > now) {
                player.sendMessage(Component.text("Debes esperar " + Math.max(1, (cooldownUntil - now + 999) / 1000)
                        + "s antes de volver a usar este warp.", NamedTextColor.RED));
                return;
            }
            if (!pendingUses.add(useKey)) {
                player.sendMessage(Component.text("Ya tienes un uso de este warp en proceso.", NamedTextColor.RED));
                return;
            }
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,name,display_name,world,x,y,z,yaw,pitch,created_at,permission,visibility,cooldown,max_uses,cost,cost_currency "
                                + "FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    query.setString(1, key);
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        String display = row.getString(3);
                        HomeService.Home home = new HomeService.Home("server-warp:" + row.getString(1), null,
                                display == null || display.isBlank() ? row.getString(2) : display, row.getString(4),
                                row.getDouble(5), row.getDouble(6), row.getDouble(7), row.getFloat(8), row.getFloat(9),
                                "", "ENDER_PEARL", false, row.getLong(10));
                        return new WarpAccess(home, key, row.getString(11), row.getString(12),
                                row.getInt(13), row.getInt(14), row.getString(15), row.getString(16));
                    }
                }
            }).whenComplete((warp, failure) -> plugin.runSync(() -> {
                if (!active || !player.isOnline()) { pendingUses.remove(useKey); return; }
                if (failure != null) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("No se pudo consultar el destino.", NamedTextColor.RED));
                    return;
                }
                if (warp == null) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("Ese warp no existe.", NamedTextColor.RED));
                    return;
                }
                boolean admin = player.hasPermission("sourcecore.warp.warp.admin");
                String visibility = warp.visibility() == null ? "PUBLIC" : warp.visibility().toUpperCase(Locale.ROOT);
                String customPermission = warp.permission() == null ? "" : warp.permission().trim();
                boolean visible = switch (visibility) {
                    case "PUBLIC" -> customPermission.isBlank() || player.hasPermission(customPermission);
                    case "RESTRICTED" -> !customPermission.isBlank() && player.hasPermission(customPermission);
                    case "PRIVATE" -> player.hasPermission("sourcecore.warp.warp." + key);
                    default -> false;
                };
                if (!admin && !visible) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("No tienes permiso para usar este warp.", NamedTextColor.RED));
                    return;
                }
                java.math.BigDecimal cost;
                try { cost = new java.math.BigDecimal(warp.cost() == null ? "0" : warp.cost()); }
                catch (NumberFormatException invalid) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("El precio de este warp no es válido; acceso bloqueado.", NamedTextColor.RED));
                    return;
                }
                if (cost.signum() < 0) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("El precio de este warp no es válido; acceso bloqueado.", NamedTextColor.RED));
                    return;
                }
                HomeService homes = plugin.services().find(HomeService.class).orElse(null);
                if (homes == null) {
                    pendingUses.remove(useKey);
                    player.sendMessage(Component.text("El servicio de teletransporte no está disponible.", NamedTextColor.RED));
                    return;
                }
                boolean bypassLimit = player.hasPermission("sourcecore.warp.bypass.limit");
                reserveUse(warp, player.getUniqueId(), bypassLimit).whenComplete((reserved, reserveFailure) -> plugin.runSync(() -> {
                    if (!active) {
                        pendingUses.remove(useKey);
                        if (Boolean.TRUE.equals(reserved)) releaseUse(warp, player.getUniqueId(), true);
                        return;
                    }
                    if (reserveFailure != null || !Boolean.TRUE.equals(reserved)) {
                        pendingUses.remove(useKey);
                        player.sendMessage(Component.text(reserveFailure == null
                                ? "El warp cambió o alcanzaste su límite de usos; vuelve a intentarlo."
                                : "No se pudo reservar el uso del warp.", NamedTextColor.RED));
                        return;
                    }
                    beginWarpTeleport(player, warp, homes, cost, useKey, bypassLimit);
                }));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) return List.of();
            return cachedNames.stream().filter(warp -> visibleTo(sender, warp))
                    .map(WarpName::name)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
    }

    private void beginWarpTeleport(Player player, WarpAccess warp, HomeService homes,
                                    java.math.BigDecimal cost, String useKey, boolean bypassLimit) {
        if (!active || !player.isOnline()) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            return;
        }
        World world = null;
        try { world = Bukkit.getWorld(UUID.fromString(warp.home().world())); }
        catch (IllegalArgumentException ignored) { }
        if (world == null) world = Bukkit.getWorld(warp.home().world());
        if (world == null) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            player.sendMessage(Component.text("El mundo de destino no está disponible.", NamedTextColor.RED));
            return;
        }
        final World destinationWorld = world;
        String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
        if (currency != null) currency = currency.trim().toLowerCase(Locale.ROOT);
        if (currency == null || !currency.matches("[a-z0-9_-]{1,32}")) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            player.sendMessage(Component.text("La moneda de warps no está configurada correctamente.", NamedTextColor.RED));
            return;
        }
        java.util.Optional<dev.sourcecore.api.SourceCoreApi.CurrencyInfo> currencyInfo =
                plugin.api().economy().currency(currency);
        if (currencyInfo.isEmpty()) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            player.sendMessage(Component.text("La moneda de warps no existe.", NamedTextColor.RED));
            return;
        }
        if (cost.signum() > 0 && !currency.equals(warp.costCurrency())) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            player.sendMessage(Component.text("La moneda configurada no coincide con la moneda de este warp; el acceso está bloqueado.", NamedTextColor.RED));
            return;
        }
        try {
            cost = cost.setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidPrecision) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), true);
            player.sendMessage(Component.text("El precio del warp supera la precisión de la moneda.", NamedTextColor.RED));
            return;
        }
        dev.sourcecore.warp.WarpPaymentCoordinator coordinator = payments;
        java.util.concurrent.CompletableFuture<String> prepared = cost.signum() == 0
                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                : coordinator.prepare(player.getUniqueId(), warp.key(), cost, currency);
        prepared.whenComplete((operationId, prepareFailure) -> plugin.runSync(() -> {
            if (prepareFailure != null) {
                pendingUses.remove(useKey);
                releaseUse(warp, player.getUniqueId(), true);
                player.sendMessage(Component.text("No se pudo reservar el pago del warp: "
                        + safeFailure(prepareFailure), NamedTextColor.RED));
                return;
            }
            if (!active || !player.isOnline()) {
                pendingUses.remove(useKey);
                if (operationId != null) coordinator.refund(operationId, "player/module unavailable before teleport");
                releaseUse(warp, player.getUniqueId(), true);
                return;
            }
            java.util.concurrent.CompletableFuture<Void> mark = operationId == null
                    ? java.util.concurrent.CompletableFuture.completedFuture(null)
                    : coordinator.markTeleporting(operationId);
            mark.whenComplete((ignored, markFailure) -> plugin.runSync(() -> {
                if (!active || !player.isOnline()) {
                    pendingUses.remove(useKey);
                    if (operationId != null) coordinator.refund(operationId, "module/player unavailable before teleport");
                    releaseUse(warp, player.getUniqueId(), true);
                    return;
                }
                if (markFailure != null) {
                    pendingUses.remove(useKey);
                    if (operationId != null) coordinator.refund(operationId, "could not begin teleport");
                    releaseUse(warp, player.getUniqueId(), true);
                    player.sendMessage(Component.text("No se pudo iniciar el pago seguro del warp.", NamedTextColor.RED));
                    return;
                }
                homes.teleportLocationAsync(player,
                        new Location(destinationWorld, warp.home().x(), warp.home().y(), warp.home().z(),
                                warp.home().yaw(), warp.home().pitch()),
                        "sourcecore.warp.warp.use", "warp.teleport", warp.home().name())
                        .whenComplete((moved, teleportFailure) -> {
                            if (Boolean.TRUE.equals(moved) && teleportFailure == null) {
                                if (operationId == null) {
                                    plugin.runSync(() -> {
                                        pendingUses.remove(useKey);
                                        if (active && warp.cooldownSeconds() > 0) cooldowns.put(useKey,
                                                System.currentTimeMillis() + warp.cooldownSeconds() * 1000L);
                                    });
                                } else {
                                    coordinator.markTeleported(operationId).thenCompose(done -> coordinator.settle(operationId))
                                            .whenComplete((done, settlementFailure) -> {
                                                if (settlementFailure != null) plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                                        "Warp was successful but payment settlement is pending recovery: " + operationId,
                                                        settlementFailure);
                                            });
                                    plugin.runSync(() -> {
                                        pendingUses.remove(useKey);
                                        if (active && warp.cooldownSeconds() > 0) cooldowns.put(useKey,
                                                System.currentTimeMillis() + warp.cooldownSeconds() * 1000L);
                                    });
                                }
                            } else {
                                if (operationId != null) coordinator.refund(operationId, "safe warp teleport failed")
                                        .exceptionally(refundFailure -> {
                                            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                                    "Could not refund failed paid warp " + operationId, refundFailure);
                                            return null;
                                        });
                                releaseUse(warp, player.getUniqueId(), true);
                                plugin.runSync(() -> pendingUses.remove(useKey));
                            }
                        });
            }));
        }));
    }

    private static String safeFailure(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private java.util.concurrent.CompletableFuture<Boolean> reserveUse(WarpAccess warp, UUID playerId, boolean bypassLimit) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement priceQuery = connection.prepareStatement(
                    "SELECT cost,cost_currency FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                priceQuery.setString(1, warp.key());
                try (ResultSet row = priceQuery.executeQuery()) {
                    if (!row.next()) return false;
                    String currentRaw = row.getString(1);
                    java.math.BigDecimal currentCost = currentRaw == null || currentRaw.isBlank()
                            ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(currentRaw);
                    java.math.BigDecimal quotedCost = new java.math.BigDecimal(warp.cost() == null ? "0" : warp.cost());
                    if (currentCost.compareTo(quotedCost) != 0
                            || !java.util.Objects.equals(warp.costCurrency(), row.getString(2))) return false;
                }
            }
            if (warp.maxUses() > 0 && !bypassLimit) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT uses FROM sourcecore_warp_server_uses WHERE warp_name=? AND player_uuid=?")) {
                    query.setString(1, warp.key());
                    query.setString(2, playerId.toString());
                    try (ResultSet row = query.executeQuery()) {
                        if (row.next() && row.getInt(1) >= warp.maxUses()) return false;
                    }
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_server_warps SET visits=visits+1 WHERE name_key=?")) {
                update.setString(1, warp.key());
                if (update.executeUpdate() != 1) return false;
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_server_uses(warp_name,player_uuid,uses) VALUES(?,?,1) "
                            + "ON CONFLICT(warp_name,player_uuid) DO UPDATE SET uses=uses+1")) {
                update.setString(1, warp.key());
                update.setString(2, playerId.toString());
                update.executeUpdate();
            }
            return true;
        });
    }

    private void releaseUse(WarpAccess warp, UUID player, boolean decrementUsage) {
        plugin.database().transaction(connection -> {
            if (decrementUsage) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_server_uses SET uses=MAX(0,uses-1) WHERE warp_name=? AND player_uuid=?")) {
                    update.setString(1, warp.key());
                    update.setString(2, player.toString());
                    update.executeUpdate();
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_server_warps SET visits=MAX(0,visits-1) WHERE name_key=?")) {
                update.setString(1, warp.key());
                update.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().warning("Could not roll back a rejected server-warp use reservation: " + failure.getMessage());
            return null;
        });
    }

    private final class WarpsCommand extends SimpleCommand {
        private WarpsCommand() { super(plugin, "warps", "sourcecore.warp.warp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 1 && args[0].equalsIgnoreCase("gui")) {
                if (sender instanceof Player player) new ServerWarpMenu(player, cachedNames.stream()
                        .filter(warp -> visibleTo(player, warp)).toList()).open();
                else sender.sendMessage(Component.text("El catálogo visual solo está disponible dentro del juego.", NamedTextColor.RED));
                return;
            }
            if (args.length == 1 && args[0].equalsIgnoreCase("favorites")) {
                if (sender instanceof Player player) listFavorites(player);
                else sender.sendMessage(Component.text("Los favoritos son personales y requieren un jugador.", NamedTextColor.RED));
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("favorites") && args[1].equalsIgnoreCase("gui")) {
                if (sender instanceof Player player) openFavorites(player);
                else sender.sendMessage(Component.text("Los favoritos son personales y requieren un jugador.", NamedTextColor.RED));
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("favorite")) {
                if (sender instanceof Player player) toggleFavorite(player, args[1]);
                else sender.sendMessage(Component.text("Los favoritos son personales y requieren un jugador.", NamedTextColor.RED));
                return;
            }
            if (args.length != 0) {
                sender.sendMessage(Component.text("Uso: /warps [gui|favorites [gui]|favorite <nombre>]", NamedTextColor.YELLOW));
                return;
            }
            List<String> names = cachedNames.stream().filter(warp -> visibleTo(sender, warp))
                    .map(WarpName::name).toList();
            if (names.isEmpty()) sender.sendMessage(Component.text("Todavía no hay warps disponibles.", NamedTextColor.GRAY));
            else {
                sender.sendMessage(Component.text("Warps disponibles (" + names.size() + "):", NamedTextColor.GOLD));
                sender.sendMessage(Component.text(String.join(", ", names), NamedTextColor.YELLOW));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("gui", "favorites", "favorite"));
            if (args.length == 2 && args[0].equalsIgnoreCase("favorite"))
                return filter(args[1], cachedNames.stream().filter(warp -> visibleTo(sender, warp)).map(WarpName::name).toList());
            if (args.length == 2 && args[0].equalsIgnoreCase("favorites")) return filter(args[1], List.of("gui"));
            return List.of();
        }
    }

    private void toggleFavorite(Player player, String rawName) {
        String key = normalize(rawName);
        UUID playerId = player.getUniqueId();
        plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT name,permission,visibility FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                query.setString(1, key);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    return new WarpName(row.getString(1), key, row.getString(2), row.getString(3));
                }
            }
        }).whenComplete((snapshot, lookupFailure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (lookupFailure != null) {
                player.sendMessage(Component.text("No se pudo consultar el warp.", NamedTextColor.RED));
                return;
            }
            if (snapshot == null || !visibleTo(player, snapshot)) {
                player.sendMessage(Component.text("Ese warp no está disponible para tus favoritos.", NamedTextColor.RED));
                return;
            }
            plugin.database().transaction(connection -> {
                try (PreparedStatement verify = connection.prepareStatement(
                        "SELECT name,permission,visibility FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    verify.setString(1, key);
                    try (ResultSet row = verify.executeQuery()) {
                        if (!row.next() || !snapshot.name().equals(row.getString(1))
                                || !java.util.Objects.equals(snapshot.permission(), row.getString(2))
                                || !java.util.Objects.equals(snapshot.visibility(), row.getString(3))) return null;
                    }
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_server_favorites WHERE player_uuid=? AND warp_name=?")) {
                    delete.setString(1, playerId.toString()); delete.setString(2, key);
                    if (delete.executeUpdate() > 0) return false;
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_server_favorites(player_uuid,warp_name) VALUES(?,?)")) {
                    insert.setString(1, playerId.toString()); insert.setString(2, key);
                    insert.executeUpdate();
                }
                return true;
            }).whenComplete((added, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) player.sendMessage(Component.text("No se pudo actualizar el favorito.", NamedTextColor.RED));
                else if (added == null) player.sendMessage(Component.text("El acceso al warp cambió; vuelve a intentarlo.", NamedTextColor.RED));
                else {
                    player.sendMessage(Component.text(Boolean.TRUE.equals(added)
                            ? "Warp añadido a favoritos." : "Warp eliminado de favoritos.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(playerId, player.getName(),
                            "warp.favorite", key, "SUCCESS", Boolean.TRUE.equals(added) ? "added" : "removed");
                }
            }));
        }));
    }

    private void listFavorites(Player player) {
        UUID playerId = player.getUniqueId();
        plugin.database().supply(connection -> {
            List<WarpName> favorites = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT w.name,w.permission,w.visibility FROM sourcecore_warp_server_favorites f "
                            + "JOIN sourcecore_warp_server_warps w ON w.name_key=f.warp_name "
                            + "WHERE f.player_uuid=? ORDER BY w.name_key LIMIT 100")) {
                query.setString(1, playerId.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) favorites.add(new WarpName(rows.getString(1), normalize(rows.getString(1)),
                            rows.getString(2), rows.getString(3)));
                }
            }
            return List.copyOf(favorites);
        }).whenComplete((favorites, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null) player.sendMessage(Component.text("No se pudieron cargar tus favoritos.", NamedTextColor.RED));
            else {
                List<String> visible = favorites.stream().filter(warp -> visibleTo(player, warp))
                        .map(WarpName::name).toList();
                if (visible.isEmpty()) player.sendMessage(Component.text("No tienes warps favoritos disponibles.", NamedTextColor.GRAY));
                else {
                    player.sendMessage(Component.text("Tus warps favoritos:", NamedTextColor.GOLD));
                    visible.forEach(name -> player.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
                }
            }
        }));
    }

    private void openFavorites(Player viewer) {
        UUID playerId = viewer.getUniqueId();
        plugin.database().supply(connection -> {
            List<WarpName> favorites = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT w.name,w.permission,w.visibility FROM sourcecore_warp_server_favorites f "
                            + "JOIN sourcecore_warp_server_warps w ON w.name_key=f.warp_name "
                            + "WHERE f.player_uuid=? ORDER BY w.name_key LIMIT 200")) {
                query.setString(1, playerId.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) favorites.add(new WarpName(rows.getString(1), normalize(rows.getString(1)),
                            rows.getString(2), rows.getString(3)));
                }
            }
            return List.copyOf(favorites);
        }).whenComplete((favorites, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) return;
            if (failure != null) {
                viewer.sendMessage(Component.text("No se pudieron cargar tus favoritos.", NamedTextColor.RED));
                return;
            }
            List<WarpName> visible = favorites.stream().filter(warp -> visibleTo(viewer, warp)).toList();
            if (visible.isEmpty()) viewer.sendMessage(Component.text("No tienes warps favoritos disponibles.", NamedTextColor.GRAY));
            else new ServerWarpMenu(viewer, visible).open();
        }));
    }

    private final class ServerWarpMenu extends PagedMenu<WarpName> {
        private final List<WarpName> entries;
        private ServerWarpMenu(Player viewer, List<WarpName> entries) {
            super(plugin, viewer);
            this.entries = List.copyOf(entries);
        }

        @Override protected Component title() {
            return Component.text("SourceCore - Warps", NamedTextColor.DARK_AQUA);
        }

        @Override protected List<WarpName> entries() { return entries; }
        @Override protected boolean searchable() { return true; }
        @Override protected String searchText(WarpName warp) {
            return warp.name() + " " + warp.key() + " " + warp.visibility();
        }

        @Override protected ItemStack icon(WarpName warp) {
            return ItemBuilder.of(org.bukkit.Material.ENDER_PEARL)
                    .name(Component.text(warp.name(), NamedTextColor.GREEN))
                    .lore(List.of(Component.text("Visibilidad: " + warp.visibility(), NamedTextColor.GRAY),
                            Component.text(warp.permission() == null || warp.permission().isBlank()
                                    ? "Sin permiso adicional" : "Permiso: " + warp.permission(), NamedTextColor.GRAY),
                            Component.text("Clic izquierdo: visitar", NamedTextColor.YELLOW),
                            Component.text("Clic derecho: favorito", NamedTextColor.YELLOW)))
                    .build();
        }

        @Override protected void onSelect(WarpName warp, MenuItem.MenuClick click) {
            if (click.isLeft()) {
                viewer.closeInventory();
                viewer.performCommand("warp " + warp.name());
            } else if (click.isRight()) {
                viewer.performCommand("warps favorite " + warp.name());
            }
        }

        @Override protected java.util.function.Supplier<Menu> parent() { return () -> null; }
    }

    private final class SetWarpCommand extends SimpleCommand {
        private SetWarpCommand() { super(plugin, "setwarp", "sourcecore.warp.warp.admin"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 0 && args[0].equalsIgnoreCase("price")) {
                setPrice(sender, args);
                return;
            }
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden establecer un warp.", NamedTextColor.RED));
                return;
            }
            if (args.length != 1) {
                sender.sendMessage(Component.text("Uso: /setwarp <nombre> | /setwarp price <nombre> <cantidad>", NamedTextColor.YELLOW));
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
        private void setPrice(CommandSender sender, String[] args) {
            if (args.length != 3) {
                sender.sendMessage(Component.text("Uso: /setwarp price <nombre> <cantidad>", NamedTextColor.YELLOW));
                return;
            }
            java.math.BigDecimal amount;
            try { amount = new java.math.BigDecimal(args[2]); }
            catch (NumberFormatException invalid) {
                sender.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                return;
            }
            if (amount.signum() < 0 || amount.compareTo(new java.math.BigDecimal("1000000000000")) > 0) {
                sender.sendMessage(Component.text("El precio debe estar entre 0 y 1000000000000.", NamedTextColor.RED));
                return;
            }
            String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
            currency = currency == null ? null : currency.trim().toLowerCase(Locale.ROOT);
            var info = currency == null ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                    : plugin.api().economy().currency(currency);
            if (info.isEmpty()) {
                sender.sendMessage(Component.text("La moneda configurada no está disponible.", NamedTextColor.RED));
                return;
            }
            try { amount = amount.setScale(info.get().decimals(), java.math.RoundingMode.UNNECESSARY); }
            catch (ArithmeticException invalidPrecision) {
                sender.sendMessage(Component.text("El precio supera la precisión de la moneda.", NamedTextColor.RED));
                return;
            }
            final String currencyId = currency;
            final String key = normalize(args[1]);
            final String storedPrice = amount.toPlainString();
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_server_warps SET cost=?,cost_currency=? WHERE name_key=?")) {
                    update.setString(1, storedPrice);
                    update.setString(2, currencyId);
                    update.setString(3, key);
                    return update.executeUpdate();
                }
            }).whenComplete((updated, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo actualizar el precio del warp.", NamedTextColor.RED));
                else if (updated == 0) sender.sendMessage(Component.text("Ese warp no existe.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Precio actualizado: " + storedPrice + " " + currencyId, NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player
                                    ? player.getUniqueId() : null, sender.getName(),
                            "warp.price", key, "SUCCESS", "price=" + storedPrice + " " + currencyId);
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("price"));
            return List.of();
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
                try (PreparedStatement pending = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_payment_operations WHERE warp_name=? "
                                + "AND beneficiary_account=? AND state NOT IN ('SETTLED','REFUNDED') LIMIT 1")) {
                    pending.setString(1, key);
                    pending.setString(2, dev.sourcecore.api.EconomyAccounts.treasury());
                    try (ResultSet row = pending.executeQuery()) {
                        if (row.next()) return -1;
                    }
                }
                int removed;
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    delete.setString(1, key);
                    removed = delete.executeUpdate();
                }
                if (removed == 1) {
                    try (PreparedStatement favorites = connection.prepareStatement(
                            "DELETE FROM sourcecore_warp_server_favorites WHERE warp_name=?")) {
                        favorites.setString(1, key);
                        favorites.executeUpdate();
                    }
                    try (PreparedStatement usage = connection.prepareStatement(
                            "DELETE FROM sourcecore_warp_server_uses WHERE warp_name=?")) {
                        usage.setString(1, key);
                        usage.executeUpdate();
                    }
                }
                return removed;
            }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo eliminar el warp.", NamedTextColor.RED));
                else if (deleted == -1) sender.sendMessage(Component.text(
                        "No se puede eliminar este warp mientras existan pagos pendientes o en revisión.", NamedTextColor.RED));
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
