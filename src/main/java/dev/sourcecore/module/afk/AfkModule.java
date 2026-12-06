package dev.sourcecore.module.afk;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.AfkEnterEvent;
import dev.sourcecore.api.event.AfkExitEvent;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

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
    /** Nombre de lista que había antes de aplicar el prefijo y el que se aplicó (para no pisar a otros plugins). */
    private final Map<UUID, Component> previousListName = new ConcurrentHashMap<>();
    private final Map<UUID, Component> appliedListName = new ConcurrentHashMap<>();

    public AfkModule(SourceCorePlugin plugin) {
        super(plugin, "afk");
    }

    @Override
    protected void start() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            lastActivity.put(player.getUniqueId(), now);
        }
        listen(this);
        commands(new AfkCommand());
        long interval = Math.max(1, cfgInt("afk.check-interval-seconds", 5)) * 20L;
        repeat(this::check, interval, interval);
    }

    @Override
    protected void stop() {
        for (UUID id : afkSince.keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                clearVisual(player);
            }
        }
        afkSince.clear();
        lastActivity.clear();
        previousListName.clear();
        appliedListName.clear();
    }

    @Override
    public void reload() {
        // El intervalo cambia con la configuración: se reprograma la tarea.
        plugin.modules().disable(id());
        plugin.modules().enable(id());
    }

    // ---- Estado ----

    public boolean isAfk(Player player) {
        return afkSince.containsKey(player.getUniqueId());
    }

    public long idleMillis(Player player) {
        Long last = lastActivity.get(player.getUniqueId());
        return last == null ? 0L : Math.max(0L, System.currentTimeMillis() - last);
    }

    public boolean setAfk(Player player, boolean afk, boolean automatic) {
        if (afk == isAfk(player)) {
            return true;
        }
        if (afk) {
            AfkEnterEvent event = new AfkEnterEvent(player, automatic);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                return false;
            }
            afkSince.put(player.getUniqueId(), System.currentTimeMillis());
            applyVisual(player);
            announce(player, "afk.now-afk");
        } else {
            Long since = afkSince.remove(player.getUniqueId());
            lastActivity.put(player.getUniqueId(), System.currentTimeMillis());
            clearVisual(player);
            Bukkit.getPluginManager().callEvent(new AfkExitEvent(player,
                    since == null ? 0L : System.currentTimeMillis() - since));
            announce(player, "afk.no-longer-afk");
        }
        return true;
    }

    private void announce(Player player, String key) {
        if (!cfgBool("afk.broadcast", true)) {
            return;
        }
        for (Player other : Bukkit.getOnlinePlayers()) {
            var data = plugin.players().get(other.getUniqueId());
            boolean muted = data != null && !data.notifications();
            if (muted && !other.equals(player)) {
                continue;
            }
            plugin.messenger().sendRaw(other, key, Messenger.p("player", player.getName()));
        }
        Bukkit.getConsoleSender().sendMessage(plugin.messenger().component(Bukkit.getConsoleSender(), key,
                Messenger.p("player", player.getName())));
    }

    private void applyVisual(Player player) {
        if (cfgBool("afk.visual.tab-prefix", true)) {
            Component before = player.playerListName();
            Component applied = plugin.messenger().component(player, "afk.tab-prefix").append(before);
            previousListName.put(player.getUniqueId(), before);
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
        long timeout = Math.max(10, cfgInt("afk.timeout-seconds", 300)) * 1000L;
        long now = System.currentTimeMillis();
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
            if (last != null && now - last >= timeout) {
                setAfk(player, true, true);
            }
        }
    }

    // ---- Seguimiento de actividad ----

    private void activity(Player player) {
        lastActivity.put(player.getUniqueId(), System.currentTimeMillis());
        if (isAfk(player)) {
            setAfk(player, false, true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var from = event.getFrom();
        var to = event.getTo();
        boolean moved = from.getBlockX() != to.getBlockX() || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ();
        boolean rotated = cfgBool("afk.detect-rotation", true)
                && (Math.abs(from.getYaw() - to.getYaw()) > 1.0f || Math.abs(from.getPitch() - to.getPitch()) > 1.0f);
        if (moved || rotated) {
            activity(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastActivity.put(id, System.currentTimeMillis());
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
        String message = event.getMessage().toLowerCase(java.util.Locale.ROOT);
        if (message.equals("/afk") || message.startsWith("/afk ")) {
            return;
        }
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        activity(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        lastActivity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastActivity.remove(id);
        afkSince.remove(id);
        previousListName.remove(id);
        appliedListName.remove(id);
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
