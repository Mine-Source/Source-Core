package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** YAML-defined player-facing commands with safe action defaults and lifecycle-owned registration. */
public final class CustomCommandsModule implements Module, Listener {
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Set<String> PROTECTED = Set.of(
            "stop", "op", "deop", "reload", "restart", "ban", "ban-ip", "pardon", "kick", "whitelist",
            "save-all", "save-off", "plugins", "pl", "version", "ver", "execute", "sourcecore", "sourcechat",
            "schat", "nchat", "nc", "msg", "m", "w", "tell", "whisper", "reply", "r", "ignore", "unignore",
            "togglemsg", "tm", "helpop", "mail", "correo", "mailbox", "channel", "ch", "staffchat", "sc",
            "conv", "mute", "unmute", "channelmute", "cmute", "channelunmute", "cunmute", "clearchat", "cc",
            "lockchat", "slowmode", "chatspy", "spy", "broadcast", "bc", "announce", "ann", "anuncio",
            "chatgame", "chatlog", "chatfilter", "chatbots", "announcements", "motd", "joinquit", "cg", "nick", "nickname", "realname", "coins", "pay", "lang", "idioma", "language",
            "rules", "reglas", "ping", "players", "online", "plist", "staff", "stafflist", "spawn", "setspawn",
            "tpa", "home", "warp", "ah");
    private static final int MAX_COMMANDS = 100;
    private static final int MAX_PAGES = 50;
    private static final int MAX_RUN = 10;
    private static final Set<String> DANGEROUS_ACTIONS = Set.of("stop", "op", "deop", "reload", "restart", "execute", "ban", "ban-ip", "pardon", "kick", "whitelist");

    private record TitleData(String title, String subtitle, int fadeIn, int stay, int fadeOut) { }
    private record Definition(String name, List<String> aliases, String description, String permission, int cooldown,
                              List<String> messages, String actionbar, TitleData title, String sound,
                              String bookTitle, String bookAuthor, List<String> pages, List<String> actions) { }

    private final SourceCorePlugin plugin;
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();
    private volatile boolean enabled;
    private volatile boolean allowPlayerActions = true;
    private volatile boolean allowConsoleActions;
    private volatile List<Definition> definitions = List.of();

    public CustomCommandsModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "custom-commands"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        reload();
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("custom-commands.yml");
        boolean nextEnabled = config.getBoolean("enabled", true);
        boolean nextPlayerActions = config.getBoolean("allow-player-actions", true);
        boolean nextConsoleActions = config.getBoolean("allow-console-actions", false);
        List<Definition> parsed;
        try {
            parsed = nextEnabled ? parse(config) : List.of();
        } catch (RuntimeException failure) {
            plugin.getLogger().warning("custom-commands.yml is invalid; the last registered command set was kept.");
            return;
        }
        plugin.commands().unregisterAll(id());
        cooldowns.clear();
        enabled = nextEnabled;
        allowPlayerActions = nextPlayerActions;
        allowConsoleActions = nextConsoleActions;
        definitions = List.copyOf(parsed);
        for (Definition definition : definitions) {
            plugin.commands().register(id(), new CustomCommand(definition));
        }
        plugin.commands().syncPlayers();
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        cooldowns.clear();
        running.clear();
        definitions = List.of();
        plugin.commands().syncPlayers();
        enabled = false;
    }

    private List<Definition> parse(org.bukkit.configuration.file.FileConfiguration config) {
        var root = config.getConfigurationSection("commands");
        if (root == null) return List.of();
        List<Definition> loaded = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        for (String rawName : root.getKeys(false).stream().limit(MAX_COMMANDS).toList()) {
            String name = rawName.toLowerCase(Locale.ROOT);
            var section = root.getConfigurationSection(rawName);
            if (section == null || !NAME.matcher(name).matches() || PROTECTED.contains(name)
                    || !section.getBoolean("enabled", true) || !names.add(name)) continue;
            List<String> aliases = section.getStringList("aliases").stream()
                    .map(value -> value.toLowerCase(Locale.ROOT).trim())
                    .filter(value -> NAME.matcher(value).matches() && !value.equals(name) && !PROTECTED.contains(value))
                    .distinct().limit(10).toList();
            String permission = bounded(section.getString("permission", ""), 128);
            int cooldown = clamp(section.getInt("cooldown", 2), 0, 3600);
            String singleMessage = section.getString("message", "");
            List<String> messages = (section.isList("message") ? section.getStringList("message")
                    : singleMessage == null || singleMessage.isBlank() ? List.<String>of() : List.of(singleMessage))
                    .stream().filter(value -> value != null && !value.isBlank()).limit(50)
                    .map(value -> bounded(value, 2048)).toList();
            String actionbar = bounded(section.getString("actionbar", ""), 2048);
            TitleData title = null;
            var titleSection = section.getConfigurationSection("title");
            if (titleSection != null) title = new TitleData(bounded(titleSection.getString("title", ""), 2048),
                    bounded(titleSection.getString("subtitle", ""), 2048),
                    clamp(titleSection.getInt("fade-in", 10), 0, 200),
                    clamp(titleSection.getInt("stay", 50), 0, 1200),
                    clamp(titleSection.getInt("fade-out", 20), 0, 200));
            String bookTitle = "Libro";
            String bookAuthor = "SourceCore";
            List<String> pages = List.of();
            var book = section.getConfigurationSection("book");
            if (book != null) {
                bookTitle = bounded(book.getString("title", "Libro"), 64);
                bookAuthor = bounded(book.getString("author", "SourceCore"), 64);
                pages = book.getStringList("pages").stream().limit(MAX_PAGES)
                        .map(value -> bounded(value, 1500)).toList();
            }
            List<String> actions = section.getStringList("run").stream().limit(MAX_RUN)
                    .map(value -> bounded(value, 256)).filter(value -> !value.isBlank()).toList();
            loaded.add(new Definition(name, aliases,
                    bounded(section.getString("description", "Comando personalizado"), 256),
                    permission, cooldown, messages, actionbar, title,
                    bounded(section.getString("sound", ""), 128), bookTitle, bookAuthor, pages, actions));
        }
        return List.copyOf(loaded);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        cooldowns.remove(id);
        running.remove(id);
    }

    private final class CustomCommand extends SimpleCommand {
        private final Definition definition;

        private CustomCommand(Definition definition) {
            super(plugin, definition.name(), definition.permission().isBlank() ? null : definition.permission(),
                    definition.aliases().toArray(String[]::new));
            this.definition = definition;
            setDescription(definition.description());
            setUsage("/" + definition.name());
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = sender instanceof Player value ? value : null;
            if (player != null && definition.cooldown() > 0) {
                long now = System.currentTimeMillis();
                Long until = cooldowns.get(player.getUniqueId());
                if (until != null && until > now) {
                    plugin.messenger().send(player, "chat.custom-command.cooldown",
                            Messenger.p("seconds", String.valueOf((until - now + 999) / 1000)));
                    return;
                }
                if (cooldowns.size() > 500) cooldowns.values().removeIf(value -> value < now);
                cooldowns.put(player.getUniqueId(), now + definition.cooldown() * 1000L);
            }
            TagResolver resolver = resolver(sender, args, player);
            for (String line : definition.messages()) Platform.send(sender, text(replacePlaceholders(line, sender, player), resolver));
            if (player == null) return;
            if (!definition.actionbar().isBlank()) Platform.actionBar(player, text(replacePlaceholders(definition.actionbar(), sender, player), resolver));
            if (definition.title() != null && (!definition.title().title().isBlank()
                    || !definition.title().subtitle().isBlank())) {
                TitleData title = definition.title();
                player.showTitle(Title.title(text(replacePlaceholders(title.title(), sender, player), resolver), text(replacePlaceholders(title.subtitle(), sender, player), resolver),
                        Title.Times.times(Duration.ofMillis(title.fadeIn() * 50L),
                                Duration.ofMillis(title.stay() * 50L), Duration.ofMillis(title.fadeOut() * 50L))));
            }
            playSound(player, definition.sound());
            if (!definition.pages().isEmpty()) {
                List<Component> pages = definition.pages().stream()
                        .map(page -> text(replacePlaceholders(page, sender, player), resolver)).toList();
                player.openBook(Book.book(text(replacePlaceholders(definition.bookTitle(), sender, player), resolver),
                        text(replacePlaceholders(definition.bookAuthor(), sender, player), resolver), pages));
            }
            runActions(player);
        }

        private void runActions(Player player) {
            if (definition.actions().isEmpty() || !running.add(player.getUniqueId())) return;
            try {
                for (String raw : definition.actions()) {
                    String action = raw.trim();
                    boolean console = action.regionMatches(true, 0, "[console]", 0, 9);
                    if (console) {
                        if (!allowConsoleActions || definition.permission().isBlank()) continue;
                        action = action.substring(9).trim();
                    } else {
                        if (!allowPlayerActions) continue;
                        if (action.regionMatches(true, 0, "[player]", 0, 8)) action = action.substring(8).trim();
                    }
                    action = action.replace("%player%", player.getName()).replace("%world%", player.getWorld().getName());
                    if (!safeAction(action)) continue;
                    if (action.startsWith("/")) action = action.substring(1).trim();
                    if (action.isBlank()) continue;
                    if (console) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), action);
                    else player.performCommand(action);
                }
            } finally {
                running.remove(player.getUniqueId());
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) { return List.of(); }

        @Override
        protected void usage(CommandSender sender) {
            plugin.messenger().send(sender, "errors.usage",
                    Messenger.p("usage", "/" + definition.name()));
        }
    }

    private static String replacePlaceholders(String raw, CommandSender sender, Player player) {
        if (raw == null) return "";
        return raw.replace("%player%", sender.getName())
                .replace("%world%", player == null ? "-" : player.getWorld().getName())
                .replace("%online%", String.valueOf(Bukkit.getOnlinePlayers().size()))
                .replace("%max%", String.valueOf(Bukkit.getMaxPlayers()));
    }

    private TagResolver resolver(CommandSender sender, String[] args, Player player) {
        String joined = String.join(" ", args);
        return TagResolver.resolver(
                Placeholder.unparsed("player", sender.getName()),
                Placeholder.component("displayname", player == null ? Component.text(sender.getName()) : player.displayName()),
                Placeholder.unparsed("online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                Placeholder.unparsed("max", String.valueOf(Bukkit.getMaxPlayers())),
                Placeholder.unparsed("world", player == null ? "-" : player.getWorld().getName()),
                Placeholder.unparsed("args", joined.length() > 100 ? "" : joined));
    }

    private static Component text(String raw, TagResolver resolver) {
        if (raw == null || raw.isBlank()) return Component.empty();
        if (!raw.contains("<")) return LegacyComponentSerializer.legacyAmpersand().deserialize(raw);
        return MiniMessage.miniMessage().deserialize(raw, resolver);
    }

    private static void playSound(Player player, String raw) {
        if (raw == null || raw.isBlank()) return;
        String[] parts = raw.trim().split("\\s+", 3);
        String name = parts[0].toUpperCase(Locale.ROOT).replace(':', '_').replace('.', '_');
        if (name.startsWith("MINECRAFT_")) name = name.substring("MINECRAFT_".length());
        float volume = parts.length > 1 ? parseFloat(parts[1], 1.0f, 0.0f, 4.0f) : 1.0f;
        float pitch = parts.length > 2 ? parseFloat(parts[2], 1.0f, 0.5f, 2.0f) : 1.0f;
        try { player.playSound(player.getLocation(), Sound.valueOf(name), volume, pitch); }
        catch (IllegalArgumentException ignored) { }
    }

    private static float parseFloat(String raw, float fallback, float minimum, float maximum) {
        try { return Math.max(minimum, Math.min(maximum, Float.parseFloat(raw))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static boolean safeAction(String action) {
        if (action == null || action.isBlank() || action.length() > 256 || action.contains(";")
                || action.indexOf('\n') >= 0 || action.indexOf('\r') >= 0 || action.indexOf('\t') >= 0) return false;
        String root = action.trim();
        if (root.startsWith("/")) root = root.substring(1).trim();
        if (root.isBlank()) return false;
        root = root.split(" +", 2)[0].toLowerCase(Locale.ROOT);
        int namespace = root.indexOf(':');
        if (namespace >= 0) root = root.substring(namespace + 1);
        return !DANGEROUS_ACTIONS.contains(root);
    }

    private static String bounded(String value, int maximum) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return clean.length() > maximum ? clean.substring(0, maximum) : clean;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
