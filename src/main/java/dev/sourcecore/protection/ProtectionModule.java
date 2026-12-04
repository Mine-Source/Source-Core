package dev.sourcecore.protection;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Protecciones generales limitadas a lo que la API de Bukkit/Paper permite hacer con fiabilidad:
 * límites de frecuencia por acción, cooldown y reglas de perlas de ender, y validación de stacks.
 * No es un anti-cheat ni intercepta paquetes.
 */
public final class ProtectionModule extends AbstractModule implements Listener {

    public static final String BYPASS = "sourcecore.protection.bypass";

    /** Acciones con límite de frecuencia (clave de configuración = nombre de la acción). */
    public enum RateAction {
        INTERACT("interact"), INVENTORY_CLICK("inventory-click"), DROP("drop"), COMMAND("command"), BLOCK_PLACE("block-place");

        final String key;

        RateAction(String key) {
            this.key = key;
        }
    }

    private static final class Window {
        long start;
        int count;
    }

    private final Map<UUID, Map<RateAction, Window>> windows = new HashMap<>();
    private final Map<RateAction, Long> violations = new EnumMap<>(RateAction.class);

    public ProtectionModule(SourceCorePlugin plugin) {
        super(plugin, "protection");
    }

    @Override
    protected void start() {
        listen(this);
        repeat(this::cleanup, 1200L, 1200L);
    }

    @Override
    protected void stop() {
        windows.clear();
        violations.clear();
    }

    public Map<RateAction, Long> violations() {
        return new EnumMap<>(violations);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get("config.yml");
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        windows.values().removeIf(map -> {
            map.values().removeIf(window -> now - window.start > 5000L);
            return map.isEmpty();
        });
    }

    // ---- Límites de frecuencia ----

    /** Devuelve true si la acción excede el límite por segundo y debe cancelarse. */
    private boolean limited(Player player, RateAction action) {
        if (!cfg().getBoolean("protection.rate-limits.enabled", true) || player.hasPermission(BYPASS)) {
            return false;
        }
        int limit = cfg().getInt("protection.rate-limits." + action.key, 0);
        if (limit <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        Window window = windows.computeIfAbsent(player.getUniqueId(), id -> new EnumMap<>(RateAction.class))
                .computeIfAbsent(action, key -> new Window());
        if (now - window.start >= 1000L) {
            window.start = now;
            window.count = 0;
        }
        window.count++;
        if (window.count <= limit) {
            return false;
        }
        if (window.count == limit + 1) {
            violations.merge(action, 1L, Long::sum);
            report(player, action, limit);
        }
        return true;
    }

    private void report(Player player, RateAction action, int limit) {
        if (cfg().getBoolean("protection.log-to-console", true)) {
            plugin.getLogger().warning("[Protección] " + player.getName() + " excedió el límite de " + action.key
                    + " (" + limit + "/s)");
        }
        if (cfg().getBoolean("protection.notify-staff", true)) {
            plugin.alerts().raise("protection:" + player.getUniqueId() + ":" + action.key, "protection", Severity.WARNING,
                    "/whois " + player.getName(), "alerts.protection-rate", Messenger.p("player", player.getName()),
                    Messenger.p("action", action.key), Messenger.p("limit", limit));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL) {
            return;
        }
        Player player = event.getPlayer();
        if (limited(player, RateAction.INTERACT)) {
            event.setCancelled(true);
            return;
        }
        ItemStack item = event.getItem();
        if (item != null && item.getType() == Material.ENDER_PEARL && (event.getAction() == Action.RIGHT_CLICK_AIR
                || event.getAction() == Action.RIGHT_CLICK_BLOCK) && pearlWorldDisabled(player.getWorld().getName())
                && !player.hasPermission(BYPASS)) {
            event.setUseItemInHand(Event.Result.DENY);
            plugin.messenger().error(player, "protection.pearl-world");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (limited(player, RateAction.INVENTORY_CLICK)) {
            event.setCancelled(true);
            return;
        }
        if (!oversizeEnabled() || player.hasPermission(BYPASS)) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        if (isOversized(current)) {
            handleOversize(player, current);
            event.setCurrentItem(current);
        }
        ItemStack cursor = event.getCursor();
        if (isOversized(cursor)) {
            handleOversize(player, cursor);
            event.getView().setCursor(cursor);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (limited(event.getPlayer(), RateAction.DROP)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (limited(event.getPlayer(), RateAction.COMMAND)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (limited(event.getPlayer(), RateAction.BLOCK_PLACE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        windows.remove(event.getPlayer().getUniqueId());
    }

    // ---- Perlas de ender ----

    private boolean pearlWorldDisabled(String world) {
        List<String> disabled = cfg().getStringList("protection.ender-pearls.disabled-worlds");
        return disabled.contains(world);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl) || !(pearl.getShooter() instanceof Player player)
                || player.hasPermission(BYPASS)) {
            return;
        }
        int seconds = Math.max(0, cfg().getInt("protection.ender-pearls.cooldown-seconds", 0));
        if (seconds > 0) {
            // Cooldown nativo del objeto: el cliente lo muestra y el servidor lo aplica sin cancelar eventos.
            player.setCooldown(Material.ENDER_PEARL, seconds * 20);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPearlTeleport(PlayerTeleportEvent event) {
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL || event.getTo() == null
                || event.getPlayer().hasPermission(BYPASS)) {
            return;
        }
        if (event.getTo().getWorld() != null && pearlWorldDisabled(event.getTo().getWorld().getName())) {
            event.setCancelled(true);
            plugin.messenger().error(event.getPlayer(), "protection.pearl-world");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEndermite(CreatureSpawnEvent event) {
        if (event.getEntityType() == EntityType.ENDERMITE
                && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.ENDER_PEARL
                && cfg().getBoolean("protection.ender-pearls.block-endermites", false)) {
            event.setCancelled(true);
        }
    }

    // ---- Validación de objetos ----

    private boolean oversizeEnabled() {
        return cfg().getBoolean("protection.items.detect-oversized", true);
    }

    private static boolean isOversized(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        int max = stack.getMaxStackSize();
        return max > 0 && stack.getAmount() > max;
    }

    /** Registra el hallazgo y, si está activado, reduce el stack al máximo permitido. */
    private void handleOversize(Player player, ItemStack stack) {
        int amount = stack.getAmount();
        int max = stack.getMaxStackSize();
        if (cfg().getBoolean("protection.items.clamp-oversized", true)) {
            stack.setAmount(max);
        }
        if (cfg().getBoolean("protection.log-to-console", true)) {
            plugin.getLogger().warning("[Protección] Stack anómalo de " + stack.getType().name() + " (" + amount + "/" + max
                    + ") detectado en " + player.getName());
        }
        if (cfg().getBoolean("protection.notify-staff", true)) {
            plugin.alerts().raise("protection-oversize:" + player.getUniqueId(), "protection", Severity.WARNING,
                    "/whois " + player.getName(), "alerts.protection-oversize", Messenger.p("player", player.getName()),
                    Messenger.p("item", stack.getType().name().toLowerCase(Locale.ROOT)), Messenger.p("amount", amount),
                    Messenger.p("max", max));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || !oversizeEnabled() || player.hasPermission(BYPASS)) {
            return;
        }
        Item item = event.getItem();
        ItemStack stack = item.getItemStack();
        if (isOversized(stack)) {
            handleOversize(player, stack);
            item.setItemStack(stack);
        }
    }
}
