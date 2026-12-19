package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.metadata.FixedMetadataValue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Persistent staff mode. Ambiguous inventory restores are quarantined instead of duplicated. */
public final class StaffModeModule implements Module, Listener {
    private static final int MAGIC = 0x5343534D;
    private static final int VERSION = 1;
    private static final int SLOT_COUNT = 42;
    private static final int MAX_ITEM_BYTES = 1_048_576;
    private static final int MAX_SNAPSHOT_BYTES = 8 * 1_048_576;

    private record Session(UUID playerId, String playerName, byte[] snapshot, String gameMode,
                           boolean allowFlight, boolean flying, boolean invulnerable,
                           boolean collidable, boolean canPickup, String world, double x, double y, double z,
                           float yaw, float pitch, boolean vanishedBefore, String state) { }
    private record InventoryState(ItemStack[] storage, ItemStack[] armor, ItemStack offhand, ItemStack cursor) { }

    private final SourceCorePlugin plugin;
    private final NamespacedKey toolKey;
    private final NamespacedKey sourceAdminToolKey = new NamespacedKey("sourceadmin", "staff_tool");
    private final NamespacedKey sourceAdminVanishKey = new NamespacedKey("sourceadmin", "vanished");
    private final Set<UUID> activeStaff = ConcurrentHashMap.newKeySet();
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile boolean active;

    public StaffModeModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.toolKey = new NamespacedKey(plugin, "staff_tool");
    }

    @Override public String id() { return "staff-mode"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        active = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new StaffModeCommand());
        for (Player player : Bukkit.getOnlinePlayers()) {
            hideActiveStaffFrom(player);
            loadSession(player);
        }
    }

    @Override
    public void disable() {
        active = false;
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        for (UUID id : Set.copyOf(activeStaff)) {
            Player player = Bukkit.getPlayer(id);
            Session session = sessions.get(id);
            if (player == null || session == null) continue;
            plugin.database().transaction(connection -> {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_staff_mode_sessions SET state='RESTORING',updated_at=? WHERE player_uuid=?")) {
                    update.setLong(1, System.currentTimeMillis());
                    update.setString(2, id.toString());
                    update.executeUpdate();
                }
                return null;
            }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not mark staff session for safe shutdown restore: " + id, failure);
                    return;
                }
                if (player.isOnline()) restoreSession(player, session, true);
            }));
        }
        activeStaff.clear();
        loading.clear();
        sessions.clear();
    }

    private byte[] capture(Player player) throws IOException {
        PlayerInventory inventory = player.getInventory();
        ItemStack[] storage = inventory.getStorageContents();
        ItemStack[] armor = inventory.getArmorContents();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(SLOT_COUNT);
            for (int slot = 0; slot < SLOT_COUNT; slot++) {
                ItemStack item = slot < 36 ? storage[slot] : slot < 40 ? armor[slot - 36]
                        : slot == 40 ? inventory.getItemInOffHand() : player.getItemOnCursor();
                if (item == null || item.getType().isAir()) {
                    out.writeBoolean(false);
                    continue;
                }
                byte[] payload = item.serializeAsBytes();
                if (payload.length == 0 || payload.length > MAX_ITEM_BYTES) throw new IOException("Invalid item payload size.");
                out.writeBoolean(true);
                out.writeInt(payload.length);
                out.write(payload);
                if (bytes.size() > MAX_SNAPSHOT_BYTES) throw new IOException("Staff snapshot exceeds 8 MiB.");
            }
        }
        byte[] result = bytes.toByteArray();
        if (result.length > MAX_SNAPSHOT_BYTES) throw new IOException("Staff snapshot exceeds 8 MiB.");
        return result;
    }

    private InventoryState decode(byte[] data) throws IOException {
        if (data == null || data.length < 12 || data.length > MAX_SNAPSHOT_BYTES) throw new IOException("Invalid snapshot size.");
        ItemStack[] storage = new ItemStack[36];
        ItemStack[] armor = new ItemStack[4];
        ItemStack offhand = new ItemStack(Material.AIR);
        ItemStack cursor = new ItemStack(Material.AIR);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION || in.readInt() != SLOT_COUNT) {
                throw new IOException("Unsupported staff snapshot format.");
            }
            for (int slot = 0; slot < SLOT_COUNT; slot++) {
                if (!in.readBoolean()) continue;
                int length = in.readInt();
                if (length <= 0 || length > MAX_ITEM_BYTES || length > in.available()) throw new IOException("Invalid item length.");
                byte[] payload = in.readNBytes(length);
                ItemStack item;
                try { item = ItemStack.deserializeBytes(payload); }
                catch (RuntimeException corrupt) { throw new IOException("Could not decode inventory item.", corrupt); }
                if (item == null || item.getType().isAir()) throw new IOException("Invalid item in snapshot.");
                if (slot < 36) storage[slot] = item;
                else if (slot < 40) armor[slot - 36] = item;
                else if (slot == 40) offhand = item;
                else cursor = item;
            }
            if (in.available() != 0) throw new IOException("Unexpected trailing snapshot data.");
        }
        return new InventoryState(storage, armor, offhand, cursor);
    }

    private ItemStack tool(Material material, Component name, String id) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name);
        meta.getPersistentDataContainer().set(toolKey, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    private String toolId(ItemStack item) {
        return item == null || !item.hasItemMeta() ? null
                : item.getItemMeta().getPersistentDataContainer().get(toolKey, PersistentDataType.STRING);
    }

    private boolean isStaffTool(ItemStack item) {
        if (toolId(item) != null) return true;
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        String legacy = item.getItemMeta().getPersistentDataContainer()
                .get(sourceAdminToolKey, PersistentDataType.STRING);
        return legacy != null && Set.of("players", "freeze", "inspect", "vanish", "menu", "exit").contains(legacy);
    }

    private boolean isStaffInventory(Player player) {
        PlayerInventory inventory = player.getInventory();
        for (ItemStack item : inventory.getStorageContents()) {
            if (item != null && !item.getType().isAir() && !isStaffTool(item)) return false;
        }
        for (ItemStack item : inventory.getArmorContents()) {
            if (item != null && !item.getType().isAir() && !isStaffTool(item)) return false;
        }
        ItemStack offhand = inventory.getItemInOffHand();
        if (offhand != null && !offhand.getType().isAir() && !isStaffTool(offhand)) return false;
        ItemStack cursor = player.getItemOnCursor();
        return cursor == null || cursor.getType().isAir() || isStaffTool(cursor);
    }

    private void applyStaffMode(Player player, Session session) {
        applyStaffMode(player, session, true);
    }

    private void applyStaffMode(Player player, Session session, boolean persistActiveState) {
        if (!active || !player.isOnline()) return;
        player.closeInventory();
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setArmorContents(new ItemStack[4]);
        inventory.setItemInOffHand(new ItemStack(Material.AIR));
        player.setItemOnCursor(new ItemStack(Material.AIR));
        inventory.setItem(0, tool(Material.COMPASS,
                plugin.messenger().component(player, "gui.staff-mode.teleport-tool"), "teleport"));
        inventory.setItem(8, tool(Material.BOOK,
                plugin.messenger().component(player, "gui.staff-mode.inspect-tool"), "inspect"));
        player.setAllowFlight(true);
        player.setFlying(true);
        player.setInvulnerable(true);
        player.setCollidable(false);
        player.setCanPickupItems(false);
        activeStaff.add(player.getUniqueId());
        sessions.put(player.getUniqueId(), session);
        player.setMetadata("sourceadmin:vanished", new FixedMetadataValue(plugin, true));
        hideStaffFromPlayers(player);
        if (persistActiveState) setState(player.getUniqueId(), "ACTIVE", null);
        player.sendMessage(Component.text("Modo staff activado. Tu inventario original está protegido.", NamedTextColor.GREEN));
    }

    private void hideStaffFromPlayers(Player staff) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(staff) && !viewer.hasPermission("sourcecore.staffmode.see")) viewer.hidePlayer(plugin, staff);
        }
    }

    private void hideActiveStaffFrom(Player viewer) {
        if (viewer.hasPermission("sourcecore.staffmode.see")) return;
        for (UUID id : activeStaff) {
            Player staff = Bukkit.getPlayer(id);
            if (staff != null && !staff.equals(viewer)) viewer.hidePlayer(plugin, staff);
        }
    }

    private void showStaff(Player staff) {
        for (Player viewer : Bukkit.getOnlinePlayers()) if (!viewer.equals(staff)) viewer.showPlayer(plugin, staff);
    }

    private void enableStaffMode(Player player) {
        UUID id = player.getUniqueId();
        if (!active || activeStaff.contains(id)) return;
        if (loading.contains(id)) {
            player.sendMessage(Component.text("Tu sesión staff se está verificando; espera un momento.", NamedTextColor.YELLOW));
            return;
        }
        final byte[] snapshot;
        try { snapshot = capture(player); }
        catch (RuntimeException | IOException failure) {
            player.sendMessage(Component.text("No se pudo proteger tu inventario: " + failure.getMessage(), NamedTextColor.RED));
            return;
        }
        var originalLocation = player.getLocation();
        Session session = new Session(id, player.getName(), snapshot, player.getGameMode().name(),
                player.getAllowFlight(), player.isFlying(), player.isInvulnerable(),
                player.isCollidable(), player.getCanPickupItems(), originalLocation.getWorld().getName(),
                originalLocation.getX(), originalLocation.getY(), originalLocation.getZ(),
                originalLocation.getYaw(), originalLocation.getPitch(),
                player.getPersistentDataContainer().has(sourceAdminVanishKey, PersistentDataType.BYTE)
                        || player.hasMetadata("sourceadmin:vanished"), "PENDING_ENABLE");
        loading.add(id);
        plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_staff_mode_sessions(player_uuid,player_name,snapshot_data,game_mode,"
                            + "allow_flight,flying,invulnerable,collidable,can_pickup,state,created_at,updated_at,"
                            + "world,x,y,z,yaw,pitch,vanished_before) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,'PENDING_ENABLE',?,?,?,?,?,?,?,?)")) {
                insert.setString(1, id.toString());
                insert.setString(2, session.playerName());
                insert.setBytes(3, snapshot);
                insert.setString(4, session.gameMode());
                insert.setInt(5, session.allowFlight() ? 1 : 0);
                insert.setInt(6, session.flying() ? 1 : 0);
                insert.setInt(7, session.invulnerable() ? 1 : 0);
                insert.setInt(8, session.collidable() ? 1 : 0);
                insert.setInt(9, session.canPickup() ? 1 : 0);
                long now = System.currentTimeMillis();
                insert.setLong(10, now);
                insert.setLong(11, now);
                insert.setString(12, session.world());
                insert.setDouble(13, session.x());
                insert.setDouble(14, session.y());
                insert.setDouble(15, session.z());
                insert.setFloat(16, session.yaw());
                insert.setFloat(17, session.pitch());
                insert.setInt(18, session.vanishedBefore() ? 1 : 0);
                return insert.executeUpdate() == 1;
            }
        }).whenComplete((created, failure) -> plugin.runSync(() -> {
            loading.remove(id);
            if (!active || !player.isOnline()) return;
            if (failure != null || !Boolean.TRUE.equals(created)) {
                player.sendMessage(Component.text(failure == null
                        ? "Ya existe una sesión staff pendiente; usa /staffmode recover si requiere revisión."
                        : "No se pudo guardar la protección del inventario.", NamedTextColor.RED));
                return;
            }
            applyStaffMode(player, session);
            if (plugin.audit() != null) plugin.audit().record(id, player.getName(),
                    "staffmode.enable", id.toString(), "SUCCESS", "snapshot-bytes=" + snapshot.length);
        }));
    }

    private void disableStaffMode(Player player) {
        UUID id = player.getUniqueId();
        Session session = sessions.get(id);
        if (session == null) {
            loadSession(player).thenAccept(found -> {
                if (found != null) plugin.runSync(() -> disableStaffMode(player));
            });
            return;
        }
        plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_staff_mode_sessions SET state='RESTORING',updated_at=? "
                            + "WHERE player_uuid=? AND state IN ('ACTIVE','PENDING_ENABLE')")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, id.toString());
                return update.executeUpdate() == 1;
            }
        }).whenComplete((marked, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null || !Boolean.TRUE.equals(marked)) {
                player.sendMessage(Component.text("No se pudo iniciar la restauración segura. No salgas del servidor.", NamedTextColor.RED));
                return;
            }
            restoreSession(player, new Session(session.playerId(), session.playerName(), session.snapshot(),
                    session.gameMode(), session.allowFlight(), session.flying(), session.invulnerable(),
                    session.collidable(), session.canPickup(), session.world(), session.x(), session.y(), session.z(),
                    session.yaw(), session.pitch(), session.vanishedBefore(), "RESTORING"), true);
        }));
    }

    private void restoreSession(Player player, Session session, boolean requireStaffInventory) {
        if (requireStaffInventory && !isStaffInventory(player)) {
            markManualReview(session.playerId(), "Inventory contains items outside the staff kit.");
            player.sendMessage(Component.text("Restauración detenida: el inventario cambió y requiere revisión administrativa.", NamedTextColor.RED));
            return;
        }
        final InventoryState restored;
        final GameMode gameMode;
        try {
            restored = decode(session.snapshot());
            gameMode = GameMode.valueOf(session.gameMode());
        } catch (IOException | IllegalArgumentException failure) {
            markManualReview(session.playerId(), "Snapshot decode failed: " + failure.getMessage());
            player.sendMessage(Component.text("El respaldo está dañado; se conservó para revisión y no se modificó tu inventario.", NamedTextColor.RED));
            return;
        }
        player.closeInventory();
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setStorageContents(restored.storage());
        inventory.setArmorContents(restored.armor());
        inventory.setItemInOffHand(restored.offhand());
        player.setItemOnCursor(restored.cursor());
        player.setGameMode(gameMode);
        player.setAllowFlight(session.allowFlight());
        player.setFlying(session.allowFlight() && session.flying());
        player.setInvulnerable(session.invulnerable());
        player.setCollidable(session.collidable());
        player.setCanPickupItems(session.canPickup());
        if (session.world() != null && !session.world().isBlank()
                && Double.isFinite(session.x()) && Double.isFinite(session.y()) && Double.isFinite(session.z())
                && Float.isFinite(session.yaw()) && Float.isFinite(session.pitch())) {
            org.bukkit.World originalWorld = Bukkit.getWorld(session.world());
            if (originalWorld != null) {
                player.teleport(new org.bukkit.Location(originalWorld, session.x(), session.y(), session.z(),
                        session.yaw(), session.pitch()), org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
            } else {
                plugin.getLogger().warning("Original staff-mode world '" + session.world()
                        + "' is unavailable; restored inventory without teleporting " + player.getUniqueId() + ".");
            }
        }
        activeStaff.remove(player.getUniqueId());
        sessions.remove(player.getUniqueId());
        if (session.vanishedBefore()) {
            player.getPersistentDataContainer().set(sourceAdminVanishKey, PersistentDataType.BYTE, (byte) 1);
            player.setMetadata("sourceadmin:vanished", new FixedMetadataValue(plugin, true));
            player.setSleepingIgnored(true);
            hideStaffFromPlayers(player);
        } else {
            player.getPersistentDataContainer().remove(sourceAdminVanishKey);
            player.removeMetadata("sourceadmin:vanished", plugin);
            player.setSleepingIgnored(false);
            showStaff(player);
        }
        deleteSession(player.getUniqueId()).whenComplete((ignored, failure) -> {
            if (failure != null) plugin.getLogger().log(Level.SEVERE,
                    "Staff inventory restored but the session row remains; manual review is required.", failure);
        });
        player.sendMessage(Component.text("Modo staff desactivado. Inventario y estado restaurados.", NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                "staffmode.disable", player.getUniqueId().toString(), "SUCCESS", "inventory-restored");
    }

    private CompletableFuture<Void> deleteSession(UUID id) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_staff_mode_sessions WHERE player_uuid=? AND state='RESTORING'")) {
                delete.setString(1, id.toString());
                delete.executeUpdate();
            }
            return null;
        });
    }

    private void setState(UUID id, String state, String error) {
        plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_staff_mode_sessions SET state=?,updated_at=?,last_error=? WHERE player_uuid=?")) {
                update.setString(1, state);
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, error);
                update.setString(4, id.toString());
                update.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.SEVERE, "Could not update staff-mode state for " + id, failure);
            return null;
        });
    }

    private void markManualReview(UUID id, String reason) {
        plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_staff_mode_sessions SET state='MANUAL_REVIEW',updated_at=?,last_error=? WHERE player_uuid=?")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, reason == null || reason.length() <= 512 ? reason : reason.substring(0, 512));
                update.setString(3, id.toString());
                update.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.SEVERE, "Could not quarantine staff-mode session " + id, failure);
            return null;
        });
    }

    private CompletableFuture<Session> loadSession(Player player) {
        UUID id = player.getUniqueId();
        if (!loading.add(id)) return CompletableFuture.completedFuture(sessions.get(id));
        return plugin.database().supply(connection -> readSession(connection, id))
                .whenComplete((session, failure) -> plugin.runSync(() -> {
                    loading.remove(id);
                    if (!active || !player.isOnline()) return;
                    if (failure != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not load staff-mode session for " + id, failure);
                        player.sendMessage(Component.text("No se pudo verificar tu sesión staff. Contacta a un administrador.", NamedTextColor.RED));
                        return;
                    }
                    if (session == null) return;
                    sessions.put(id, session);
                    if ("ACTIVE".equals(session.state()) || "PENDING_ENABLE".equals(session.state())) applyStaffMode(player, session);
                    else if ("RESTORING".equals(session.state())) restoreSession(player, session, true);
                    else if ("MANUAL_REVIEW".equals(session.state())) {
                        if (isStaffInventory(player)) applyStaffMode(player, session, false);
                        else player.sendMessage(Component.text("Tu respaldo staff está en revisión manual; no se modificó tu inventario.", NamedTextColor.RED));
                    }
                }));
    }

    private Session readSession(java.sql.Connection connection, UUID id) throws java.sql.SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT player_uuid,player_name,snapshot_data,game_mode,allow_flight,flying,invulnerable,"
                        + "collidable,can_pickup,state,world,x,y,z,yaw,pitch,vanished_before "
                        + "FROM sourcecore_staff_mode_sessions WHERE player_uuid=?")) {
            query.setString(1, id.toString());
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) return null;
                return new Session(UUID.fromString(row.getString(1)), row.getString(2), row.getBytes(3),
                        row.getString(4), row.getInt(5) == 1, row.getInt(6) == 1,
                        row.getInt(7) == 1, row.getInt(8) == 1, row.getInt(9) == 1,
                        row.getString(11), row.getDouble(12), row.getDouble(13), row.getDouble(14),
                        (float) row.getDouble(15), (float) row.getDouble(16), row.getInt(17) == 1, row.getString(10));
            }
        }
    }

    private void recover(CommandSender sender, String rawName) {
        Player target = Bukkit.getPlayerExact(rawName);
        if (target == null) {
            sender.sendMessage(Component.text("El jugador debe estar conectado para una recuperación segura.", NamedTextColor.RED));
            return;
        }
        UUID targetId = target.getUniqueId();
        plugin.database().supply(connection -> readSession(connection, targetId))
                .whenComplete((session, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo leer el respaldo staff.", NamedTextColor.RED));
                        return;
                    }
                    if (session == null || !Set.of("RESTORING", "MANUAL_REVIEW").contains(session.state())) {
                        sender.sendMessage(Component.text("No existe una sesión que requiera recuperación manual.", NamedTextColor.GRAY));
                        return;
                    }
                    if (!isStaffInventory(target)) {
                        sender.sendMessage(Component.text("El inventario contiene objetos ajenos al kit staff. Revisa antes de restaurar.", NamedTextColor.RED));
                        return;
                    }
                    plugin.database().transaction(connection -> {
                        try (PreparedStatement update = connection.prepareStatement(
                                "UPDATE sourcecore_staff_mode_sessions SET state='RESTORING',updated_at=? WHERE player_uuid=?")) {
                            update.setLong(1, System.currentTimeMillis());
                            update.setString(2, target.getUniqueId().toString());
                            update.executeUpdate();
                        }
                        return null;
                    }).whenComplete((ignored, markFailure) -> plugin.runSync(() -> {
                        if (markFailure != null) {
                            sender.sendMessage(Component.text("No se pudo marcar la recuperación.", NamedTextColor.RED));
                            return;
                        }
                        sessions.put(target.getUniqueId(), session);
                        restoreSession(target, session, true);
                        sender.sendMessage(Component.text("Recuperación iniciada para " + target.getName() + ".", NamedTextColor.GREEN));
                    }));
                }));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        hideActiveStaffFrom(event.getPlayer());
        loadSession(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        activeStaff.remove(id);
        sessions.remove(id);
        loading.remove(id);
        if (!event.getPlayer().getPersistentDataContainer().has(sourceAdminVanishKey, PersistentDataType.BYTE)) {
            event.getPlayer().removeMetadata("sourceadmin:vanished", plugin);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !activeStaff.contains(player.getUniqueId())) return;
        boolean staffMenu = event.getView().getTitle().contains("Teletransporte");
        if (!staffMenu || event.isShiftClick() || event.getClickedInventory() == null
                || event.getClickedInventory() == player.getInventory()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && activeStaff.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (activeStaff.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && activeStaff.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (activeStaff.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (activeStaff.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (activeStaff.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (activeStaff.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && activeStaff.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && activeStaff.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!activeStaff.contains(player.getUniqueId())) return;
        String tool = toolId(event.getItem());
        event.setCancelled(true);
        if ("teleport".equals(tool) && event.getAction().isRightClick()) {
            List<Player> targets = Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player))
                    .filter(target -> player.hasPermission("sourcecore.staffmode.see") || !activeStaff.contains(target.getUniqueId()))
                    .toList();
            new StaffTargetMenu(player, targets).open();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player staff = event.getPlayer();
        if (!activeStaff.contains(staff.getUniqueId())) return;
        event.setCancelled(true);
        String tool = toolId(staff.getInventory().getItemInMainHand());
        if (tool == null) tool = toolId(staff.getInventory().getItemInOffHand());
        if (!"inspect".equals(tool) || !(event.getRightClicked() instanceof Player target)) return;
        staff.sendMessage(Component.text("Jugador: " + target.getName() + " | UUID: " + target.getUniqueId()
                + " | Mundo: " + target.getWorld().getName() + " | Modo: " + target.getGameMode(), NamedTextColor.AQUA));
    }

    private final class StaffTargetMenu extends PagedMenu<Player> {
        private StaffTargetMenu(Player viewer, List<Player> targets) { super(viewer, targets, 45); }
        @Override protected Component title(Player viewer) {
            return plugin.messenger().component(viewer, "gui.staff-mode.teleport-title");
        }
        @Override protected ItemStack icon(Player viewer, Player target) {
            return ItemBuilder.of(Material.PLAYER_HEAD).name(Component.text(target.getName(), NamedTextColor.AQUA))
                    .lore(List.of(Component.text("Mundo: " + (target.isOnline() ? target.getWorld().getName() : "offline"), NamedTextColor.GRAY),
                            Component.text("Clic para teletransportarte", NamedTextColor.YELLOW))).build();
        }
        @Override protected String searchText(Player target) { return target.getName(); }
        @Override protected void onSelect(Player viewer, Player target, MenuItem.MenuClick click) {
            if (!target.isOnline() || !viewer.isOnline()) return;
            viewer.teleport(target.getLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
            viewer.sendMessage(Component.text("Teletransportado a " + target.getName() + ".", NamedTextColor.GREEN));
        }
    }

    private final class StaffModeCommand extends SimpleCommand {
        private StaffModeCommand() { super(plugin, "staffmode", "sourcecore.staffmode.use"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 && sender instanceof Player player) {
                if (activeStaff.contains(player.getUniqueId())) disableStaffMode(player);
                else enableStaffMode(player);
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("recover")
                    && sender.hasPermission("sourcecore.staffmode.admin")) {
                recover(sender, args[1]);
                return;
            }
            sender.sendMessage(plugin.messenger().component(sender, "commands.staffmode.usage"));
        }
        @Override protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("recover"));
            if (args.length == 2 && args[0].equalsIgnoreCase("recover")) {
                return filter(args[1], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
            }
            return List.of();
        }
    }
}
