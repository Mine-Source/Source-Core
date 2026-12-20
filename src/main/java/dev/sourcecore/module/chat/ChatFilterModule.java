package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Locale;
import java.text.Normalizer;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Configurable, bounded chat filtering that leaves the normal Bukkit chat pipeline intact. */
@SuppressWarnings("deprecation")
public final class ChatFilterModule implements Module, Listener {
    private static final Pattern LINKS = Pattern.compile("(?i)(https?://|www\\.)\\S+");
    private final SourceCorePlugin plugin;
    private final Set<UUID> bypass = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, MessageState> messageStates = new ConcurrentHashMap<>();
    private volatile List<String> blockedWords = List.of();
    private volatile List<String> normalizedBlockedWords = List.of();
    private volatile boolean enabled;
    private volatile boolean blockLinks;
    private volatile int maxLength;
    private volatile int capsThreshold;
    private volatile int capsMinLetters;
    private volatile long messageCooldown;
    private volatile long duplicateWindow;
    private volatile String blockedMessage;
    private BukkitTask bypassRefreshTask;

    private record MessageState(String normalized, long lastSentAt) { }

    public ChatFilterModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-filters"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        var config = plugin.configs().get("chat.yml");
        enabled = config.getBoolean("enabled", true);
        blockLinks = config.getBoolean("block-links", false);
        maxLength = Math.max(64, Math.min(512, config.getInt("max-message-length", 256)));
        capsThreshold = Math.max(50, Math.min(100, config.getInt("caps-threshold-percent", 80)));
        capsMinLetters = Math.max(3, Math.min(100, config.getInt("caps-min-letters", 12)));
        messageCooldown = Math.max(0, Math.min(10_000, config.getLong("message-cooldown-ms", 500)));
        duplicateWindow = Math.max(0, Math.min(30_000, config.getLong("duplicate-window-ms", 3000)));
        blockedMessage = config.getString("blocked-message", "Tu mensaje fue bloqueado por el filtro de chat (<reason>).")
                .replaceAll("<[^>]+>", "");
        int maxBlockedWords = Math.max(1, Math.min(6000, config.getInt("max-blocked-words", 6000)));
        blockedWords = config.getStringList("blocked-words").stream()
                .map(value -> value.toLowerCase(Locale.ROOT).trim())
                .filter(value -> !value.isBlank() && value.length() <= 64).distinct().limit(maxBlockedWords).toList();
        normalizedBlockedWords = blockedWords.stream().map(ChatFilterModule::normalizeForFilter)
                .filter(value -> !value.isBlank()).distinct().toList();
        for (Player player : Bukkit.getOnlinePlayers()) refreshBypass(player);
        plugin.services().register(ChatFilterModule.class, this, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        bypassRefreshTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) refreshBypass(player);
        }, 1200L, 1200L);
    }

    @Override
    public void disable() {
        enabled = false;
        if (bypassRefreshTask != null) {
            bypassRefreshTask.cancel();
            bypassRefreshTask = null;
        }
        HandlerList.unregisterAll(this);
        plugin.services().unregisterOwner(id());
        bypass.clear();
        messageStates.clear();
    }

    private void refreshBypass(Player player) {
        if (player.hasPermission("sourcecore.chat.filter.bypass")) bypass.add(player.getUniqueId());
        else bypass.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        String reason = rejectionReason(event.getPlayer().getUniqueId(), event.getMessage());
        if (reason == null) return;
        event.setCancelled(true);
        Player player = event.getPlayer();
        plugin.runSync(() -> {
            if (player.isOnline()) player.sendMessage(Component.text(
                    blockedMessage.replace("<reason>", reason), NamedTextColor.RED));
        });
    }

    /** Shared check for normal chat and SourceCore's explicit channel/staff chat commands. */
    public boolean accept(UUID playerId, String message) {
        return rejectionReason(playerId, message) == null;
    }

    private String rejectionReason(UUID id, String message) {
        if (!enabled || bypass.contains(id)) return null;
        // Cosmetic/legacy formatting must not alter length, link, word, caps or duplicate checks.
        String plain = ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', message));
        if (plain == null) plain = "";
        String lower = plain.toLowerCase(Locale.ROOT);
        String normalized = plain.length() > maxLength ? "" : normalizeForFilter(plain);
        String reason = null;
        if (plain.length() > maxLength) reason = "length";
        else if (blockLinks && LINKS.matcher(plain).find()) reason = "link";
        else if (normalizedBlockedWords.stream().anyMatch(normalized::contains)) reason = "blocked-word";
        else if (tooManyCaps(plain)) reason = "caps";
        long now = System.currentTimeMillis();
        MessageState previous = messageStates.get(id);
        if (reason == null && previous != null) {
            if (messageCooldown > 0 && now - previous.lastSentAt() < messageCooldown) reason = "rate";
            else if (duplicateWindow > 0 && previous.normalized().equals(normalized)
                    && now - previous.lastSentAt() < duplicateWindow) reason = "duplicate";
        }
        if (reason == null) messageStates.put(id, new MessageState(normalized, now));
        return reason;
    }

    /**
     * Accent- and leet-insensitive comparison. Punctuation and separators are discarded so
     * simple obfuscations such as b.a.d, b@d and b4d cannot bypass a literal blocked-word entry.
     * The input is bounded by maxLength before this method is called.
     */
    private static String normalizeForFilter(String input) {
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        StringBuilder normalized = new StringBuilder(Math.min(512, decomposed.length()));
        for (int i = 0; i < decomposed.length() && normalized.length() < 512; i++) {
            char value = decomposed.charAt(i);
            if (Character.getType(value) == Character.NON_SPACING_MARK
                    || Character.getType(value) == Character.COMBINING_SPACING_MARK
                    || Character.getType(value) == Character.ENCLOSING_MARK) continue;
            char mapped = switch (value) {
                case '0' -> 'o';
                case '1', '!' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '
        int letters = 0;
        int upper = 0;
        for (int i = 0; i < message.length(); i++) {
            char value = message.charAt(i);
            if (Character.isLetter(value)) {
                letters++;
                if (Character.isUpperCase(value)) upper++;
            }
        }
        return letters >= capsMinLetters && upper * 100 / letters >= capsThreshold;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        refreshBypass(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        bypass.remove(id);
        messageStates.remove(id);
    }
}
 -> 's';
                case '7' -> 't';
                case '8' -> 'b';
                default -> value;
            };
            if (Character.isLetterOrDigit(mapped)) normalized.append(mapped);
        }
        return normalized.toString();
    }

    private boolean tooManyCaps(String message) {
        int letters = 0;
        int upper = 0;
        for (int i = 0; i < message.length(); i++) {
            char value = message.charAt(i);
            if (Character.isLetter(value)) {
                letters++;
                if (Character.isUpperCase(value)) upper++;
            }
        }
        return letters >= capsMinLetters && upper * 100 / letters >= capsThreshold;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        refreshBypass(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        bypass.remove(id);
        messageStates.remove(id);
    }
}
