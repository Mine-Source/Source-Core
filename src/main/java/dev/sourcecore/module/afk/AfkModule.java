package dev.sourcecore.module.afk;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.AfkEnterEvent;
import dev.sourcecore.api.event.AfkExitEvent;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detección de inactividad basada en marcas de tiempo: los eventos solo actualizan un mapa y una única
 * tarea programada revisa a todos los jugadores cada pocos segundos (sin tareas por jugador).
 */
public final class AfkModule extends AbstractModule implements Listener {

    public static final String EXEMPT_PERMISSION = "sourcecore.afk.exempt";

    private final Map<UUID, Long> lastActivity = new ConcurrentHashMap<>();
    private final Map<UUID, Long> afkSince = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> transitioning = ConcurrentHashMap.newKeySet();
    /** Nombre de lista que había antes de aplicar el prefijo y el que se aplicó (para no pisar a otros plugins). */
    private final Map<UUID, Component> previousListName = new ConcurrentHashMap<>();
    private final Map<UUID, Component> appliedListName = new ConcurrentHashMap<>();
    private BukkitTask checkTask;

    public AfkModule(SourceCorePlugin plugin) {
        super(plugin, "afk");
    }

    @Override
    protected void start() {
        long now = System.nanoTime();
        for (Player player : Bukkit.getOnlinePlayers()) {
            lastActivity.put(player.getUniqueId(), now);
        }
        listen(this);
        commands(new AfkCommand());
        scheduleCheck();
    }

    @Override
    protected void stop() {
        cancelTask(checkTask);
        for (Map.Entry<UUID, Long> entry : new java.util.HashMap<>(afkSince).entrySet()) {
            UUID id = entry.getKey();
            if (!transitioning.add(id)) {
                afkSince.remove(id);
                continue;
            }
            try {
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    clearVisual(player);
                    Bukkit.getPluginManager().callEvent(new AfkExitEvent(player,
                            Math.max(0L, (System.nanoTime() - entry.getValue()) / 1_000_000L)));
                }
                afkSince.remove(id);
            } finally {
                transitioning.remove(id);
            }
        }
        lastActivity.clear();
        previousListName.clear();
        appliedListName.clear();
        checkTask = null;
    }

    @Override
    public void reload() {
        // Reprogramar sin desactivar el módulo: recargar no debe borrar estados AFK ni su tiempo acumulado.
        cancelTask(checkTask);
        scheduleCheck();
        boolean showPrefix = cfgBool("afk.visual.tab-prefix", true);
        for (UUID id : afkSince.keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) {
                continue;
            }
            clearVisual(player);
            if (showPrefix) {
                applyVisual(player);
            }
        }
    }

    private void scheduleCheck() {
        long interval = Math.max(1, cfgInt("afk.check-interval-seconds", 5)) * 20L;
        checkTask = repeat(this::check, interval, interval);
    }

    // ---- Estado ----

    public boolean isAfk(Player player) {
        return afkSince.containsKey(player.getUniqueId());
    }

    public long idleMillis(Player player) {
        Long last = lastActivity.get(player.getUniqueId());
        return last == null ? 0L : Math.max(0L, (System.nanoTime() - last) / 1_000_000L);
    }

    public boolean setAfk(Player player, boolean afk, boolean automatic) {
        if (!isActive()) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (!transitioning.add(id)) {
            return false;
        }
        try {
            if (afk == isAfk(player)) {
                return true;
            }
            if (afk) {
                AfkEnterEvent event = new AfkEnterEvent(player, automatic);
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled()) {
                    // Evita volver a disparar el evento cancelado en cada ciclo de comprobación.
                    lastActivity.put(id, System.nanoTime());
                    return false;
                }
                // Un listener puede desactivar el módulo o el jugador puede desconectarse durante el evento.
                if (!isActive() || !player.isOnline()) {
                    return false;
                }
                afkSince.put(id, System.nanoTime());
                applyVisual(player);
                announce(player, "afk.now-afk", "afk.self-now-afk");
            } else {
                Long since = afkSince.remove(id);
                lastActivity.put(id, System.nanoTime());
                clearVisual(player);
                Bukkit.getPluginManager().callEvent(new AfkExitEvent(player,
                        since == null ? 0L : Math.max(0L, (System.nanoTime() - since) / 1_000_000L)));
                announce(player, "afk.no-longer-afk", "afk.self-no-longer-afk");
            }
            return true;
        } finally {
            transitioning.remove(id);
        }
    }

    private void announce(Player player, String publicKey, String privateKey) {
        // El jugador afectado recibe siempre su confirmación en privado; nunca se duplica
        // su propio cambio de estado como si fuera un anuncio dirigido a los demás.
        plugin.messenger().sendRaw(player, privateKey, Messenger.p("player", player.getName()));
        if (!cfgBool("afk.broadcast", true)) {
            return;
        }
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(player)) {
                continue;
            }
            var data = plugin.players().get(other.getUniqueId());
            if (data != null && !data.notifications()) {
                continue;
            }
            plugin.messenger().sendRaw(other, publicKey, Messenger.p("player", player.getName()));
        }
        Bukkit.getConsoleSender().sendMessage(plugin.messenger().component(Bukkit.getConsoleSender(), publicKey,
                Messenger.p("player", player.getName())));
    }

    private void applyVisual(Player player) {
        if (cfgBool("afk.visual.tab-prefix", true)) {
            Component before = player.playerListName();
            Component base = before == null ? Component.text(player.getName()) : before;
            Component applied = plugin.messenger().component(player, "afk.tab-prefix").append(base);
            // ConcurrentHashMap no admite null; el componente por defecto se traduce a null al restaurar.
            previousListName.put(player.getUniqueId(), base);
            appliedListName.put(player.getUniqueId(), applied);
            player.playerListName(applied);
        }
    }

    /** Restaura el nombre de lista anterior solo si nadie más lo cambió mientras estaba AFK. */
    private void clearVisual(Player player) {
        Component applied = appliedListName.remove(player.getUniqueId());
        Component before = previousListName.remove(player.getUniqueId());
        if (applied == null) {
            return;
        }
        if (applied.equals(player.playerListName())) {
            player.playerListName(before == null || before.equals(Component.text(player.getName())) ? null : before);
        }
    }

    // ---- Revisión periódica ----

    private void check() {
        long timeoutNanos = Math.max(10, cfgInt("afk.timeout-seconds", 300)) * 1_000_000_000L;
        long now = System.nanoTime();
        boolean exemptCreative = cfgBool("afk.exempt-creative", false);
        boolean exemptSpectator = cfgBool("afk.exempt-spectator", true);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isAfk(player) || player.hasPermission(EXEMPT_PERMISSION)) {
                continue;
            }
            switch (player.getGameMode()) {
                case SPECTATOR -> {
                    if (exemptSpectator) {
                        continue;
                    }
                }
                case CREATIVE -> {
                    if (exemptCreative) {
                        continue;
                    }
                }
                default -> {
                }
            }
            if (cfgBool("afk.exempt-vehicle", false) && player.isInsideVehicle()) {
                continue;
            }
            Long last = lastActivity.get(player.getUniqueId());
            if (last != null && now - last >= timeoutNanos) {
                setAfk(player, true, true);
            }
        }
    }

    // ---- Seguimiento de actividad ----

    private void activity(Player player) {
        lastActivity.put(player.getUniqueId(), System.nanoTime());
        if (isAfk(player)) {
            setAfk(player, false, true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        // Un intento de movimiento cancelado no desplazó al jugador y no debe reiniciar el AFK.
        if (event.isCancelled()) {
            return;
        }
        var from = event.getFrom();
        var to = event.getTo();
        if (to == null) {
            activity(player);
            return;
        }
        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        boolean moved = from.getWorld() != to.getWorld() || dx * dx + dy * dy + dz * dz > 0.0001;
        float yawDelta = Math.abs(from.getYaw() - to.getYaw());
        yawDelta = Math.min(yawDelta, 360.0f - yawDelta);
        boolean rotated = cfgBool("afk.detect-rotation", true)
                && (yawDelta > 1.0f || Math.abs(from.getPitch() - to.getPitch()) > 1.0f);
        if (moved || rotated) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncPlayerChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastActivity.put(id, System.nanoTime());
        if (afkSince.containsKey(id)) {
            onMainThread(() -> {
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    setAfk(player, false, true);
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage().trim().toLowerCase(java.util.Locale.ROOT);
        if (message.startsWith("/")) {
            message = message.substring(1);
        }
        int separator = message.indexOf(' ');
        if (separator >= 0) {
            message = message.substring(0, separator);
        }
        int namespace = message.lastIndexOf(':');
        if (namespace >= 0) {
            message = message.substring(namespace + 1);
        }
        if (!message.equals("afk")) {
            activity(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlace(BlockPlaceEvent event) {
        activity(event.getPlayer());
    }

    // Las acciones de inventario y de interacción también son actividad real:
    // abrir el inventario con E, mover objetos, soltar, cambiar de mano, consumir o pescar
    // no deben dejar al jugador marcado como AFK por permanecer quieto.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrop(PlayerDropItemEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHeld(PlayerItemHeldEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConsume(PlayerItemConsumeEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            activity(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAnimation(PlayerAnimationEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFish(PlayerFishEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        lastActivity.put(event.getPlayer().getUniqueId(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        boolean ownsTransition = transitioning.add(id);
        try {
            Long since = afkSince.get(id);
            if (ownsTransition && since != null) {
                Bukkit.getPluginManager().callEvent(new AfkExitEvent(player,
                        Math.max(0L, (System.nanoTime() - since) / 1_000_000L)));
            }
            lastActivity.remove(id);
            afkSince.remove(id);
            previousListName.remove(id);
            appliedListName.remove(id);
        } finally {
            if (ownsTransition) {
                transitioning.remove(id);
            }
        }
    }

    // ---- /afk ----

    private final class AfkCommand extends SimpleCommand {
        AfkCommand() {
            super(AfkModule.this.plugin, "afk", "sourcecore.afk");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target;
            if (args.length >= 1) {
                if (!sender.hasPermission("sourcecore.afk.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                target = findOnline(sender, args[0]);
                if (target == null) {
                    return;
                }
            } else {
                target = requirePlayer(sender);
                if (target == null) {
                    return;
                }
            }
            if (!setAfk(target, !isAfk(target), false)) {
                plugin.messenger().error(sender, "afk.cancelled");
            }
        }

        @Override
        protected java.util.List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1 && sender.hasPermission("sourcecore.afk.others")) {
                return onlineNames(sender, args[0]);
            }
            return java.util.List.of();
        }
    }
}
