package dev.sourcecore.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.api.event.ChatMailReceivedEvent;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.function.Supplier;

/**
 * Crash-recoverable SourceMail attachment custody on the unified chat database.
 *
 * The sender's item is first journaled, then marked and saved in playerdata before removal.
 * Recipient claims use the inverse journal: a marked item is saved to playerdata before the
 * database marks the attachment as claimed. Marked stacks cannot be moved, dropped, consumed,
 * damaged, picked up or traded. Recovery resolves every non-terminal journal state on join.
 */
public final class ChatAttachmentService implements Listener {
    private static final int MAX_ATTACHMENT_BYTES = 65_536;
    private static final long MAX_TOTAL_ATTACHMENT_BYTES = 4L * 1024L * 1024L;
    private static final String TABLE = "sourcecore_chat_mail_attachments";
    private static final String MAIL = "sourcecore_chat_mail";

    private record Attachment(long mailId, UUID sender, UUID recipient, String state,
                              String token, byte[] payload, int amount) { }

    private final SourceCorePlugin plugin;
    private final NamespacedKey markerKey;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public ChatAttachmentService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.markerKey = new NamespacedKey(plugin, "chat-mail-transaction");
    }

    public CompletableFuture<Boolean> send(Player sender, String recipientName, String subject, String body) {
        if (!Bukkit.isPrimaryThread()) return CompletableFuture.failedFuture(
                new IllegalStateException("Mail attachment send must start on the server thread."));
        ItemStack held = sender == null ? null : sender.getInventory().getItemInMainHand();
        return send(sender, recipientName, subject, body, held);
    }

    public CompletableFuture<Boolean> send(Player sender, String recipientName, String subject, String body, ItemStack requestedItem) {
        if (!Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Mail attachment send must start on the server thread."));
        }
        if (sender == null || !sender.isOnline() || recipientName == null || subject == null || body == null) {
            return CompletableFuture.completedFuture(false);
        }
        ItemStack hand = sender.getInventory().getItemInMainHand();
        if (hand == null || requestedItem == null || requestedItem.getType().isAir()
                || hand.getType().isAir() || hand.getAmount() < 1 || hand.getAmount() > 127
                || requestedItem.getAmount() != hand.getAmount() || !hand.isSimilar(requestedItem)
                || isMarked(hand) || isMarked(requestedItem)) {
            return CompletableFuture.completedFuture(false);
        }
        ItemStack original = requestedItem.clone();
        byte[] payload;
        try {
            payload = original.serializeAsBytes();
        } catch (RuntimeException invalid) {
            return CompletableFuture.completedFuture(false);
        }
        if (payload.length == 0 || payload.length > MAX_ATTACHMENT_BYTES) {
            return CompletableFuture.completedFuture(false);
        }
        String safeSubject = clean(subject, 64);
        String safeBody = clean(body, 500);
        if (safeSubject.isBlank() || safeBody.isBlank() || safeSubject.length() != subject.length()
                || safeBody.length() != body.length()) {
            return CompletableFuture.completedFuture(false);
        }
        UUID senderId = sender.getUniqueId();
        String senderName = sender.getName();
        String message = "[" + safeSubject + "] " + safeBody;
        return plugin.players().repository().findByName(recipientName.trim()).thenCompose(found -> {
            if (found.isEmpty() || found.get().uuid().equals(senderId)) return CompletableFuture.completedFuture(false);
            PlayerData recipient = found.get();
            String token = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            CompletableFuture<Long> create = plugin.database().transaction(connection -> {
                if (ignored(connection, recipient.uuid(), senderId)) return -3L;
                if (count(connection, "SELECT COUNT(*) FROM " + MAIL
                        + " WHERE sender_uuid=? AND created_at>=?", senderId.toString(), now - 86_400_000L) >= 100) return -4L;
                if (count(connection, "SELECT COUNT(*) FROM " + MAIL
                        + " WHERE recipient_uuid=? AND deleted_by_recipient=0 AND read_at IS NULL",
                        recipient.uuid().toString()) >= 100) return -2L;
                if (count(connection, "SELECT COALESCE(SUM(length(item_data)),0) FROM " + TABLE
                        + " WHERE state IN ('SEND_PREPARED','SEND_MARKED','AVAILABLE','CLAIM_PREPARED','CLAIM_ADDED')") + payload.length
                        > MAX_TOTAL_ATTACHMENT_BYTES) return -5L;
                long mailId;
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO " + MAIL + "(sender_uuid,sender_name,recipient_uuid,recipient_name,message,created_at) "
                                + "VALUES(?,?,?,?,?,?)", PreparedStatement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, senderId.toString());
                    insert.setString(2, senderName);
                    insert.setString(3, recipient.uuid().toString());
                    insert.setString(4, recipient.name());
                    insert.setString(5, message);
                    insert.setLong(6, now);
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new SQLException("Mail insert did not return its identity.");
                        mailId = keys.getLong(1);
                    }
                }
                try (PreparedStatement attachment = connection.prepareStatement(
                        "INSERT INTO " + TABLE + "(mail_id,legacy_source,legacy_id,item_data,item_amount,state,imported_at,claim_operation_id) "
                                + "VALUES(?,?,?,?,?,'SEND_PREPARED',?,?)")) {
                    attachment.setLong(1, mailId);
                    attachment.setString(2, "sourcecore-runtime");
                    attachment.setString(3, token);
                    attachment.setBytes(4, payload);
                    attachment.setInt(5, original.getAmount());
                    attachment.setLong(6, now);
                    attachment.setString(7, token);
                    attachment.executeUpdate();
                }
                return mailId;
            });
            return create.thenCompose(mailId -> {
                if (mailId <= 0) return CompletableFuture.completedFuture(mailId == -3L ? false : false);
                return onMain(() -> {
                    if (!sender.isOnline()) return CompletableFuture.completedFuture(false);
                    ItemStack current = sender.getInventory().getItemInMainHand();
                    if (current == null || !current.isSimilar(original) || current.getAmount() != original.getAmount()) {
                        return deletePrepared(mailId).thenApply(ignored -> false);
                    }
                    try {
                        sender.getInventory().setItemInMainHand(mark(original, token));
                        sender.saveData();
                    } catch (RuntimeException failure) {
                        if (containsToken(sender, token)) {
                            removeToken(sender, token);
                            try { sender.saveData(); }
                            catch (RuntimeException rollbackFailure) {
                                // The PREPARED journal remains so join recovery can reconcile the inventory marker.
                                return CompletableFuture.completedFuture(false);
                            }
                        }
                        return deletePrepared(mailId).thenApply(ignored -> false);
                    }
                    return setState(mailId, "SEND_PREPARED", "SEND_MARKED", token)
                            .thenCompose(marked -> {
                                if (!marked) return CompletableFuture.completedFuture(false);
                                ItemStack tagged = sender.getInventory().getItemInMainHand();
                                if (!isToken(tagged, token)) return CompletableFuture.completedFuture(false);
                                sender.getInventory().setItemInMainHand(null);
                                try {
                                    sender.saveData();
                                } catch (RuntimeException failure) {
                                    return CompletableFuture.completedFuture(false);
                                }
                                return setState(mailId, "SEND_MARKED", "AVAILABLE", token)
                                        .thenCompose(committed -> onMain(() -> {
                                            if (committed) {
                                                if (sender.isOnline()) sender.sendMessage(net.kyori.adventure.text.Component.text(
                                                        "Correo con adjunto enviado a " + recipient.name() + ".", net.kyori.adventure.text.format.NamedTextColor.GREEN));
                                                Player online = Bukkit.getPlayer(recipient.uuid());
                                                if (online != null) online.sendMessage(net.kyori.adventure.text.Component.text(
                                                        "Tienes un nuevo correo con adjunto. Usa /mail inbox.", net.kyori.adventure.text.format.NamedTextColor.GOLD));
                                                Bukkit.getPluginManager().callEvent(new ChatMailReceivedEvent(
                                                        senderId, senderName, recipient.uuid(), recipient.name(), safeSubject, true));
                                            }
                                            return CompletableFuture.completedFuture(committed);
                                        }));
                            });
                });
            });
        });
    }

    public CompletableFuture<Boolean> claim(Player recipient, long mailId) {
        if (!Bukkit.isPrimaryThread()) return CompletableFuture.failedFuture(
                new IllegalStateException("Mail attachment claims must start on the server thread."));
        if (recipient == null || !recipient.isOnline() || mailId <= 0) return CompletableFuture.completedFuture(false);
        if (recipient.getInventory().firstEmpty() < 0) return CompletableFuture.completedFuture(false);
        UUID owner = recipient.getUniqueId();
        String token = UUID.randomUUID().toString();
        return plugin.database().transaction(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT a.item_data,a.item_amount FROM " + TABLE + " a JOIN " + MAIL + " m ON m.id=a.mail_id "
                            + "WHERE a.mail_id=? AND m.recipient_uuid=? AND m.deleted_by_recipient=0 AND a.state='AVAILABLE'")) {
                query.setLong(1, mailId);
                query.setString(2, owner.toString());
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) return null;
                    byte[] data = row.getBytes(1);
                    int amount = row.getInt(2);
                    if (data == null || data.length == 0 || data.length > MAX_ATTACHMENT_BYTES
                            || amount < 1 || amount > 127) throw new SQLException("Stored mail attachment is corrupt.");
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE " + TABLE + " SET state='CLAIM_PREPARED',claim_operation_id=? "
                                    + "WHERE mail_id=? AND state='AVAILABLE'")) {
                        update.setString(1, token);
                        update.setLong(2, mailId);
                        if (update.executeUpdate() != 1) return null;
                    }
                    return new Attachment(mailId, null, owner, "CLAIM_PREPARED", token, data, amount);
                }
            }
        }).thenCompose(attachment -> {
            if (attachment == null) return CompletableFuture.completedFuture(false);
            return onMain(() -> {
                if (!recipient.isOnline()) return setState(mailId, "CLAIM_PREPARED", "AVAILABLE", null)
                        .thenApply(changed -> false);
                if (recipient.getInventory().firstEmpty() < 0) return setState(mailId, "CLAIM_PREPARED", "AVAILABLE", null)
                        .thenApply(changed -> false);
                try {
                    ItemStack item = ItemStack.deserializeBytes(attachment.payload());
                    if (item == null || item.getType().isAir()) throw new IllegalArgumentException("Invalid serialized mail item.");
                    item.setAmount(attachment.amount());
                    ItemStack tagged = mark(item, token);
                    int slot = recipient.getInventory().firstEmpty();
                    recipient.getInventory().setItem(slot, tagged);
                    recipient.saveData();
                } catch (RuntimeException failure) {
                    removeToken(recipient, token);
                    try {
                        recipient.saveData();
                    } catch (RuntimeException rollbackFailure) {
                        return CompletableFuture.completedFuture(false);
                    }
                    return setState(mailId, "CLAIM_PREPARED", "AVAILABLE", null)
                            .thenApply(changed -> false);
                }
                return setState(mailId, "CLAIM_PREPARED", "CLAIM_ADDED", token)
                        .thenCompose(changed -> {
                            if (!changed) return CompletableFuture.completedFuture(false);
                            return setState(mailId, "CLAIM_ADDED", "CLAIMED", token)
                                    .thenCompose(claimed -> {
                                        if (!claimed) return CompletableFuture.completedFuture(false);
                                        return onMain(() -> {
                                            removeToken(recipient, token);
                                            try {
                                                recipient.saveData();
                                            } catch (RuntimeException failure) {
                                                return CompletableFuture.completedFuture(false);
                                            }
                                            return clearClaimToken(mailId).thenApply(cleared -> {
                                                if (cleared && recipient.isOnline()) recipient.sendMessage(
                                                        net.kyori.adventure.text.Component.text("Adjunto reclamado correctamente.",
                                                                net.kyori.adventure.text.format.NamedTextColor.GREEN));
                                                return cleared;
                                            });
                                        });
                                    });
                        });
            });
        });
    }

    public void recover(Player player) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread() || !busy.add(player.getUniqueId())) return;
        UUID id = player.getUniqueId();
        plugin.database().supply(connection -> {
            List<Attachment> pending = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT a.mail_id,m.sender_uuid,m.recipient_uuid,a.state,a.claim_operation_id,a.item_data,a.item_amount "
                            + "FROM " + TABLE + " a JOIN " + MAIL + " m ON m.id=a.mail_id "
                            + "WHERE (m.sender_uuid=? AND a.state IN ('SEND_PREPARED','SEND_MARKED')) "
                            + "OR (m.recipient_uuid=? AND (a.state IN ('CLAIM_PREPARED','CLAIM_ADDED') "
                            + "OR (a.state='CLAIMED' AND a.claim_operation_id IS NOT NULL))) "
                            + "ORDER BY a.imported_at,a.mail_id")) {
                query.setString(1, id.toString());
                query.setString(2, id.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) pending.add(new Attachment(rows.getLong(1), UUID.fromString(rows.getString(2)),
                            UUID.fromString(rows.getString(3)), rows.getString(4), rows.getString(5),
                            rows.getBytes(6), rows.getInt(7)));
                }
            }
            return pending;
        }).whenComplete((pending, failure) -> plugin.runSync(() -> {
            if (failure != null || pending == null || !player.isOnline()) {
                busy.remove(id);
                return;
            }
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (Attachment item : pending) chain = chain.thenCompose(ignored ->
                    recoverOne(player, item).exceptionally(problem -> {
                        plugin.getLogger().log(Level.SEVERE, "SourceMail attachment recovery remains pending for mail #" + item.mailId(), problem);
                        return null;
                    }));
            chain.whenComplete((ignored, problem) -> plugin.runSync(() -> busy.remove(id)));
        }));
    }

    private CompletableFuture<Void> recoverOne(Player player, Attachment a) {
        String token = a.token();
        if (token == null || token.isBlank()) return CompletableFuture.failedFuture(
                new SQLException("Mail attachment recovery record has no transaction token."));
        return onMain(() -> {
            boolean marker = containsToken(player, token);
            return switch (a.state()) {
            case "SEND_PREPARED" -> {
                if (marker) removeToken(player, token);
                try { player.saveData(); } catch (RuntimeException ex) { yield CompletableFuture.failedFuture(ex); }
                yield deletePrepared(a.mailId());
            }
            case "SEND_MARKED" -> {
                if (marker) {
                    removeToken(player, token);
                    try { player.saveData(); } catch (RuntimeException ex) { yield CompletableFuture.failedFuture(ex); }
                    yield deletePrepared(a.mailId());
                }
                yield setState(a.mailId(), "SEND_MARKED", "AVAILABLE", token).thenApply(changed -> null);
            }
            case "CLAIM_PREPARED", "CLAIM_ADDED" -> {
                if (marker) {
                    yield setState(a.mailId(), a.state(), "CLAIMED", token).thenCompose(changed ->
                            onMain(() -> {
                                removeToken(player, token);
                                try { player.saveData(); }
                                catch (RuntimeException ex) { return CompletableFuture.failedFuture(ex); }
                                return clearClaimToken(a.mailId()).thenApply(cleared -> null);
                            }));
                }
                yield setState(a.mailId(), a.state(), "AVAILABLE", null).thenApply(changed -> null);
            }
            case "CLAIMED" -> {
                if (marker) {
                    removeToken(player, token);
                    try { player.saveData(); }
                    catch (RuntimeException ex) { yield CompletableFuture.failedFuture(ex); }
                }
                yield clearClaimToken(a.mailId()).thenApply(changed -> null);
            }
            default -> CompletableFuture.completedFuture(null);
            };
        });
    }

    private CompletableFuture<Boolean> clearClaimToken(long mailId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + TABLE + " SET claim_operation_id=NULL WHERE mail_id=? AND state='CLAIMED'")) {
                update.setLong(1, mailId);
                return update.executeUpdate() == 1;
            }
        });
    }

    private <T> CompletableFuture<T> onMain(Supplier<CompletableFuture<T>> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        plugin.runSync(() -> {
            try {
                operation.get().whenComplete((value, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                    else result.complete(value);
                });
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private CompletableFuture<Boolean> setState(long mailId, String expected, String next, String token) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + TABLE + " SET state=?,claim_operation_id=?,claimed_at=? "
                            + "WHERE mail_id=? AND state=?")) {
                update.setString(1, next);
                update.setString(2, token);
                if ("CLAIMED".equals(next)) update.setLong(3, System.currentTimeMillis());
                else update.setNull(3, java.sql.Types.BIGINT);
                update.setLong(4, mailId);
                update.setString(5, expected);
                return update.executeUpdate() == 1;
            }
        });
    }

    private CompletableFuture<Void> deletePrepared(long mailId) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement deleteAttachment = connection.prepareStatement(
                    "DELETE FROM " + TABLE + " WHERE mail_id=? AND state IN ('SEND_PREPARED','SEND_MARKED')")) {
                deleteAttachment.setLong(1, mailId);
                if (deleteAttachment.executeUpdate() != 1) return null;
            }
            try (PreparedStatement deleteMail = connection.prepareStatement(
                    "DELETE FROM " + MAIL + " WHERE id=?")) {
                deleteMail.setLong(1, mailId);
                deleteMail.executeUpdate();
            }
            return null;
        });
    }

    private boolean ignored(Connection connection, UUID recipient, UUID sender) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
            query.setString(1, recipient.toString());
            query.setString(2, sender.toString());
            try (ResultSet row = query.executeQuery()) { return row.next(); }
        }
    }

    private static long count(Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                Object value = args[i];
                if (value instanceof String string) query.setString(i + 1, string);
                else if (value instanceof Long number) query.setLong(i + 1, number);
                else if (value instanceof Integer number) query.setInt(i + 1, number);
                else query.setObject(i + 1, value);
            }
            try (ResultSet row = query.executeQuery()) { return row.next() ? row.getLong(1) : 0L; }
        }
    }

    private ItemStack mark(ItemStack source, String token) {
        ItemStack item = source.clone();
        var meta = item.getItemMeta();
        if (meta == null) throw new IllegalArgumentException("Mail attachment cannot hold a transaction marker.");
        meta.getPersistentDataContainer().set(markerKey, PersistentDataType.STRING, token);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isMarked(ItemStack item) {
        return markerToken(item) != null;
    }

    private String markerToken(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(markerKey, PersistentDataType.STRING);
    }

    private boolean isToken(ItemStack item, String token) { return token.equals(markerToken(item)); }

    private boolean containsToken(Player player, String token) {
        for (ItemStack item : player.getInventory().getContents()) if (isToken(item, token)) return true;
        return isToken(player.getInventory().getItemInOffHand(), token);
    }

    private void removeToken(Player player, String token) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot=0; slot<contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!isToken(item, token)) continue;
            var meta = item.getItemMeta();
            meta.getPersistentDataContainer().remove(markerKey);
            item.setItemMeta(meta);
            player.getInventory().setItem(slot, item);
        }
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (isToken(offhand, token)) {
            var meta = offhand.getItemMeta();
            meta.getPersistentDataContainer().remove(markerKey);
            offhand.setItemMeta(meta);
            player.getInventory().setItemInOffHand(offhand);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        int hotbar = event.getHotbarButton();
        boolean hotbarItem = hotbar >= 0 && hotbar < event.getWhoClicked().getInventory().getSize()
                && isMarked(event.getWhoClicked().getInventory().getItem(hotbar));
        if (isMarked(event.getCurrentItem()) || isMarked(event.getCursor()) || hotbarItem) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (isMarked(event.getOldCursor())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryMove(InventoryMoveItemEvent event) {
        if (isMarked(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryPickup(InventoryPickupItemEvent event) {
        if (isMarked(event.getItem().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityPickup(EntityPickupItemEvent event) {
        if (isMarked(event.getItem().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (isMarked(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (isMarked(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(PlayerItemDamageEvent event) {
        if (isMarked(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (isMarked(event.getMainHandItem()) || isMarked(event.getOffHandItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (isMarked(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        event.getDrops().removeIf(this::isMarked);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> recover(event.getPlayer()));
    }

    private static String clean(String raw, int max) {
        if (raw == null) return "";
        String clean = raw.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
