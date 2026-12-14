package dev.sourcecore.module.playerinfo;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.module.afk.AfkModule;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.storage.PlayerService;
import dev.sourcecore.util.Compass;
import dev.sourcecore.util.Durations;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Comandos informativos: ping, seen, playtime, near, list, compass, depth y whois. */
public final class PlayerInfoModule extends AbstractModule {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    public PlayerInfoModule(SourceCorePlugin plugin) {
        super(plugin, "player-info");
    }

    @Override
    protected void start() {
        commands(new PingCommand(), new SeenCommand(), new PlaytimeCommand(), new NearCommand(), new ListCommand(),
                new CompassCommand(), new DepthCommand(), new WhoisCommand());
    }

    /** Hace clic -> /whois en el nombre de un jugador. */
    private Component playerComponent(CommandSender viewer, String name) {
        Component comp = Component.text(name);
        if (viewer.hasPermission("sourcecore.whois")) {
            comp = comp.clickEvent(ClickEvent.runCommand("/sourcecore:whois " + name))
                    .hoverEvent(HoverEvent.showText(plugin.messenger().component(viewer, "player.click-whois")));
        }
        return comp;
    }

    private boolean afk(Player player) {
        AfkModule module = plugin.modules().active(AfkModule.class);
        return module != null && module.isAfk(player);
    }

    private Player onlinePlayer(String name) {
        Player exact = Bukkit.getPlayerExact(name);
        if (exact != null) {
            return exact;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(name)) {
                return player;
            }
        }
        return null;
    }

    private boolean canView(CommandSender sender, Player target) {
        return !(sender instanceof Player viewer) || viewer.equals(target) || viewer.canSee(target);
    }

    private void hiddenPlayer(CommandSender sender, String name) {
        plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", name));
    }

    private static String date(long millis) {
        return millis <= 0 ? "-" : DATE.format(Instant.ofEpochMilli(millis));
    }

    private void sync(Runnable runnable) {
        onMainThread(runnable);
    }

    private final class PingCommand extends SimpleCommand {
        PingCommand() {
            super(PlayerInfoModule.this.plugin, "ping", "sourcecore.ping");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player target;
            if (args.length >= 1) {
                if (!sender.hasPermission("sourcecore.ping.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                target = findOnline(sender, args[0]);
            } else {
                target = requirePlayer(sender);
            }
            if (target == null) {
                return;
            }
            int ping = target.getPing();
            String quality = ping < 80 ? "good" : ping < 150 ? "medium" : "bad";
            if (target.equals(sender)) {
                plugin.messenger().send(sender, "player.ping.self", Messenger.p("ping", ping),
                        Messenger.c("quality", plugin.messenger().component(sender, "player.ping.quality." + quality)));
            } else {
                plugin.messenger().send(sender, "player.ping.other", Messenger.p("player", target.getName()),
                        Messenger.p("ping", ping),
                        Messenger.c("quality", plugin.messenger().component(sender, "player.ping.quality." + quality)));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 && sender.hasPermission("sourcecore.ping.others") ? onlineNames(sender, args[0]) : List.of();
        }
    }

    private final class SeenCommand extends SimpleCommand {
        SeenCommand() {
            super(PlayerInfoModule.this.plugin, "seen", "sourcecore.seen");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            String name = args[0];
            Player online = onlinePlayer(name);
            if (online != null) {
                if (!canView(sender, online)) {
                    hiddenPlayer(sender, name);
                    return;
                }
                PlayerData data = plugin.players().get(online.getUniqueId());
                long first = data == null ? 0L : data.firstJoin();
                plugin.messenger().send(sender, "player.seen.online", Messenger.p("player", online.getName()),
                        Messenger.p("first", date(first)));
                return;
            }
            plugin.players().findByName(name).whenComplete((result, error) -> sync(() -> {
                Player nowOnline = onlinePlayer(name);
                if (nowOnline != null) {
                    if (!canView(sender, nowOnline)) {
                        hiddenPlayer(sender, name);
                        return;
                    }
                    PlayerData live = plugin.players().get(nowOnline.getUniqueId());
                    plugin.messenger().send(sender, "player.seen.online", Messenger.p("player", nowOnline.getName()),
                            Messenger.p("first", date(live == null ? 0L : live.firstJoin())));
                    return;
                }
                if (error != null || result == null || result.isEmpty()) {
                    plugin.messenger().error(sender, "player.seen.never", Messenger.p("player", name));
                    return;
                }
                PlayerData data = result.get();
                long ago = Math.max(0L, (System.currentTimeMillis() - data.lastSeen()) / 1000L);
                plugin.messenger().send(sender, "player.seen.offline", Messenger.p("player", data.name()),
                        Messenger.p("last", date(data.lastSeen())), Messenger.p("ago", Durations.format(ago)),
                        Messenger.p("first", date(data.firstJoin())));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 ? onlineNames(sender, args[0]) : List.of();
        }
    }

    private final class PlaytimeCommand extends SimpleCommand {
        PlaytimeCommand() {
            super(PlayerInfoModule.this.plugin, "playtime", "sourcecore.playtime", "pt");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length >= 1 && !args[0].equalsIgnoreCase(sender.getName())) {
                if (!sender.hasPermission("sourcecore.playtime.others")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                Player online = onlinePlayer(args[0]);
                if (online != null) {
                    if (!canView(sender, online)) {
                        hiddenPlayer(sender, args[0]);
                        return;
                    }
                    plugin.messenger().send(sender, "player.playtime.other", Messenger.p("player", online.getName()),
                            Messenger.p("time", Durations.ticks(PlayerService.playtimeTicks(online))));
                    return;
                }
                String name = args[0];
                plugin.players().findByName(name).whenComplete((result, error) -> sync(() -> {
                    Player nowOnline = onlinePlayer(name);
                    if (nowOnline != null) {
                        if (!canView(sender, nowOnline)) {
                            hiddenPlayer(sender, name);
                            return;
                        }
                        plugin.messenger().send(sender, "player.playtime.other", Messenger.p("player", nowOnline.getName()),
                                Messenger.p("time", Durations.ticks(PlayerService.playtimeTicks(nowOnline))));
                        return;
                    }
                    if (error != null || result == null || result.isEmpty()) {
                        plugin.messenger().error(sender, "player.seen.never", Messenger.p("player", name));
                    } else {
                        plugin.messenger().send(sender, "player.playtime.other", Messenger.p("player", result.get().name()),
                                Messenger.p("time", Durations.ticks(result.get().playtimeTicks())));
                    }
                }));
                return;
            }
            Player player = requirePlayer(sender);
            if (player != null) {
                plugin.messenger().send(player, "player.playtime.self",
                        Messenger.p("time", Durations.ticks(PlayerService.playtimeTicks(player))));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 && sender.hasPermission("sourcecore.playtime.others") ? onlineNames(sender, args[0]) : List.of();
        }
    }

    private final class NearCommand extends SimpleCommand {
        NearCommand() {
            super(PlayerInfoModule.this.plugin, "near", "sourcecore.near");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            int max = Math.max(10, cfgInt("player-info.near.max-radius", 500));
            int radius = Math.max(1, Math.min(max, cfgInt("player-info.near.default-radius", 100)));
            if (args.length >= 1) {
                int parsed = parseInt(args[0]);
                if (parsed < 1 || parsed > max) {
                    plugin.messenger().error(player, "player.near.range", Messenger.p("max", max));
                    return;
                }
                radius = parsed;
            }
            Location here = player.getLocation();
            double r2 = (double) radius * radius;
            List<Player> nearby = new ArrayList<>();
            for (Player other : player.getWorld().getPlayers()) {
                if (!other.equals(player) && player.canSee(other) && other.getLocation().distanceSquared(here) <= r2) {
                    nearby.add(other);
                }
            }
            if (nearby.isEmpty()) {
                plugin.messenger().send(player, "player.near.none", Messenger.p("radius", radius));
                return;
            }
            nearby.sort(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(here)));
            plugin.messenger().send(player, "player.near.header", Messenger.p("radius", radius), Messenger.p("count", nearby.size()));
            for (Player other : nearby) {
                int distance = (int) Math.round(other.getLocation().distance(here));
                dev.sourcecore.util.Platform.send(player, playerComponent(player, other.getName())
                        .append(Component.text(" - " + distance + "m")));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 ? filter(args[0], List.of("50", "100", "250", "500")) : List.of();
        }
    }

    private final class ListCommand extends SimpleCommand {
        ListCommand() {
            super(PlayerInfoModule.this.plugin, "list", "sourcecore.list", "who", "online");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            List<Player> visible = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!(sender instanceof Player viewer) || viewer.canSee(player)) {
                    visible.add(player);
                }
            }
            visible.sort(Comparator.comparing(p -> p.getName().toLowerCase(Locale.ROOT)));
            plugin.messenger().send(sender, "player.list.header", Messenger.p("online", visible.size()),
                    Messenger.p("max", Bukkit.getMaxPlayers()));
            if (visible.isEmpty()) {
                return;
            }
            Component line = Component.empty();
            for (int i = 0; i < visible.size(); i++) {
                Player player = visible.get(i);
                Component name = playerComponent(sender, player.getName());
                if (afk(player)) {
                    name = plugin.messenger().component(sender, "afk.list-marker").append(name);
                }
                line = line.append(name);
                if (i < visible.size() - 1) {
                    line = line.append(Component.text(", "));
                }
            }
            dev.sourcecore.util.Platform.send(sender, line);
        }
    }

    private final class CompassCommand extends SimpleCommand {
        CompassCommand() {
            super(PlayerInfoModule.this.plugin, "compass", "sourcecore.compass", "brujula");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            float yaw = player.getLocation().getYaw();
            plugin.messenger().send(player, "player.compass.facing",
                    Messenger.c("direction", plugin.messenger().component(player, "player.compass.dir." + Compass.directionKey(yaw))),
                    Messenger.p("degrees", Compass.bearing(yaw)));
        }
    }

    private final class DepthCommand extends SimpleCommand {
        DepthCommand() {
            super(PlayerInfoModule.this.plugin, "depth", "sourcecore.depth", "altura");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            Location loc = player.getLocation();
            int y = loc.getBlockY();
            int diff = y - player.getWorld().getSeaLevel();
            String key = diff == 0 ? "player.depth.sea" : diff > 0 ? "player.depth.above" : "player.depth.below";
            plugin.messenger().send(player, key, Messenger.p("y", y), Messenger.p("blocks", Math.abs(diff)));
        }
    }

    private final class WhoisCommand extends SimpleCommand {
        WhoisCommand() {
            super(PlayerInfoModule.this.plugin, "whois", "sourcecore.whois");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            Player target = onlinePlayer(args[0]);
            if (target != null) {
                if (!canView(sender, target)) {
                    hiddenPlayer(sender, args[0]);
                    return;
                }
                showOnline(sender, target);
                return;
            }
            String name = args[0];
            plugin.players().findByName(name).whenComplete((result, error) -> sync(() -> {
                Player nowOnline = onlinePlayer(name);
                if (nowOnline != null) {
                    if (!canView(sender, nowOnline)) {
                        hiddenPlayer(sender, name);
                        return;
                    }
                    showOnline(sender, nowOnline);
                    return;
                }
                if (error != null || result == null || result.isEmpty()) {
                    plugin.messenger().error(sender, "player.seen.never", Messenger.p("player", name));
                    return;
                }
                PlayerData data = result.get();
                plugin.messenger().sendRaw(sender, "player.whois.header", Messenger.p("player", data.name()));
                plugin.messenger().sendRaw(sender, "player.whois.uuid", Messenger.p("uuid", data.uuid().toString()));
                plugin.messenger().sendRaw(sender, "player.whois.offline", Messenger.p("last", date(data.lastSeen())));
                plugin.messenger().sendRaw(sender, "player.whois.first", Messenger.p("first", date(data.firstJoin())));
                plugin.messenger().sendRaw(sender, "player.whois.playtime",
                        Messenger.p("time", Durations.ticks(data.playtimeTicks())));
            }));
        }

        private void showOnline(CommandSender sender, Player target) {
            Messenger m = plugin.messenger();
            PlayerData data = plugin.players().get(target.getUniqueId());
            m.sendRaw(sender, "player.whois.header", Messenger.p("player", target.getName()));
            m.sendRaw(sender, "player.whois.uuid", Messenger.p("uuid", target.getUniqueId().toString()));
            m.sendRaw(sender, "player.whois.status", Messenger.p("gamemode", target.getGameMode().name()),
                    Messenger.p("health", String.format(Locale.ROOT, "%.1f", target.getHealth())),
                    Messenger.p("food", target.getFoodLevel()), Messenger.p("level", target.getLevel()));
            m.sendRaw(sender, "player.whois.ping", Messenger.p("ping", target.getPing()));
            if (sender.hasPermission("sourcecore.whois.location")) {
                Location l = target.getLocation();
                m.sendRaw(sender, "player.whois.location", Messenger.p("world", l.getWorld().getName()),
                        Messenger.p("x", l.getBlockX()), Messenger.p("y", l.getBlockY()), Messenger.p("z", l.getBlockZ()));
            }
            if (sender.hasPermission("sourcecore.whois.ip") && target.getAddress() != null
                    && target.getAddress().getAddress() != null) {
                m.sendRaw(sender, "player.whois.ip", Messenger.p("ip", target.getAddress().getAddress().getHostAddress()));
            }
            m.sendRaw(sender, "player.whois.first", Messenger.p("first", date(data == null ? 0L : data.firstJoin())));
            m.sendRaw(sender, "player.whois.playtime", Messenger.p("time", Durations.ticks(PlayerService.playtimeTicks(target))));
            m.sendRaw(sender, "player.whois.language", Messenger.p("language", m.language(target)),
                    Messenger.p("afk", plugin.messenger().plain(sender, afk(target) ? "gui.common.yes" : "gui.common.no")));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 ? onlineNames(sender, args[0]) : List.of();
        }
    }
}
