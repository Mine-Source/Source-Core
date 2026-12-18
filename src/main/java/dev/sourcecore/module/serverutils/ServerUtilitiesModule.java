package dev.sourcecore.module.serverutils;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.Durations;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** /serverinfo, /world, /rules y /help. */
public final class ServerUtilitiesModule extends AbstractModule {

    private static final int HELP_PAGE_SIZE = 8;

    public ServerUtilitiesModule(SourceCorePlugin plugin) {
        super(plugin, "server-utilities");
    }

    @Override
    protected void start() {
        commands(new ServerInfoCommand(), new WorldCommand(), new RulesCommand(),
                new SleepingPercentageCommand(), new WorldRuleCommand(), new HelpCommand());
    }

    private final class ServerInfoCommand extends SimpleCommand {
        ServerInfoCommand() {
            super(ServerUtilitiesModule.this.plugin, "serverinfo", "sourcecore.serverinfo", "si");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Messenger m = plugin.messenger();
            long uptime = ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;
            double tps = Platform.tps();
            m.sendRaw(sender, "server.info.header");
            m.sendRaw(sender, "server.info.software", Messenger.p("name", Bukkit.getName()),
                    Messenger.p("version", Bukkit.getBukkitVersion()));
            m.sendRaw(sender, "server.info.build", Messenger.p("build", Bukkit.getVersion()));
            m.sendRaw(sender, "server.info.players", Messenger.p("online", Bukkit.getOnlinePlayers().size()),
                    Messenger.p("max", Bukkit.getMaxPlayers()));
            m.sendRaw(sender, "server.info.uptime", Messenger.p("time", Durations.format(uptime)));
            m.sendRaw(sender, "server.info.tps", Messenger.p("tps", tps < 0 ? "-" : String.format(Locale.ROOT, "%.2f", tps)));
            m.sendRaw(sender, "server.info.worlds", Messenger.p("count", Bukkit.getWorlds().size()));
            m.sendRaw(sender, "server.info.plugins", Messenger.p("count", Bukkit.getPluginManager().getPlugins().length));
            m.sendRaw(sender, "server.info.java", Messenger.p("java", System.getProperty("java.version")));
            m.sendRaw(sender, "server.info.distances", Messenger.p("view", Bukkit.getViewDistance()),
                    Messenger.p("sim", Bukkit.getSimulationDistance()));
        }
    }

    private final class WorldCommand extends SimpleCommand {
        WorldCommand() {
            super(ServerUtilitiesModule.this.plugin, "world", "sourcecore.world");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            World world;
            if (args.length >= 1) {
                world = Bukkit.getWorld(args[0]);
                if (world == null) {
                    plugin.messenger().error(sender, "server.world.unknown", Messenger.p("world", args[0]));
                    return;
                }
            } else if (sender instanceof Player player) {
                world = player.getWorld();
            } else {
                List<World> loadedWorlds = Bukkit.getWorlds();
                if (loadedWorlds.isEmpty()) {
                    plugin.messenger().error(sender, "server.world.none");
                    return;
                }
                world = loadedWorlds.get(0);
            }
            Messenger m = plugin.messenger();
            m.sendRaw(sender, "server.world.header", Messenger.p("world", world.getName()));
            m.sendRaw(sender, "server.world.environment", Messenger.p("environment", world.getEnvironment().name()),
                    Messenger.p("difficulty", world.getDifficulty().name()));
            m.sendRaw(sender, "server.world.time", Messenger.p("time", world.getTime()),
                    Messenger.p("day", world.getFullTime() / 24000L));
            m.sendRaw(sender, "server.world.weather", Messenger.c("weather", m.component(sender,
                    world.hasStorm() ? (world.isThundering() ? "server.world.storm" : "server.world.rain") : "server.world.clear")));
            m.sendRaw(sender, "server.world.players", Messenger.p("count", Platform.playerCount(world)));
            m.sendRaw(sender, "server.world.chunks", Messenger.p("chunks", Platform.loadedChunkCount(world)),
                    Messenger.p("entities", Platform.loadedEntityCount(world)), Messenger.p("tiles", Platform.loadedTileEntityCount(world)));
            m.sendRaw(sender, "server.world.border", Messenger.p("size", (long) world.getWorldBorder().getSize()));
            m.sendRaw(sender, "server.world.spawn", Messenger.p("x", world.getSpawnLocation().getBlockX()),
                    Messenger.p("y", world.getSpawnLocation().getBlockY()), Messenger.p("z", world.getSpawnLocation().getBlockZ()));
            if (sender.hasPermission("sourcecore.world.seed")) {
                m.sendRaw(sender, "server.world.seed", Messenger.p("seed", world.getSeed()));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) {
                return List.of();
            }
            return filter(args[0], Bukkit.getWorlds().stream().map(World::getName).collect(Collectors.toList()));
        }
    }

    private final class RulesCommand extends SimpleCommand {
        RulesCommand() {
            super(ServerUtilitiesModule.this.plugin, "rules", "sourcecore.rules", "reglas");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Messenger m = plugin.messenger();
            m.sendRaw(sender, "server.rules.header");
            for (String line : plugin.localization().lines(m.language(sender), "server.rules.lines")) {
                dev.sourcecore.util.Platform.send(sender, plugin.localization().parse(line));
            }
        }
    }

    private final class SleepingPercentageCommand extends SimpleCommand {
        SleepingPercentageCommand() {
            super(ServerUtilitiesModule.this.plugin, "sleepingpercentage", "sourcecore.world.gamerule");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            World world;
            int valueIndex;
            if (args.length == 0) {
                world = sender instanceof Player player ? player.getWorld()
                        : Bukkit.getWorlds().stream().findFirst().orElse(null);
                valueIndex = -1;
            } else if (args.length == 1) {
                Integer parsed = parse(args[0]);
                if (parsed != null) {
                    world = sender instanceof Player player ? player.getWorld()
                            : Bukkit.getWorlds().stream().findFirst().orElse(null);
                    valueIndex = 0;
                } else {
                    world = Bukkit.getWorld(args[0]);
                    valueIndex = -1;
                }
            } else {
                world = Bukkit.getWorld(args[0]);
                valueIndex = 1;
            }
            if (world == null) {
                plugin.messenger().error(sender, "server.sleeping.world-unknown");
                return;
            }
            if (valueIndex < 0) {
                plugin.messenger().sendRaw(sender, "server.sleeping.current",
                        Messenger.p("world", world.getName()),
                        Messenger.p("percentage", world.getGameRuleValue(GameRule.PLAYERS_SLEEPING_PERCENTAGE)));
                return;
            }
            Integer percentage = parse(args[valueIndex]);
            if (percentage == null || percentage < 0 || percentage > 100) {
                plugin.messenger().error(sender, "server.sleeping.invalid");
                return;
            }
            if (!world.setGameRule(GameRule.PLAYERS_SLEEPING_PERCENTAGE, percentage)) {
                plugin.messenger().error(sender, "server.sleeping.failed");
                return;
            }
            plugin.messenger().sendRaw(sender, "server.sleeping.changed",
                    Messenger.p("world", world.getName()), Messenger.p("percentage", percentage));
            if (plugin.audit() != null) plugin.audit().record(
                    sender instanceof Player player ? player.getUniqueId() : null,
                    sender.getName(), "world.gamerule.sleeping-percentage", world.getName(),
                    "SUCCESS", Integer.toString(percentage));
        }

        private Integer parse(String value) {
            try { return Integer.valueOf(value); }
            catch (NumberFormatException ignored) { return null; }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> values = new ArrayList<>(Bukkit.getWorlds().stream().map(World::getName).toList());
                values.addAll(List.of("0", "25", "50", "75", "100"));
                return values.stream().filter(value -> value.toLowerCase(Locale.ROOT)
                        .startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 2) return List.of("0", "25", "50", "75", "100");
            return List.of();
        }
    }

    private final class WorldRuleCommand extends SimpleCommand {
        WorldRuleCommand() {
            super(ServerUtilitiesModule.this.plugin, "worldrule", "sourcecore.world.gamerule");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args.length > 3) {
                plugin.messenger().error(sender, "server.sleeping.worldrule-usage");
                return;
            }
            World world;
            String ruleName;
            String value = null;
            if (args.length == 1) {
                world = defaultWorld(sender);
                ruleName = args[0];
            } else if (args.length == 2 && Bukkit.getWorld(args[0]) != null) {
                world = Bukkit.getWorld(args[0]);
                ruleName = args[1];
            } else if (args.length == 2) {
                world = defaultWorld(sender);
                ruleName = args[0];
                value = args[1];
            } else {
                world = Bukkit.getWorld(args[0]);
                ruleName = args[1];
                value = args[2];
            }
            if (world == null) {
                plugin.messenger().error(sender, "server.sleeping.world-unknown");
                return;
            }
            GameRule<?> rule = null;
            for (GameRule<?> candidate : GameRule.values()) {
                if (candidate.getName().equalsIgnoreCase(ruleName)) {
                    rule = candidate;
                    break;
                }
            }
            if (rule == null) {
                plugin.messenger().error(sender, "server.sleeping.rule-unknown", Messenger.p("rule", ruleName));
                return;
            }
            if (value == null) {
                plugin.messenger().sendRaw(sender, "server.sleeping.rule-current",
                        Messenger.p("world", world.getName()), Messenger.p("rule", rule.getName()),
                        Messenger.p("value", world.getGameRuleValue(rule)));
                return;
            }
            if (!world.setGameRuleValue(rule.getName(), value)) {
                plugin.messenger().error(sender, "server.sleeping.rule-invalid",
                        Messenger.p("rule", rule.getName()), Messenger.p("value", value));
                return;
            }
            plugin.messenger().sendRaw(sender, "server.sleeping.rule-changed",
                    Messenger.p("world", world.getName()), Messenger.p("rule", rule.getName()),
                    Messenger.p("value", world.getGameRuleValue(rule)));
            if (plugin.audit() != null) plugin.audit().record(
                    sender instanceof Player player ? player.getUniqueId() : null,
                    sender.getName(), "world.gamerule.change", world.getName(),
                    "SUCCESS", rule.getName() + "=" + value);
        }

        private World defaultWorld(CommandSender sender) {
            if (sender instanceof Player player) return player.getWorld();
            return Bukkit.getWorlds().stream().findFirst().orElse(null);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> values = new ArrayList<>(Bukkit.getWorlds().stream().map(World::getName).toList());
                for (GameRule<?> rule : GameRule.values()) values.add(rule.getName());
                return values.stream().filter(value -> value.toLowerCase(Locale.ROOT)
                        .startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 2 && Bukkit.getWorld(args[0]) != null) {
                return java.util.Arrays.stream(GameRule.values()).map(rule -> rule.getName())
                        .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            return List.of();
        }
    }

    private final class HelpCommand extends SimpleCommand {
        HelpCommand() {
            super(ServerUtilitiesModule.this.plugin, "help", "sourcecore.help", "ayuda", "?");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Messenger m = plugin.messenger();
            List<SimpleCommand> visible = visibleCommands(sender);
            Integer requestedPage = args.length >= 1 ? parsePage(args[0]) : 1;
            if (requestedPage == null) {
                String name = args[0].toLowerCase(Locale.ROOT);
                for (SimpleCommand command : visible) {
                    if (command.getName().equals(name) || command.getAliases().contains(name)) {
                        m.sendRaw(sender, "server.help.command-header", Messenger.p("command", command.getName()));
                        m.sendRaw(sender, "server.help.description", Messenger.c("text",
                                m.component(sender, command.descriptionKey())));
                        m.sendRaw(sender, "server.help.usage", Messenger.c("text", m.component(sender, command.usageKey())));
                        if (!command.getAliases().isEmpty()) {
                            m.sendRaw(sender, "server.help.aliases", Messenger.p("aliases", String.join(", ", command.getAliases())));
                        }
                        return;
                    }
                }
                m.error(sender, "server.help.unknown", Messenger.p("command", args[0]));
                return;
            }
            int page = Math.max(1, requestedPage);
            int pages = Math.max(1, (visible.size() + HELP_PAGE_SIZE - 1) / HELP_PAGE_SIZE);
            page = Math.max(1, Math.min(page, pages));
            m.sendRaw(sender, "server.help.header", Messenger.p("page", page), Messenger.p("pages", pages));
            int from = (page - 1) * HELP_PAGE_SIZE;
            for (int i = from; i < Math.min(visible.size(), from + HELP_PAGE_SIZE); i++) {
                SimpleCommand command = visible.get(i);
                Component line = m.component(sender, "server.help.entry", Messenger.p("command", command.getName()),
                        Messenger.c("description", m.component(sender, command.descriptionKey())))
                        .clickEvent(ClickEvent.suggestCommand("/sourcecore:" + command.getName() + " "))
                        .hoverEvent(HoverEvent.showText(m.component(sender, command.usageKey())));
                dev.sourcecore.util.Platform.send(sender, line);
            }
            if (pages > 1) {
                Component prev = m.component(sender, "server.help.prev").clickEvent(ClickEvent.runCommand("/sourcecore:help " + (page - 1)));
                Component next = m.component(sender, "server.help.next").clickEvent(ClickEvent.runCommand("/sourcecore:help " + (page + 1)));
                dev.sourcecore.util.Platform.send(sender, page > 1 ? prev.append(Component.text("  ")).append(next) : next);
            }
        }

        private Integer parsePage(String value) {
            try {
                return Integer.valueOf(value);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private List<SimpleCommand> visibleCommands(CommandSender sender) {
            List<SimpleCommand> list = new ArrayList<>();
            for (SimpleCommand command : plugin.commands().all()) {
                String permission = command.getPermission();
                if (permission == null || sender.hasPermission(permission)) {
                    list.add(command);
                }
            }
            list.sort((a, b) -> a.getName().compareTo(b.getName()));
            return list;
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (SimpleCommand command : visibleCommands(sender)) {
                names.add(command.getName());
            }
            return filter(args[0], names);
        }
    }
}
