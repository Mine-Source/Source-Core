package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyPlayer;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.VaultService;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Personal item vault with persistent pages, one-editor locking and explicit paid page unlocks. */
public final class VaultModule implements Module, Listener {
    private static final int FIRST_STORAGE_SLOT = 9;
    private final SourceCorePlugin plugin;
    private final Map<UUID, VaultSession> sessions = new HashMap<>();
    private VaultService service;
    private ServiceRegistry.RegistrationHandle registration;
    private NamespacedKey rawItemKey;

    public VaultModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "vault";
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("economy");
    }

    @Override
    public void enable() {
        service = new VaultService(plugin);
        rawItemKey = new NamespacedKey(plugin, "vault-raw-item");
        registration = plugin.services().register(VaultService.class, service, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new VaultCommand());
    }

    @Override
    public void reload() {
        if (service != null) service.reload();
    }

    @Override
    public void disable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof VaultSession session) {
                player.closeInventory();
            }
        }
        HandlerList.unregisterAll(this);
        sessions.clear();
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
    }

    private void openPage(Player viewer, UUID owner, String ownerName, int page) {
        if (!viewer.getUniqueId().equals(owner) && plugin.audit() != null) {
            plugin.audit().record(viewer.getUniqueId(), viewer.getName(), "vault.inspect", owner.toString(),
                    "INFO", "Inspected vault page " + page + " for " + ownerName + ".");
        }
        if (page < 1 || page > service.maxPages()) {
            plugin.messenger().error(viewer, "vault.invalid-page",
                    Messenger.p("max", service.maxPages()));
            return;
        }
        VaultSession current = sessions.get(owner);
        if (current != null && current.viewer.isOnline()
                && current.viewer.getOpenInventory().getTopInventory().getHolder() == current
                && !current.viewer.equals(viewer)) {
            plugin.messenger().error(viewer, "vault.busy", Messenger.p("player", current.viewer.getName()));
            return;
        }
        service.load(owner, page).whenComplete((data, failure) -> plugin.runSync(() -> {
            if (!viewer.isOnline()) return;
            if (failure != null) {
                plugin.getLogger().warning("Could not load vault page for " + owner + ": " + failure.getMessage());
                plugin.messenger().error(viewer, "errors.internal");
                return;
            }
            if (!data.unlockedPages().contains(page)) {
                plugin.messenger().error(viewer, "vault.locked",
                        Messenger.p("page", page), Messenger.p("price", plugin.api().economy().format(
                                service.currency(), service.price(page))));
                return;
            }
            VaultSession previous = sessions.get(owner);
            if (previous != null && previous.viewer.equals(viewer)
                    && viewer.getOpenInventory().getTopInventory().getHolder() == previous) {
                viewer.closeInventory();
            }
            VaultSession session = new VaultSession(viewer, owner, ownerName, page);
            Inventory inventory = Bukkit.createInventory(session, 54,
                    ChatColor.DARK_PURPLE + "Vault · " + ownerName + " · " + page);
            session.inventory = inventory;
            renderHeader(session, data.unlockedPages());
            restoreItems(session, data.items());
            sessions.put(owner, session);
            viewer.openInventory(inventory);
            plugin.messenger().sound(viewer, Sound.BLOCK_ENDER_CHEST_OPEN, 0.5f, 1.1f);
        }));
    }

    private void renderHeader(VaultSession session, Set<Integer> unlocked) {
        for (int page = 1; page <= 8; page++) {
            Material material;
            Component name;
            if (page > service.maxPages()) {
                material = Material.GRAY_STAINED_GLASS_PANE;
                name = plugin.messenger().component(session.viewer, "vault.gui.unavailable");
            } else if (unlocked.contains(page)) {
                material = page == session.page ? Material.LIME_STAINED_GLASS_PANE : Material.ENDER_CHEST;
                name = plugin.messenger().component(session.viewer,
                        page == session.page ? "vault.gui.page-current" : "vault.gui.page-open",
                        Messenger.p("page", page));
            } else {
                material = Material.RED_STAINED_GLASS_PANE;
                name = plugin.messenger().component(session.viewer, "vault.gui.page-locked",
                        Messenger.p("page", page), Messenger.p("price", plugin.api().economy().format(
                                service.currency(), service.price(page))));
            }
            session.inventory.setItem(page - 1, named(material, name));
        }
        session.inventory.setItem(8, named(Material.BARRIER,
                plugin.messenger().component(session.viewer, "vault.gui.close")));
    }

    private ItemStack named(Material material, Component displayName) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(displayName);
            item.setItemMeta(meta);
        }
        return item;
    }

    private void restoreItems(VaultSession session, String[] raw) {
        for (int slot = 0; slot < VaultService.PAGE_SLOTS; slot++) {
            String encoded = raw[slot];
            if (encoded == null) continue;
            ItemStack item = VaultService.decode(encoded);
            if (item == null || item.getType().isAir()) {
                item = new ItemStack(Material.BARRIER);
                ItemMeta meta = item.getItemMeta();
                if (meta != null) {
                    meta.displayName(Component.text("Invalid stored item (preserved)"));
                    meta.getPersistentDataContainer().set(rawItemKey, PersistentDataType.STRING, encoded);
                    item.setItemMeta(meta);
                }
            }
            session.inventory.setItem(FIRST_STORAGE_SLOT + slot, item);
        }
    }

    private void scheduleSave(VaultSession session) {
        session.dirty = true;
        if (session.saveScheduled) return;
        session.saveScheduled = true;
        try {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                session.saveScheduled = false;
                if (session.dirty) save(session);
            }, 1L);
        } catch (IllegalPluginAccessException ignored) {
            // Shutdown will still attempt the final snapshot from InventoryCloseEvent.
        }
    }

    private void save(VaultSession session) {
        if (session.readOnly || session.inventory == null || !session.dirty) return;
        session.dirty = false;
        String[] snapshot = new String[VaultService.PAGE_SLOTS];
        try {
            for (int slot = 0; slot < snapshot.length; slot++) {
                ItemStack item = session.inventory.getItem(FIRST_STORAGE_SLOT + slot);
                if (VaultService.empty(item)) continue;
                String raw = item.getType() == Material.BARRIER && item.hasItemMeta()
                        ? item.getItemMeta().getPersistentDataContainer().get(rawItemKey, PersistentDataType.STRING)
                        : null;
                snapshot[slot] = raw == null ? VaultService.encode(item) : raw;
            }
        } catch (RuntimeException failure) {
            session.dirty = true;
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Vault snapshot was not saved because an item could not be serialized. owner=" + session.owner, failure);
            plugin.messenger().error(session.viewer, "vault.save-error");
            return;
        }
        VaultService currentService = service;
        if (currentService != null) {
            long version = ++session.snapshotVersion;
            persistSnapshot(currentService, session, snapshot, version, 0);
        }
    }

    private void persistSnapshot(VaultService currentService, VaultSession session, String[] snapshot,
                                 long version, int attempt) {
        if (session.snapshotVersion != version) return;
        currentService.save(session.owner, session.page, snapshot).whenComplete((ignored, failure) -> {
            if (failure == null || session.snapshotVersion != version) return;
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Could not persist latest vault snapshot for " + session.owner + " page " + session.page
                            + " (attempt " + (attempt + 1) + "); retaining it for retry.", failure);
            if (plugin.isEnabled()) {
                long delay = Math.min(1200L, 20L << Math.min(attempt, 6));
                scheduleLater(() -> persistSnapshot(currentService, session, snapshot, version, attempt + 1), delay);
            }
        });
    }

    private void scheduleLater(Runnable action, long ticks) {
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTaskLater(plugin, action, Math.max(1L, ticks));
        } catch (IllegalPluginAccessException ignored) {
            // The database queue retains any already submitted snapshot during shutdown.
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof VaultSession session)) return;
        if (!event.getWhoClicked().equals(session.viewer)) {
            event.setCancelled(true);
            return;
        }
        int raw = event.getRawSlot();
        if (raw < 0) return;
        // Admin access to another player's vault is deliberately read-only.
        if (session.readOnly && raw >= FIRST_STORAGE_SLOT) {
            event.setCancelled(true);
            return;
        }
        if (raw < FIRST_STORAGE_SLOT) {
            event.setCancelled(true);
            if (raw == 8) {
                session.viewer.closeInventory();
                return;
            }
            int page = raw + 1;
            if (page > service.maxPages()) return;
            if (raw == session.page - 1) return;
            service.load(session.owner, page).whenComplete((data, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().error(session.viewer, "errors.internal");
                } else if (data.unlockedPages().contains(page)) {
                    save(session);
                    openPage(session.viewer, session.owner, session.ownerName, page);
                } else {
                    plugin.messenger().error(session.viewer, "vault.locked",
                            Messenger.p("page", page), Messenger.p("price", plugin.api().economy().format(
                                    service.currency(), service.price(page))));
                }
            }));
            return;
        }
        if (raw < session.inventory.getSize()) {
            ItemStack incoming = null;
            if (event.isShiftClick() || event.getClick() == ClickType.DOUBLE_CLICK
                    || event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP) {
                incoming = null;
            } else if (event.getClick() == ClickType.NUMBER_KEY) {
                int hotbar = event.getHotbarButton();
                if (hotbar >= 0) incoming = session.viewer.getInventory().getItem(hotbar);
            } else if (event.getClick() == ClickType.SWAP_OFFHAND) {
                incoming = session.viewer.getInventory().getItemInOffHand();
            } else {
                incoming = event.getCursor();
            }
            if (!VaultService.empty(incoming) && !service.allowed(incoming)) {
                event.setCancelled(true);
                plugin.messenger().error(session.viewer, "vault.blacklisted");
                return;
            }
            scheduleSave(session);
        } else if (event.isShiftClick()) {
            ItemStack moving = event.getCurrentItem();
            if (!VaultService.empty(moving) && !service.allowed(moving)) {
                event.setCancelled(true);
                plugin.messenger().error(session.viewer, "vault.blacklisted");
                return;
            }
            scheduleSave(session);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof VaultSession session)) return;
        if (session.readOnly) {
            event.setCancelled(true);
            return;
        }
        boolean touchesStorage = false;
        for (int raw : event.getRawSlots()) {
            if (raw < FIRST_STORAGE_SLOT) {
                event.setCancelled(true);
                return;
            }
            if (raw < session.inventory.getSize()) touchesStorage = true;
        }
        if (touchesStorage && !VaultService.empty(event.getOldCursor()) && !service.allowed(event.getOldCursor())) {
            event.setCancelled(true);
            plugin.messenger().error(session.viewer, "vault.blacklisted");
            return;
        }
        if (touchesStorage) scheduleSave(session);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof VaultSession session)) return;
        save(session);
        sessions.remove(session.owner, session);
    }

    private final class VaultSession implements InventoryHolder {
        private final Player viewer;
        private final UUID owner;
        private final String ownerName;
        private final int page;
        private final boolean readOnly;
        private Inventory inventory;
        private boolean dirty;
        private boolean saveScheduled;
        private long snapshotVersion;

        private VaultSession(Player viewer, UUID owner, String ownerName, int page) {
            this.viewer = viewer;
            this.owner = owner;
            this.ownerName = ownerName;
            this.page = page;
            this.readOnly = !viewer.getUniqueId().equals(owner);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final class VaultCommand extends SimpleCommand {
        private VaultCommand() {
            super(plugin, "vault", "sourcecore.economy.vault.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length == 0) {
                openPage(player, player.getUniqueId(), player.getName(), 1);
                return;
            }
            if (args[0].equalsIgnoreCase("unlock")) {
                unlock(player, args);
                return;
            }
            int page = parseInt(args[0]);
            if (page > 0) {
                openPage(player, player.getUniqueId(), player.getName(), page);
                return;
            }
            if (!player.hasPermission("sourcecore.economy.vault.admin") || args.length != 1) {
                usage(sender);
                return;
            }
            plugin.api().economy().player(args[0]).whenComplete((target, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().error(player, "errors.internal");
                } else if (target.isEmpty()) {
                    plugin.messenger().error(player, "errors.player-not-found", Messenger.p("player", args[0]));
                } else {
                    EconomyPlayer owner = target.get();
                    openPage(player, owner.uuid(), owner.name(), 1);
                }
            }));
        }

        private void unlock(Player player, String[] args) {
            if (args.length < 2 || args.length > 3) {
                usage(player);
                return;
            }
            UUID owner = player.getUniqueId();
            int page;
            boolean free = false;
            if (args.length == 2) {
                page = parseInt(args[1]);
            } else {
                if (!player.hasPermission("sourcecore.economy.vault.admin")) {
                    plugin.messenger().error(player, "errors.no-permission");
                    return;
                }
                page = parseInt(args[2]);
                if (page < 2 || page > service.maxPages()) {
                    plugin.messenger().error(player, "vault.invalid-page", Messenger.p("max", service.maxPages()));
                    return;
                }
                free = true;
                String targetName = args[1];
                plugin.api().economy().player(targetName).whenComplete((target, failure) -> plugin.runSync(() -> {
                    if (failure != null) plugin.messenger().error(player, "errors.internal");
                    else if (target.isEmpty()) plugin.messenger().error(player, "errors.player-not-found",
                            Messenger.p("player", targetName));
                    else unlockTarget(player, target.get().uuid(), page, true);
                }));
                return;
            }
            if (page < 2 || page > service.maxPages()) {
                plugin.messenger().error(player, "vault.invalid-page", Messenger.p("max", service.maxPages()));
                return;
            }
            unlockTarget(player, owner, page, free);
        }

        private void unlockTarget(Player payer, UUID owner, int page, boolean free) {
            service.unlock(payer.getUniqueId(), owner, page, free, payer.getName())
                    .whenComplete((unlocked, failure) -> plugin.runSync(() -> {
                        if (failure != null) {
                            if (plugin.audit() != null) plugin.audit().record(payer.getUniqueId(), payer.getName(),
                                    "vault.page.unlock", owner.toString(), "FAILURE", "page=" + page
                                            + ", free=" + free + ", failureType=" + failure.getClass().getSimpleName());
                            if (hasCause(failure, "insufficient-funds")) {
                                plugin.messenger().error(payer, "vault.insufficient");
                            } else {
                                plugin.getLogger().warning("Vault unlock failed: " + failure.getMessage());
                                plugin.messenger().error(payer, "errors.internal");
                            }
                            return;
                        }
                        if (Boolean.TRUE.equals(unlocked)) {
                            if (plugin.audit() != null) plugin.audit().record(payer.getUniqueId(), payer.getName(),
                                    "vault.page.unlock", owner.toString(), "SUCCESS", "page=" + page + ", free=" + free);
                            plugin.messenger().send(payer, "vault.unlocked", Messenger.p("page", page));
                        } else {
                            plugin.messenger().send(payer, "vault.already-unlocked", Messenger.p("page", page));
                        }
                    }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> options = new ArrayList<>(List.of("unlock"));
                for (int page = 1; page <= service.maxPages(); page++) options.add(String.valueOf(page));
                if (sender.hasPermission("sourcecore.economy.vault.admin")) options.addAll(onlineNames(sender, args[0]));
                return filter(args[0], options);
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("unlock")) {
                List<String> options = new ArrayList<>();
                for (int page = 2; page <= service.maxPages(); page++) options.add(String.valueOf(page));
                return filter(args[1], options);
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("unlock")
                    && sender.hasPermission("sourcecore.economy.vault.admin")) {
                return filter(args[2], java.util.stream.IntStream.rangeClosed(2, service.maxPages())
                        .mapToObj(String::valueOf).toList());
            }
            return List.of();
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean hasCause(Throwable failure, String message) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (message.equals(current.getMessage())) return true;
        }
        return false;
    }
}
