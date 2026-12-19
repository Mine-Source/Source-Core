package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.BankService;
import dev.sourcecore.economy.BankService.Account;
import dev.sourcecore.economy.BankService.BankException;
import dev.sourcecore.economy.BankService.Member;
import dev.sourcecore.economy.BankService.StatementLine;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Personal/shared bank module with GUI workflows and scheduled interest. */
public final class BankModule implements Module {
    private final SourceCorePlugin plugin;
    private BankService service;
    private BukkitTask interestTask;
    private ServiceRegistry.RegistrationHandle registration;

    public BankModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "bank";
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("economy");
    }

    @Override
    public void enable() {
        service = new BankService(plugin, plugin.api().currencyRegistry(), plugin.api().economyLedger());
        registration = plugin.services().register(BankService.class, service, id());
        plugin.commands().register(id(), new BankCommand());
        int interval = Math.max(1, Math.min(10080,
                plugin.configs().get("economy.yml").getInt("bank.interest.interval-minutes", 60)));
        long ticks = interval * 60L * 20L;
        interestTask = Bukkit.getScheduler().runTaskTimer(plugin, () ->
                service.payInterest().exceptionally(failure -> {
                    plugin.getLogger().warning("Bank interest cycle failed: " + failure.getMessage());
                    return 0;
                }), ticks, ticks);
    }

    @Override
    public void disable() {
        if (interestTask != null) {
            interestTask.cancel();
            interestTask = null;
        }
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
    }

    public BankService service() {
        return service;
    }

    private void openMain(Player player) {
        service.mine(player.getUniqueId()).whenComplete((accounts, failure) -> plugin.runSync(() -> {
            if (failure != null) {
                showError(player, failure);
                return;
            }
            new BankMainMenu(player, accounts).open();
        }));
    }

    private void openAccount(Player player, String id) {
        boolean admin = player.hasPermission("sourcecore.economy.bank.admin");
        service.get(id, player.getUniqueId(), admin).whenComplete((account, failure) -> plugin.runSync(() -> {
            if (failure != null) {
                showError(player, failure);
                openMain(player);
                return;
            }
            new BankAccountMenu(player, account).open();
        }));
    }

    private void showError(Player player, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
        if (cause instanceof BankException bank) {
            plugin.messenger().error(player, bank.key());
        } else if (cause instanceof IllegalArgumentException) {
            plugin.messenger().error(player, "bank.invalid");
        } else {
            plugin.getLogger().warning("Bank operation failed: " + cause.getMessage());
            plugin.messenger().error(player, "errors.internal");
        }
    }

    private final class BankCommand extends SimpleCommand {
        private BankCommand() {
            super(plugin, "bank", "sourcecore.economy.bank.use", "banking");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length > 1) {
                usage(sender);
                return;
            }
            if (args.length == 1) openAccount(player, args[0]);
            else openMain(player);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return List.of();
        }
    }

    private final class BankMainMenu extends Menu {
        private final List<Account> accounts;

        private BankMainMenu(Player viewer) {
            this(viewer, null);
        }

        private BankMainMenu(Player viewer, List<Account> accounts) {
            super(plugin, viewer, 6);
            this.accounts = accounts;
        }

        @Override
        protected Component title() {
            return msg().component(viewer, "gui.bank.title");
        }

        @Override
        protected void build() {
            if (accounts == null) {
                set(4, icon(Material.CLOCK, "gui.bank.loading"), null);
                closeButton(53);
                service.mine(viewer.getUniqueId()).whenComplete((loaded, failure) -> plugin.runSync(() -> {
                    if (failure != null) showError(viewer, failure);
                    else new BankMainMenu(viewer, loaded).open();
                }));
                return;
            }
            set(4, icon(Material.GOLD_BLOCK, "gui.bank.header",
                    Messenger.p("count", accounts.size())), null);
            int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};
            for (int i = 0; i < Math.min(accounts.size(), slots.length); i++) {
                Account account = accounts.get(i);
                set(slots[i], icon("SHARED".equals(account.type()) ? Material.ENDER_CHEST : Material.CHEST,
                        "gui.bank.account", Messenger.p("name", account.name()),
                        Messenger.p("id", account.id()),
                        Messenger.p("balance", plugin.api().economy().format(account.currency(), account.balance())),
                        Messenger.p("currency", account.currency()),
                        Messenger.p("role", account.role())), click -> openAccount(viewer, account.id()));
            }
            set(47, icon(Material.BARREL, "gui.bank.create-personal"), click -> promptCreate(viewer, "PERSONAL"));
            set(51, icon(Material.ENDER_CHEST, "gui.bank.create-shared"), click -> promptCreate(viewer, "SHARED"));
            if (viewer.hasPermission("sourcecore.economy.bank.admin")) {
                set(49, icon(Material.BEACON, "gui.bank.admin"), click ->
                        service.all().whenComplete((all, failure) -> plugin.runSync(() -> {
                            if (failure != null) showError(viewer, failure);
                            else new BankMainMenu(viewer, all).open();
                        })));
            }
            closeButton(53);
            fillEmpty();
        }

        private void promptCreate(Player player, String type) {
            if (!player.hasPermission("sourcecore.economy.bank.create")) {
                msg().error(player, "errors.no-permission");
                return;
            }
            plugin.menus().input().prompt(player, "gui.bank.prompt-name", name -> {
                String currency = plugin.api().economy().defaultCurrency();
                service.create(player.getUniqueId(), player.getName(), name, type, currency)
                        .whenComplete((id, failure) -> plugin.runSync(() -> {
                            if (failure != null) showError(player, failure);
                            else {
                                msg().send(player, "bank.created", Messenger.p("id", id), Messenger.p("name", name));
                            }
                            openMain(player);
                        }));
            }, () -> openMain(player));
        }
    }

    private final class BankAccountMenu extends Menu {
        private final Account account;

        private BankAccountMenu(Player viewer, Account account) {
            super(plugin, viewer, 6);
            this.account = account;
        }

        @Override
        protected Component title() {
            return msg().component(viewer, "gui.bank.account-title", Messenger.p("name", account.name()));
        }

        @Override
        protected void build() {
            set(4, icon(Material.CHEST, "gui.bank.account",
                    Messenger.p("name", account.name()), Messenger.p("id", account.id()),
                    Messenger.p("balance", plugin.api().economy().format(account.currency(), account.balance())),
                    Messenger.p("currency", account.currency()), Messenger.p("role", account.role())), null);
            set(20, icon(Material.HOPPER, "gui.bank.deposit"), click -> promptAmount(viewer, "deposit"));
            if (account.canWithdraw()) {
                set(22, icon(Material.GOLD_INGOT, "gui.bank.withdraw"), click -> promptAmount(viewer, "withdraw"));
                set(24, icon(Material.EXPERIENCE_BOTTLE, "gui.bank.transfer"), click -> promptTransfer(viewer));
            }
            if ("SHARED".equals(account.type())) {
                set(30, icon(Material.PLAYER_HEAD, "gui.bank.members"), click -> openMembers(viewer));
            }
            set(32, icon(Material.WRITABLE_BOOK, "gui.bank.statement"), click -> openStatement(viewer));
            if (viewer.hasPermission("sourcecore.economy.bank.admin")) {
                set(40, icon(Material.CLOCK, "gui.bank.interest",
                        Messenger.p("enabled", account.interestEnabled() ? "ON" : "OFF")),
                        click -> service.toggleInterest(viewer.getName(), account.id())
                                .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                                    if (failure != null) showError(viewer, failure);
                                    openAccount(viewer, account.id());
                                })));
            }
            if ("OWNER".equals(account.role()) || viewer.hasPermission("sourcecore.economy.bank.admin")) {
                set(42, icon(Material.BARRIER, "gui.bank.close"), click -> promptClose(viewer));
            }
            backButton(45, () -> new BankMainMenu(viewer));
            closeButton(53);
            fillEmpty();
        }

        private void promptAmount(Player player, String action) {
            plugin.menus().input().prompt(player, "gui.bank.prompt-amount", raw -> {
                BigDecimal amount;
                try {
                    amount = new BigDecimal(raw);
                    if (amount.signum() <= 0) throw new NumberFormatException();
                } catch (NumberFormatException invalid) {
                    msg().error(player, "errors.invalid-amount");
                    openAccount(player, account.id());
                    return;
                }
                var future = action.equals("deposit")
                        ? service.deposit(player.getUniqueId(), account.id(), amount)
                        : service.withdraw(player.getUniqueId(), account.id(), amount);
                future.whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) showError(player, failure);
                    else msg().send(player, action.equals("deposit") ? "bank.deposited" : "bank.withdrawn",
                            Messenger.p("amount", plugin.api().economy().format(account.currency(), amount)));
                    openAccount(player, account.id());
                }));
            }, () -> openAccount(player, account.id()));
        }

        private void promptTransfer(Player player) {
            plugin.menus().input().prompt(player, "gui.bank.prompt-target", target ->
                    plugin.menus().input().prompt(player, "gui.bank.prompt-amount", raw -> {
                        BigDecimal amount;
                        try {
                            amount = new BigDecimal(raw);
                            if (amount.signum() <= 0) throw new NumberFormatException();
                        } catch (NumberFormatException invalid) {
                            msg().error(player, "errors.invalid-amount");
                            openAccount(player, account.id());
                            return;
                        }
                        service.transfer(player.getUniqueId(), account.id(), target, amount)
                                .whenComplete((name, failure) -> plugin.runSync(() -> {
                                    if (failure != null) showError(player, failure);
                                    else msg().send(player, "bank.transferred",
                                            Messenger.p("amount", plugin.api().economy().format(account.currency(), amount)),
                                            Messenger.p("target", name));
                                    openAccount(player, account.id());
                                }));
                    }, () -> openAccount(player, account.id())),
                    () -> openAccount(player, account.id()));
        }

        private void openMembers(Player player) {
            service.members(account.id(), player.getUniqueId(),
                    player.hasPermission("sourcecore.economy.bank.admin")).whenComplete((members, failure) -> plugin.runSync(() -> {
                if (failure != null) showError(player, failure);
                else new BankMembersMenu(player, account, members).open();
            }));
        }

        private void openStatement(Player player) {
            service.statement(account.id(), player.getUniqueId(),
                    player.hasPermission("sourcecore.economy.bank.admin"))
                    .whenComplete((lines, failure) -> plugin.runSync(() -> {
                        if (failure != null) showError(player, failure);
                        else new BankStatementMenu(player, account, lines).open();
                    }));
        }

        private void promptClose(Player player) {
            plugin.menus().input().prompt(player, "gui.bank.prompt-confirm", text -> {
                if (!text.equalsIgnoreCase("confirm")) {
                    msg().send(player, "bank.close-cancelled");
                    openAccount(player, account.id());
                    return;
                }
                service.close(player.getUniqueId(), account.id(),
                        player.hasPermission("sourcecore.economy.bank.admin"))
                        .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                            if (failure != null) showError(player, failure);
                            else msg().send(player, "bank.closed");
                            openMain(player);
                        }));
            }, () -> openAccount(player, account.id()));
        }
    }

    private final class BankMembersMenu extends Menu {
        private final Account account;
        private final List<Member> members;

        private BankMembersMenu(Player viewer, Account account, List<Member> members) {
            super(plugin, viewer, 6);
            this.account = account;
            this.members = members;
        }

        @Override
        protected Component title() {
            return msg().component(viewer, "gui.bank.members-title", Messenger.p("name", account.name()));
        }

        @Override
        protected void build() {
            int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
            for (int i = 0; i < Math.min(members.size(), slots.length); i++) {
                Member member = members.get(i);
                set(slots[i], icon(Material.PLAYER_HEAD, "gui.bank.member",
                        Messenger.p("name", member.name()), Messenger.p("role", member.role())), click -> {
                    if (!"OWNER".equals(account.role()) || member.uuid().equals(account.owner())) return;
                    String next = "ADMIN".equals(member.role()) ? "MEMBER" : "ADMIN";
                    if (click.isRight()) next = null;
                    service.setRole(viewer.getUniqueId(), account.id(), UUID.fromString(member.uuid()), next)
                            .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                                if (failure != null) showError(viewer, failure);
                                openMembers(viewer);
                            }));
                });
            }
            if ("OWNER".equals(account.role())) {
                set(49, icon(Material.PLAYER_HEAD, "gui.bank.add-member"), click ->
                        plugin.menus().input().prompt(viewer, "gui.bank.prompt-target", name ->
                                service.addMember(viewer.getUniqueId(), account.id(), name)
                                        .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                                            if (failure != null) showError(viewer, failure);
                                            openMembers(viewer);
                                        })), () -> openMembers(viewer)));
            }
            backButton(45, () -> new BankAccountMenu(viewer, account));
            closeButton(53);
            fillEmpty();
        }

        private void openMembers(Player player) {
            service.members(account.id(), player.getUniqueId(),
                    player.hasPermission("sourcecore.economy.bank.admin")).whenComplete((list, failure) -> plugin.runSync(() -> {
                if (failure != null) showError(player, failure);
                else new BankMembersMenu(player, account, list).open();
            }));
        }
    }

    private final class BankStatementMenu extends Menu {
        private final Account account;
        private final List<StatementLine> lines;

        private BankStatementMenu(Player viewer, Account account, List<StatementLine> lines) {
            super(plugin, viewer, 6);
            this.account = account;
            this.lines = lines;
        }

        @Override
        protected Component title() {
            return msg().component(viewer, "gui.bank.statement-title", Messenger.p("name", account.name()));
        }

        @Override
        protected void build() {
            set(4, icon(Material.WRITABLE_BOOK, "gui.bank.statement"), null);
            int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
            for (int i = 0; i < Math.min(lines.size(), slots.length); i++) {
                StatementLine line = lines.get(i);
                set(slots[i], ItemBuilder.of(line.incoming() ? Material.LIME_DYE : Material.RED_DYE)
                        .name(msg().component(viewer, "gui.bank.statement-line",
                                Messenger.p("type", line.type()),
                                Messenger.p("amount", plugin.api().economy().format(account.currency(), line.amount()))))
                        .lore(List.of(msg().component(viewer, "gui.bank.statement-note",
                                Messenger.p("note", line.note() == null ? "" : line.note())))).build(), null);
            }
            backButton(45, () -> { openAccount(viewer, account.id()); return null; });
            closeButton(53);
            fillEmpty();
        }
    }
}
