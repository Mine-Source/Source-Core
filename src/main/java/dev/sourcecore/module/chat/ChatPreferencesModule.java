package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import dev.sourcecore.storage.PlayerData;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;

/** Enforces per-player public chat preferences in the standard Bukkit chat pipeline. */
@SuppressWarnings("deprecation")
public final class ChatPreferencesModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private volatile boolean enabled = true;

    public ChatPreferencesModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-preferences"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        enabled = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
    }

    @Override public void reload() { }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!enabled) return;
        UUID id = event.getPlayer().getUniqueId();
        PlayerData data = plugin.players().get(id);
        if (data == null || data.chatEnabled()) return;
        event.setCancelled(true);
        Player player = event.getPlayer();
        plugin.runSync(() -> {
            if (player.isOnline()) plugin.messenger().send(player, "chat.preferences.public-disabled");
        });
    }
}
