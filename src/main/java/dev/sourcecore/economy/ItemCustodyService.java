package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Inventory item custody journal shared by Bazaar, trade, auctions and player-shop listings.
 * A tagged reservation is saved before removal. The consuming domain operation and COMMITTED
 * journal row share one SQLite transaction. An interrupted uncommitted reservation is refunded
 * through the durable mailbox before its marker is cleared.
 */
public final class ItemCustodyService implements Listener {
    private static final int JOURNAL_VERSION = 1;
    private static final int MAX_ITEM_BYTES = 1_048_576;
    private static final String TABLE = "sourcecore_economy_item_operations";

    private record Journal(ItemOperation operation, boolean baselineSaved) { }

    private final SourceCorePlugin plugin;
    private final NamespacedKey markerKey;
    private final Set<UUID> locked = ConcurrentHashMap.newKeySet();
    private final Set<UUID> recovering = ConcurrentHashMap.newKeySet();

    public ItemCustodyService(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        markerKey = new NamespacedKey(plugin, "item-operation");
    }

    /** Main-thread only. The returned operation must be committed in the caller's DB transaction or refunded. */
    public ItemOperation prepareRemoval(Player player, ItemStack template, int amount, String source) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Item reservations must start on the server thread.");
        if (player == null || !player.isOnline() || template == null || template.getType().isAir()
                || amount <= 0 || source == null || source.isBlank() || source.length() > 128) {
            throw new IllegalArgumentException("Invalid inventory item reservation.");
        }
        UUID owner = player.getUniqueId();
        if (locked.contains(owner) || recovering.contains(owner)) {
            throw new IllegalStateException("Inventory is busy with another durable item operation.");
        }
        ItemStack canonical = template.clone();
        canonical.setAmount(1);
        String itemData = encode(canonical);
        int baseline = countSimilar(player, canonical);
        if (baseline < amount) throw new IllegalArgumentException("Not enough matching items in the inventory.");

        String id = UUID.randomUUID().toString();
        ItemOperation operation = new ItemOperation(id, owner, itemData, amount, baseline, source);
        File journal = journalFile(id);
        try {
            writeJournal(journal, new Journal(operation, false));
        } catch (IOException failure) {
            throw new IllegalStateException("Could not persist inventory reservation journal.", failure);
        }
        locked.add(owner);

        try {
            tagSimilar(player, canonical, id);
            if (!savePlayer(player, "item reservation baseline")) {
                stripToken(player, id);
                if (savePlayer(player, "item reservation baseline rollback")) deleteJournal(journal);
                else plugin.getLogger().severe("Item operation baseline rollback is pending: " + id);
                locked.remove(owner);
                throw new IllegalStateException("Could not persist the tagged inventory baseline.");
            }
            writeJournal(journal, new Journal(operation, true));
            int removed = removeTagged(player, id, amount);
            if (removed != amount || !savePlayer(player, "item reservation removal")) {
                // Keep the marker and sidecar intact. Recovery compares the saved tagged amount
                // with the baseline and refunds only the amount that was durably removed.
                throw new IllegalStateException("Could not durably remove the reserved items.");
            }
            return operation;
        } catch (RuntimeException | LinkageError failure) {
            if (locked.contains(owner)) {
                // If the durable baseline exists, retain the journal and lock until join recovery
                // proves whether a partial removal occurred. Never clear an ambiguous token.
                if (!new File(journal.getPath()).isFile()) locked.remove(owner);
            }
            throw failure;
        }
    }

    /**
     * Reserves up to twenty different item stacks for one domain operation while acquiring
     * the owner's inventory lock only once. All per-stack sidecars are durable before any
     * stack is removed, allowing exact recovery of partially completed batch reservations.
     */
    public List<ItemOperation> prepareRemovalBatch(Player player, List<ItemStack> requested, String source) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Item reservations must start on the server thread.");
        if (player == null || !player.isOnline() || requested == null || requested.isEmpty()
                || requested.size() > 20 || source == null || source.isBlank() || source.length() > 128) {
            throw new IllegalArgumentException("Invalid inventory item reservation batch.");
        }
        UUID owner = player.getUniqueId();
        if (locked.contains(owner) || recovering.contains(owner))
            throw new IllegalStateException("Inventory is busy with another durable item operation.");

        List<ItemOperation> operations = new ArrayList<>();
        List<File> journals = new ArrayList<>();
        for (ItemStack requestedItem : requested) {
            if (requestedItem == null || requestedItem.getType().isAir()
                    || requestedItem.getAmount() <= 0 || requestedItem.getAmount() > 127) {
                throw new IllegalArgumentException("Invalid item in inventory reservation batch.");
            }
            ItemStack canonical = requestedItem.clone();
            int amount = canonical.getAmount();
            canonical.setAmount(1);
            int baseline = countSimilar(player, canonical);
            if (baseline < amount) throw new IllegalArgumentException("Not enough matching items in the inventory.");
            ItemOperation operation = new ItemOperation(UUID.randomUUID().toString(), owner,
                    encode(canonical), amount, baseline, source);
            File journal = journalFile(operation.operationId());
            try {
                writeJournal(journal, new Journal(operation, false));
            } catch (IOException failure) {
                for (File created : journals) deleteJournal(created);
                throw new IllegalStateException("Could not persist inventory reservation batch.", failure);
            }
            operations.add(operation);
            journals.add(journal);
        }

        locked.add(owner);
        boolean baselineSaved = false;
        try {
            for (ItemOperation operation : operations) {
                ItemStack template = decode(operation.itemData());
                if (template == null) throw new IllegalStateException("Reserved item could not be decoded.");
                tagSimilar(player, template, operation.operationId());
            }
            if (!savePlayer(player, "item reservation batch baseline"))
                throw new IllegalStateException("Could not persist the tagged inventory baseline.");
            baselineSaved = true;
            for (int i = 0; i < operations.size(); i++)
                writeJournal(journals.get(i), new Journal(operations.get(i), true));
            for (ItemOperation operation : operations) {
                int removed = removeTagged(player, operation.operationId(), operation.amount());
                if (removed != operation.amount())
                    throw new IllegalStateException("Could not remove the full reserved item stack.");
            }
            if (!savePlayer(player, "item reservation batch removal"))
                throw new IllegalStateException("Could not persist the reserved inventory removal.");
            return List.copyOf(operations);
        } catch (RuntimeException | LinkageError failure) {
            if (!baselineSaved) {
                for (ItemOperation operation : operations) stripToken(player, operation.operationId());
                if (savePlayer(player, "item reservation batch rollback")) {
                    for (File journal : journals) deleteJournal(journal);
                    locked.remove(owner);
                } else {
                    plugin.getLogger().severe("Item reservation batch rollback remains journaled for recovery: " + owner);
                }
            }
            // Once the tagged baseline is durable, leave every journal and marker untouched.
            // Join recovery will compare each token count with its saved baseline independently.
            throw failure;
        }
    }

    /** Commits and clears a complete inventory reservation batch. */
    public CompletableFuture<Void> completeBatch(Player player, List<ItemOperation> operations) {
        if (operations == null || operations.isEmpty()) return CompletableFuture.completedFuture(null);
        List<ItemOperation> copy = List.copyOf(operations);
        return onMain(() -> {
            UUID owner = copy.get(0).owner();
            boolean inventoryCleaned = player != null && player.isOnline();
            if (inventoryCleaned) {
                for (ItemOperation operation : copy) {
                    if (!owner.equals(operation.owner())) throw new IllegalArgumentException("Mixed owners in item-operation batch.");
                    stripToken(player, operation.operationId());
                }
                if (!savePlayer(player, "committed item operation batch cleanup"))
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Could not persist committed item operation cleanup; join recovery will retry."));
                locked.remove(owner);
            }
            if (inventoryCleaned) {
                for (ItemOperation operation : copy) deleteJournal(journalFile(operation.operationId()));
            }
            // Keep sidecars while offline. Join recovery sees COMMITTED in SQLite and strips stale markers.
            return CompletableFuture.completedFuture(null);
        });
    }

    /** Refunds an uncommitted batch into the shared mailbox in one durable transaction. */
    public CompletableFuture<Void> refundBatch(List<ItemOperation> operations) {
        if (operations == null || operations.isEmpty()) return CompletableFuture.completedFuture(null);
        List<ItemOperation> copy = List.copyOf(operations);
        UUID owner = copy.get(0).owner();
        for (ItemOperation operation : copy) {
            validateOperation(operation);
            if (!owner.equals(operation.owner())) throw new IllegalArgumentException("Mixed owners in item-operation batch.");
        }
        return plugin.database().transaction(connection -> {
            for (ItemOperation operation : copy) {
                String current = state(connection, operation.operationId());
                if ("COMMITTED".equals(current))
                    throw new SQLException("A committed item operation cannot be refunded.");
                if (!"REFUNDED".equals(current) && !"ABORTED".equals(current)) {
                    MailboxService.addWithin(connection, operation.owner(), operation.itemData(),
                            operation.amount(), operation.source() + "-refund",
                            "item-operation-refund:" + operation.operationId());
                    writeState(connection, operation, "REFUNDED");
                }
            }
            return null;
        }).thenCompose(ignored -> onMain(() -> {
            Player player = Bukkit.getPlayer(owner);
            boolean inventoryCleaned = player != null && player.isOnline();
            if (inventoryCleaned) {
                for (ItemOperation operation : copy) stripToken(player, operation.operationId());
                if (!savePlayer(player, "refunded item operation batch cleanup"))
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Could not save refunded item operation batch cleanup."));
                locked.remove(owner);
            }
            if (inventoryCleaned) {
                for (ItemOperation operation : copy) deleteJournal(journalFile(operation.operationId()));
            }
            // Keep sidecars while offline. Join recovery sees REFUNDED and clears inventory markers.
            return CompletableFuture.completedFuture(null);
        }));
    }

    /** Called inside the same java.sql.Connection transaction as the listing, trade or order mutation. */
    public void commitWithin(Connection connection, ItemOperation operation) throws SQLException {
        validateOperation(operation);
        String hash = sha256(operation.itemData());
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO " + TABLE
                        + "(operation_id,owner,payload_hash,amount,baseline,source,state,created) "
                        + "VALUES(?,?,?,?,?,?,'COMMITTED',?)")) {
            insert.setString(1, operation.operationId());
            insert.setString(2, operation.owner().toString());
            insert.setString(3, hash);
            insert.setInt(4, operation.amount());
            insert.setInt(5, operation.baseline());
            insert.setString(6, operation.source());
            insert.setLong(7, System.currentTimeMillis());
            insert.executeUpdate();
        }
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT owner,payload_hash,amount,baseline,source,state FROM " + TABLE + " WHERE operation_id=?")) {
            query.setString(1, operation.operationId());
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()
                        || !operation.owner().toString().equals(row.getString(1))
                        || !hash.equals(row.getString(2))
                        || operation.amount() != row.getInt(3)
                        || operation.baseline() != row.getInt(4)
                        || !operation.source().equals(row.getString(5))
                        || !"COMMITTED".equals(row.getString(6))) {
                    throw new SQLException("Item operation identity conflicts with an existing journal record.");
                }
            }
        }
    }

    /** Remove the inventory marker only after the domain transaction committed. */
    public CompletableFuture<Void> complete(Player player, ItemOperation operation) {
        return onMain(() -> {
            if (player != null && player.isOnline()) {
                stripToken(player, operation.operationId());
                if (!savePlayer(player, "committed item operation cleanup")) {
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Could not persist committed item operation cleanup; join recovery will retry."));
                }
                locked.remove(operation.owner());
            }
            if (player != null && player.isOnline()) deleteJournal(journalFile(operation.operationId()));
            return CompletableFuture.completedFuture(null);
        });
    }

    /** Idempotently refund a reservation after its consuming domain transaction failed. */
    public CompletableFuture<Void> refund(ItemOperation operation) {
        validateOperation(operation);
        return plugin.database().transaction(connection -> {
            String state = state(connection, operation.operationId());
            if ("COMMITTED".equals(state)) throw new SQLException("A committed item operation cannot be refunded.");
            if ("REFUNDED".equals(state) || "ABORTED".equals(state)) return false;
            MailboxService.addWithin(connection, operation.owner(), operation.itemData(), operation.amount(),
                    operation.source() + "-refund", "item-operation-refund:" + operation.operationId());
            writeState(connection, operation, "REFUNDED");
            return true;
        }).thenCompose(refunded -> onMain(() -> {
            Player player = Bukkit.getPlayer(operation.owner());
            if (player != null && player.isOnline()) {
                stripToken(player, operation.operationId());
                if (!savePlayer(player, "refunded item operation cleanup")) {
                    return CompletableFuture.failedFuture(new IllegalStateException("Could not save the refunded inventory marker cleanup."));
                }
                locked.remove(operation.owner());
            }
            if (player != null && player.isOnline()) deleteJournal(journalFile(operation.operationId()));
            return CompletableFuture.completedFuture(null);
        }));
    }

    /** Reconciles outstanding sidecar journals before the player can manipulate the reserved inventory. */
    public void recover(Player player) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()
                || !recovering.add(player.getUniqueId())) return;
        UUID owner = player.getUniqueId();
        locked.add(owner);
        plugin.database().supply(connection -> readJournals(owner)).thenCompose(journals -> {
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (Journal journal : journals) {
                chain = chain.thenCompose(ignored -> recoverOne(player, journal));
            }
            return chain;
        }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
            recovering.remove(owner);
            if (failure != null) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "Item custody recovery remains pending for " + owner, failure);
                locked.add(owner);
            } else {
                locked.remove(owner);
            }
        }));
    }

    private List<Journal> readJournals(UUID owner) throws SQLException {
        File dir = journalDirectory();
        if (!dir.exists()) return List.of();
        File[] files = dir.listFiles((parent, name) -> name.endsWith(".itemop"));
        if (files == null || files.length == 0) return List.of();
        List<Journal> result = new ArrayList<>();
        for (File file : files) {
            try {
                Journal journal = readJournal(file);
                if (!journal.operation().owner().equals(owner)) continue;
                result.add(journal);
            } catch (IOException | RuntimeException corrupt) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "Corrupt item custody journal retained for manual recovery: " + file.getName(), corrupt);
            }
        }
        return result;
    }

    private CompletableFuture<Void> recoverOne(Player player, Journal journal) {
        ItemOperation operation = journal.operation();
        ItemOperation clean = operation;
        return plugin.database().supply(connection -> state(connection, clean.operationId()))
                .thenCompose(state -> onMain(() -> {
                    if (!player.isOnline()) return CompletableFuture.failedFuture(
                            new IllegalStateException("Player disconnected during item custody recovery."));
                    if ("COMMITTED".equals(state) || "REFUNDED".equals(state) || "ABORTED".equals(state)) {
                        stripToken(player, clean.operationId());
                        if (!savePlayer(player, "terminal item operation recovery")) {
                            return CompletableFuture.failedFuture(new IllegalStateException("Could not save terminal item recovery."));
                        }
                        deleteJournal(journalFile(clean.operationId()));
                        return CompletableFuture.completedFuture(null);
                    }
                    int present = countToken(player, clean.operationId());
                    if (!journal.baselineSaved()) {
                        stripToken(player, clean.operationId());
                        if (!savePlayer(player, "untouched item operation recovery")) {
                            return CompletableFuture.failedFuture(new IllegalStateException("Could not restore untouched item reservation."));
                        }
                        return markAborted(clean).thenRun(() -> deleteJournal(journalFile(clean.operationId())));
                    }
                    if (present < 0 || present > clean.baseline()) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Item custody token count is inconsistent; manual recovery required."));
                    }
                    int removed = Math.max(0, Math.min(clean.amount(), clean.baseline() - present));
                    if (removed == 0) {
                        stripToken(player, clean.operationId());
                        if (!savePlayer(player, "no-debit item operation recovery")) {
                            return CompletableFuture.failedFuture(new IllegalStateException("Could not save inventory recovery."));
                        }
                        return markAborted(clean).thenRun(() -> deleteJournal(journalFile(clean.operationId())));
                    }
                    ItemOperation refund = new ItemOperation(clean.operationId(), clean.owner(), clean.itemData(),
                            removed, clean.baseline(), clean.source());
                    return refund(refund);
                }));
    }

    private CompletableFuture<Void> markAborted(ItemOperation operation) {
        return plugin.database().transaction(connection -> {
            String state = state(connection, operation.operationId());
            if ("COMMITTED".equals(state) || "REFUNDED".equals(state)) return null;
            writeState(connection, operation, "ABORTED");
            return null;
        });
    }

    private static String state(Connection connection, String operationId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT state FROM " + TABLE + " WHERE operation_id=?")) {
            query.setString(1, operationId);
            try (ResultSet row = query.executeQuery()) { return row.next() ? row.getString(1) : null; }
        }
    }

    private static void writeState(Connection connection, ItemOperation operation, String next) throws SQLException {
        String hash = sha256(operation.itemData());
        try (PreparedStatement upsert = connection.prepareStatement(
                "INSERT INTO " + TABLE
                        + "(operation_id,owner,payload_hash,amount,baseline,source,state,created) VALUES(?,?,?,?,?,?,?,?) "
                        + "ON CONFLICT(operation_id) DO UPDATE SET state=excluded.state "
                        + "WHERE owner=excluded.owner AND payload_hash=excluded.payload_hash "
                        + "AND amount=excluded.amount AND baseline=excluded.baseline AND source=excluded.source "
                        + "AND " + TABLE + ".state NOT IN ('COMMITTED','REFUNDED')")) {
            upsert.setString(1, operation.operationId());
            upsert.setString(2, operation.owner().toString());
            upsert.setString(3, hash);
            upsert.setInt(4, operation.amount());
            upsert.setInt(5, operation.baseline());
            upsert.setString(6, operation.source());
            upsert.setString(7, next);
            upsert.setLong(8, System.currentTimeMillis());
            upsert.executeUpdate();
        }
        String current = state(connection, operation.operationId());
        if (!next.equals(current)) throw new SQLException("Item operation state transition was rejected.");
    }

    private CompletableFuture<Void> onMain(java.util.function.Supplier<CompletableFuture<Void>> operation) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        plugin.runSync(() -> {
            try {
                operation.get().whenComplete((ignored, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                    else result.complete(null);
                });
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private int countSimilar(Player player, ItemStack template) {
        int count = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (empty(item) || itemOperationToken(item) != null || !item.isSimilar(template)) continue;
            count = Math.addExact(count, item.getAmount());
        }
        return count;
    }

    private void tagSimilar(Player player, ItemStack template, String id) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        int found = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (empty(item) || itemOperationToken(item) != null || !item.isSimilar(template)) continue;
            ItemMeta meta = item.getItemMeta();
            if (meta == null) throw new IllegalStateException("Cannot tag a reserved item.");
            meta.getPersistentDataContainer().set(markerKey, PersistentDataType.STRING, id);
            if (!item.setItemMeta(meta)) throw new IllegalStateException("Could not mark reserved item.");
            found = Math.addExact(found, item.getAmount());
        }
        if (found < 1) throw new IllegalStateException("Reserved inventory items disappeared.");
        player.getInventory().setStorageContents(contents);
    }

    private int removeTagged(Player player, String id, int amount) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        int remaining = amount;
        for (int slot = 0; slot < contents.length && remaining > 0; slot++) {
            ItemStack item = contents[slot];
            if (!id.equals(itemOperationToken(item))) continue;
            int take = Math.min(remaining, item.getAmount());
            if (take == item.getAmount()) contents[slot] = null;
            else item.setAmount(item.getAmount() - take);
            remaining -= take;
        }
        player.getInventory().setStorageContents(contents);
        return amount - remaining;
    }

    private int countToken(Player player, String id) {
        int amount = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (id.equals(itemOperationToken(item))) amount = Math.addExact(amount, item.getAmount());
        }
        return amount;
    }

    private void stripToken(Player player, String id) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!id.equals(itemOperationToken(item))) continue;
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().remove(markerKey);
            item.setItemMeta(meta);
            contents[slot] = item;
        }
        player.getInventory().setStorageContents(contents);
    }

    private String itemOperationToken(ItemStack item) {
        if (empty(item) || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(markerKey, PersistentDataType.STRING);
    }

    private boolean savePlayer(Player player, String reason) {
        try {
            player.saveData();
            return true;
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Could not save player data during " + reason, failure);
            return false;
        }
    }

    private String encode(ItemStack item) {
        byte[] bytes = item.serializeAsBytes();
        if (bytes.length == 0 || bytes.length > MAX_ITEM_BYTES) throw new IllegalArgumentException("Item payload exceeds one MiB.");
        return Base64.getEncoder().encodeToString(bytes);
    }

    private ItemStack decode(String data) {
        try {
            byte[] bytes = Base64.getDecoder().decode(data);
            if (bytes.length == 0 || bytes.length > MAX_ITEM_BYTES) return null;
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private File journalDirectory() {
        return new File(plugin.getDataFolder(), "data/item-operations");
    }

    private File journalFile(String operationId) {
        return new File(journalDirectory(), operationId + ".itemop");
    }

    private void writeJournal(File target, Journal journal) throws IOException {
        File dir = journalDirectory();
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not create item-operation journal directory.");
        if (Files.isSymbolicLink(dir.toPath())) throw new IOException("Item-operation journal directory cannot be a symbolic link.");
        File temp = new File(dir, target.getName() + ".tmp");
        byte[] payload = journal.operation().itemData().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream file = new FileOutputStream(temp);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(file))) {
            out.writeInt(JOURNAL_VERSION);
            out.writeUTF(journal.operation().operationId());
            out.writeUTF(journal.operation().owner().toString());
            out.writeUTF(journal.operation().source());
            out.writeInt(journal.operation().amount());
            out.writeInt(journal.operation().baseline());
            out.writeBoolean(journal.baselineSaved());
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
            file.getFD().sync();
        }
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private Journal readJournal(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile() || file.length() <= 0
                || file.length() > (MAX_ITEM_BYTES * 2L) + 2048L) throw new IOException("Invalid item-operation journal file.");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != JOURNAL_VERSION) throw new IOException("Unsupported item-operation journal version.");
            String id = in.readUTF();
            UUID owner = UUID.fromString(in.readUTF());
            String source = in.readUTF();
            int amount = in.readInt();
            int baseline = in.readInt();
            boolean baselineSaved = in.readBoolean();
            int length = in.readInt();
            if (length <= 0 || length > MAX_ITEM_BYTES * 2 || length > in.available()) throw new IOException("Invalid item payload.");
            byte[] payload = in.readNBytes(length);
            if (in.read() != -1) throw new IOException("Unexpected trailing item-operation journal data.");
            ItemOperation operation = new ItemOperation(id, owner, new String(payload, StandardCharsets.UTF_8),
                    amount, baseline, source);
            return new Journal(operation, baselineSaved);
        }
    }

    private void deleteJournal(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException failure) {
            plugin.getLogger().warning("Could not delete completed item-operation journal " + file.getName() + ".");
        }
    }

    private void validateOperation(ItemOperation operation) {
        if (operation == null || operation.owner() == null) throw new IllegalArgumentException("Invalid item operation.");
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte b : hash) result.append(String.format("%02x", b));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable.", impossible);
        }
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
    public void onInventoryMove(InventoryMoveItemEvent event) {
        if (hasOperationToken(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryPickup(InventoryPickupItemEvent event) {
        if (hasOperationToken(event.getItem().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) || hasOperationToken(event.getItemDrop().getItemStack()))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) || hasOperationToken(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) || hasOperationToken(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) || hasOperationToken(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) || hasOperationToken(event.getItemInHand()))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && locked.contains(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        if (!locked.contains(event.getEntity().getUniqueId())) return;
        event.setKeepInventory(true);
        event.getDrops().clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> recover(event.getPlayer()), 1L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID owner = event.getPlayer().getUniqueId();
        locked.add(owner);
    }
}
