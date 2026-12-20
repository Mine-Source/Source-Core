package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mention notifications migrated from SourceChat; preference-aware and main-thread safe. */
@SuppressWarnings("deprecation")
public final class ChatMentionsModule implements Module, Listener {
    private static final Pattern MENTION = Pattern.compile("(?<![A-Za-z0-9_])@([A-Za-z0-9_]{1,16})(?![A-Za-z0-9_])");
    private final SourceCorePlugin plugin;
    private volatile boolean enabled;
    private volatile boolean everyoneEnabled;

    public ChatMentionsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-mentions"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("chat.yml");
        enabled = config.getBoolean("mentions.enabled", true);
        everyoneEnabled = config.getBoolean("mentions.everyone-enabled", false);
    }

    @Override
    public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!enabled) return;
        String message = event.getMessage();
        if (message == null || message.isBlank() || message.length() > 512) return;
        UUID senderId = event.getPlayer().getUniqueId();
        String senderName = event.getPlayer().getName();
        boolean everyone = everyoneEnabled && message.toLowerCase(Locale.ROOT).matches("(?s).*\\B@everyone\\b.*");
        Set<String> mentionedNames = new LinkedHashSet<>();
        Matcher matcher = MENTION.matcher(message);
        while (matcher.find() && mentionedNames.size() < 50) {
            String name = matcher.group(1);
            if (!name.equalsIgnoreCase("everyone")) mentionedNames.add(name.toLowerCase(Locale.ROOT));
        }
        if (mentionedNames.isEmpty() && !everyone) return;
        plugin.runSync(() -> {
            Player sender = Bukkit.getPlayer(senderId);
            if (sender == null || !sender.isOnline()) return;
            boolean broadcastMention = everyone && sender.hasPermission("sourcecore.chat.mention.everyone");
            for (Player target : Bukkit.getOnlinePlayers()) {
                if (target.getUniqueId().equals(senderId)) continue;
                if (!broadcastMention && !mentionedNames.contains(target.getName().toLowerCase(Locale.ROOT))) continue;
                PlayerData preferences = plugin.players().get(target.getUniqueId());
                if (preferences != null && !preferences.notifications()) continue;
                Component notice = plugin.messenger().component(target, "chat.mention.received",
                        Messenger.p("player", senderName)).clickEvent(ClickEvent.runCommand("/msg " + senderName + " "));
                target.sendMessage(notice);
                if (preferences == null || preferences.sounds()) {
                    target.playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.6f);
                }
            }
        });
    }
}
