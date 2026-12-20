package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Durable, unique player nicknames migrated from SourceChat's profile/name subsystem. */
public final class NicknameModule implements Module, Listener {
    private static final Pattern VALID = Pattern.compile("^[\\p{L}\\p{N}_ ]{3,16}$");
    private final SourceCorePlugin plugin;
    private volatile long generation;
    private final Map<UUID, NameSnapshot> previousNames = new ConcurrentHashMap<>();
    private record NameSnapshot(String displayName, String playerListName) { }

    public NicknameModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "nicknames"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        generation++;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new NickCommand(), new RealNameCommand());
        for (Player player : Bukkit.getOnlinePlayers()) load(player);
    }

    @Override
    public void disable() {
        generation++;
        plugin.commands().unregisterAll(id());
        HandlerList.unregisterAll(this);
        for (Player player : Bukkit.getOnlinePlayers()) reset(player);
        previousNames.clear();
    }

    @Override public void reload() { }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) { load(event.getPlayer()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { previousNames.remove(event.getPlayer().getUniqueId()); }

    private void load(Player player) {
        UUID id = player.getUniqueId();
        long token = generation;
        plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT nickname FROM sourcecore_chat_nicknames WHERE owner_uuid=?")) {
                query.setString(1, id.toString());
                try (ResultSet rows = query.executeQuery()) {
                    return rows.next() ? rows.getString(1) : null;
                }
            }
        }).whenComplete((nickname, failure) -> plugin.runSync(() -> {
            if (token != generation || failure != null || !player.isOnline()) return;
            if (nickname != null) apply(player, nickname);
        }));
    }

    private void apply(Player player, String nickname) {
        previousNames.computeIfAbsent(player.getUniqueId(), ignored ->
                new NameSnapshot(player.getDisplayName(), player.getPlayerListName()));
        player.setDisplayName(nickname);
        player.setPlayerListName(nickname);
    }

    private void reset(Player player) {
        NameSnapshot previous = previousNames.remove(player.getUniqueId());
        if (previous == null) return;
        player.setDisplayName(previous.displayName());
        player.setPlayerListName(previous.playerListName());
    }

    private CompletableFuture<Boolean> save(UUID owner, String nickname) {
        String lower = nickname.toLowerCase(Locale.ROOT);
        return plugin.database().transaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_chat_nicknames(owner_uuid,nickname,nickname_lower,updated_at) VALUES(?,?,?,?) "
                            + "ON CONFLICT(owner_uuid) DO UPDATE SET nickname=excluded.nickname,"
                            + "nickname_lower=excluded.nickname_lower,updated_at=excluded.updated_at")) {
                upsert.setString(1, owner.toString());
                upsert.setString(2, nickname);
                upsert.setString(3, lower);
                upsert.setLong(4, System.currentTimeMillis());
                try {
                    upsert.executeUpdate();
                    return true;
                } catch (java.sql.SQLException conflict) {
                    String message = conflict.getMessage();
                    if (message != null && message.toLowerCase(Locale.ROOT).contains("unique constraint")) return false;
                    throw conflict;
                }
            }
        });
    }

    private CompletableFuture<Void> clear(UUID owner) {
        return plugin.database().run(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_chat_nicknames WHERE owner_uuid=?")) {
                delete.setString(1, owner.toString());
                delete.executeUpdate();
            }
            return null;
        });
    }

    private final class NickCommand extends SimpleCommand {
        private NickCommand() { super(plugin, "nick", "sourcecore.chat.nick", "nickname"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target;
            String value;
            if (args.length == 0) {
                usage(sender);
                return;
            }
            Player possibleTarget = args.length >= 2 ? Bukkit.getPlayerExact(args[0]) : null;
            if (possibleTarget != null && !possibleTarget.equals(sender)) {
                if (!sender.hasPermission("sourcecore.chat.nick.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                target = findOnline(sender, args[0]);
                if (target == null) return;
                value = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
            } else {
                target = requirePlayer(sender);
                if (target == null) return;
                value = String.join(" ", args);
            }
            if (value.equalsIgnoreCase("off") || value.equalsIgnoreCase("reset")) {
                UUID owner = target.getUniqueId();
                clear(owner).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        plugin.messenger().error(sender, "errors.database");
                        return;
                    }
                    reset(target);
                    plugin.messenger().send(sender, "chat.nick.reset", Messenger.p("player", target.getName()));
                }));
                return;
            }
            String nickname = ChatColor.stripColor(value.trim());
            if (nickname == null || !VALID.matcher(nickname).matches()) {
                plugin.messenger().send(sender, "chat.nick.invalid");
                return;
            }
            UUID owner = target.getUniqueId();
            save(owner, nickname).whenComplete((saved, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().error(sender, "errors.database");
                } else if (!Boolean.TRUE.equals(saved)) {
                    plugin.messenger().send(sender, "chat.nick.taken");
                } else {
                    if (target.isOnline()) apply(target, nickname);
                    plugin.messenger().send(sender, "chat.nick.set",
                            Messenger.p("player", target.getName()), Messenger.p("nickname", nickname));
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1 && sender.hasPermission("sourcecore.chat.nick.others"))
                return onlineNames(sender, args[0]);
            return List.of();
        }
    }

    private final class RealNameCommand extends SimpleCommand {
        private RealNameCommand() { super(plugin, "realname", "sourcecore.chat.nick.lookup"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length < 1) { usage(sender); return; }
            String nickname = String.join(" ", args).toLowerCase(Locale.ROOT);
            plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT p.name FROM sourcecore_chat_nicknames n "
                                + "JOIN player_data p ON p.uuid=n.owner_uuid WHERE n.nickname_lower=?")) {
                    query.setString(1, nickname);
                    try (ResultSet rows = query.executeQuery()) { return rows.next() ? rows.getString(1) : null; }
                }
            }).whenComplete((name, failure) -> plugin.runSync(() -> {
                if (failure != null) plugin.messenger().error(sender, "errors.database");
                else if (name == null) plugin.messenger().send(sender, "chat.nick.not-found");
                else plugin.messenger().send(sender, "chat.nick.realname", Messenger.p("player", name));
            }));
        }
    }
}
