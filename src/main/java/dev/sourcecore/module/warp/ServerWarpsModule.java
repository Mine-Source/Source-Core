package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.warp.HomeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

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
                               int cooldownSeconds, int maxUses, String cost) { }

    private final SourceCorePlugin plugin;
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final Set<String> pendingUses = ConcurrentHashMap.newKeySet();
    private dev.sourcecore.warp.WarpPaymentCoordinator payments;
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
        payments = plugin.services().find(dev.sourcecore.warp.WarpPaymentCoordinator.class).orElse(null);
        refreshNames();
        plugin.commands().register(id(), new WarpCommand(), new WarpsCommand(),
                new SetWarpCommand(), new DeleteWarpCommand(), new WarpPaymentsCommand());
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
                        "SELECT id,name,display_name,world,x,y,z,yaw,pitch,created_at,permission,visibility,cooldown,max_uses,cost "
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
                                row.getInt(13), row.getInt(14), row.getString(15));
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
                        if (Boolean.TRUE.equals(reserved)) releaseUse(warp, player.getUniqueId(), !bypassLimit);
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
            return cachedNames.stream().filter(name -> name.toLowerCase(Locale.ROOT)
                    .startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
    }

    private void beginWarpTeleport(Player player, WarpAccess warp, HomeService homes,
                                    java.math.BigDecimal cost, String useKey, boolean bypassLimit) {
        if (!active || !player.isOnline()) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), !bypassLimit);
            return;
        }
        World world = null;
        try { world = Bukkit.getWorld(UUID.fromString(warp.home().world())); }
        catch (IllegalArgumentException ignored) { }
        if (world == null) world = Bukkit.getWorld(warp.home().world());
        if (world == null) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), !bypassLimit);
            player.sendMessage(Component.text("El mundo de destino no está disponible.", NamedTextColor.RED));
            return;
        }
        final World destinationWorld = world;
        String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
        if (currency != null) currency = currency.trim().toLowerCase(Locale.ROOT);
        if (currency == null || !currency.matches("[a-z0-9_-]{1,32}")) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), !bypassLimit);
            player.sendMessage(Component.text("La moneda de warps no está configurada correctamente.", NamedTextColor.RED));
            return;
        }
        java.util.Optional<dev.sourcecore.api.SourceCoreApi.CurrencyInfo> currencyInfo =
                plugin.api().economy().currency(currency);
        if (currencyInfo.isEmpty()) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), !bypassLimit);
            player.sendMessage(Component.text("La moneda de warps no existe.", NamedTextColor.RED));
            return;
        }
        try {
            cost = cost.setScale(currencyInfo.get().decimals(), java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidPrecision) {
            pendingUses.remove(useKey);
            releaseUse(warp, player.getUniqueId(), !bypassLimit);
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
                releaseUse(warp, player.getUniqueId(), !bypassLimit);
                player.sendMessage(Component.text("No se pudo reservar el pago del warp: "
                        + safeFailure(prepareFailure), NamedTextColor.RED));
                return;
            }
            if (!active || !player.isOnline()) {
                pendingUses.remove(useKey);
                if (operationId != null) coordinator.refund(operationId, "player/module unavailable before teleport");
                releaseUse(warp, player.getUniqueId(), !bypassLimit);
                return;
            }
            java.util.concurrent.CompletableFuture<Void> mark = operationId == null
                    ? java.util.concurrent.CompletableFuture.completedFuture(null)
                    : coordinator.markTeleporting(operationId);
            mark.whenComplete((ignored, markFailure) -> plugin.runSync(() -> {
                if (!active || !player.isOnline()) {
                    pendingUses.remove(useKey);
                    if (operationId != null) coordinator.refund(operationId, "module/player unavailable before teleport");
                    releaseUse(warp, player.getUniqueId(), !bypassLimit);
                    return;
                }
                if (markFailure != null) {
                    pendingUses.remove(useKey);
                    if (operationId != null) coordinator.refund(operationId, "could not begin teleport");
                    releaseUse(warp, player.getUniqueId(), !bypassLimit);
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
                                releaseUse(warp, player.getUniqueId(), !bypassLimit);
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
                    "SELECT cost FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                priceQuery.setString(1, warp.key());
                try (ResultSet row = priceQuery.executeQuery()) {
                    if (!row.next()) return false;
                    String currentRaw = row.getString(1);
                    java.math.BigDecimal currentCost = currentRaw == null || currentRaw.isBlank()
                            ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(currentRaw);
                    java.math.BigDecimal quotedCost = new java.math.BigDecimal(warp.cost() == null ? "0" : warp.cost());
                    if (currentCost.compareTo(quotedCost) != 0) return false;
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
            if (warp.maxUses() > 0 && !bypassLimit) {
                try (PreparedStatement update = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_server_uses(warp_name,player_uuid,uses) VALUES(?,?,1) "
                                + "ON CONFLICT(warp_name,player_uuid) DO UPDATE SET uses=uses+1")) {
                    update.setString(1, warp.key());
                    update.setString(2, playerId.toString());
                    update.executeUpdate();
                }
            }
            return true;
        });
    }

    private void releaseUse(WarpAccess warp, UUID player, boolean decrementUsage) {
        plugin.database().transaction(connection -> {
            if (warp.maxUses() > 0 && decrementUsage) {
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

    private final class WarpPaymentsCommand extends SimpleCommand {
        private WarpPaymentsCommand() {
            super(plugin, "warppayments", "sourcecore.warp.payment.admin");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (payments == null) {
                sender.sendMessage(Component.text("El servicio de pagos de warps no está disponible.", NamedTextColor.RED));
                return;
            }
            if (args.length == 1 && args[0].equalsIgnoreCase("review")) {
                payments.manualReview(20).whenComplete((entries, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo consultar la revisión de pagos.", NamedTextColor.RED));
                        return;
                    }
                    if (entries.isEmpty()) {
                        sender.sendMessage(Component.text("No hay pagos de warps pendientes de revisión.", NamedTextColor.GREEN));
                        return;
                    }
                    sender.sendMessage(Component.text("Pagos de warps que requieren revisión:", NamedTextColor.GOLD));
                    for (var entry : entries) {
                        sender.sendMessage(Component.text(entry.operationId() + " | " + entry.owner()
                                + " | " + entry.warp() + " | " + entry.amount() + " " + entry.currency()
                                + " | " + entry.state() + " | " + entry.lastError(), NamedTextColor.YELLOW));
                    }
                }));
                return;
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("settle") || args[0].equalsIgnoreCase("refund"))) {
                boolean arrived = args[0].equalsIgnoreCase("settle");
                payments.resolveManual(args[1], arrived).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo resolver el pago: " + safeFailure(failure), NamedTextColor.RED));
                    } else {
                        sender.sendMessage(Component.text(arrived
                                ? "Pago liquidado. Se confirmó que el jugador llegó al destino."
                                : "Pago reembolsado. Se confirmó que el jugador no llegó al destino.", NamedTextColor.GREEN));
                        if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player
                                        ? player.getUniqueId() : null, sender.getName(),
                                arrived ? "warp.payment.manual-settle" : "warp.payment.manual-refund",
                                args[1], "SUCCESS", "staff confirmed playerArrived=" + arrived);
                    }
                }));
                return;
            }
            sender.sendMessage(Component.text("Uso: /warppayments review | settle <operation-id> | refund <operation-id>",
                    NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("review", "settle", "refund"));
            return List.of();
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
                try (PreparedStatement pending = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_payment_operations WHERE warp_name=? "
                                + "AND beneficiary_account=? AND state NOT IN ('SETTLED','REFUNDED') LIMIT 1")) {
                    pending.setString(1, key);
                    pending.setString(2, dev.sourcecore.api.EconomyAccounts.treasury());
                    try (ResultSet row = pending.executeQuery()) {
                        if (row.next()) return -1;
                    }
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    delete.setString(1, key);
                    return delete.executeUpdate();
                }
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
