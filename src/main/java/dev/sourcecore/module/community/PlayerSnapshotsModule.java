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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Version-aware inventory/ender-chest snapshots with automatic pre-restore rollback snapshots. */
public final class PlayerSnapshotsModule implements Module, Listener {
    private static final int MAX_REASON = 200;
    private static final int MAX_ITEM_BYTES = 1_048_576;
    private static final int MAX_TOTAL_BYTES = 8 * 1_048_576;
    private final SourceCorePlugin plugin;
    private final Set<UUID> restoring = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ConcurrentHashMap<UUID, BukkitTask> restoreTimeouts = new java.util.concurrent.ConcurrentHashMap<>();

    private record ItemBlob(String container, int slot, byte[] data) { }
    private record SnapshotData(long id, UUID target, String targetName, String reason,
                                long createdAt, List<ItemBlob> items) { }

    public PlayerSnapshotsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "player-snapshots"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new SnapshotCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        for (BukkitTask task : restoreTimeouts.values()) task.cancel();
        restoreTimeouts.clear();
        restoring.clear();
    }

    private void releaseRestoreLock(UUID targetId) {
        restoring.remove(targetId);
        BukkitTask timeout = restoreTimeouts.remove(targetId);
        if (timeout != null) timeout.cancel();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && restoring.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && restoring.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (restoring.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && restoring.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (restoring.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (restoring.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (restoring.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (restoring.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        releaseRestoreLock(event.getPlayer().getUniqueId());
    }

    private List<ItemBlob> capture(Player target) {
        List<ItemBlob> blobs = new ArrayList<>();
        int total = 0;
        PlayerInventory inventory = target.getInventory();
        total = addContainer(blobs, "storage", inventory.getStorageContents(), total);
        total = addContainer(blobs, "armor", inventory.getArmorContents(), total);
        total = addItem(blobs, "offhand", 0, inventory.getItemInOffHand(), total);
        addContainer(blobs, "ender", target.getEnderChest().getContents(), total);
        int bytes = blobs.stream().mapToInt(blob -> blob.data().length).sum();
        if (bytes > MAX_TOTAL_BYTES) {
            throw new IllegalStateException("Snapshot exceeds the 8 MiB safety limit");
        }
        return List.copyOf(blobs);
    }

    private int addContainer(List<ItemBlob> blobs, String container, ItemStack[] contents, int total) {
        int bytes = total;
        for (int slot = 0; slot < contents.length; slot++) {
            bytes = addItem(blobs, container, slot, contents[slot], bytes);
        }
        return bytes;
    }

    private int addItem(List<ItemBlob> blobs, String container, int slot, ItemStack item, int total) {
        if (item == null || item.getType().isAir()) return total;
        byte[] data = item.serializeAsBytes();
        if (data.length == 0 || data.length > MAX_ITEM_BYTES || total + data.length > MAX_TOTAL_BYTES) {
            throw new IllegalStateException("Snapshot item payload exceeds the safety limit");
        }
        blobs.add(new ItemBlob(container, slot, data));
        return total + data.length;
    }

    private CompletableFuture<Long> save(Player target, UUID actorId, String actorName,
                                         String reason, List<ItemBlob> blobs) {
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        long now = System.currentTimeMillis();
        return plugin.database().transaction(connection -> {
            long snapshotId;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_player_snapshots(target_uuid,target_name,actor_uuid,actor_name,reason,created_at) "
                            + "VALUES(?,?,?,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, targetId.toString());
                insert.setString(2, targetName);
                insert.setString(3, actorId == null ? null : actorId.toString());
                insert.setString(4, actorName);
                insert.setString(5, reason);
                insert.setLong(6, now);
                insert.executeUpdate();
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    if (!keys.next()) throw new java.sql.SQLException("Snapshot insert did not return an ID");
                    snapshotId = keys.getLong(1);
                }
            }
            try (PreparedStatement insertItem = connection.prepareStatement(
                    "INSERT INTO sourcecore_player_snapshot_items(snapshot_id,container,slot,item_data) VALUES(?,?,?,?)")) {
                for (ItemBlob blob : blobs) {
                    insertItem.setLong(1, snapshotId);
                    insertItem.setString(2, blob.container());
                    insertItem.setInt(3, blob.slot());
                    insertItem.setBytes(4, blob.data());
                    insertItem.addBatch();
                }
                if (!blobs.isEmpty()) insertItem.executeBatch();
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM sourcecore_player_snapshots WHERE target_uuid=? AND id NOT IN "
                            + "(SELECT id FROM sourcecore_player_snapshots WHERE target_uuid=? ORDER BY created_at DESC,id DESC LIMIT 50)")) {
                prune.setString(1, targetId.toString());
                prune.setString(2, targetId.toString());
                prune.executeUpdate();
            }
            try (PreparedStatement pruneItems = connection.prepareStatement(
                    "DELETE FROM sourcecore_player_snapshot_items WHERE snapshot_id NOT IN "
                            + "(SELECT id FROM sourcecore_player_snapshots)")) {
                pruneItems.executeUpdate();
            }
            return snapshotId;
        });
    }

    private CompletableFuture<SnapshotData> load(long id, UUID targetId) {
        return plugin.database().supply(connection -> {
            String targetName;
            String reason;
            long createdAt;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT target_name,reason,created_at FROM sourcecore_player_snapshots WHERE id=? AND target_uuid=?")) {
                query.setLong(1, id);
                query.setString(2, targetId.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    targetName = row.getString(1);
                    reason = row.getString(2);
                    createdAt = row.getLong(3);
                }
            }
            List<ItemBlob> blobs = new ArrayList<>();
            int total = 0;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT container,slot,item_data FROM sourcecore_player_snapshot_items WHERE snapshot_id=? ORDER BY container,slot")) {
                query.setLong(1, id);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        byte[] data = rows.getBytes(3);
                        if (data == null || data.length == 0 || data.length > MAX_ITEM_BYTES
                                || total + data.length > MAX_TOTAL_BYTES) {
                            throw new java.sql.SQLException("Snapshot item payload is invalid or exceeds size limits");
                        }
                        total += data.length;
                        blobs.add(new ItemBlob(rows.getString(1), rows.getInt(2), data));
                    }
                }
            }
            return new SnapshotData(id, targetId, targetName, reason, createdAt, List.copyOf(blobs));
        });
    }

    private boolean restore(Player target, SnapshotData snapshot) {
        ItemStack[] storage = new ItemStack[target.getInventory().getStorageContents().length];
        ItemStack[] armor = new ItemStack[target.getInventory().getArmorContents().length];
        ItemStack[] ender = new ItemStack[target.getEnderChest().getSize()];
        ItemStack offhand = null;
        try {
            for (ItemBlob blob : snapshot.items()) {
                ItemStack item = ItemStack.deserializeBytes(blob.data());
                if (item == null) throw new IllegalStateException("Could not deserialize snapshot item");
                switch (blob.container()) {
                    case "storage" -> {
                        if (blob.slot() < 0 || blob.slot() >= storage.length) throw new IllegalStateException("Invalid storage slot");
                        storage[blob.slot()] = item;
                    }
                    case "armor" -> {
                        if (blob.slot() < 0 || blob.slot() >= armor.length) throw new IllegalStateException("Invalid armor slot");
                        armor[blob.slot()] = item;
                    }
                    case "ender" -> {
                        if (blob.slot() < 0 || blob.slot() >= ender.length) throw new IllegalStateException("Invalid ender slot");
                        ender[blob.slot()] = item;
                    }
                    case "offhand" -> {
                        if (blob.slot() != 0) throw new IllegalStateException("Invalid offhand slot");
                        offhand = item;
                    }
                    default -> throw new IllegalStateException("Unknown snapshot container");
                }
            }
        } catch (RuntimeException invalid) {
            target.sendMessage(Component.text("Snapshot corrupto o incompatible; no se modificó tu inventario.", NamedTextColor.RED));
            plugin.getLogger().warning("Could not decode player snapshot #" + snapshot.id() + ": " + invalid.getMessage());
            return false;
        }
        target.getInventory().setStorageContents(storage);
        target.getInventory().setArmorContents(armor);
        target.getInventory().setItemInOffHand(offhand);
        target.getEnderChest().setContents(ender);
        target.updateInventory();
        target.sendMessage(Component.text("Tu inventario fue restaurado desde el snapshot #" + snapshot.id() + ".", NamedTextColor.GREEN));
        return true;
    }

    private final class SnapshotCommand extends SimpleCommand {
        private SnapshotCommand() { super(plugin, "snapshot", "sourcecore.admin.snapshots"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "create" -> create(sender, args);
                case "list" -> list(sender, args);
                case "restore" -> restoreCommand(sender, args);
                default -> usage(sender);
            }
        }

        private void create(CommandSender sender, String[] args) {
            if (args.length < 2) {
                sender.sendMessage(Component.text("Uso: /snapshot create <jugador> [motivo]", NamedTextColor.YELLOW));
                return;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(Component.text("El jugador debe estar conectado para crear un snapshot.", NamedTextColor.RED));
                return;
            }
            String reason = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim() : "Manual snapshot";
            if (reason.isBlank() || reason.length() > MAX_REASON) {
                sender.sendMessage(Component.text("El motivo no puede superar " + MAX_REASON + " caracteres.", NamedTextColor.RED));
                return;
            }
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            List<ItemBlob> blobs;
            try { blobs = capture(target); }
            catch (RuntimeException failure) {
                sender.sendMessage(Component.text("No se pudo capturar el inventario: " + failure.getMessage(), NamedTextColor.RED));
                return;
            }
            save(target, actorId, actorName, reason, blobs).whenComplete((id, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudo guardar el snapshot.", NamedTextColor.RED));
                else {
                    sender.sendMessage(Component.text("Snapshot #" + id + " creado para " + target.getName() + ".", NamedTextColor.GREEN));
                    if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                            "player-snapshot.create", target.getUniqueId().toString(), "SUCCESS", "snapshot_id=" + id);
                }
            }));
        }

        private void list(CommandSender sender, String[] args) {
            if (args.length != 2) {
                sender.sendMessage(Component.text("Uso: /snapshot list <jugador>", NamedTextColor.YELLOW));
                return;
            }
            plugin.players().repository().findByName(args[1]).thenCompose(found -> {
                if (found.isEmpty()) return CompletableFuture.completedFuture(null);
                UUID targetId = found.get().uuid();
                return plugin.database().supply(connection -> {
                    List<String> entries = new ArrayList<>();
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT id,reason,actor_name,created_at FROM sourcecore_player_snapshots "
                                    + "WHERE target_uuid=? ORDER BY created_at DESC,id DESC LIMIT 50")) {
                        query.setString(1, targetId.toString());
                        try (ResultSet rows = query.executeQuery()) {
                            while (rows.next()) entries.add("#" + rows.getLong(1) + " " + rows.getString(2)
                                    + " — " + rows.getString(3) + " — " + java.time.Instant.ofEpochMilli(rows.getLong(4)));
                        }
                    }
                    return List.copyOf(entries);
                });
            }).whenComplete((entries, failure) -> plugin.runSync(() -> {
                if (failure != null) sender.sendMessage(Component.text("No se pudieron cargar los snapshots.", NamedTextColor.RED));
                else if (entries == null) sender.sendMessage(Component.text("Jugador no encontrado.", NamedTextColor.RED));
                else if (entries.isEmpty()) sender.sendMessage(Component.text("No hay snapshots para ese jugador.", NamedTextColor.GRAY));
                else {
                    sender.sendMessage(Component.text("Snapshots de " + args[1] + ":", NamedTextColor.GOLD));
                    entries.forEach(entry -> sender.sendMessage(Component.text(entry, NamedTextColor.YELLOW)));
                }
            }));
        }

        private void restoreCommand(CommandSender sender, String[] args) {
            if (args.length != 4 || !args[3].equalsIgnoreCase("confirm")) {
                sender.sendMessage(Component.text("Uso: /snapshot restore <jugador> <id> confirm", NamedTextColor.YELLOW));
                return;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(Component.text("El jugador debe estar conectado para restaurar un snapshot.", NamedTextColor.RED));
                return;
            }
            long id;
            try { id = Long.parseLong(args[2]); }
            catch (NumberFormatException invalid) {
                sender.sendMessage(Component.text("ID de snapshot inválido.", NamedTextColor.RED));
                return;
            }
            if (id <= 0) {
                sender.sendMessage(Component.text("ID de snapshot inválido.", NamedTextColor.RED));
                return;
            }
            UUID targetId = target.getUniqueId();
            if (!restoring.add(targetId)) {
                sender.sendMessage(Component.text("Ya hay una operación de snapshot en curso para ese jugador.", NamedTextColor.RED));
                return;
            }
            target.closeInventory();
            restoreTimeouts.put(targetId, Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (restoring.contains(targetId)) {
                    releaseRestoreLock(targetId);
                    if (target.isOnline()) target.sendMessage(Component.text("La operación de snapshot superó el tiempo máximo y se canceló.", NamedTextColor.RED));
                }
            }, 20L * 15L));
            UUID actorId = sender instanceof Player player ? player.getUniqueId() : null;
            String actorName = sender.getName();
            load(id, targetId).whenComplete((snapshot, failure) -> plugin.runSync(() -> {
                if (!restoring.contains(targetId)) return;
                if (!target.isOnline() || !plugin.modules().isActive("player-snapshots")) {
                    releaseRestoreLock(targetId);
                    sender.sendMessage(Component.text("El jugador se desconectó o el módulo se desactivó; no se restauró nada.", NamedTextColor.RED));
                    return;
                }
                if (failure != null) {
                    releaseRestoreLock(targetId);
                    sender.sendMessage(Component.text("No se pudo cargar el snapshot.", NamedTextColor.RED));
                } else if (snapshot == null) {
                    releaseRestoreLock(targetId);
                    sender.sendMessage(Component.text("Ese snapshot no pertenece a ese jugador o no existe.", NamedTextColor.RED));
                }
                else {
                    List<ItemBlob> rollback;
                    try { rollback = capture(target); }
                    catch (RuntimeException invalid) {
                        releaseRestoreLock(targetId);
                        sender.sendMessage(Component.text("No se pudo crear el snapshot de seguridad previo; no se restauró nada.", NamedTextColor.RED));
                        return;
                    }
                    save(target, actorId, actorName, "Automatic rollback before restore #" + id, rollback)
                            .whenComplete((backupId, backupFailure) -> plugin.runSync(() -> {
                                if (!restoring.contains(targetId)) return;
                                if (backupFailure != null) {
                                    releaseRestoreLock(targetId);
                                    sender.sendMessage(Component.text("No se pudo guardar el snapshot de seguridad; no se restauró nada.", NamedTextColor.RED));
                                    return;
                                }
                                if (!target.isOnline() || !plugin.modules().isActive("player-snapshots")) {
                                    releaseRestoreLock(targetId);
                                    sender.sendMessage(Component.text("El jugador se desconectó antes de aplicar el snapshot; se conservó la copia de seguridad #" + backupId + ".", NamedTextColor.RED));
                                    return;
                                }
                                boolean restored = restore(target, snapshot);
                                releaseRestoreLock(targetId);
                                if (!restored) {
                                    sender.sendMessage(Component.text("No se aplicó el snapshot. Se conservó la copia de seguridad #" + backupId + ".", NamedTextColor.RED));
                                    return;
                                }
                                sender.sendMessage(Component.text("Snapshot de seguridad previo: #" + backupId + ".", NamedTextColor.GRAY));
                                if (plugin.audit() != null) plugin.audit().record(actorId, actorName,
                                        "player-snapshot.restore", targetId.toString(), "SUCCESS",
                                        "snapshot_id=" + id + ", rollback_id=" + backupId);
                            }));
                }
            }));
        }

        private void usage(CommandSender sender) {
            sender.sendMessage(Component.text("Uso: /snapshot create <jugador> [motivo] | /snapshot list <jugador> | /snapshot restore <jugador> <id> confirm", NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("create", "list", "restore").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 4 && args[0].equalsIgnoreCase("restore")) return List.of("confirm");
            return List.of();
        }
    }
}
