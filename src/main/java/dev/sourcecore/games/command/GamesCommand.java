package dev.sourcecore.games.command;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.arena.ArenaManager;
import dev.sourcecore.games.stats.StatsDatabase;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Comando /games. Todos los textos salen de lang/*.yml. */
public final class GamesCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBS = List.of("join", "leave", "lobby", "profile", "top", "play", "admin", "help");
    private static final List<String> ADMIN_SUBS = List.of("start", "cancel", "toggle", "arena", "reload", "migrate", "help");
    private static final List<String> ARENA_SUBS = List.of("create", "delete", "list", "setgame",
            "setexit", "savemap", "addspawn", "clearspawns", "addcheckpoint", "pos1", "pos2", "setbounds", "enable", "disable");
    private static final List<String> METRICS = List.of("wins", "score", "points", "played");

    private final SourceGamesRuntime plugin;

    public GamesCommand(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player p) {
                if (p.hasPermission("sourcecore.games.use")) plugin.menus().openMain(p);
                else plugin.messages().send(p, "no-permission");
            }
            else plugin.messages().send(sender, "player-only");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "join" -> asPlayer(sender, p -> plugin.events().join(p));
            case "leave" -> asPlayer(sender, p -> plugin.events().leave(p));
            case "lobby" -> asPlayer(sender, p -> {
                if (!plugin.sendToGlobalLobby(p)) plugin.messages().send(p, "no-global-lobby");
            });
            case "profile" -> asPlayer(sender, this::profile);
            case "play" -> asPlayer(sender, p -> play(p, args));
            case "top" -> {
                if (sender instanceof Player tp && !tp.hasPermission("sourcecore.games.use")) {
                    plugin.messages().send(sender, "no-permission");
                } else {
                    top(sender, args);
                }
            }
            case "admin" -> admin(sender, args);
            default -> help(sender);
        }
        return true;
    }

    private void asPlayer(CommandSender sender, Consumer<Player> action) {
        if (!(sender instanceof Player p)) {
            plugin.messages().send(sender, "player-only");
            return;
        }
        if (!p.hasPermission("sourcecore.games.use")) {
            plugin.messages().send(p, "no-permission");
            return;
        }
        action.accept(p);
    }

    private void play(Player player, String[] args) {
        if (args.length != 2) {
            plugin.messages().send(player, "cmd.play-usage");
            return;
        }
        String gameId = args[1].toLowerCase(Locale.ROOT);
        if (!plugin.games().exists(gameId) || !plugin.games().isEnabled(gameId)) {
            plugin.messages().send(player, "cmd.unknown-game");
            return;
        }
        if (!plugin.events().startForGame(gameId)) {
            plugin.messages().send(player, "cmd.game-unavailable");
        }
    }

    private void profile(Player p) {
        plugin.stats().profile(p.getUniqueId()).thenAccept(pr -> Bukkit.getScheduler().runTask(plugin.core(), () -> {
            if (!p.isOnline()) return;
            plugin.messages().send(p, "stats.header");
            line(p, "stats.label.played", pr.played());
            line(p, "stats.label.wins", pr.wins());
            line(p, "stats.label.losses", pr.losses());
            line(p, "stats.label.score", pr.score());
            line(p, "stats.label.points", pr.gamePoints());
            line(p, "stats.label.streak", pr.streak());
            line(p, "stats.label.best", pr.bestStreak());
        }));
    }

    private void line(Player p, String labelKey, Object value) {
        plugin.messages().send(p, "stats.line", "label", plugin.messages().plain(plugin.messages().raw(labelKey)), "value", value);
    }

    private void top(CommandSender sender, String[] args) {
        String metric = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "wins";
        String gameId = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : null;
        if (!METRICS.contains(metric)) {
            plugin.messages().send(sender, "cmd.top-usage");
            return;
        }
        if (gameId != null && !plugin.games().exists(gameId)) {
            plugin.messages().send(sender, "cmd.unknown-game");
            return;
        }
        plugin.stats().top(gameId, metric, 10).thenAccept(list -> Bukkit.getScheduler().runTask(plugin.core(), () -> {
            plugin.messages().send(sender, "stats.header");
            if (list.isEmpty()) {
                plugin.messages().send(sender, "cmd.top-empty");
                return;
            }
            int i = 1;
            for (StatsDatabase.TopEntry entry : list) {
                plugin.messages().send(sender, "stats.line", "label", "#" + i++ + " " + entry.name(), "value", entry.value());
            }
        }));
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("sourcecore.games.admin")) {
            plugin.messages().send(sender, "no-permission");
            return;
        }
        if (args.length == 1) {
            if (sender instanceof Player p) plugin.menus().openAdmin(p);
            else plugin.messages().send(sender, "cmd.admin-usage");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "start" -> {
                Arena target = null;
                if (args.length > 2) {
                    target = plugin.arenas().get(args[2]);
                    if (target == null) {
                        plugin.messages().send(sender, "admin.arena.gone");
                        return;
                    }
                }
                plugin.messages().send(sender, plugin.events().adminStart(target)
                        ? "admin.event.started" : "admin.event.start-failed");
            }
            case "cancel" -> plugin.messages().send(sender, plugin.events().adminCancel()
                    ? "admin.event.cancelled" : "admin.event.none");
            case "toggle" -> toggle(sender, args);
            case "arena" -> arena(sender, args);
            case "migrate" -> {
                boolean preview = !(args.length > 2 && args[2].equalsIgnoreCase("apply"));
                java.util.List<String> changes = plugin.migrator().migrateAll(!preview);
                if (changes.isEmpty()) {
                    plugin.messages().send(sender, "admin.migrate-none");
                    return;
                }
                for (String c : changes.subList(0, Math.min(20, changes.size()))) {
                    plugin.messages().send(sender, "admin.migrate-line", "change", c);
                }
                if (preview) {
                    plugin.messages().send(sender, "admin.migrate-preview", "count", changes.size());
                } else {
                    plugin.audit().admin(sender.getName(), "config.migrate", changes.size() + " cambios");
                    plugin.reloadAll();
                    plugin.messages().send(sender, "admin.migrate-done", "count", changes.size());
                }
            }
            case "reload" -> {
                plugin.reloadAll();
                plugin.audit().admin(sender.getName(), "reload", "configuración");
            plugin.messages().send(sender, "admin.reloaded");
            }
            default -> plugin.messages().send(sender, "cmd.admin-usage");
        }
    }

    private void toggle(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.toggle-usage");
            return;
        }
        String id = args[2].toLowerCase(Locale.ROOT);
        if (!plugin.games().exists(id)) {
            plugin.messages().send(sender, "cmd.unknown-game");
            return;
        }
        if (args.length < 4) {
            plugin.messages().send(sender, plugin.games().isEnabled(id)
                    ? "cmd.toggle-status-on" : "cmd.toggle-status-off", "game", plugin.games().plainName(id));
            return;
        }
        boolean value = args[3].equalsIgnoreCase("on");
        plugin.games().setEnabled(id, value);
        plugin.audit().admin(sender.getName(), "game.toggle", id + "=" + value);
        plugin.messages().send(sender, value ? "admin.game.activated" : "admin.game.deactivated", "game", plugin.games().plainName(id));
    }

    private void arena(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.arena-usage");
            return;
        }
        String op = args[2].toLowerCase(Locale.ROOT);
        ArenaManager am = plugin.arenas();

        if (op.equals("list")) {
            if (am.all().isEmpty()) plugin.messages().send(sender, "cmd.arena-list-empty");
            for (Arena a : am.all()) {
                String state = plugin.messages().plain(plugin.messages().raw(
                        a.isReady() ? "admin.arena.list-line-ready" : "admin.arena.list-line-missing"));
                plugin.messages().send(sender, "cmd.arena-list-line",
                        "name", a.name(), "game", plugin.games().plainName(a.gameId()), "state", state);
            }
            return;
        }
        if (args.length < 4) {
            plugin.messages().send(sender, "cmd.arena-name-missing");
            return;
        }
        String name = args[3];

        if (op.equals("create")) {
            if (!name.matches("[A-Za-z0-9_-]{1,32}")) {
                plugin.messages().send(sender, "admin.arena.bad-name");
                return;
            }
            if (args.length <= 4) {
                plugin.messages().send(sender, "cmd.game-required");
                return;
            }
            String game = args[4].toLowerCase(Locale.ROOT);
            if (!plugin.games().exists(game)) {
                plugin.messages().send(sender, "cmd.unknown-game");
                return;
            }
            plugin.audit().admin(sender.getName(), "arena.create", name + " (" + game + ")");
            plugin.messages().send(sender, am.create(name, game) ? "admin.arena.created" : "admin.arena.exists", "arena", name);
            return;
        }
        if (op.equals("delete")) {
            dev.sourcecore.games.arena.Arena target = am.get(name);
            if (target != null && target.busy()) {
                plugin.messages().send(sender, "admin.arena.delete-busy");
                return;
            }
            plugin.audit().admin(sender.getName(), "arena.delete", name);
            plugin.messages().send(sender, am.delete(name) ? "admin.arena.deleted" : "admin.arena.gone", "arena", name);
            return;
        }

        Arena a = am.get(name);
        if (a == null) {
            plugin.messages().send(sender, "admin.arena.gone");
            return;
        }
        if (a != null && a.busy() && List.of("setgame", "enable", "disable", "clearspawns", "addspawn", "setexit", "addcheckpoint", "setbounds").contains(op)) {
            plugin.messages().send(sender, "admin.arena.edit-busy");
            return;
        }
        switch (op) {
            case "setgame" -> {
                String game = args.length > 4 ? args[4].toLowerCase(Locale.ROOT) : "";
                if (!plugin.games().exists(game)) {
                    plugin.messages().send(sender, "admin.arena.unknown-game");
                    return;
                }
                a.setGameId(game);
                am.save();
                plugin.messages().send(sender, "admin.arena.game-set", "game", plugin.games().plainName(game));
            }
            case "enable", "disable" -> {
                a.setEnabled(op.equals("enable"));
                am.save();
                plugin.messages().send(sender, op.equals("enable") ? "admin.arena.toggled-on" : "admin.arena.toggled-off");
            }
            case "clearspawns" -> {
                a.clearSpawns();
                am.save();
                plugin.messages().send(sender, "admin.arena.spawns-cleared");
            }
            default -> locationOp(sender, a, op);
        }
    }

    private void locationOp(CommandSender sender, Arena a, String op) {
        if (!(sender instanceof Player p)) {
            plugin.messages().send(sender, "player-only");
            return;
        }
        ArenaManager am = plugin.arenas();
        Location here = p.getLocation();
        switch (op) {
            case "savemap" -> {
                if (a.busy()) {
                    plugin.messages().send(p, "admin.arena.map-busy");
                } else {
                    var r = plugin.maps().save(a);
                    if (r.ok()) {
                        plugin.audit().admin(p.getName(), "map.save", a.name() + " (" + r.blocks() + " bloques)");
                        plugin.messages().send(p, "admin.arena.map-saved", "blocks", r.blocks());
                    } else {
                        plugin.messages().send(p, r.error(), "max", r.max());
                    }
                }
            }
            case "setexit" -> { if (!a.canPlace(here)) { plugin.messages().send(p, "admin.arena.outside-bounds"); return; } a.setExit(here); am.save(); plugin.messages().send(p, "admin.arena.exit-set"); }
            case "addspawn" -> {
                if (!a.canPlace(here)) { plugin.messages().send(p, "admin.arena.outside-bounds"); return; }
                a.addSpawn(here);
                am.save();
                plugin.messages().send(p, "admin.arena.spawn-added", "count", a.spawns().size());
            }
            case "addcheckpoint" -> { if (!a.canPlace(here)) { plugin.messages().send(p, "admin.arena.outside-bounds"); return; } a.addCheckpoint(here); am.save(); plugin.messages().send(p, "admin.arena.checkpoint-added"); }
            case "pos1" -> { am.setPos1(p.getUniqueId(), here); plugin.messages().send(p, "admin.arena.pos1-saved"); }
            case "pos2" -> { am.setPos2(p.getUniqueId(), here); plugin.messages().send(p, "admin.arena.pos2-saved"); }
            case "setbounds" -> {
                Location p1 = am.pos1(p.getUniqueId());
                Location p2 = am.pos2(p.getUniqueId());
                if (p1 == null || p2 == null) {
                    plugin.messages().send(p, "admin.arena.need-pos");
                } else if (p1.getWorld() == null || !p1.getWorld().equals(p2.getWorld())) {
                    plugin.messages().send(p, "admin.arena.pos-world");
                } else {
                    a.setBounds(p1, p2);
                    am.save();
                    plugin.messages().send(p, "admin.arena.bounds-ok");
                }
            }
            default -> plugin.messages().send(p, "cmd.unknown-op");
        }
    }

    private void help(CommandSender sender) {
        for (String line : plugin.messages().list("help")) {
            sender.sendMessage(plugin.messages().parse(line));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return filter(SUBS, args[0]);
        String first = args[0].toLowerCase(Locale.ROOT);
        if (first.equals("play") && args.length == 2) return filter(plugin.games().enabledIds(), args[1]);
        if (first.equals("top") && args.length == 2) return filter(METRICS, args[1]);
        if (first.equals("top") && args.length == 3) return filter(plugin.games().enabledIds(), args[2]);
        if (first.equals("admin")) {
            if (args.length == 2) return filter(ADMIN_SUBS, args[1]);
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (sub.equals("start") && args.length == 3) return filter(names(plugin.arenas().all()), args[2]);
            if (sub.equals("toggle") && args.length == 3) return filter(plugin.games().enabledIds(), args[2]);
            if (sub.equals("toggle") && args.length == 4) return filter(List.of("on", "off"), args[3]);
            if (sub.equals("arena") && args.length == 3) return filter(ARENA_SUBS, args[2]);
            if (sub.equals("arena") && args.length == 4) return filter(names(plugin.arenas().all()), args[3]);
        }
        return List.of();
    }

    private static List<String> names(Collection<Arena> arenas) {
        List<String> out = new ArrayList<>();
        for (Arena a : arenas) out.add(a.name());
        return out;
    }

    private static List<String> filter(Collection<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String o : options) {
            if (o.toLowerCase(Locale.ROOT).startsWith(p)) out.add(o);
        }
        return out;
    }
}
