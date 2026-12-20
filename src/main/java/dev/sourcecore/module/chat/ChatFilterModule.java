package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.ArrayList;
import java.util.Arrays;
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
    private volatile int maxBlockedWords;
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
        reload();
        plugin.services().register(ChatFilterModule.class, this, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new FilterCommand());
        plugin.commands().syncPlayers();
        bypassRefreshTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) refreshBypass(player);
        }, 1200L, 1200L);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("chat.yml");
        enabled = config.getBoolean("enabled", true);
        blockLinks = config.getBoolean("block-links", false);
        maxLength = Math.max(64, Math.min(512, config.getInt("max-message-length", 256)));
        capsThreshold = Math.max(50, Math.min(100, config.getInt("caps-threshold-percent", 80)));
        capsMinLetters = Math.max(3, Math.min(100, config.getInt("caps-min-letters", 12)));
        messageCooldown = Math.max(0, Math.min(10_000, config.getLong("message-cooldown-ms", 500)));
        duplicateWindow = Math.max(0, Math.min(30_000, config.getLong("duplicate-window-ms", 3000)));
        blockedMessage = config.getString("blocked-message", "Tu mensaje fue bloqueado por el filtro de chat (<reason>).")
                .replaceAll("<(?!reason>)[^>]+>", "");
        maxBlockedWords = Math.max(1, Math.min(6000, config.getInt("max-blocked-words", 6000)));
        blockedWords = config.getStringList("blocked-words").stream()
                .map(value -> value.toLowerCase(Locale.ROOT).trim())
                .filter(value -> !value.isBlank() && value.length() <= 64).distinct().limit(maxBlockedWords).toList();
        normalizedBlockedWords = blockedWords.stream().map(ChatFilterModule::normalizeForWordFilter)
                .filter(value -> !value.isBlank()).distinct().toList();
        for (Player player : Bukkit.getOnlinePlayers()) refreshBypass(player);
    }

    @Override
    public void disable() {
        enabled = false;
        if (bypassRefreshTask != null) {
            bypassRefreshTask.cancel();
            bypassRefreshTask = null;
        }
        plugin.commands().unregisterAll(id());
        plugin.commands().syncPlayers();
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
        return rejectionReason(id, message, true);
    }

    private String contentRejectionReason(UUID id, String message) {
        return rejectionReason(id, message, false);
    }

    private String rejectionReason(UUID id, String message, boolean applyChatRateLimits) {
        if (!enabled || bypass.contains(id)) return null;
        // Cosmetic/legacy formatting must not alter length, link, word, caps or duplicate checks.
        String plain = ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', message));
        if (plain == null) plain = "";
        String lower = plain.toLowerCase(Locale.ROOT);
        String normalized = plain.length() > maxLength ? "" : normalizeForFilter(plain);
        String wordNormalized = plain.length() > maxLength ? "" : normalizeForWordFilter(plain);
        String paddedWords = " " + wordNormalized + " ";
        String reason = null;
        if (plain.length() > maxLength) reason = "length";
        else if (blockLinks && LINKS.matcher(plain).find()) reason = "link";
        else if (normalizedBlockedWords.stream().anyMatch(word -> paddedWords.contains(" " + word + " "))) reason = "blocked-word";
        else if (tooManyCaps(plain)) reason = "caps";
        long now = System.currentTimeMillis();
        MessageState previous = applyChatRateLimits ? messageStates.get(id) : null;
        if (reason == null && previous != null) {
            if (messageCooldown > 0 && now - previous.lastSentAt() < messageCooldown) reason = "rate";
            else if (duplicateWindow > 0 && previous.normalized().equals(normalized)
                    && now - previous.lastSentAt() < duplicateWindow) reason = "duplicate";
        }
        if (reason == null && applyChatRateLimits) messageStates.put(id, new MessageState(normalized, now));
        return reason;
    }

    /**
     * Accent- and leet-insensitive comparison. Punctuation and separators are discarded so
     * simple obfuscations such as b.a.d, b@d and b4d cannot bypass a literal blocked-word entry.
     * The input is bounded by maxLength before this method is called.
     */
    private final class FilterCommand extends SimpleCommand {
        private FilterCommand() { super(plugin, "chatfilter", "sourcecore.chat.filter.manage"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) { usage(sender); return; }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reload" -> {
                    ChatFilterModule.this.reload();
                    plugin.messenger().send(sender, "chat.filter.reloaded");
                }
                case "add" -> addWord(sender, args);
                case "remove" -> removeWord(sender, args);
                case "list" -> listWords(sender, args);
                case "status" -> plugin.messenger().send(sender, "chat.filter.status",
                        Messenger.p("enabled", String.valueOf(enabled)),
                        Messenger.p("links", String.valueOf(blockLinks)),
                        Messenger.p("count", String.valueOf(blockedWords.size())));
                default -> usage(sender);
            }
        }

        private void addWord(CommandSender sender, String[] args) {
            if (args.length < 2) { usage(sender); return; }
            String word = String.join(" ", Arrays.copyOfRange(args, 1, args.length))
                    .trim().toLowerCase(Locale.ROOT);
            if (word.isBlank() || word.length() > 64 || word.codePoints().anyMatch(Character::isISOControl)
                    || normalizeForFilter(word).isBlank()) {
                plugin.messenger().error(sender, "chat.filter.invalid-word");
                return;
            }
            List<String> values = new ArrayList<>(plugin.configs().get("chat.yml").getStringList("blocked-words"));
            String normalized = normalizeForFilter(word);
            if (values.stream().map(ChatFilterModule::normalizeForFilter).anyMatch(normalized::equals)) {
                plugin.messenger().error(sender, "chat.filter.word-exists", Messenger.p("word", word));
                return;
            }
            if (values.size() >= maxBlockedWords) {
                plugin.messenger().error(sender, "chat.filter.word-limit", Messenger.p("limit", String.valueOf(maxBlockedWords)));
                return;
            }
            values.add(word);
            plugin.configs().get("chat.yml").set("blocked-words", values);
            plugin.configs().save("chat.yml");
            ChatFilterModule.this.reload();
            plugin.messenger().send(sender, "chat.filter.word-added", Messenger.p("word", word));
        }

        private void removeWord(CommandSender sender, String[] args) {
            if (args.length < 2) { usage(sender); return; }
            String requested = String.join(" ", Arrays.copyOfRange(args, 1, args.length))
                    .trim().toLowerCase(Locale.ROOT);
            String normalized = normalizeForFilter(requested);
            List<String> values = new ArrayList<>(plugin.configs().get("chat.yml").getStringList("blocked-words"));
            boolean removed = values.removeIf(value -> normalizeForFilter(value).equals(normalized));
            if (!removed) {
                plugin.messenger().error(sender, "chat.filter.word-missing", Messenger.p("word", requested));
                return;
            }
            plugin.configs().get("chat.yml").set("blocked-words", values);
            plugin.configs().save("chat.yml");
            ChatFilterModule.this.reload();
            plugin.messenger().send(sender, "chat.filter.word-removed", Messenger.p("word", requested));
        }

        private void listWords(CommandSender sender, String[] args) {
            int page = 1;
            if (args.length > 2) { usage(sender); return; }
            if (args.length == 2) {
                try { page = Math.max(1, Integer.parseInt(args[1])); }
                catch (NumberFormatException invalid) { usage(sender); return; }
            }
            int pages = Math.max(1, (blockedWords.size() + 9) / 10);
            page = Math.min(page, pages);
            plugin.messenger().send(sender, "chat.filter.list-header",
                    Messenger.p("page", String.valueOf(page)), Messenger.p("pages", String.valueOf(pages)),
                    Messenger.p("count", String.valueOf(blockedWords.size())));
            int start = (page - 1) * 10;
            for (int i = start; i < Math.min(blockedWords.size(), start + 10); i++) {
                plugin.messenger().send(sender, "chat.filter.list-entry",
                        Messenger.p("index", String.valueOf(i + 1)), Messenger.p("word", blockedWords.get(i)));
            }
            if (blockedWords.isEmpty()) plugin.messenger().send(sender, "chat.filter.list-empty");
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("reload", "add", "remove", "list", "status").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2 && args[0].equalsIgnoreCase("remove")) {
                String prefix = args[1].toLowerCase(Locale.ROOT);
                return blockedWords.stream().filter(value -> value.startsWith(prefix)).limit(50).toList();
            }
            return List.of();
        }
    }

    /**
     * Normalizes offense terms while retaining word boundaries. Punctuation inside a token is
     * discarded (b.a.d -> bad), but spaces remain so a short blocked word does not reject a
     * harmless larger word containing the same letters.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        String[] lines = event.getLines();
        String content = String.join(" ", lines);
        String reason = contentRejectionReason(event.getPlayer().getUniqueId(), content);
        if (reason == null) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(Component.text(
                blockedMessage.replace("<reason>", "contenido:" + reason), NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBookEdit(PlayerEditBookEvent event) {
        BookMeta meta = event.getNewBookMeta();
        List<String> pages = meta.getPages();
        if (pages.size() > 100) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("El libro supera el límite de páginas permitido.", NamedTextColor.RED));
            return;
        }
        int total = 0;
        for (String page : pages) {
            if (page == null) continue;
            total += page.length();
            if (total > 16_384) {
                event.setCancelled(true);
                event.getPlayer().sendMessage(Component.text("El contenido del libro supera el límite permitido.", NamedTextColor.RED));
                return;
            }
            String reason = contentRejectionReason(event.getPlayer().getUniqueId(), page);
            if (reason != null) {
                event.setCancelled(true);
                event.getPlayer().sendMessage(Component.text(
                        blockedMessage.replace("<reason>", "contenido:" + reason), NamedTextColor.RED));
                return;
            }
        }
    }

    private static String normalizeForWordFilter(String input) {
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        StringBuilder normalized = new StringBuilder(Math.min(512, decomposed.length()));
        boolean pendingSpace = false;
        for (int i = 0; i < decomposed.length() && normalized.length() < 512; i++) {
            char value = decomposed.charAt(i);
            int type = Character.getType(value);
            if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK) continue;
            char mapped = switch (value) {
                case '0' -> 'o';
                case '1', '!' -> 'i';
                case '2' -> 'z';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '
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
                case '5', '$' -> 's';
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
 -> 's';
                case '6' -> 'g';
                case '7' -> 't';
                case '8' -> 'b';
                case '9' -> 'g';
                default -> value;
            };
            if (Character.isLetterOrDigit(mapped)) {
                if (pendingSpace && normalized.length() > 0) normalized.append(' ');
                normalized.append(mapped);
                pendingSpace = false;
            } else if (Character.isWhitespace(mapped)) {
                pendingSpace = true;
            }
            // Punctuation and symbol separators are dropped to catch common obfuscation.
        }
        return normalized.toString().trim();
    }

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
                case '5', '$' -> 's';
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
