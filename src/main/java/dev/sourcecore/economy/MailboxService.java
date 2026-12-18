package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.api.SourceCoreApi.ItemDeliveryService;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Durable mailbox delivery. Inventory stacks are tagged and saved before a database claim is acknowledged;
 * interrupted claims are reconciled against those tags before any pending item can be delivered again.
 */
public final class MailboxService implements Listener, ItemDeliveryService {
    private static final int MAX_ROWS_PER_PASS = 200;
    private static final int MAX_ITEM_BYTES = 1_048_576;
    private final SourceCorePlugin plugin;
    private final NamespacedKey deliveryKey;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    private final Set<UUID> locked = ConcurrentHashMap.newKeySet();
    private final Set<UUID> quarantined = ConcurrentHashMap.newKeySet();

    public MailboxService(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.deliveryKey = new NamespacedKey(plugin, "mailbox-delivery");
    }

    @Override
    public boolean isAvailable() {
        return plugin.isEnabled();
    }

    @Override
    public CompletableFuture<Void> enqueue(UUID owner, ItemStack template, int amount, String source, String operationId) {
        return add(owner, template, amount, source, operationId);
    }

    public CompletableFuture<Void> add(UUID owner, ItemStack template, int amount, String source, String operationId) {
        if (owner == null || template == null || template.getType().isAir() || amount <= 0
                || source == null || source.isBlank() || source.length() > 128
                || operationId == null || operationId.isBlank() || operationId.length() > 128) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid mailbox delivery."));
        }
        String itemData;
        try {
            itemData = encode(template);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
        return plugin.database().transaction(connection -> {
            addWithin(connection, owner, itemData, amount, source, operationId);
            return null;
        }).thenRun(() -> plugin.runSync(() -> {
            Player player = Bukkit.getPlayer(owner);
            if (player != null) deliver(player);
        }));
    }

    static void addWithin(Connection connection, UUID owner, String itemData, int amount,
                          String source, String operationId) throws SQLException {
        if (amount <= 0) return;
        if (owner == null || itemData == null || itemData.isBlank() || itemData.length() > 8_388_608
                || source == null || source.length() > 128 || operationId == null
                || operationId.isBlank() || operationId.length() > 128) {
            throw new IllegalArgumentException("Invalid mailbox delivery payload.");
        }
        String hash = sha256(itemData);
        try (PreparedStatement prior = connection.prepareStatement(
                "SELECT owner,payload_hash,amount,source FROM sourcecore_economy_mailbox_receipts WHERE operation_id=?")) {
            prior.setString(1, operationId);
            try (ResultSet rows = prior.executeQuery()) {
                if (rows.next()) {
                    boolean same = owner.toString().equals(rows.getString(1))
                            && hash.equals(rows.getString(2))
                            && amount == rows.getInt(3)
                            && source.equals(rows.getString(4));
                    if (!same) throw new SQLException("Mailbox idempotency key conflicts with a different delivery.");
                    return;
                }
            }
        }
        try (PreparedStatement receipt = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_mailbox_receipts(operation_id,owner,payload_hash,amount,source,created)"
                        + " VALUES(?,?,?,?,?,?)")) {
            receipt.setString(1, operationId);
            receipt.setString(2, owner.toString());
            receipt.setString(3, hash);
            receipt.setInt(4, amount);
            receipt.setString(5, source);
            receipt.setLong(6, System.currentTimeMillis());
            receipt.executeUpdate();
        }
        try (PreparedStatement pending = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_pending_items"
                        + "(owner,item_data,amount,source,ts,delivery_key,claim_token,claim_amount,claim_baseline,claimed_at)"
                        + " VALUES(?,?,?,?,?,?,NULL,0,0,0)")) {
            pending.setString(1, owner.toString());
            pending.setString(2, itemData);
            pending.setInt(3, amount);
            pending.setString(4, source);
            pending.setLong(5, System.currentTimeMillis());
            pending.setString(6, operationId);
            pending.executeUpdate();
        }
    }

    @Override
    public CompletableFuture<Integer> pendingCount(UUID owner) {
        return plugin.database().supply(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COALESCE(SUM(amount),0) FROM sourcecore_economy_pending_items "
                            + "WHERE owner=? AND amount>0")) {
                statement.setString(1, owner.toString());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getInt(1) : 0;
                }
            }
        });
    }

    public void deliver(Player player) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()) return;
        UUID owner = player.getUniqueId();
        if (quarantined.contains(owner) || !busy.add(owner)) return;
        locked.add(owner);
        reconcile(player, 0);
    }

    private void reconcile(Player player, int attempt) {
        UUID owner = player.getUniqueId();
        Map<String, Integer> tokens = countTokens(player);
        plugin.database().supply(connection -> {
            List<Claim> claims = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id,claim_token,claim_amount,claim_baseline,amount FROM sourcecore_economy_pending_items "
                            + "WHERE owner=? AND claim_token IS NOT NULL ORDER BY id")) {
                statement.setString(1, owner.toString());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) claims.add(new Claim(rows.getLong(1), rows.getString(2),
                            rows.getInt(3), rows.getInt(4), rows.getInt(5)));
                }
            }
            return claims;
        }).thenCompose(claims -> plugin.database().transaction(connection -> {
            Set<String> unresolved = new HashSet<>();
            Set<String> known = new HashSet<>();
            for (Claim claim : claims) {
                known.add(claim.token());
                int present = tokens.getOrDefault(claim.token(), 0);
                int delivered = present - claim.baseline();
                if (delivered < 0 || delivered > Math.min(claim.claimAmount(), claim.amount())) {
                    unresolved.add(claim.token());
                    continue;
                }
                boolean ok = delivered > 0
                        ? acknowledge(connection, claim.id(), owner, claim.token(), delivered)
                        : release(connection, claim.id(), owner, claim.token());
                if (!ok) unresolved.add(claim.token());
            }
            return new ReconcileResult(unresolved, known);
        })).whenComplete((result, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) {
                busy.remove(owner);
                locked.remove(owner);
                return;
            }
            if (failure != null || result == null) {
                retry(player, attempt + 1, failure);
                return;
            }
            Set<String> strip = new HashSet<>(tokens.keySet());
            strip.removeAll(result.unresolved());
            stripTokens(player, strip);
            if (!result.unresolved().isEmpty()) {
                quarantined.add(owner);
                busy.remove(owner);
                locked.remove(owner);
                plugin.getLogger().severe("Mailbox claims quarantined for manual recovery; no items were reissued. owner="
                        + owner + " claims=" + result.unresolved());
                return;
            }
            quarantined.remove(owner);
            loadPending(player, 0, 0);
        }));
    }

    private void loadPending(Player player, int delivered, int attempt) {
        UUID owner = player.getUniqueId();
        plugin.database().supply(connection -> {
            List<Row> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id,item_data,amount,source FROM sourcecore_economy_pending_items "
                            + "WHERE owner=? AND claim_token IS NULL AND amount>0 ORDER BY id LIMIT ?")) {
                statement.setString(1, owner.toString());
                statement.setInt(2, MAX_ROWS_PER_PASS);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) rows.add(new Row(result.getLong(1), result.getString(2),
                            result.getInt(3), result.getString(4)));
                }
            }
            return rows;
        }).whenComplete((rows, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) {
                busy.remove(owner);
                locked.remove(owner);
                return;
            }
            if (failure != null || rows == null) {
                retryLoad(player, delivered, attempt + 1, failure);
                return;
            }
            if (rows.isEmpty()) {
                finish(player, delivered);
                return;
            }
            deliverRow(player, rows, 0, delivered);
        }));
    }

    private void deliverRow(Player player, List<Row> rows, int index, int deliveredTotal) {
        UUID owner = player.getUniqueId();
        if (!player.isOnline()) {
            busy.remove(owner);
            locked.remove(owner);
            return;
        }
        if (index >= rows.size()) {
            if (rows.size() >= MAX_ROWS_PER_PASS) loadPending(player, deliveredTotal, 0);
            else finish(player, deliveredTotal);
            return;
        }
        Row row = rows.get(index);
        ItemStack template = decode(row.itemData());
        if (template == null) {
            plugin.getLogger().severe("Mailbox item cannot be decoded; retaining row " + row.id() + " for manual recovery.");
            deliverRow(player, rows, index + 1, deliveredTotal);
            return;
        }
        int fit = space(player, template);
        if (fit <= 0) {
            finish(player, deliveredTotal);
            plugin.messenger().send(player, "mailbox.full");
            return;
        }
        int take = Math.min(fit, row.amount());
        String token = UUID.randomUUID().toString();
        int baseline;
        try {
            baseline = tagExisting(player, template, token);
            if (!savePlayer(player, "mailbox claim baseline")) {
                stripTokens(player, Set.of(token));
                finish(player, deliveredTotal);
                return;
            }
        } catch (RuntimeException | LinkageError error) {
            stripTokens(player, Set.of(token));
            savePlayer(player, "mailbox claim preparation rollback");
            plugin.getLogger().warning("Could not prepare mailbox inventory claim: " + error.getMessage());
            finish(player, deliveredTotal);
            return;
        }
        plugin.database().transaction(connection -> claim(connection, row.id(), owner, token, take, baseline))
                .whenComplete((claimed, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline()) {
                        busy.remove(owner);
                        locked.remove(owner);
                        return;
                    }
                    if (failure != null || !Boolean.TRUE.equals(claimed)) {
                        stripTokens(player, Set.of(token));
                        savePlayer(player, "mailbox claim rollback");
                        retry(player, 1, failure);
                        return;
                    }
                    int inserted;
                    try {
                        inserted = give(player, withToken(template, token), take);
                    } catch (RuntimeException | LinkageError error) {
                        plugin.getLogger().warning("Mailbox insertion failed; reconciling tagged inventory: " + error.getMessage());
                        retry(player, 1, error);
                        return;
                    }
                    int tagged = countToken(player, token) - baseline;
                    if (tagged < 0 || tagged > take || inserted != tagged) {
                        quarantineAfterSave(player, row, token, "inventory insertion count was ambiguous", 0);
                        return;
                    }
                    if (!savePlayer(player, "mailbox item delivery")) {
                        retryPersist(player, row, token, tagged, rows, index, deliveredTotal, 0);
                        return;
                    }
                    if (tagged == 0) {
                        plugin.database().transaction(connection -> release(connection, row.id(), owner, token))
                                .whenComplete((released, releaseFailure) -> plugin.runSync(() -> {
                                    if (Boolean.TRUE.equals(released) && releaseFailure == null) {
                                        stripTokens(player, Set.of(token));
                                        savePlayer(player, "mailbox empty claim cleanup");
                                        finish(player, deliveredTotal);
                                        plugin.messenger().send(player, "mailbox.full");
                                    } else retry(player, 1, releaseFailure);
                                }));
                        return;
                    }
                    acknowledgeDelivery(player, row, token, tagged, rows, index, deliveredTotal, 0);
                }));
    }

    private void quarantineAfterSave(Player player, Row row, String token, String reason, int attempt) {
        UUID owner = player.getUniqueId();
        if (!player.isOnline()) {
            busy.remove(owner);
            locked.remove(owner);
            return;
        }
        if (savePlayer(player, "mailbox ambiguous delivery quarantine")) {
            quarantined.add(owner);
            busy.remove(owner);
            locked.remove(owner);
            plugin.getLogger().severe("Mailbox delivery quarantined for manual reconciliation. owner="
                    + owner + " row=" + row.id() + " token=" + token + " reason=" + reason);
            return;
        }
        scheduleLater(() -> quarantineAfterSave(player, row, token, reason, attempt + 1), 20L);
    }

    private void retryPersist(Player player, Row row, String token, int amount,
                              List<Row> rows, int index, int deliveredTotal, int attempt) {
        if (!player.isOnline()) {
            busy.remove(player.getUniqueId());
            locked.remove(player.getUniqueId());
            return;
        }
        if (savePlayer(player, "mailbox item delivery retry")) {
            if (amount > 0) acknowledgeDelivery(player, row, token, amount, rows, index, deliveredTotal, 0);
            else plugin.database().transaction(connection -> release(connection, row.id(),
                    player.getUniqueId(), token)).whenComplete((released, failure) -> plugin.runSync(() -> {
                if (Boolean.TRUE.equals(released) && failure == null) {
                    stripTokens(player, Set.of(token));
                    savePlayer(player, "mailbox empty claim cleanup");
                    finish(player, deliveredTotal);
                } else retry(player, attempt + 1, failure);
            }));
            return;
        }
        if (attempt % 30 == 0) plugin.getLogger().warning("Mailbox delivery save is retrying; inventory remains locked. owner="
                + player.getUniqueId() + " row=" + row.id());
        scheduleLater(() -> retryPersist(player, row, token, amount, rows, index, deliveredTotal, attempt + 1), 20L);
    }

    private void acknowledgeDelivery(Player player, Row row, String token, int amount,
                                      List<Row> rows, int index, int deliveredTotal, int attempt) {
        UUID owner = player.getUniqueId();
        if (!savePlayer(player, "mailbox delivery acknowledgement")) {
            retryAck(player, row, token, amount, rows, index, deliveredTotal, attempt + 1);
            return;
        }
        plugin.database().transaction(connection -> acknowledge(connection, row.id(), owner, token, amount))
                .whenComplete((acknowledged, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline()) {
                        busy.remove(owner);
                        locked.remove(owner);
                        return;
                    }
                    if (failure != null || !Boolean.TRUE.equals(acknowledged)) {
                        retryAck(player, row, token, amount, rows, index, deliveredTotal, attempt + 1);
                        return;
                    }
                    stripTokens(player, Set.of(token));
                    if (!savePlayer(player, "mailbox marker cleanup")) {
                        retry(player, 1, null);
                        return;
                    }
                    int total = deliveredTotal + amount;
                    if (amount < row.amount()) {
                        finish(player, total);
                        plugin.messenger().send(player, "mailbox.full");
                    } else deliverRow(player, rows, index + 1, total);
                }));
    }

    private void retryAck(Player player, Row row, String token, int amount,
                          List<Row> rows, int index, int deliveredTotal, int attempt) {
        if (!player.isOnline()) {
            busy.remove(player.getUniqueId());
            locked.remove(player.getUniqueId());
            return;
        }
        if (attempt % 30 == 1) plugin.getLogger().warning("Mailbox acknowledgement is retrying; inventory remains locked. owner="
                + player.getUniqueId() + " row=" + row.id());
        scheduleLater(() -> acknowledgeDelivery(player, row, token, amount, rows, index, deliveredTotal, attempt), 20L);
    }

    private void retry(Player player, int attempt, Throwable failure) {
        if (failure != null && attempt % 30 == 1) {
            plugin.getLogger().warning("Mailbox recovery is waiting for storage; inventory remains protected. owner="
                    + player.getUniqueId() + " error=" + failure.getMessage());
        }
        scheduleLater(() -> reconcile(player, attempt), 20L);
    }

    private void retryLoad(Player player, int delivered, int attempt, Throwable failure) {
        if (failure != null && attempt % 30 == 1) plugin.getLogger().warning(
                "Mailbox pending-item query failed; rows remain untouched. owner=" + player.getUniqueId());
        scheduleLater(() -> loadPending(player, delivered, attempt), 20L);
    }


    private void scheduleLater(Runnable action, long ticks) {
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTaskLater(plugin, action, Math.max(1L, ticks));
        } catch (IllegalPluginAccessException ignored) {
            // A storage callback may finish while SourceCore is shutting down.
        }
    }

    private void finish(Player player, int delivered) {
        UUID owner = player.getUniqueId();
        busy.remove(owner);
        locked.remove(owner);
        if (delivered > 0 && player.isOnline()) plugin.messenger().send(player, "mailbox.delivered",
                Messenger.p("amount", delivered));
    }

    private boolean savePlayer(Player player, String context) {
        try {
            player.saveData();
            return true;
        } catch (RuntimeException | LinkageError error) {
            plugin.getLogger().warning("Could not save player inventory during " + context + ": " + error.getMessage());
            return false;
        }
    }

    private int tagExisting(Player player, ItemStack template, String token) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        int baseline = 0;
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (empty(item) || !item.isSimilar(template)) continue;
            ItemMeta meta = item.getItemMeta();
            if (meta == null) throw new IllegalStateException("Item metadata unavailable.");
            meta.getPersistentDataContainer().set(deliveryKey, PersistentDataType.STRING, token);
            if (!item.setItemMeta(meta)) throw new IllegalStateException("Could not tag existing inventory stack.");
            baseline = Math.addExact(baseline, item.getAmount());
            contents[i] = item;
        }
        player.getInventory().setStorageContents(contents);
        return baseline;
    }

    private ItemStack withToken(ItemStack template, String token) {
        ItemStack item = template.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta == null) throw new IllegalStateException("Item metadata unavailable.");
        meta.getPersistentDataContainer().set(deliveryKey, PersistentDataType.STRING, token);
        if (!item.setItemMeta(meta)) throw new IllegalStateException("Could not tag delivered item.");
        return item;
    }

    private Map<String, Integer> countTokens(Player player) {
        Map<String, Integer> result = new HashMap<>();
        for (ItemStack item : player.getInventory().getStorageContents()) {
            String token = token(item);
            if (token != null) result.merge(token, item.getAmount(), Integer::sum);
        }
        return result;
    }

    private int countToken(Player player, String expected) {
        int count = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (expected.equals(token(item))) count += item.getAmount();
        }
        return count;
    }

    private String token(ItemStack item) {
        if (empty(item) || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(deliveryKey, PersistentDataType.STRING);
    }

    private void stripTokens(Player player, Set<String> tokens) {
        if (tokens.isEmpty()) return;
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (empty(item) || !tokens.contains(token(item))) continue;
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().remove(deliveryKey);
            item.setItemMeta(meta);
            contents[i] = item;
        }
        player.getInventory().setStorageContents(contents);
    }

    private static int space(Player player, ItemStack template) {
        int max = Math.max(1, template.getMaxStackSize());
        int available = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (empty(item)) available += max;
            else if (item.isSimilar(template)) available += Math.max(0, max - item.getAmount());
        }
        return available;
    }

    private static int give(Player player, ItemStack template, int amount) {
        int left = amount;
        int max = Math.max(1, template.getMaxStackSize());
        while (left > 0) {
            int requested = Math.min(max, left);
            ItemStack stack = template.clone();
            stack.setAmount(requested);
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(stack);
            int remaining = leftovers.values().stream().mapToInt(ItemStack::getAmount).sum();
            int inserted = requested - Math.min(requested, remaining);
            left -= inserted;
            if (inserted == 0) break;
        }
        return amount - left;
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    static String encode(ItemStack template) {
        try {
            ItemStack item = template.clone();
            item.setAmount(1);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (BukkitObjectOutputStream out = new BukkitObjectOutputStream(bytes)) {
                out.writeObject(item);
            }
            if (bytes.size() <= 0 || bytes.size() > MAX_ITEM_BYTES) {
                throw new IllegalArgumentException("Serialized item exceeds one MiB.");
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception failure) {
            throw new IllegalArgumentException("Could not serialize mailbox item.", failure);
        }
    }

    static ItemStack decode(String data) {
        if (data == null || data.isBlank() || data.length() > (MAX_ITEM_BYTES * 4L / 3L) + 8L) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(data);
            if (bytes.length > MAX_ITEM_BYTES) return null;
            try (BukkitObjectInputStream in = new BukkitObjectInputStream(new ByteArrayInputStream(bytes))) {
                Object value = in.readObject();
                return value instanceof ItemStack item ? item : null;
            }
        } catch (Exception failure) {
            return null;
        }
    }

    static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte item : hash) result.append(String.format("%02x", item));
            return result.toString();
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 unavailable.", impossible);
        }
    }

    private static boolean claim(Connection connection, long rowId, UUID owner, String token,
                                 int amount, int baseline) throws SQLException {
        if (amount <= 0 || baseline < 0) return false;
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE sourcecore_economy_pending_items SET claim_token=?,claim_amount=?,claim_baseline=?,claimed_at=? "
                        + "WHERE id=? AND owner=? AND claim_token IS NULL AND amount>=?")) {
            statement.setString(1, token);
            statement.setInt(2, amount);
            statement.setInt(3, baseline);
            statement.setLong(4, System.currentTimeMillis());
            statement.setLong(5, rowId);
            statement.setString(6, owner.toString());
            statement.setInt(7, amount);
            return statement.executeUpdate() == 1;
        }
    }

    private static boolean acknowledge(Connection connection, long rowId, UUID owner,
                                       String token, int delivered) throws SQLException {
        if (delivered <= 0) return release(connection, rowId, owner, token);
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE sourcecore_economy_pending_items SET amount=amount-?,claim_token=NULL,"
                        + "claim_amount=0,claim_baseline=0,claimed_at=0 "
                        + "WHERE id=? AND owner=? AND claim_token=? AND claim_amount>=? AND amount>=?")) {
            statement.setInt(1, delivered);
            statement.setLong(2, rowId);
            statement.setString(3, owner.toString());
            statement.setString(4, token);
            statement.setInt(5, delivered);
            statement.setInt(6, delivered);
            if (statement.executeUpdate() == 0) return false;
        }
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM sourcecore_economy_pending_items WHERE id=? AND amount<=0")) {
            delete.setLong(1, rowId);
            delete.executeUpdate();
        }
        return true;
    }

    private static boolean release(Connection connection, long rowId, UUID owner, String token) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE sourcecore_economy_pending_items SET claim_token=NULL,claim_amount=0,"
                        + "claim_baseline=0,claimed_at=0 WHERE id=? AND owner=? AND claim_token=?")) {
            statement.setLong(1, rowId);
            statement.setString(2, owner.toString());
            statement.setString(3, token);
            return statement.executeUpdate() == 1;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        scheduleLater(() -> deliver(event.getPlayer()), 1L);
    }

    /** Clears a quarantined claim after an administrator has reconciled the inventory/database state. */
    public void retryRecovery(UUID owner) {
        if (owner == null) return;
        quarantined.remove(owner);
        Player player = Bukkit.getPlayer(owner);
        if (player != null) deliver(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && locked.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && locked.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        Entity entity = event.getEntity();
        if (entity instanceof Player player && locked.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        if (!locked.contains(event.getEntity().getUniqueId())) return;
        event.setKeepInventory(true);
        event.getDrops().clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID owner = event.getPlayer().getUniqueId();
        busy.remove(owner);
        locked.remove(owner);
    }

    private record Row(long id, String itemData, int amount, String source) {
    }

    private record Claim(long id, String token, int claimAmount, int baseline, int amount) {
    }

    private record ReconcileResult(Set<String> unresolved, Set<String> known) {
    }
}
