package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.storage.PlayerData;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Persistent staff freeze: blocks movement and inventory/world interaction while preserving chat access. */
public final class PlayerFreezeModule implements Module, Listener {
    private static final int MAX_REASON = 200;
    private final SourceCorePlugin plugin;
    private final Map<UUID, FreezeInfo> frozen = new ConcurrentHashMap<>();

    private record FreezeInfo(String playerName, String reason) { }

    public PlayerFreezeModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "player-freeze"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new FreezeCommand(), new UnfreezeCommand(), new FrozenListCommand());
        loadFrozen();
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        frozen.clear();
    }

    private void loadFrozen() {
        plugin.database().supply(connection -> {
            Map<UUID, FreezeInfo> loaded = new java.util.HashMap<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT player_uuid,player_name,reason FROM sourcecore_player_freezes LIMIT 10000");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        loaded.put(UUID.fromString(rows.getString(1)), new FreezeInfo(rows.getString(2), rows.getString(3)));
                    } catch (IllegalArgumentException invalid) {
                        plugin.getLogger().warning("Skipping freeze record with invalid player UUID.");
                    }
                }
            }
            return Map.copyOf(loaded);
        }).whenComplete((loaded, failure) -> plugin.runSync(() -> {
            if (!plugin.modules().isActive(id())) return;
            if (failure != null) plugin.getLogger().warning("Could not load persistent player freeze records.");
            else frozen.putAll(loaded);
        }));
    }

    private CompletableFuture<PlayerData> resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return CompletableFuture.completedFuture(new PlayerData(online.getUniqueId(), online.getName()));
        return plugin.players().repository().findByName(name).thenApply(optional -> optional.orElse(null));
    }

    private boolean isFrozen(Player player) {
        return frozen.containsKey(player.getUniqueId()) && !player.hasPermission("sourcecore.admin.freeze.bypass");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT player_name,reason FROM sourcecore_player_freezes WHERE player_uuid=?")) {
                query.setString(1, id.toString());
                try (ResultSet row = query.executeQuery()) {
                    return row.next() ? new FreezeInfo(row.getString(1), row.getString(2)) : null;
                }
            }
        }).whenComplete((info, failure) -> plugin.runSync(() -> {
            if (!player.isOnline() || !plugin.modules().isActive(id())) return;
            if (failure == null && info != null) {
                frozen.put(id, info);
                player.sendMessage(Component.text("Estás inmovilizado por el equipo. Motivo: " + info.reason(), NamedTextColor.RED));
            }
        }));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent) return;
        if (!isFrozen(event.getPlayer())) return;
        if (event.getTo() == null) return;
        // Freeze position, not view direction: yaw/pitch may still change so the player can look around.
        if (event.getFrom().getWorld() != event.getTo().getWorld()
                || event.getFrom().distanceSquared(event.getTo()) > 1.0E-6) {
            event.setTo(event.getFrom());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHotbarChange(PlayerItemHeldEvent event) {
        if (isFrozen(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) { if (isFrozen(event.getPlayer())) event.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProjectile(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player player && isFrozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (isFrozen(event.getPlayer())) event.setCancelled(true);
    }

    private final class FreezeCommand extends SimpleCommand {
        private FreezeCommand() { super(plugin, "freeze", "sourcecore.admin.freeze"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length < 1) {
                sender.sendMessage(Component.text("Uso: /freeze <jugador> [motivo]", NamedTextColor.YELLOW));
                return;
            }
            String targetName = args[0];
            String reason = args.length > 1 ? String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim() : "Staff intervention";
            if (reason.isBlank() || reason.length() > MAX_REASON) {
                sender.sendMessage(Component.text("El motivo no puede superar " + MAX_REASON + " caracteres.", NamedTextColor.RED));
                return;
            }
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            resolve(targetName).thenCompose(target -> {
                if (target == null) return CompletableFuture.completedFuture(false);
                UUID targetId = target.uuid();
                if (actorId != null && actorId.equals(targetId)) {
                    return CompletableFuture.completedFuture(false);
                }
                String safeName = target.name();
                return plugin.database().transaction(connection -> {
                    try (PreparedStatement upsert = connection.prepareStatement(
                            "INSERT INTO sourcecore_player_freezes(player_uuid,player_name,actor_uuid,actor_name,reason,created_at) "
                                    + "VALUES(?,?,?,?,?,?) ON CONFLICT(player_uuid) DO UPDATE SET "
                                    + "player_name=excluded.player_name,actor_uuid=excluded.actor_uuid,actor_name=excluded.actor_name,"
                                    + "reason=excluded.reason,created_at=excluded.created_at")) {
                        upsert.setString(1, targetId.toString());
                        upsert.setString(2, safeName);
                        upsert.setString(3, actorId == null ? null : actorId.toString());
                        upsert.setString(4, actorName);
                        upsert.setString(5, reason);
                        upsert.setLong(6, System.currentTimeMillis());
                        upsert.executeUpdate();
                    }
                    return true;
                }).thenApply(saved -> {
                    if (saved) plugin.runSync(() -> {
                        if (!plugin.modules().isActive(id())) return;
                        frozen.put(targetId, new FreezeInfo(safeName, reason));
                        Player online = Bukkit.getPlayer(targetId);
                        if (online != null) online.sendMessage(Component.text("Has sido inmovilizado por el equipo. Motivo: " + reason, NamedTextColor.RED));
                    });
                    return saved;
                });
            }).whenComplete((saved, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo aplicar el bloqueo.", NamedTextColor.RED));
                else if (!Boolean.TRUE.equals(saved)) sender.sendMessage(Component.text("Jugador no encontrado o no puedes inmovilizarte a ti mismo.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text(targetName + " inmovilizado.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                            "player.freeze", targetName, "SUCCESS", "freeze enabled");
                }
            }));
        }

        @Override protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class UnfreezeCommand extends SimpleCommand {
        private UnfreezeCommand() { super(plugin, "unfreeze", "sourcecore.admin.freeze"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length != 1) {
                sender.sendMessage(Component.text("Uso: /unfreeze <jugador>", NamedTextColor.YELLOW));
                return;
            }
            String targetName = args[0];
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            resolve(targetName).thenCompose(target -> {
                if (target == null) return CompletableFuture.completedFuture(false);
                UUID targetId = target.uuid();
                return plugin.database().transaction(connection -> {
                    try (PreparedStatement delete = connection.prepareStatement(
                            "DELETE FROM sourcecore_player_freezes WHERE player_uuid=?")) {
                        delete.setString(1, targetId.toString());
                        return delete.executeUpdate() > 0;
                    }
                }).thenApply(removed -> {
                    if (removed) plugin.runSync(() -> {
                        if (!plugin.modules().isActive(id())) return;
                        frozen.remove(targetId);
                        Player online = Bukkit.getPlayer(targetId);
                        if (online != null) online.sendMessage(Component.text("Tu inmovilización fue retirada.", NamedTextColor.GREEN));
                    });
                    return removed;
                });
            }).whenComplete((removed, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo retirar el bloqueo.", NamedTextColor.RED));
                else if (!Boolean.TRUE.equals(removed)) sender.sendMessage(Component.text("Ese jugador no está inmovilizado.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text(targetName + " liberado.", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                            "player.unfreeze", targetName, "SUCCESS", "freeze removed");
                }
            }));
        }

        @Override protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return frozen.values().stream().map(FreezeInfo::playerName).distinct()
                    .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }

    private final class FrozenListCommand extends SimpleCommand {
        private FrozenListCommand() { super(plugin, "frozen", "sourcecore.admin.freeze"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (frozen.isEmpty()) sender.sendMessage(Component.text("No hay jugadores inmovilizados.", NamedTextColor.GRAY));
            else {
                sender.sendMessage(Component.text("Jugadores inmovilizados:", NamedTextColor.GOLD));
                frozen.values().stream().map(FreezeInfo::playerName).distinct().sorted()
                        .forEach(name -> sender.sendMessage(Component.text(name, NamedTextColor.YELLOW)));
            }
        }
    }
}
