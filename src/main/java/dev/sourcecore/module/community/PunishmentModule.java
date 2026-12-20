package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.admin.ExternalPunishmentCommandRouter;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.storage.PlayerData;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Persistent native moderation records. Ban and mute enforcement is UUID-based and survives
 * reconnects/restarts; temporary punishments expire from their persisted timestamp.
 */
public final class PunishmentModule implements Module, Listener {
    private static final int MAX_REASON = 300;
    private static final int HISTORY_LIMIT = 20;
    private static final long MAX_DURATION_MILLIS = Duration.ofDays(365).toMillis();

    private record Punishment(String id, UUID target, String targetName, String type,
                              String reason, long createdAt, Long expiresAt, boolean active) { }

    public record PunishmentEntry(String id, UUID target, String targetName, String type, String reason,
                                  long createdAt, Long expiresAt, boolean active) { }

    private record HistoryRow(String id, String type, String reason, long createdAt, Long expiresAt,
                               boolean active, String actorName, Long revokedAt, String revokedBy, String revokeReason) { }

    private final SourceCorePlugin plugin;
    private ExternalPunishmentCommandRouter externalRouter;
    private final ConcurrentHashMap<UUID, Punishment> activeMutes = new ConcurrentHashMap<>();
    private final Set<UUID> loadingPlayers = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean expirySweepInFlight = new AtomicBoolean();
    private BukkitTask expiryTask;
    private volatile boolean active;

    public PunishmentModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "punishments"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        active = true;
        externalRouter = new ExternalPunishmentCommandRouter(plugin);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (externalRouter.externalModeConfigured()) {
            Bukkit.getPluginManager().registerEvents(externalRouter, plugin);
            if (externalRouter.providerLabel().equals("unavailable")) {
                plugin.getLogger().warning("External punishment provider is configured but unavailable or its exact version is not accepted; external actions will fail closed.");
            }
        }
        plugin.commands().register(id(), new PunishCommand());
        expiryTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::expireStale, 20L * 60L, 20L * 60L);
        for (Player player : Bukkit.getOnlinePlayers()) loadPlayer(player);
    }

    @Override
    public void disable() {
        active = false;
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
        HandlerList.unregisterAll(this);
        if (externalRouter != null) HandlerList.unregisterAll(externalRouter);
        externalRouter = null;
        plugin.commands().unregisterAll(id());
        activeMutes.clear();
        loadingPlayers.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (active) loadPlayer(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        activeMutes.remove(event.getPlayer().getUniqueId());
        loadingPlayers.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!active) return;
        UUID playerId = event.getPlayer().getUniqueId();
        Punishment mute = activeMutes.get(playerId);
        if (mute == null) {
            if (loadingPlayers.contains(playerId)) {
                event.setCancelled(true);
                plugin.runSync(() -> {
                    if (event.getPlayer().isOnline()) event.getPlayer().sendMessage(
                            Component.text("Verificando tu estado de moderación; espera un momento antes de hablar.", NamedTextColor.YELLOW));
                });
            }
            return;
        }
        if (mute.expiresAt() != null && mute.expiresAt() <= System.currentTimeMillis()) {
            event.setCancelled(true);
            activeMutes.remove(event.getPlayer().getUniqueId(), mute);
            loadingPlayers.add(playerId);
            deactivate(mute.id(), null, "temporary punishment expired")
                    .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (failure != null) plugin.getLogger().log(Level.WARNING, "Could not expire mute " + mute.id(), failure);
                        if (event.getPlayer().isOnline()) loadPlayer(event.getPlayer());
                    }));
            return;
        }
        event.setCancelled(true);
        plugin.runSync(() -> {
            if (event.getPlayer().isOnline()) {
                event.getPlayer().sendMessage(Component.text("No puedes hablar mientras estés silenciado. Motivo: "
                        + mute.reason(), NamedTextColor.RED));
            }
        });
    }

    private void loadPlayer(Player player) {
        if (!active) return;
        UUID id = player.getUniqueId();
        loadingPlayers.add(id);
        plugin.database().supply(connection -> {
            List<Punishment> rows = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,target_uuid,target_name,type,reason,created_at,expires_at,active "
                            + "FROM sourcecore_punishments WHERE target_uuid=? AND active=1 "
                            + "AND type IN ('BAN','TEMPBAN','MUTE','TEMPMUTE') "
                            + "ORDER BY CASE WHEN type IN ('BAN','TEMPBAN') THEN 0 ELSE 1 END,created_at DESC LIMIT 100")) {
                query.setString(1, id.toString());
                try (ResultSet result = query.executeQuery()) {
                    while (result.next()) {
                        long expiry = result.getLong(7);
                        Long expiresAt = result.wasNull() ? null : expiry;
                        rows.add(new Punishment(result.getString(1), UUID.fromString(result.getString(2)),
                                result.getString(3), result.getString(4), result.getString(5),
                                result.getLong(6), expiresAt, result.getInt(8) == 1));
                    }
                }
            }
            return rows;
        }).whenComplete((rows, failure) -> plugin.runSync(() -> {
            if (!active || !player.isOnline()) {
                loadingPlayers.remove(id);
                return;
            }
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not load active punishments for " + player.getUniqueId(), failure);
                // Keep chat fail-closed until the persisted punishment state can be verified.
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (active && player.isOnline()) loadPlayer(player);
                    else loadingPlayers.remove(id);
                }, 100L);
                return;
            }
            loadingPlayers.remove(id);
            activeMutes.remove(id);
            long now = System.currentTimeMillis();
            Punishment ban = null;
            Punishment mute = null;
            for (Punishment punishment : rows) {
                if (punishment.expiresAt() != null && punishment.expiresAt() <= now) {
                    deactivate(punishment.id(), null, "temporary punishment expired");
                    continue;
                }
                if (("BAN".equals(punishment.type()) || "TEMPBAN".equals(punishment.type())) && ban == null) ban = punishment;
                if (("MUTE".equals(punishment.type()) || "TEMPMUTE".equals(punishment.type())) && mute == null) mute = punishment;
            }
            if (mute != null) activeMutes.put(id, mute);
            if (ban != null) {
                String message = "Has sido expulsado por una sanción activa. Motivo: " + ban.reason();
                player.kickPlayer(message);
                if (plugin.audit() != null) plugin.audit().record(null, "SourceCore",
                        "punishment.enforce-ban", id.toString(), "SUCCESS", "punishment=" + ban.id());
            }
        }));
    }

    public boolean isMuted(UUID playerId) {
        if (playerId == null) return false;
        Punishment mute = activeMutes.get(playerId);
        if (mute == null) return false;
        if (mute.expiresAt() != null && mute.expiresAt() <= System.currentTimeMillis()) {
            activeMutes.remove(playerId, mute);
            loadingPlayers.add(playerId);
            deactivate(mute.id(), null, "temporary punishment expired")
                    .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (failure != null) plugin.getLogger().log(Level.WARNING, "Could not expire mute " + mute.id(), failure);
                        Player online = Bukkit.getPlayer(playerId);
                        if (online != null) loadPlayer(online);
                    }));
            return true;
        }
        return true;
    }

    public CompletableFuture<List<PunishmentEntry>> history(UUID target, int requestedLimit) {
        if (target == null) return CompletableFuture.completedFuture(List.of());
        int limit = Math.max(1, Math.min(100, requestedLimit));
        return plugin.database().supply(connection -> {
            List<PunishmentEntry> entries = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,target_uuid,target_name,type,reason,created_at,expires_at,active "
                            + "FROM sourcecore_punishments WHERE target_uuid=? ORDER BY created_at DESC LIMIT ?")) {
                query.setString(1, target.toString());
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        long rawExpiry = rows.getLong(7);
                        Long expiry = rows.wasNull() ? null : rawExpiry;
                        entries.add(new PunishmentEntry(rows.getString(1), UUID.fromString(rows.getString(2)),
                                rows.getString(3), rows.getString(4), rows.getString(5), rows.getLong(6),
                                expiry, rows.getInt(8) == 1));
                    }
                }
            }
            return List.copyOf(entries);
        });
    }

    private void expireStale() {
        if (!expirySweepInFlight.compareAndSet(false, true)) return;
        plugin.runSync(() -> {
            if (!active) return;
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (loadingPlayers.contains(online.getUniqueId())) loadPlayer(online);
            }
        });
        plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_punishments SET active=0,revoked_at=?,revoke_reason='temporary punishment expired' "
                            + "WHERE active=1 AND expires_at IS NOT NULL AND expires_at<=?")) {
                long now = System.currentTimeMillis();
                update.setLong(1, now);
                update.setLong(2, now);
                return update.executeUpdate();
            }
        }).whenComplete((count, failure) -> {
            expirySweepInFlight.set(false);
            if (failure != null) plugin.getLogger().log(Level.WARNING, "Punishment expiry sweep failed.", failure);
        });
    }

    private CompletableFuture<Boolean> deactivate(String id, CommandSender actor, String reason) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_punishments SET active=0,revoked_at=?,revoked_by_uuid=?,revoked_by_name=?,revoke_reason=? "
                            + "WHERE id=? AND active=1")) {
                update.setLong(1, System.currentTimeMillis());
                if (actor instanceof Player player) update.setString(2, player.getUniqueId().toString());
                else update.setNull(2, java.sql.Types.VARCHAR);
                update.setString(3, actor == null ? "SourceCore" : actor.getName());
                update.setString(4, safeText(reason, MAX_REASON));
                update.setString(5, id);
                return update.executeUpdate() == 1;
            }
        });
    }

    private void openHistoryGui(Player viewer, String rawName) {
        resolveTarget(rawName).thenCompose(target -> history(target.uuid(), 100)
                .thenApply(entries -> new HistoryView(target.name(), entries)))
                .whenComplete((view, failure) -> plugin.runSync(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) {
                        viewer.sendMessage(Component.text("No se pudo cargar el historial: " + safeFailure(failure), NamedTextColor.RED));
                        return;
                    }
                    new PunishmentHistoryMenu(viewer, view.targetName(), view.entries()).open();
                }));
    }

    private record HistoryView(String targetName, List<PunishmentEntry> entries) { }

    private final class PunishmentHistoryMenu extends PagedMenu<PunishmentEntry> {
        private final String targetName;

        private PunishmentHistoryMenu(Player viewer, String targetName, List<PunishmentEntry> entries) {
            super(viewer, entries, 45);
            this.targetName = targetName;
        }

        @Override
        protected Component title(Player viewer) {
            return plugin.messenger().component(viewer, "gui.punishments.history-title",
                    dev.sourcecore.lang.Messenger.p("player", targetName));
        }

        @Override
        protected ItemStack icon(Player viewer, PunishmentEntry entry) {
            boolean ban = entry.type().equals("BAN") || entry.type().equals("TEMPBAN");
            Material material = entry.active() ? (ban ? Material.REDSTONE_BLOCK : Material.NOTE_BLOCK) : Material.PAPER;
            List<Component> lore = new ArrayList<>();
            lore.add(Component.text("ID: " + entry.id(), NamedTextColor.DARK_GRAY));
            lore.add(Component.text("Motivo: " + entry.reason(), NamedTextColor.GRAY));
            lore.add(Component.text("Creada: " + java.time.Instant.ofEpochMilli(entry.createdAt()), NamedTextColor.GRAY));
            if (entry.expiresAt() != null) {
                lore.add(Component.text("Expira: " + java.time.Instant.ofEpochMilli(entry.expiresAt()), NamedTextColor.GRAY));
            }
            lore.add(Component.text(entry.active() ? "ACTIVA" : "CERRADA",
                    entry.active() ? NamedTextColor.RED : NamedTextColor.GREEN));
            lore.add(Component.text("Clic para ver detalles", NamedTextColor.YELLOW));
            return ItemBuilder.of(material).name(Component.text(entry.type() + " - " + entry.targetName(),
                    entry.active() ? NamedTextColor.RED : NamedTextColor.GRAY)).lore(lore).build();
        }

        @Override
        protected String searchText(PunishmentEntry entry) {
            return entry.id() + " " + entry.type() + " " + entry.targetName() + " " + entry.reason();
        }

        @Override
        protected void onSelect(Player viewer, PunishmentEntry entry, MenuItem.MenuClick click) {
            viewer.sendMessage(Component.text("Caso " + entry.id() + " | " + entry.type() + " | "
                    + (entry.active() ? "ACTIVO" : "CERRADO") + " | " + entry.reason(), NamedTextColor.YELLOW));
            if (entry.active()) viewer.sendMessage(Component.text("Para revocar: /punish pardon " + entry.id(), NamedTextColor.GRAY));
        }
    }

    private CompletableFuture<PlayerData> resolveTarget(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return CompletableFuture.completedFuture(new PlayerData(online.getUniqueId(), online.getName()));
        return plugin.players().repository().findByName(name).thenApply(Optional::orElseThrow);
    }

    private CompletableFuture<String> createPunishment(CommandSender actor, PlayerData target, String type,
                                                       String reason, Long expiresAt) {
        String id = UUID.randomUUID().toString();
        boolean enforce = Set.of("BAN", "TEMPBAN", "MUTE", "TEMPMUTE").contains(type);
        long now = System.currentTimeMillis();
        UUID actorId = actor instanceof Player player ? player.getUniqueId() : null;
        String actorName = actor.getName();
        return plugin.database().transaction(connection -> {
            if (enforce) {
                String first = ("BAN".equals(type) || "TEMPBAN".equals(type)) ? "BAN" : "MUTE";
                String second = ("BAN".equals(first)) ? "TEMPBAN" : "TEMPMUTE";
                try (PreparedStatement expire = connection.prepareStatement(
                        "UPDATE sourcecore_punishments SET active=0,revoked_at=?,revoke_reason='temporary punishment expired' "
                                + "WHERE target_uuid=? AND active=1 AND type IN (?,?) AND expires_at IS NOT NULL AND expires_at<=?")) {
                    expire.setLong(1, now);
                    expire.setString(2, target.uuid().toString());
                    expire.setString(3, first);
                    expire.setString(4, second);
                    expire.setLong(5, now);
                    expire.executeUpdate();
                }
                try (PreparedStatement existing = connection.prepareStatement(
                        "SELECT id FROM sourcecore_punishments WHERE target_uuid=? AND active=1 AND type IN (?,?) "
                                + "AND (expires_at IS NULL OR expires_at>?) ORDER BY created_at DESC LIMIT 1")) {
                    existing.setString(1, target.uuid().toString());
                    existing.setString(2, first);
                    existing.setString(3, second);
                    existing.setLong(4, now);
                    try (ResultSet row = existing.executeQuery()) {
                        if (row.next()) throw new SQLException("El jugador ya tiene una sanción activa de este tipo ("
                                + row.getString(1) + "). Revócala antes de crear otra.");
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_punishments(id,target_uuid,target_name,actor_uuid,actor_name,type,reason,created_at,expires_at,active) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                insert.setString(1, id);
                insert.setString(2, target.uuid().toString());
                insert.setString(3, target.name());
                if (actorId == null) insert.setNull(4, java.sql.Types.VARCHAR);
                else insert.setString(4, actorId.toString());
                insert.setString(5, actorName);
                insert.setString(6, type);
                insert.setString(7, reason);
                insert.setLong(8, now);
                if (expiresAt == null) insert.setNull(9, java.sql.Types.BIGINT);
                else insert.setLong(9, expiresAt);
                insert.setInt(10, enforce ? 1 : 0);
                insert.executeUpdate();
            }
            return id;
        });
    }

    private final class PunishCommand extends SimpleCommand {
        private PunishCommand() {
            super(plugin, "punish", "sourcecore.admin.punishments");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "history" -> history(sender, args);
                case "gui" -> {
                    if (args.length != 2 || !(sender instanceof Player player)) usage(sender);
                    else openHistoryGui(player, args[1]);
                }
                case "pardon" -> pardon(sender, args);
                case "unban" -> revokeByType(sender, args, "BAN", "TEMPBAN");
                case "unmute" -> revokeByType(sender, args, "MUTE", "TEMPMUTE");
                case "ban", "tempban", "mute", "tempmute", "warn", "kick" -> apply(sender, args);
                default -> usage(sender);
            }
        }

        private void apply(CommandSender sender, String[] args) {
            String action = args[0].toUpperCase(Locale.ROOT);
            int reasonIndex = 2;
            Long expiresAt = null;
            if ("TEMPBAN".equals(action) || "TEMPMUTE".equals(action)) {
                if (args.length < 4) { usage(sender); return; }
                Long duration = parseDuration(args[2]);
                if (duration == null) {
                    sender.sendMessage(Component.text("Duración inválida. Usa 10m, 2h, 7d o 1w (máximo 365d).", NamedTextColor.RED));
                    return;
                }
                expiresAt = System.currentTimeMillis() + duration;
                reasonIndex = 3;
            }
            if (args.length <= reasonIndex) { usage(sender); return; }
            String targetName = args[1];
            String reason = safeText(String.join(" ", java.util.Arrays.copyOfRange(args, reasonIndex, args.length)), MAX_REASON);
            if (reason.isBlank()) { usage(sender); return; }
            if (externalRouter != null && externalRouter.externalModeConfigured()) {
                applyExternal(sender, action, targetName,
                        ("TEMPBAN".equals(action) || "TEMPMUTE".equals(action)) ? args[2] : null, reason);
                return;
            }
            final Long expiry = expiresAt;
            resolveTarget(targetName).thenCompose(target -> {
                if ("KICK".equals(action) && Bukkit.getPlayer(target.uuid()) == null) {
                    return CompletableFuture.failedFuture(new IllegalArgumentException("El jugador debe estar conectado para expulsarlo."));
                }
                return createPunishment(sender, target, action, reason, expiry).thenApply(id -> {
                    Player online = Bukkit.getPlayer(target.uuid());
                    if (online != null) plugin.runSync(() -> applyOnline(online, action, reason, expiry, id));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "punishment." + action.toLowerCase(Locale.ROOT), target.uuid().toString(),
                            "SUCCESS", "id=" + id + ",reason=" + reason + ",expires=" + expiry);
                    return id;
                });
            }).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo aplicar la sanción: "
                        + safeFailure(failure), NamedTextColor.RED));
                else sender.sendMessage(Component.text("Sanción registrada. ID: " + id, NamedTextColor.GREEN));
            }));
        }

        private void applyExternal(CommandSender sender, String action, String targetName,
                                   String duration, String reason) {
            resolveTarget(targetName).whenComplete((target, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    sender.sendMessage(Component.text("No se pudo resolver al jugador: " + safeFailure(failure), NamedTextColor.RED));
                    return;
                }
                Player online = Bukkit.getPlayer(target.uuid());
                if (sender instanceof Player actor && actor.getUniqueId().equals(target.uuid())) {
                    sender.sendMessage(Component.text("No puedes sancionarte a ti mismo.", NamedTextColor.RED));
                    return;
                }
                if (online != null && online.hasPermission("sourcecore.admin.punishments.exempt")) {
                    sender.sendMessage(Component.text("El jugador está exento de sanciones.", NamedTextColor.RED));
                    return;
                }
                if ("KICK".equals(action) && online == null) {
                    sender.sendMessage(Component.text("El jugador debe estar conectado para expulsarlo.", NamedTextColor.RED));
                    return;
                }
                String command = externalRouter.routeAction(action.toLowerCase(Locale.ROOT),
                        target.name(), duration, reason);
                if (command == null) {
                    sender.sendMessage(Component.text("Proveedor externo no disponible, API no compatible o versión exacta no aceptada. No se aplicó ninguna sanción.", NamedTextColor.RED));
                    return;
                }
                boolean dispatched = Bukkit.dispatchCommand(sender, command);
                if (!dispatched) {
                    sender.sendMessage(Component.text("El proveedor no aceptó el comando de sanción.", NamedTextColor.RED));
                    return;
                }
                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                        sender.getName(), "punishment.external." + action.toLowerCase(Locale.ROOT),
                        target.uuid().toString(), "SUBMITTED", "provider=" + externalRouter.providerLabel()
                                + ",reason=" + reason);
                sender.sendMessage(Component.text("Solicitud enviada a " + externalRouter.providerLabel()
                        + ". La confirmación final y el historial pertenecen al proveedor.", NamedTextColor.GREEN));
            }));
        }

        private void revokeExternal(CommandSender sender, String targetName, String verb) {
            resolveTarget(targetName).whenComplete((target, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    sender.sendMessage(Component.text("No se pudo resolver al jugador: " + safeFailure(failure), NamedTextColor.RED));
                    return;
                }
                String command = externalRouter.routeAction(verb, target.name(), null, "revoked by staff");
                if (command == null) {
                    sender.sendMessage(Component.text("Proveedor externo no disponible o versión no aceptada; no se revocó ninguna sanción.", NamedTextColor.RED));
                    return;
                }
                boolean dispatched = Bukkit.dispatchCommand(sender, command);
                if (!dispatched) {
                    sender.sendMessage(Component.text("El proveedor no aceptó la revocación.", NamedTextColor.RED));
                    return;
                }
                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                        sender.getName(), "punishment.external." + verb, target.uuid().toString(),
                        "SUBMITTED", "provider=" + externalRouter.providerLabel());
                sender.sendMessage(Component.text("Solicitud de revocación enviada a "
                        + externalRouter.providerLabel() + "; verifica el resultado en el proveedor.", NamedTextColor.GREEN));
            }));
        }

        private void applyOnline(Player target, String type, String reason, Long expiresAt, String id) {
            if (!active || !target.isOnline()) return;
            if ("BAN".equals(type) || "TEMPBAN".equals(type)) {
                target.kickPlayer("Has sido baneado. Motivo: " + reason);
            } else if ("MUTE".equals(type) || "TEMPMUTE".equals(type)) {
                activeMutes.put(target.getUniqueId(), new Punishment(id, target.getUniqueId(), target.getName(),
                        type, reason, System.currentTimeMillis(), expiresAt, true));
                target.sendMessage(Component.text("Has sido silenciado. Motivo: " + reason, NamedTextColor.RED));
            } else if ("WARN".equals(type)) {
                target.sendMessage(Component.text("Advertencia del equipo: " + reason, NamedTextColor.RED));
            } else if ("KICK".equals(type)) {
                target.kickPlayer("Has sido expulsado. Motivo: " + reason);
            }
        }

        private void pardon(CommandSender sender, String[] args) {
            if (externalRouter != null && externalRouter.externalModeConfigured()) {
                sender.sendMessage(Component.text("El proveedor externo no admite revocación por ID mediante SourceCore; usa /punish unban o /punish unmute.", NamedTextColor.RED));
                return;
            }
            if (args.length < 2) { usage(sender); return; }
            String id = args[1];
            String reason = args.length > 2 ? safeText(String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)), MAX_REASON)
                    : "revoked by staff";
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT target_uuid,type FROM sourcecore_punishments WHERE id=? AND active=1")) {
                    query.setString(1, id);
                    try (ResultSet row = query.executeQuery()) {
                        return row.next() ? new String[]{row.getString(1), row.getString(2)} : null;
                    }
                }
            }).thenCompose(target -> {
                if (target == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Sanción activa no encontrada."));
                return deactivate(id, sender, reason).thenApply(changed -> {
                    if (!changed) throw new IllegalStateException("La sanción ya fue revocada por otra operación.");
                    return target;
                });
            }).whenComplete((target, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo revocar: " + safeFailure(failure), NamedTextColor.RED));
                else {
                    UUID targetId = UUID.fromString(target[0]);
                    Player online = Bukkit.getPlayer(targetId);
                    if (online != null) {
                        online.sendMessage(Component.text("Una sanción activa ha sido retirada.", NamedTextColor.GREEN));
                        loadPlayer(online);
                    } else {
                        activeMutes.remove(targetId);
                    }
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "punishment.pardon", id, "SUCCESS", reason);
                    sender.sendMessage(Component.text("Sanción revocada.", NamedTextColor.GREEN));
                }
            }));
        }

        private void revokeByType(CommandSender sender, String[] args, String first, String second) {
            if (args.length != 2) { usage(sender); return; }
            if (externalRouter != null && externalRouter.externalModeConfigured()) {
                revokeExternal(sender, args[1], first.equals("BAN") ? "unban" : "unmute");
                return;
            }
            resolveTarget(args[1]).thenCompose(target -> plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_punishments SET active=0,revoked_at=?,revoked_by_uuid=?,revoked_by_name=?,revoke_reason=? "
                                + "WHERE target_uuid=? AND type IN (?,?) AND active=1")) {
                    update.setLong(1, System.currentTimeMillis());
                    if (sender instanceof Player player) update.setString(2, player.getUniqueId().toString());
                    else update.setNull(2, java.sql.Types.VARCHAR);
                    update.setString(3, sender.getName());
                    update.setString(4, "revoked by staff");
                    update.setString(5, target.uuid().toString());
                    update.setString(6, first);
                    update.setString(7, second);
                    return update.executeUpdate();
                }
            }).thenApply(count -> new Object[]{target, count})).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo retirar la sanción: " + safeFailure(failure), NamedTextColor.RED));
                else {
                    PlayerData target = (PlayerData) result[0];
                    int count = (Integer) result[1];
                    Player online = Bukkit.getPlayer(target.uuid());
                    if (online != null) {
                        online.sendMessage(Component.text("La sanción ha sido retirada.", NamedTextColor.GREEN));
                        loadPlayer(online);
                    } else {
                        activeMutes.remove(target.uuid());
                    }
                    sender.sendMessage(Component.text("Sanciones retiradas: " + count, NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                            sender.getName(), "punishment.revoke", target.uuid().toString(), "SUCCESS", "count=" + count);
                }
            }));
        }

        private void history(CommandSender sender, String[] args) {
            if (externalRouter != null && externalRouter.externalModeConfigured()) {
                sender.sendMessage(Component.text("El historial del proveedor externo debe consultarse desde su interfaz; SourceCore no muestra registros locales como si fueran del proveedor.", NamedTextColor.YELLOW));
                return;
            }
            if (args.length != 2) { usage(sender); return; }
            resolveTarget(args[1]).thenCompose(target -> plugin.database().supply(connection -> {
                List<HistoryRow> history = new ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT id,type,reason,created_at,expires_at,active,actor_name,revoked_at,revoked_by_name,revoke_reason "
                                + "FROM sourcecore_punishments WHERE target_uuid=? ORDER BY created_at DESC LIMIT ?")) {
                    query.setString(1, target.uuid().toString());
                    query.setInt(2, HISTORY_LIMIT);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) {
                            long rawExpiry = rows.getLong(5);
                            Long expiry = rows.wasNull() ? null : rawExpiry;
                            long rawRevoked = rows.getLong(8);
                            Long revoked = rows.wasNull() ? null : rawRevoked;
                            history.add(new HistoryRow(rows.getString(1), rows.getString(2), rows.getString(3),
                                    rows.getLong(4), expiry, rows.getInt(6) == 1, rows.getString(7),
                                    revoked, rows.getString(9), rows.getString(10)));
                        }
                    }
                }
                return new Object[]{target, history};
            })).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    sender.sendMessage(Component.text("No se pudo consultar el historial: " + safeFailure(failure), NamedTextColor.RED));
                    return;
                }
                PlayerData target = (PlayerData) result[0];
                @SuppressWarnings("unchecked")
                List<HistoryRow> history = (List<HistoryRow>) result[1];
                sender.sendMessage(Component.text("Historial de sanciones de " + target.name() + ":", NamedTextColor.GOLD));
                if (history.isEmpty()) sender.sendMessage(Component.text("Sin sanciones registradas.", NamedTextColor.GRAY));
                for (HistoryRow entry : history) {
                    String expiry = entry.expiresAt() == null ? "permanente"
                            : java.time.Instant.ofEpochMilli(entry.expiresAt()).toString();
                    String status = entry.active() ? "ACTIVA" : "cerrada";
                    String revoked = entry.revokedAt() == null ? ""
                            : " | revocada por " + entry.revokedBy() + " (" + entry.revokeReason() + ")";
                    sender.sendMessage(Component.text(entry.id() + " | " + entry.type() + " | " + status
                            + " | " + expiry + " | por " + entry.actorName() + " | " + entry.reason() + revoked,
                            NamedTextColor.YELLOW));
                }
            }));
        }

        private void usage(CommandSender sender) {
            sender.sendMessage(Component.text("Uso: /punish <ban|tempban|mute|tempmute|warn|kick> <jugador> [duración] <motivo> | "
                    + "history <jugador> | unban/unmute <jugador> | pardon <id> [motivo]", NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0],
                    List.of("ban", "tempban", "mute", "tempmute", "warn", "kick", "unban", "unmute", "history", "gui", "pardon"));
            if (args.length == 2 && List.of("gui", "history", "unban", "unmute").contains(args[0].toLowerCase(Locale.ROOT))) {
                return filter(args[1], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
            }
            return List.of();
        }
    }

    private static Long parseDuration(String raw) {
        if (raw == null || raw.length() < 2 || raw.length() > 12) return null;
        String value = raw.toLowerCase(Locale.ROOT);
        char unit = value.charAt(value.length() - 1);
        long multiplier = switch (unit) {
            case 'm' -> 60_000L;
            case 'h' -> 3_600_000L;
            case 'd' -> 86_400_000L;
            case 'w' -> 604_800_000L;
            default -> 0L;
        };
        if (multiplier == 0L) return null;
        try {
            long amount = Long.parseLong(value.substring(0, value.length() - 1));
            if (amount <= 0 || amount > MAX_DURATION_MILLIS / multiplier) return null;
            return Math.multiplyExact(amount, multiplier);
        } catch (ArithmeticException | NumberFormatException invalid) {
            return null;
        }
    }

    private static String safeText(String value, int maximum) {
        if (value == null) return "";
        String normalized = value.replaceAll("\\p{Cntrl}", "").trim();
        return normalized.length() > maximum ? normalized.substring(0, maximum) : normalized;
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
}
