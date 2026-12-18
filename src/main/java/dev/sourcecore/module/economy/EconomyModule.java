package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.EconomyService;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerJoinEvent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** First migrated player-facing economy commands. Domain services are added to this module incrementally. */
public final class EconomyModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private final List<SimpleCommand> commands = new ArrayList<>();

    public EconomyModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "economy";
    }

    @Override
    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        commands.clear();
        commands.add(new BalanceCommand(plugin));
        commands.add(new PayCommand(plugin));
        commands.add(new BalanceTopCommand(plugin));
        commands.add(new AdminEconomyCommand(plugin));
        plugin.commands().register(id(), commands.toArray(SimpleCommand[]::new));
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
        commands.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        plugin.api().economy().initializePlayer(event.getPlayer().getUniqueId())
                .whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().warning("Could not initialize economy accounts for "
                                + event.getPlayer().getUniqueId() + ": " + failure.getMessage());
                    }
                });
    }

    private static Player onlineTarget(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getName().equalsIgnoreCase(name)) {
                    target = online;
                    break;
                }
            }
        }
        if (target != null && sender instanceof Player viewer && !viewer.equals(target) && !viewer.canSee(target)) {
            return null;
        }
        return target;
    }

    private static BigDecimal parseAmount(String input) {
        BigDecimal value = parseNonNegative(input);
        return value != null && value.signum() > 0 ? value : null;
    }

    private static BigDecimal parseNonNegative(String input) {
        try {
            BigDecimal value = new BigDecimal(input);
            return value.signum() >= 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static CurrencyInfo resolveCurrency(EconomyService economy, String id) {
        return id == null ? economy.currency(economy.defaultCurrency()).orElse(null)
                : economy.currency(id).orElse(null);
    }

    private static final class BalanceCommand extends SimpleCommand {
        private BalanceCommand(SourceCorePlugin plugin) {
            super(plugin, "balance", "sourcecore.economy.use", "bal", "money");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 2) {
                usage(sender);
                return;
            }
            Player target;
            CurrencyInfo selected = null;
            if (args.length == 0) {
                target = requirePlayer(sender);
                if (target == null) return;
            } else if (args.length == 1) {
                CurrencyInfo possibleCurrency = plugin.api().economy().currency(args[0]).orElse(null);
                if (possibleCurrency != null) {
                    target = requirePlayer(sender);
                    if (target == null) return;
                    selected = possibleCurrency;
                } else {
                    target = onlineTarget(sender, args[0]);
                }
            } else {
                target = onlineTarget(sender, args[0]);
                if (target == null) {
                    plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", args[0]));
                    return;
                }
                selected = resolveCurrency(plugin.api().economy(), args[1]);
                if (selected == null) {
                    plugin.messenger().error(sender, "economy.unknown-currency",
                            Messenger.p("currency", args[1]));
                    return;
                }
            }
            if (target == null) {
                plugin.messenger().error(sender, "errors.player-not-found",
                        Messenger.p("player", args.length == 0 ? "" : args[0]));
                return;
            }
            if (!target.equals(sender) && !sender.hasPermission("sourcecore.economy.others")) {
                plugin.messenger().error(sender, "errors.no-permission");
                return;
            }
            EconomyService economy = plugin.api().economy();
            String account = EconomyAccounts.player(target.getUniqueId());
            List<CurrencyInfo> currencies = selected == null ? List.copyOf(economy.currencies()) : List.of(selected);
            if (currencies.isEmpty()) {
                plugin.messenger().send(sender, "economy.no-currencies");
                return;
            }
            List<CompletableFuture<BigDecimal>> futures = currencies.stream()
                    .map(currency -> economy.balance(account, currency.id()))
                    .toList();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((ignored, failure) ->
                    plugin.runSync(() -> {
                        if (failure != null) {
                            plugin.getLogger().warning("Could not read economy balance: " + failure.getMessage());
                            plugin.messenger().error(sender, "errors.internal");
                            return;
                        }
                        plugin.messenger().sendRaw(sender, "economy.balance-header",
                                Messenger.p("player", target.getName()));
                        for (int i = 0; i < currencies.size(); i++) {
                            BigDecimal balance = futures.get(i).join();
                            CurrencyInfo currency = currencies.get(i);
                            plugin.messenger().sendRaw(sender, "economy.balance-line",
                                    Messenger.p("currency", currency.name()),
                                    Messenger.p("amount", economy.format(currency.id(), balance)));
                        }
                    }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> options = new ArrayList<>(onlineNames(sender, args[0]));
                plugin.api().economy().currencies().stream().map(CurrencyInfo::id)
                        .filter(id -> id.toLowerCase(java.util.Locale.ROOT).startsWith(args[0].toLowerCase(java.util.Locale.ROOT)))
                        .forEach(options::add);
                return options;
            }
            if (args.length == 2) {
                return filter(args[1], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList());
            }
            return List.of();
        }
    }

    private static final class PayCommand extends SimpleCommand {
        private PayCommand(SourceCorePlugin plugin) {
            super(plugin, "pay", "sourcecore.economy.pay");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player payer = requirePlayer(sender);
            if (payer == null) return;
            if (args.length < 2 || args.length > 3) {
                usage(sender);
                return;
            }
            Player target = onlineTarget(sender, args[0]);
            if (target == null) {
                plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", args[0]));
                return;
            }
            if (target.equals(payer)) {
                plugin.messenger().error(sender, "economy.pay-self");
                return;
            }
            BigDecimal amount = parseAmount(args[1]);
            if (amount == null) {
                plugin.messenger().error(sender, "errors.invalid-amount");
                return;
            }
            EconomyService economy = plugin.api().economy();
            CurrencyInfo currency = resolveCurrency(economy, args.length == 3 ? args[2] : null);
            if (currency == null) {
                plugin.messenger().error(sender, "economy.unknown-currency",
                        Messenger.p("currency", args.length == 3 ? args[2] : ""));
                return;
            }
            if (!currency.transferable()) {
                plugin.messenger().error(sender, "economy.currency-not-transferable",
                        Messenger.p("currency", currency.name()));
                return;
            }
            BigDecimal minimum;
            try {
                minimum = new BigDecimal(plugin.configs().get("economy.yml").getString("min-transfer", "0.01"));
            } catch (NumberFormatException invalidMinimum) {
                minimum = new BigDecimal("0.01");
                plugin.getLogger().warning("economy.yml min-transfer is invalid; using 0.01.");
            }
            if (amount.compareTo(minimum) < 0) {
                plugin.messenger().error(sender, "economy.minimum-transfer",
                        Messenger.p("amount", economy.format(currency.id(), minimum)));
                return;
            }
            String from = EconomyAccounts.player(payer.getUniqueId());
            String to = EconomyAccounts.player(target.getUniqueId());
            String operationId = "pay:" + UUID.randomUUID();
            economy.pay(from, to, currency.id(), amount, operationId,
                    "player-pay:" + payer.getUniqueId() + "->" + target.getUniqueId())
                    .whenComplete((payment, failure) -> plugin.runSync(() -> {
                        if (failure != null) {
                            plugin.getLogger().warning("Economy payment failed: " + failure.getMessage());
                            plugin.messenger().error(payer, "errors.internal");
                            return;
                        }
                        if (payment.result() == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                            plugin.messenger().error(payer, "errors.insufficient-funds");
                            return;
                        }
                        String formatted = economy.format(currency.id(), payment.amount());
                        if (payment.fee().signum() > 0 || payment.tax().signum() > 0) {
                            plugin.messenger().send(payer, "economy.pay-fees",
                                    Messenger.p("fee", economy.format(currency.id(), payment.fee())),
                                    Messenger.p("tax", economy.format(currency.id(), payment.tax())));
                        }
                        plugin.messenger().send(payer, "economy.pay-sent",
                                Messenger.p("amount", formatted), Messenger.p("player", target.getName()));
                        plugin.messenger().send(target, "economy.pay-received",
                                Messenger.p("amount", formatted), Messenger.p("player", payer.getName()));
                    }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return onlineNames(sender, args[0]);
            if (args.length == 3) {
                return filter(args[2], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList());
            }
            return List.of();
        }
    }

    private static final class BalanceTopCommand extends SimpleCommand {
        private BalanceTopCommand(SourceCorePlugin plugin) {
            super(plugin, "baltop", "sourcecore.economy.use", "balancetop");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 1) {
                usage(sender);
                return;
            }
            EconomyService economy = plugin.api().economy();
            CurrencyInfo currency = resolveCurrency(economy, args.length == 1 ? args[0] : null);
            if (currency == null) {
                plugin.messenger().error(sender, "economy.unknown-currency",
                        Messenger.p("currency", args.length == 1 ? args[0] : ""));
                return;
            }
            economy.topBalances(currency.id(), 10).whenComplete((top, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.getLogger().warning("Could not load economy leaderboard: " + failure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                if (top.isEmpty()) {
                    plugin.messenger().send(sender, "economy.baltop-empty");
                    return;
                }
                plugin.messenger().sendRaw(sender, "economy.baltop-header",
                        Messenger.p("currency", currency.name()));
                for (int i = 0; i < top.size(); i++) {
                    var entry = top.get(i);
                    plugin.messenger().sendRaw(sender, "economy.baltop-line",
                            Messenger.p("rank", i + 1), Messenger.p("player", entry.playerName()),
                            Messenger.p("amount", economy.format(currency.id(), entry.balance())));
                }
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1
                    ? filter(args[0], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList())
                    : List.of();
        }
    }

    private static final class AdminEconomyCommand extends SimpleCommand {
        private AdminEconomyCommand(SourceCorePlugin plugin) {
            super(plugin, "eco", "sourcecore.economy.admin", "economy", "ecocore");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length < 3 || args.length > 4) {
                usage(sender);
                return;
            }
            String action = args[0].toLowerCase(java.util.Locale.ROOT);
            if (!action.equals("give") && !action.equals("take") && !action.equals("set")) {
                usage(sender);
                return;
            }
            Player target = onlineTarget(sender, args[1]);
            if (target == null) {
                plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", args[1]));
                return;
            }
            BigDecimal amount = action.equals("set") ? parseNonNegative(args[2]) : parseAmount(args[2]);
            if (amount == null) {
                plugin.messenger().error(sender, "errors.invalid-amount");
                return;
            }
            EconomyService economy = plugin.api().economy();
            CurrencyInfo currency = resolveCurrency(economy, args.length == 4 ? args[3] : null);
            if (currency == null) {
                plugin.messenger().error(sender, "economy.unknown-currency",
                        Messenger.p("currency", args.length == 4 ? args[3] : ""));
                return;
            }
            String account = EconomyAccounts.player(target.getUniqueId());
            String operationId = "admin:" + UUID.randomUUID();
            String reason = "admin-" + action + ":" + sender.getName();
            CompletableFuture<EconomyOperationResult> operation = switch (action) {
                case "give" -> economy.deposit(account, currency.id(), amount, operationId, reason);
                case "take" -> economy.withdraw(account, currency.id(), amount, operationId, reason);
                case "set" -> economy.setBalance(account, currency.id(), amount, operationId,
                        sender.getName(), reason);
                default -> throw new IllegalStateException("Unsupported economy admin action.");
            };
            operation.whenComplete((result, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.getLogger().warning("Admin economy adjustment failed: " + failure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                    plugin.messenger().error(sender, "errors.insufficient-funds");
                    return;
                }
                String formatted = economy.format(currency.id(), amount);
                plugin.messenger().send(sender, "economy.admin-adjusted",
                        Messenger.p("action", action), Messenger.p("amount", formatted),
                        Messenger.p("player", target.getName()));
                plugin.messenger().send(target, "economy.admin-adjusted-target",
                        Messenger.p("action", action), Messenger.p("amount", formatted));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("give", "take", "set"));
            if (args.length == 2) return onlineNames(sender, args[1]);
            if (args.length == 4) return filter(args[3], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList());
            return List.of();
        }
    }
}
