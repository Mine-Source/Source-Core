package dev.sourcecore.gui;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Entrada de texto mediante el chat: el siguiente mensaje del jugador se captura (sin que lo vean
 * los demás) y se entrega al callback en el hilo principal. "cancelar" o "cancel" aborta la entrada.
 */
public final class InputManager implements Listener {

    private static final int TIMEOUT_TICKS = 20 * 60;

    private record Prompt(Consumer<String> onInput, Runnable onCancel, BukkitTask timeout) {
    }

    private final SourceCorePlugin plugin;
    private final Map<UUID, Prompt> pending = new ConcurrentHashMap<>();

    public InputManager(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isWaiting(Player player) {
        return pending.containsKey(player.getUniqueId());
    }

    /** Solicita texto al jugador. Debe llamarse desde el hilo principal. */
    public void prompt(Player player, String promptKey, Consumer<String> onInput, Runnable onCancel) {
        cancel(player, false);
        player.closeInventory();
        BukkitTask timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Prompt removed = pending.remove(player.getUniqueId());
            if (removed != null) {
                plugin.messenger().send(player, "gui.input.timeout");
                removed.onCancel().run();
            }
        }, TIMEOUT_TICKS);
        pending.put(player.getUniqueId(), new Prompt(onInput, onCancel, timeout));
        plugin.messenger().send(player, "gui.input.prompt", Messenger.c("what", plugin.messenger().component(player, promptKey)));
        plugin.messenger().sendRaw(player, "gui.input.hint");
    }

    public void cancel(Player player, boolean runCallback) {
        Prompt prompt = pending.remove(player.getUniqueId());
        if (prompt != null) {
            prompt.timeout().cancel();
            if (runCallback) {
                prompt.onCancel().run();
            }
        }
    }

    public void shutdown() {
        for (Prompt prompt : pending.values()) {
            prompt.timeout().cancel();
        }
        pending.clear();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Prompt prompt = pending.remove(event.getPlayer().getUniqueId());
        if (prompt == null) {
            return;
        }
        event.setCancelled(true);
        prompt.timeout().cancel();
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        Player player = event.getPlayer();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (text.equalsIgnoreCase("cancelar") || text.equalsIgnoreCase("cancel") || text.isEmpty()) {
                    plugin.messenger().send(player, "gui.input.cancelled");
                    prompt.onCancel().run();
                } else {
                    prompt.onInput().accept(text);
                }
            });
        } catch (IllegalPluginAccessException ignored) {
            // El servidor puede estar apagándose mientras llega el último mensaje de chat.
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer(), false);
    }
}
