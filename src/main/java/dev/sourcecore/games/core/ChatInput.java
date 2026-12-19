package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Pide un valor escrito en el chat (nombre de comando, hora). Reglas:
 * - el mensaje no llega al chat público;
 * - "cancelar" anula la petición;
 * - pasan 60 s sin respuesta: se anula sola;
 * - si la entrada no es válida, se vuelve a pedir (el handler devuelve false);
 * - solo una petición a la vez por jugador.
 */
public final class ChatInput implements Listener {

    private static final long TIMEOUT_TICKS = 20L * 60;

    private final SourceGamesRuntime plugin;
    private final Map<UUID, Pending> waiting = new ConcurrentHashMap<>();

    public ChatInput(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    /** onInput devuelve true cuando la entrada fue aceptada; afterwards se ejecuta al terminar o cancelar. */
    public void ask(Player p, String promptKey, Function<String, Boolean> onInput, Runnable afterwards) {
        UUID id = p.getUniqueId();
        cancelWaiting(id);
        Pending pending = new Pending(onInput, afterwards);
        waiting.put(id, pending);
        plugin.messages().send(p, promptKey);
        pending.timeout = Bukkit.getScheduler().runTaskLater(plugin.core(), () -> {
            if (waiting.remove(id, pending) && p.isOnline()) {
                plugin.messages().send(p, "input.timeout");
            }
        }, TIMEOUT_TICKS);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!waiting.containsKey(id)) return;
        e.setCancelled(true);
        String text = e.getMessage();
        Bukkit.getScheduler().runTask(plugin.core(), () -> finish(id, text));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        cancelWaiting(e.getPlayer().getUniqueId());
    }

    private void finish(UUID id, String text) {
        Pending pending = waiting.get(id);
        Player p = Bukkit.getPlayer(id);
        if (pending == null || p == null) return;
        String t = text.trim();
        if (t.equalsIgnoreCase("cancelar") || t.equalsIgnoreCase("cancel")) {
            cancelWaiting(id);
            plugin.messages().send(p, "input.cancelled");
            pending.afterwards.run();
            return;
        }
        if (Boolean.TRUE.equals(pending.onInput.apply(t))) {
            cancelWaiting(id);
            pending.afterwards.run();
        }
    }

    private void cancelWaiting(UUID id) {
        Pending old = waiting.remove(id);
        if (old != null && old.timeout != null) old.timeout.cancel();
    }

    private static final class Pending {
        final Function<String, Boolean> onInput;
        final Runnable afterwards;
        BukkitTask timeout;

        Pending(Function<String, Boolean> onInput, Runnable afterwards) {
            this.onInput = onInput;
            this.afterwards = afterwards;
        }
    }
}
