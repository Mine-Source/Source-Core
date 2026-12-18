package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.EconomyService;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Persistent personal vault pages backed by the shared economy ledger and namespaced SQLite tables. */
public final class VaultService {
    public static final int PAGE_SLOTS = 45;
    private static final int MAX_ITEM_BYTES = 1_048_576;
    private final SourceCorePlugin plugin;
    private volatile Set<Material> blacklist = Set.of();

    public record PageData(String[] items, Set<Integer> unlockedPages) {
        public PageData {
            items = items.clone();
            items = items.clone();
            unlockedPages = Set.copyOf(unlockedPages);
        }

        @Override
        public String[] items() {
            return items.clone();
        }
    }

    public VaultService(SourceCorePlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        Set<Material> next = new HashSet<>();
        for (String name : plugin.configs().get("economy.yml").getStringList("personal-vault.blacklist")) {
            Material material = Material.matchMaterial(name == null ? "" : name.trim());
            if (material == null || !material.isItem()) {
                plugin.getLogger().warning("economy.yml personal-vault.blacklist: unknown item '" + name + "' (ignored).");
            } else {
                next.add(material);
            }
        }
        blacklist = Set.copyOf(next);
    }

    public int maxPages() {
        return Math.max(1, Math.min(8, plugin.configs().get("economy.yml").getInt("personal-vault.max-pages", 8)));
    }

    public int freePages() {
        return Math.max(1, Math.min(maxPages(), plugin.configs().get("economy.yml").getInt("personal-vault.free-pages", 1)));
    }

    public String currency() {
        String configured = plugin.configs().get("economy.yml").getString("personal-vault.currency", "");
        EconomyService economy = plugin.api().economy();
        if (configured == null || configured.isBlank() || economy.currency(configured).isEmpty()) {
            return economy.defaultCurrency();
        }
        return configured.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public BigDecimal price(int page) {
        if (page < 2 || page > maxPages()) throw new IllegalArgumentException("Invalid vault page.");
        String configured = plugin.configs().get("economy.yml").getString("personal-vault.page-prices." + page);
        BigDecimal value;
        try {
            value = configured == null ? null : new BigDecimal(configured);
        } catch (NumberFormatException ignored) {
            value = null;
        }
        if (value == null || value.signum() < 0) {
            value = BigDecimal.valueOf(1000L).multiply(BigDecimal.valueOf(2L).pow(page - 2));
        }
        return value;
    }

    public boolean allowed(ItemStack item) {
        if (empty(item)) return true;
        if (blacklist.contains(item.getType())) return false;
        return !plugin.configs().get("economy.yml").getBoolean("personal-vault.deny-shulker-boxes", false)
                || !Tag.SHULKER_BOXES.isTagged(item.getType());
    }

    public CompletableFuture<PageData> load(UUID owner, int page) {
        if (owner == null || page < 1 || page > maxPages()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid vault owner or page."));
        }
        int freePageCount = freePages();
        return plugin.database().supply(connection -> {
            String[] items = new String[PAGE_SLOTS];
            try (var statement = connection.prepareStatement(
                    "SELECT slot,item_data FROM sourcecore_economy_vault_items WHERE owner=? AND page=?")) {
                statement.setString(1, owner.toString());
                statement.setInt(2, page);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        int slot = rows.getInt(1);
                        if (slot >= 0 && slot < PAGE_SLOTS) items[slot] = rows.getString(2);
                    }
                }
            }
            Set<Integer> unlocked = new HashSet<>();
            try (var statement = connection.prepareStatement(
                    "SELECT page FROM sourcecore_economy_vault_pages WHERE owner=?")) {
                statement.setString(1, owner.toString());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) unlocked.add(rows.getInt(1));
                }
            }
            for (int free = 1; free <= freePageCount; free++) unlocked.add(free);
            return new PageData(items, unlocked);
        });
    }

    public CompletableFuture<Void> save(UUID owner, int page, String[] items) {
        if (owner == null || page < 1 || page > maxPages() || items == null || items.length != PAGE_SLOTS) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid vault page snapshot."));
        }
        String[] snapshot = items.clone();
        return plugin.database().transaction(connection -> {
            try (var delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_vault_items WHERE owner=? AND page=?")) {
                delete.setString(1, owner.toString());
                delete.setInt(2, page);
                delete.executeUpdate();
            }
            try (var insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_vault_items(owner,page,slot,item_data) VALUES(?,?,?,?)")) {
                for (int slot = 0; slot < snapshot.length; slot++) {
                    if (snapshot[slot] == null) continue;
                    insert.setString(1, owner.toString());
                    insert.setInt(2, page);
                    insert.setInt(3, slot);
                    insert.setString(4, snapshot[slot]);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }

    /**
     * Unlocks a page with a stable operation key. If the process stops after the debit but before
     * the page row is inserted, retrying this call replays the same ledger operation and completes
     * the unlock without charging twice.
     */
    public CompletableFuture<Boolean> unlock(UUID payer, UUID owner, int page, boolean free, String actor) {
        if (payer == null || owner == null || actor == null || actor.isBlank()
                || page < 2 || page > maxPages()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid vault unlock request."));
        }
        boolean configuredFree = free || page <= freePages();
        return plugin.database().supply(connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_economy_vault_pages WHERE owner=? AND page=?")) {
                statement.setString(1, owner.toString());
                statement.setInt(2, page);
                try (var rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        }).thenCompose(alreadyUnlocked -> {
            if (alreadyUnlocked) return CompletableFuture.completedFuture(false);
            CompletableFuture<EconomyOperationResult> debit;
            if (configuredFree) {
                debit = CompletableFuture.completedFuture(EconomyOperationResult.APPLIED);
            } else {
                String currencyId = currency();
                CurrencyInfo currencyInfo = plugin.api().economy().currency(currencyId).orElseThrow(
                        () -> new IllegalStateException("Vault currency is not registered."));
                BigDecimal amount = price(page).setScale(currencyInfo.decimals(), java.math.RoundingMode.UNNECESSARY);
                String operationId = "vault-page:" + owner + ":" + page;
                debit = amount.signum() == 0
                        ? CompletableFuture.completedFuture(EconomyOperationResult.APPLIED)
                        : plugin.api().economy().transfer(EconomyAccounts.player(payer),
                                EconomyAccounts.treasury(), currencyId, amount, operationId,
                                "vault-page-unlock:" + owner + ":" + actor);
            }
            return debit.thenCompose(result -> {
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                    return CompletableFuture.failedFuture(new IllegalStateException("insufficient-funds"));
                }
                return plugin.database().transaction(connection -> {
                    int inserted;
                    try (var statement = connection.prepareStatement(
                            "INSERT OR IGNORE INTO sourcecore_economy_vault_pages(owner,page,ts) VALUES(?,?,?)")) {
                        statement.setString(1, owner.toString());
                        statement.setInt(2, page);
                        statement.setLong(3, System.currentTimeMillis());
                        inserted = statement.executeUpdate();
                    }
                    if (inserted == 1) {
                        try (var audit = connection.prepareStatement(
                                "INSERT INTO sourcecore_economy_audit(created_at,actor,action,target,detail) VALUES(?,?,?,?,?)")) {
                            audit.setLong(1, System.currentTimeMillis());
                            audit.setString(2, actor.trim());
                            audit.setString(3, "personal-vault.unlock");
                            audit.setString(4, owner.toString());
                            audit.setString(5, "page=" + page + (configuredFree ? " free" : ""));
                            audit.executeUpdate();
                        }
                    }
                    return inserted == 1;
                });
            });
        });
    }

    public static String encode(ItemStack item) {
        if (empty(item)) return null;
        byte[] bytes = item.serializeAsBytes();
        if (bytes.length <= 0 || bytes.length > MAX_ITEM_BYTES) {
            throw new IllegalArgumentException("Vault item exceeds one MiB.");
        }
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static ItemStack decode(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > (MAX_ITEM_BYTES * 4L / 3L) + 8L) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(raw);
            if (bytes.length <= 0 || bytes.length > MAX_ITEM_BYTES) return null;
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }
}
