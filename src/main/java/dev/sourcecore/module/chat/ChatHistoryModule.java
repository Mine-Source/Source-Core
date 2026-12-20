package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/** Bounded, retention-controlled public chat history; private messages and commands are never recorded. */
public final class ChatHistoryModule implements Module, Listener {
    private static final int PAGE_SIZE = 20;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private record Target(UUID uuid, String name) { }
    private record HistoryLine(String name, String world, String message, long sentAt) { }
    private record HistoryResult(Target target, List<HistoryLine> lines) { }

    private final SourceCorePlugin plugin;
    private final ConcurrentHashMap<UUID, AtomicInteger> writeCounts = new ConcurrentHashMap<>();
    private volatile boolean enabled;
    private volatile int retentionDays;
    private volatile int maxPerPlayer;
    private BukkitTask cleanupTask;

    public ChatHistoryModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-history"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new ChatLogCommand());
        plugin.commands().syncPlayers();
        cleanupTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::cleanupExpired, 1200L, 1200L);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("chat.yml");
        enabled = config.getBoolean("history.enabled", true);
        retentionDays = Math.max(1, Math.min(365, config.getInt("history.retention-days", 7)));
        maxPerPlayer = Math.max(50, Math.min(2000, config.getInt("history.max-per-player", 200)));
    }

    @Override
    public void disable() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        plugin.commands().unregisterAll(id());
        plugin.commands().syncPlayers();
        HandlerList.unregisterAll(this);
        writeCounts.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!enabled) return;
        String message = clean(ChatColor.stripColor(event.getMessage()), 512).replace('\n', ' ').replace('\r', ' ');
        if (message.isBlank()) return;
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        String playerName = clean(player.getName(), 32);
        long sentAt = System.currentTimeMillis();
        plugin.runSync(() -> {
            if (!enabled || !plugin.isEnabled() || !player.isOnline()) return;
            String world = clean(player.getWorld().getName(), 64);
            record(playerId, playerName, world, message, sentAt);
        });
    }

    private void record(UUID playerId, String playerName, String world, String message, long sentAt) {
        AtomicInteger count = writeCounts.computeIfAbsent(playerId, ignored -> new AtomicInteger());
        boolean trim = count.incrementAndGet() >= 25;
        if (trim) count.set(0);
        plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_chat_history(player_uuid,player_name,world,message,sent_at) VALUES(?,?,?,?,?)")) {
                insert.setString(1, playerId.toString());
                insert.setString(2, playerName);
                insert.setString(3, world);
                insert.setString(4, message);
                insert.setLong(5, sentAt);
                insert.executeUpdate();
            }
            if (trim) {
                try (PreparedStatement prune = connection.prepareStatement(
                        "DELETE FROM sourcecore_chat_history WHERE player_uuid=? AND id NOT IN "
                                + "(SELECT id FROM sourcecore_chat_history WHERE player_uuid=? "
                                + "ORDER BY sent_at DESC,id DESC LIMIT ?)")) {
                    prune.setString(1, playerId.toString());
                    prune.setString(2, playerId.toString());
                    prune.setInt(3, maxPerPlayer);
                    prune.executeUpdate();
                }
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.FINE, "Could not persist public chat history entry.", unwrap(failure));
            return null;
        });
    }

    private void cleanupExpired() {
        if (!plugin.isEnabled()) return;
        long cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L;
        plugin.database().run(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_chat_history WHERE sent_at < ?")) {
                delete.setLong(1, cutoff);
                delete.executeUpdate();
            }
            return null;
        }).exceptionally(failure -> {
            plugin.getLogger().log(Level.FINE, "Could not prune expired public chat history.", unwrap(failure));
            return null;
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        writeCounts.remove(event.getPlayer().getUniqueId());
    }

    private final class ChatLogCommand extends SimpleCommand {
        private ChatLogCommand() { super(plugin, "chatlog", "sourcecore.chat.history.view"); }

        @Override
        protected void run(org.bukkit.command.CommandSender sender, String label, String[] args) {
            if (args.length < 1 || args.length > 2) { usage(sender); return; }
            int page = 1;
            if (args.length == 2) {
                try { page = Math.max(1, Math.min(100, Integer.parseInt(args[1]))); }
                catch (NumberFormatException invalid) { usage(sender); return; }
            }
            final int selectedPage = page;
            String requested = args[0];
            Target online = findOnline(requested);
            CompletableFuture<Target> targetFuture;
            if (online != null) targetFuture = CompletableFuture.completedFuture(online);
            else {
                UUID uuid = parseUuid(requested);
                if (uuid != null) targetFuture = CompletableFuture.completedFuture(new Target(uuid, requested));
                else targetFuture = plugin.database().supply(connection -> {
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT uuid,name FROM player_data WHERE name_lower=? LIMIT 1")) {
                        query.setString(1, requested.toLowerCase(Locale.ROOT));
                        try (ResultSet rows = query.executeQuery()) {
                            return rows.next() ? new Target(UUID.fromString(rows.getString("uuid")), rows.getString("name")) : null;
                        }
                    }
                });
            }
            targetFuture.thenCompose(target -> {
                if (target == null) return CompletableFuture.completedFuture(new HistoryResult(null, List.of()));
                int offset = (selectedPage - 1) * PAGE_SIZE;
                return plugin.database().supply(connection -> {
                    List<HistoryLine> lines = new ArrayList<>();
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT player_name,world,message,sent_at FROM sourcecore_chat_history "
                                    + "WHERE player_uuid=? ORDER BY sent_at DESC,id DESC LIMIT ? OFFSET ?")) {
                        query.setString(1, target.uuid().toString());
                        query.setInt(2, PAGE_SIZE);
                        query.setInt(3, offset);
                        try (ResultSet rows = query.executeQuery()) {
                            while (rows.next()) {
                                lines.add(new HistoryLine(rows.getString("player_name"), rows.getString("world"),
                                        rows.getString("message"), rows.getLong("sent_at")));
                            }
                        }
                    }
                    return new HistoryResult(target, List.copyOf(lines));
                });
            }).whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().error(sender, "errors.internal");
                    plugin.getLogger().log(Level.WARNING, "Could not load chat history.", unwrap(failure));
                    return;
                }
                if (result == null || result.target() == null) {
                    plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", requested));
                    return;
                }
                plugin.messenger().send(sender, "chat.history.header",
                        Messenger.p("player", result.target().name()), Messenger.p("page", String.valueOf(selectedPage)));
                if (result.lines().isEmpty()) {
                    plugin.messenger().send(sender, "chat.history.empty");
                    return;
                }
                for (HistoryLine line : result.lines()) {
                    TagResolver message = Messenger.c("message", Component.text(line.message()));
                    plugin.messenger().send(sender, "chat.history.entry",
                            Messenger.p("time", TIME.format(Instant.ofEpochMilli(line.sentAt()))),
                            Messenger.p("world", line.world()), message);
                }
            }));
        }

        @Override
        protected List<String> complete(org.bukkit.command.CommandSender sender, String[] args) {
            return args.length == 1 ? onlineNames(sender, args[0]) : List.of();
        }
    }

    private static Target findOnline(String name) {
        Player exact = Bukkit.getPlayerExact(name);
        if (exact != null) return new Target(exact.getUniqueId(), exact.getName());
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(name)) return new Target(player.getUniqueId(), player.getName());
        }
        return null;
    }

    private static UUID parseUuid(String value) {
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static String clean(String value, int maximum) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        return safe.length() > maximum ? safe.substring(0, maximum) : safe;
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current;
    }
}
