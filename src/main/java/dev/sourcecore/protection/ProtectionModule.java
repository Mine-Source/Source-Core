package dev.sourcecore.protection;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.AlertService.Severity;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.EntityType;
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
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Protecciones generales limitadas a lo que la API de Bukkit/Paper permite hacer con fiabilidad:
 * límites de frecuencia por acción, cooldown y reglas de perlas de ender, y validación de stacks.
 * No es un anti-cheat ni intercepta paquetes.
 */
public final class ProtectionModule extends AbstractModule implements Listener {

    public static final String BYPASS = "sourcecore.protection.bypass";

    /** Máximo de pilas adicionales generadas por cada pila anómala durante una sanitización. */
    private static final int MAX_EXTRA_STACKS_PER_ITEM = 256;
    private static final int MAX_EXTRA_STACKS_PER_SCAN = 256;

    /** Acciones con límite de frecuencia (clave de configuración = nombre de la acción). */
    public enum RateAction {
        INTERACT("interact"), INVENTORY_CLICK("inventory-click"), DROP("drop"), COMMAND("command"), BLOCK_PLACE("block-place");

        final String key;

        RateAction(String key) {
            this.key = key;
        }
    }

    private static final class Window {
        long startNanos;
        long count;
    }

    private final Map<UUID, Map<RateAction, Window>> windows = new HashMap<>();
    private final Map<String, String> warnedConfigValues = new HashMap<>();
    private final Map<RateAction, Long> violations = new EnumMap<>(RateAction.class);
    private final Set<UUID> sanitizing = new HashSet<>();
    private final Set<UUID> deferredSplitWarnings = new HashSet<>();
    /** Pilas anómalas detectadas y pilas realmente divididas (solo estas últimas son "divisiones"). */
    private long oversizeDetected;
    private long oversizeSplits;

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
        sanitizing.clear();
        deferredSplitWarnings.clear();
        oversizeDetected = 0L;
        oversizeSplits = 0L;
    }

    /** Pilas anómalas que se han dividido de verdad desde el arranque del módulo (no cuenta las solo detectadas). */
    public long oversizeSplits() {
        return oversizeSplits;
    }

    /** Pilas anómalas detectadas desde el arranque del módulo, se hayan dividido o no. */
    public long oversizeDetected() {
        return oversizeDetected;
    }

    public Map<RateAction, Long> violations() {
        return new EnumMap<>(violations);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().get("config.yml");
    }

    private int boundedConfigInt(String path, int fallback, int min, int max) {
        Object raw = cfg().get(path);
        if (raw == null) {
            warnedConfigValues.remove(path);
            return fallback;
        }
        if (!(raw instanceof Number number)) {
            warnConfig(path, raw, "debe ser un número entero; se usa " + fallback + ".");
            return fallback;
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) {
            warnConfig(path, raw, "debe ser un entero finito; se usa " + fallback + ".");
            return fallback;
        }
        if (numeric < min || numeric > max) {
            warnConfig(path, raw, "fuera de rango; se limita a [" + min + ", " + max + "].");
            numeric = Math.max(min, Math.min(max, numeric));
        } else {
            warnedConfigValues.remove(path);
        }
        return (int) numeric;
    }

    private void warnConfig(String path, Object raw, String reason) {
        String signature = String.valueOf(raw) + "|" + reason;
        if (!signature.equals(warnedConfigValues.put(path, signature))) {
            plugin.getLogger().warning("config.yml: '" + path + "' " + reason);
        }
    }

    private void cleanup() {
        long now = System.nanoTime();
        windows.values().removeIf(map -> {
            map.values().removeIf(window -> window.startNanos != 0L
                    && now - window.startNanos > 5_000_000_000L);
            return map.isEmpty();
        });
    }

    // ---- Límites de frecuencia ----

    /** Devuelve true si la acción excede el límite por segundo y debe cancelarse. */
    private boolean limited(Player player, RateAction action) {
        if (!cfg().getBoolean("protection.rate-limits.enabled", true) || player.hasPermission(BYPASS)) {
            return false;
        }
        int limit = boundedConfigInt("protection.rate-limits." + action.key, 0, 0, 1_000_000);
        if (limit <= 0) {
            return false;
        }
        long now = System.nanoTime();
        Window window = windows.computeIfAbsent(player.getUniqueId(), id -> new EnumMap<>(RateAction.class))
                .computeIfAbsent(action, key -> new Window());
        if (window.startNanos == 0L || now - window.startNanos >= 1_000_000_000L) {
            window.startNanos = now;
            window.count = 0;
        }
        window.count++;
        if (window.count <= limit) {
            return false;
        }
        if (window.count == (long) limit + 1L) {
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteractRateLimit(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL && limited(event.getPlayer(), RateAction.INTERACT)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (oversizeEnabled() && !player.hasPermission(BYPASS) && isOversized(item)) {
            scheduleSanitize(player);
        }
        if (item != null && item.getType() == Material.ENDER_PEARL && (event.getAction() == Action.RIGHT_CLICK_AIR
                || event.getAction() == Action.RIGHT_CLICK_BLOCK) && pearlWorldDisabled(player.getWorld().getName())
                && !player.hasPermission(BYPASS)) {
            event.setUseItemInHand(Event.Result.DENY);
            plugin.messenger().error(player, "protection.pearl-world");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityInteractRateLimit(PlayerInteractEntityEvent event) {
        if (limited(event.getPlayer(), RateAction.INTERACT)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        if (oversizeEnabled() && !player.hasPermission(BYPASS)
                && (isOversized(player.getInventory().getItemInMainHand())
                || isOversized(player.getInventory().getItemInOffHand()))) {
            scheduleSanitize(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (oversizeEnabled() && !player.hasPermission(BYPASS)
                && (isOversized(event.getMainHandItem()) || isOversized(event.getOffHandItem()))) {
            scheduleSanitize(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        if (oversizeEnabled() && !player.hasPermission(BYPASS)
                && isOversized(player.getInventory().getItem(event.getNewSlot()))) {
            scheduleSanitize(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onClickRateLimit(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && limited(player, RateAction.INVENTORY_CLICK)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (oversizeEnabled() && !player.hasPermission(BYPASS)
                && (isOversized(event.getCurrentItem()) || isOversized(event.getCursor())
                || (event.getHotbarButton() >= 0 && isOversized(player.getInventory().getItem(event.getHotbarButton()))))) {
            scheduleSanitize(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDropRateLimit(PlayerDropItemEvent event) {
        if (limited(event.getPlayer(), RateAction.DROP)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        // Una pila anómala no debe salir al mundo antes de que el inventario pueda sanearse.
        ItemStack dropped = event.getItemDrop().getItemStack();
        if (oversizeEnabled() && !player.hasPermission(BYPASS) && isOversized(dropped)) {
            if (cfg().getBoolean("protection.items.split-oversized", true)) {
                event.setCancelled(true);
                scheduleSanitize(player);
            } else {
                report(player, dropped);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDragLimit(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && limited(player, RateAction.INVENTORY_CLICK)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !oversizeEnabled()
                || player.hasPermission(BYPASS)) {
            return;
        }
        if (isOversized(event.getOldCursor())
                || event.getNewItems().values().stream().anyMatch(ProtectionModule::isOversized)) {
            scheduleSanitize(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (limited(event.getPlayer(), RateAction.COMMAND)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlace(BlockPlaceEvent event) {
        if (limited(event.getPlayer(), RateAction.BLOCK_PLACE)) {
            event.setCancelled(true);
        }
    }

    /** Revisa también los inventarios heredados al entrar, sin tocar el evento de login. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (oversizeEnabled() && !player.hasPermission(BYPASS)) {
            scheduleSanitize(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        windows.remove(id);
        deferredSplitWarnings.remove(id);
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
        int seconds = boundedConfigInt("protection.ender-pearls.cooldown-seconds", 0, 0, 86_400);
        if (seconds > 0) {
            // Usa long antes de convertir: un valor YAML extremo no debe desbordar los ticks.
            int cooldownTicks = (int) Math.min(Integer.MAX_VALUE, (long) seconds * 20L);
            // Cooldown nativo del objeto: el cliente lo muestra y el servidor lo aplica sin cancelar eventos.
            player.setCooldown(Material.ENDER_PEARL, cooldownTicks);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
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

    /**
     * La corrección nunca se hace dentro del evento (evita duplicaciones): se revisa el inventario real del jugador
     * en el siguiente tick, una sola vez por jugador.
     */
    private void scheduleSanitize(Player player) {
        if (!sanitizing.add(player.getUniqueId())) {
            return;
        }
        UUID id = player.getUniqueId();
        later(() -> {
            sanitizing.remove(id);
            Player online = Bukkit.getPlayer(id);
            if (online != null && !online.hasPermission(BYPASS) && oversizeEnabled()) {
                sanitize(online);
            }
        }, 1L);
    }

    /**
     * Revisa el inventario principal, la armadura, la mano secundaria y el cursor. Con {@code split-oversized} divide
     * las pilas anómalas en pilas válidas sin perder ni crear unidades; sin él, solo las detecta y registra.
     */
    private void sanitize(Player player) {
        boolean doSplit = cfg().getBoolean("protection.items.split-oversized", true);
        PlayerInventory inventory = player.getInventory();
        ItemStack[] storage = inventory.getStorageContents();
        ItemStack[] armor = inventory.getArmorContents();
        ItemStack offHand = inventory.getItemInOffHand();
        ItemStack cursor = player.getItemOnCursor();
        List<ItemStack> extra = new ArrayList<>();
        int[] splitBudget = {MAX_EXTRA_STACKS_PER_SCAN};
        boolean storageChanged = scan(player, storage, doSplit, extra, splitBudget);
        boolean armorChanged = scan(player, armor, doSplit, extra, splitBudget);
        boolean offHandChanged = false;
        if (isOversized(offHand)) {
            report(player, offHand);
            if (doSplit && canSplitSafely(offHand, splitBudget[0])) {
                List<ItemStack> parts = split(offHand);
                splitBudget[0] -= parts.size();
                extra.addAll(parts);
                oversizeSplits++;
                offHandChanged = true;
            } else if (doSplit) {
                warnDeferredSplit(player, offHand);
            }
        }
        boolean cursorChanged = false;
        if (isOversized(cursor)) {
            report(player, cursor);
            if (doSplit && canSplitSafely(cursor, splitBudget[0])) {
                List<ItemStack> parts = split(cursor);
                splitBudget[0] -= parts.size();
                extra.addAll(parts);
                oversizeSplits++;
                cursorChanged = true;
            } else if (doSplit) {
                warnDeferredSplit(player, cursor);
            }
        }
        if (storageChanged) {
            inventory.setStorageContents(storage);
        }
        if (armorChanged) {
            inventory.setArmorContents(armor);
        }
        if (offHandChanged) {
            inventory.setItemInOffHand(offHand);
        }
        if (cursorChanged) {
            player.setItemOnCursor(cursor);
        }
        if (extra.isEmpty()) {
            return;
        }
        // Los sobrantes se entregan al inventario; si otro plugin cancela el drop, se usa el ender chest.
        Map<Integer, ItemStack> leftovers = inventory.addItem(extra.toArray(new ItemStack[0]));
        boolean storedInEnderChest = false;
        long unrecoveredAmount = 0L;
        String unrecoveredType = null;
        for (ItemStack rest : leftovers.values()) {
            boolean dropped = false;
            try {
                var entity = player.getWorld().dropItem(player.getLocation(), rest);
                dropped = entity != null && entity.isValid();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "No se pudo soltar un sobrante de " + rest.getType()
                        + " para " + player.getName(), ex);
            }
            if (dropped) {
                continue;
            }
            try {
                Map<Integer, ItemStack> enderLeftovers = player.getEnderChest().addItem(rest);
                if (enderLeftovers.isEmpty()) {
                    storedInEnderChest = true;
                } else {
                    for (ItemStack remaining : enderLeftovers.values()) {
                        unrecoveredAmount += remaining.getAmount();
                        if (unrecoveredType == null) unrecoveredType = remaining.getType().name();
                    }
                }
            } catch (RuntimeException ex) {
                unrecoveredAmount += rest.getAmount();
                if (unrecoveredType == null) unrecoveredType = rest.getType().name();
                plugin.getLogger().log(Level.SEVERE, "Fallo al devolver un sobrante a " + player.getName(), ex);
            }
        }
        if (storedInEnderChest) {
            plugin.messenger().send(player, "player.items.returned-to-enderchest");
        }
        if (unrecoveredAmount > 0L) {
            plugin.getLogger().severe("No se pudieron recuperar " + unrecoveredAmount + " objetos (" + unrecoveredType
                    + ") de " + player.getName() + ": inventario y ender chest llenos o spawn cancelado.");
            plugin.messenger().error(player, "errors.internal");
        }
    }

    /** Recorre una lista de huecos: registra cada pila anómala y, si se pide, la reduce y acumula el resto en {@code extra}. */
    private boolean scan(Player player, ItemStack[] slots, boolean doSplit, List<ItemStack> extra, int[] splitBudget) {
        boolean changed = false;
        for (ItemStack stack : slots) {
            if (isOversized(stack)) {
                report(player, stack);
                if (doSplit && canSplitSafely(stack, splitBudget[0])) {
                    List<ItemStack> parts = split(stack);
                    splitBudget[0] -= parts.size();
                    extra.addAll(parts);
                    oversizeSplits++;
                    changed = true;
                } else if (doSplit) {
                    warnDeferredSplit(player, stack);
                }
            }
        }
        return changed;
    }

    /** Evita crear miles o millones de objetos a partir de un único stack corrupto. */
    private static boolean canSplitSafely(ItemStack stack, int remainingBudget) {
        int max = stack.getMaxStackSize();
        if (max <= 0 || stack.getAmount() <= max) {
            return false;
        }
        long additionalStacks = (stack.getAmount() - 1L) / max;
        return additionalStacks <= MAX_EXTRA_STACKS_PER_ITEM && additionalStacks <= remainingBudget;
    }

    /** Informa una sola vez por jugador cuando una pila es demasiado grande para dividirla de forma segura. */
    private void warnDeferredSplit(Player player, ItemStack stack) {
        if (deferredSplitWarnings.add(player.getUniqueId())) {
            plugin.getLogger().warning("[Protección] Se omitió la división automática de un stack anómalo de "
                    + stack.getType().name() + " en " + player.getName() + ": supera el límite seguro por pila o se agotó el presupuesto de esta revisión (máximo "
                    + MAX_EXTRA_STACKS_PER_SCAN + " pilas adicionales). El stack se dejó intacto para evitar "
                    + "un consumo excesivo de memoria; requiere revisión manual.");
        }
    }

    /**
     * Reduce {@code stack} a su máximo y devuelve las pilas adicionales (cada una dentro del máximo) que contienen
     * el resto exacto de unidades.
     */
    private static List<ItemStack> split(ItemStack stack) {
        int max = stack.getMaxStackSize();
        int remaining = stack.getAmount() - max;
        stack.setAmount(max);
        List<ItemStack> extra = new ArrayList<>();
        while (remaining > 0) {
            ItemStack part = stack.clone();
            int size = Math.min(max, remaining);
            part.setAmount(size);
            extra.add(part);
            remaining -= size;
        }
        return extra;
    }

    private void report(Player player, ItemStack stack) {
        oversizeDetected++;
        int amount = stack.getAmount();
        int max = stack.getMaxStackSize();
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

    /** La recogida no se modifica en el evento: se revisa el inventario real en el siguiente tick. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || !oversizeEnabled() || player.hasPermission(BYPASS)) {
            return;
        }
        if (isOversized(event.getItem().getItemStack())) {
            scheduleSanitize(player);
        }
    }
}
