package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.EconomyPlayer;
import dev.sourcecore.api.SourceCoreApi.EconomyTransaction;
import dev.sourcecore.api.SourceCoreApi.EconomyService;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.MailboxService;
import dev.sourcecore.economy.ItemCustodyService;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Migrated player-facing economy entry point. */
public final class EconomyModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private final List<SimpleCommand> commands = new ArrayList<>();
    private MailboxService mailbox;
    private ServiceRegistry.RegistrationHandle mailboxRegistration;
    private ItemCustodyService itemCustody;
    private ServiceRegistry.RegistrationHandle itemCustodyRegistration;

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
        mailbox = new MailboxService(plugin);
        Bukkit.getPluginManager().registerEvents(mailbox, plugin);
        mailboxRegistration = plugin.services().register(MailboxService.class, mailbox, id());
        itemCustody = new ItemCustodyService(plugin);
        Bukkit.getPluginManager().registerEvents(itemCustody, plugin);
        itemCustodyRegistration = plugin.services().register(ItemCustodyService.class, itemCustody, id());
        commands.clear();
        commands.add(new BalanceCommand(plugin));
        commands.add(new PayCommand(plugin));
        commands.add(new BalanceTopCommand(plugin));
        commands.add(new AdminEconomyCommand(plugin));
        commands.add(new MailboxCommand(plugin));
        plugin.commands().register(id(), commands.toArray(SimpleCommand[]::new));
        for (Player online : Bukkit.getOnlinePlayers()) itemCustody.recover(online);
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
        if (mailbox != null) HandlerList.unregisterAll(mailbox);
        if (itemCustody != null) HandlerList.unregisterAll(itemCustody);
        if (itemCustodyRegistration != null) { itemCustodyRegistration.close(); itemCustodyRegistration = null; }
        itemCustody = null;
        if (mailboxRegistration != null) {
            mailboxRegistration.close();
            mailboxRegistration = null;
        }
        mailbox = null;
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

    private static boolean hiddenFrom(CommandSender sender, UUID targetId) {
        if (!(sender instanceof Player viewer)) return false;
        Player target = Bukkit.getPlayer(targetId);
        return target != null && !viewer.equals(target) && !viewer.canSee(target);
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
            EconomyService economy = plugin.api().economy();
            if (args.length == 0) {
                Player self = requirePlayer(sender);
                if (self != null) show(sender, economy, new EconomyPlayer(self.getUniqueId(), self.getName()), null);
                return;
            }
            if (args.length == 1) {
                CurrencyInfo possibleCurrency = economy.currency(args[0]).orElse(null);
                if (possibleCurrency != null) {
                    Player self = requirePlayer(sender);
                    if (self != null) show(sender, economy, new EconomyPlayer(self.getUniqueId(), self.getName()), possibleCurrency);
                    return;
                }
                lookup(sender, economy, args[0], null);
                return;
            }
            CurrencyInfo selected = economy.currency(args[1]).orElse(null);
            if (selected == null) {
                plugin.messenger().error(sender, "economy.unknown-currency", Messenger.p("currency", args[1]));
                return;
            }
            lookup(sender, economy, args[0], selected);
        }

        private void lookup(CommandSender sender, EconomyService economy, String name, CurrencyInfo selected) {
            economy.player(name).whenComplete((player, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.getLogger().warning("Could not resolve economy player " + name + ": " + failure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                if (player.isEmpty()) {
                    plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", name));
                    return;
                }
                show(sender, economy, player.get(), selected);
            }));
        }

        private void show(CommandSender sender, EconomyService economy, EconomyPlayer target, CurrencyInfo selected) {
            boolean self = sender instanceof Player viewer && viewer.getUniqueId().equals(target.uuid());
            if (!self && !sender.hasPermission("sourcecore.economy.others")) {
                plugin.messenger().error(sender, "errors.no-permission");
                return;
            }
            if (hiddenFrom(sender, target.uuid())) {
                plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", target.name()));
                return;
            }
            String account = EconomyAccounts.player(target.uuid());
            if (selected != null) {
                economy.balance(account, selected.id()).whenComplete((balance, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        plugin.getLogger().warning("Could not read economy balance: " + failure.getMessage());
                        plugin.messenger().error(sender, "errors.internal");
                        return;
                    }
                    plugin.messenger().sendRaw(sender, "economy.balance-header", Messenger.p("player", target.name()));
                    plugin.messenger().sendRaw(sender, "economy.balance-line",
                            Messenger.p("currency", selected.name()),
                            Messenger.p("amount", economy.format(selected.id(), balance)));
                }));
                return;
            }
            economy.balances(target.uuid()).whenComplete((balances, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.getLogger().warning("Could not read economy balances: " + failure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                plugin.messenger().sendRaw(sender, "economy.balance-header", Messenger.p("player", target.name()));
                for (CurrencyInfo currency : economy.currencies()) {
                    BigDecimal balance = balances.getOrDefault(currency.id(), BigDecimal.ZERO);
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
                        .filter(id -> id.toLowerCase(java.util.Locale.ROOT)
                                .startsWith(args[0].toLowerCase(java.util.Locale.ROOT)))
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
            }
            if (amount.compareTo(minimum) < 0) {
                plugin.messenger().error(sender, "economy.minimum-transfer",
                        Messenger.p("amount", economy.format(currency.id(), minimum)));
                return;
            }

            economy.player(args[0]).whenComplete((target, lookupFailure) -> plugin.runSync(() -> {
                if (lookupFailure != null) {
                    plugin.getLogger().warning("Could not resolve payment target: " + lookupFailure.getMessage());
                    plugin.messenger().error(payer, "errors.internal");
                    return;
                }
                if (target.isEmpty()) {
                    plugin.messenger().error(payer, "errors.player-not-found", Messenger.p("player", args[0]));
                    return;
                }
                EconomyPlayer receiver = target.get();
                if (receiver.uuid().equals(payer.getUniqueId())) {
                    plugin.messenger().error(payer, "economy.pay-self");
                    return;
                }
                if (hiddenFrom(payer, receiver.uuid())) {
                    plugin.messenger().error(payer, "errors.player-not-found", Messenger.p("player", args[0]));
                    return;
                }
                String operationId = "pay:" + UUID.randomUUID();
                economy.pay(EconomyAccounts.player(payer.getUniqueId()), EconomyAccounts.player(receiver.uuid()),
                        currency.id(), amount, operationId,
                        "player-pay:" + payer.getUniqueId() + "->" + receiver.uuid())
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
                                    Messenger.p("amount", formatted), Messenger.p("player", receiver.name()));
                            Player onlineReceiver = Bukkit.getPlayer(receiver.uuid());
                            if (onlineReceiver != null) {
                                plugin.messenger().send(onlineReceiver, "economy.pay-received",
                                        Messenger.p("amount", formatted), Messenger.p("player", payer.getName()));
                            }
                        }));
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


    private static final class MailboxCommand extends SimpleCommand {
        private MailboxCommand(SourceCorePlugin plugin) {
            super(plugin, "mailbox", "sourcecore.economy.mailbox");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length != 0) {
                usage(sender);
                return;
            }
            MailboxService service = plugin.services().find(MailboxService.class).orElse(null);
            if (service == null) {
                plugin.messenger().error(sender, "errors.module-disabled");
                return;
            }
            UUID owner = player.getUniqueId();
            service.pendingCount(owner).whenComplete((count, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    plugin.getLogger().warning("Could not read mailbox count for " + owner + ": " + failure.getMessage());
                    plugin.messenger().error(player, "errors.internal");
                    return;
                }
                if (count == null || count <= 0) {
                    plugin.messenger().send(player, "mailbox.empty");
                    return;
                }
                plugin.messenger().send(player, "mailbox.pending", Messenger.p("amount", count));
                service.deliver(player);
            }));
        }
    }

    private static final class AdminEconomyCommand extends SimpleCommand {
        private AdminEconomyCommand(SourceCorePlugin plugin) {
            super(plugin, "eco", "sourcecore.economy.admin", "economy", "ecocore");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                usage(sender);
                return;
            }
            String action = args[0].toLowerCase(java.util.Locale.ROOT);
            if (action.equals("history")) {
                showHistory(sender, args);
                return;
            }
            if (args.length < 3 || args.length > 4
                    || (!action.equals("give") && !action.equals("take") && !action.equals("set"))) {
                usage(sender);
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
            economy.player(args[1]).whenComplete((target, lookupFailure) -> plugin.runSync(() -> {
                if (lookupFailure != null) {
                    plugin.getLogger().warning("Could not resolve admin economy target: " + lookupFailure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                if (target.isEmpty()) {
                    plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", args[1]));
                    return;
                }
                EconomyPlayer player = target.get();
                String account = EconomyAccounts.player(player.uuid());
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
                            Messenger.p("player", player.name()));
                    Player onlineTarget = Bukkit.getPlayer(player.uuid());
                    if (onlineTarget != null) {
                        plugin.messenger().send(onlineTarget, "economy.admin-adjusted-target",
                                Messenger.p("action", action), Messenger.p("amount", formatted));
                    }
                }));
            }));
        }

        private void showHistory(CommandSender sender, String[] args) {
            if (args.length < 2 || args.length > 3) {
                usage(sender);
                return;
            }
            EconomyService economy = plugin.api().economy();
            CurrencyInfo currency = resolveCurrency(economy, args.length == 3 ? args[2] : null);
            if (currency == null) {
                plugin.messenger().error(sender, "economy.unknown-currency",
                        Messenger.p("currency", args.length == 3 ? args[2] : ""));
                return;
            }
            economy.player(args[1]).whenComplete((target, lookupFailure) -> plugin.runSync(() -> {
                if (lookupFailure != null) {
                    plugin.getLogger().warning("Could not resolve economy history target: " + lookupFailure.getMessage());
                    plugin.messenger().error(sender, "errors.internal");
                    return;
                }
                if (target.isEmpty()) {
                    plugin.messenger().error(sender, "errors.player-not-found", Messenger.p("player", args[1]));
                    return;
                }
                EconomyPlayer player = target.get();
                economy.history(EconomyAccounts.player(player.uuid()), currency.id(), 10, 0)
                        .whenComplete((entries, failure) -> plugin.runSync(() -> {
                            if (failure != null) {
                                plugin.getLogger().warning("Could not read economy history: " + failure.getMessage());
                                plugin.messenger().error(sender, "errors.internal");
                                return;
                            }
                            if (entries.isEmpty()) {
                                plugin.messenger().send(sender, "economy.history-empty",
                                        Messenger.p("player", player.name()), Messenger.p("currency", currency.name()));
                                return;
                            }
                            plugin.messenger().sendRaw(sender, "economy.history-header",
                                    Messenger.p("player", player.name()), Messenger.p("currency", currency.name()));
                            for (EconomyTransaction entry : entries) {
                                plugin.messenger().sendRaw(sender, "economy.history-line",
                                        Messenger.p("type", entry.operationType()),
                                        Messenger.p("amount", economy.format(currency.id(), entry.amount())),
                                        Messenger.p("from", entry.fromAccount()),
                                        Messenger.p("to", entry.toAccount()),
                                        Messenger.p("reason", entry.reason()));
                            }
                        }));
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("give", "take", "set", "history"));
            if (args.length == 2) return onlineNames(sender, args[1]);
            if (args.length == 3 && args[0].equalsIgnoreCase("history")) {
                return filter(args[2], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList());
            }
            if (args.length == 4) {
                return filter(args[3], plugin.api().economy().currencies().stream().map(CurrencyInfo::id).toList());
            }
            return List.of();
        }
    }
}
