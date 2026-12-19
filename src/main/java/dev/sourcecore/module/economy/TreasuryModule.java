package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.TreasuryService;
import dev.sourcecore.economy.TreasuryService.Budget;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Treasury overview, player deposits, admin budgets and audited payouts. */
public final class TreasuryModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private TreasuryService service;
    private ServiceRegistry.RegistrationHandle registration;
    private BukkitTask subsidyTask;
    private final AtomicBoolean subsidyRunInFlight = new AtomicBoolean();
    private volatile boolean active;

    public TreasuryModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "treasury"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        active = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        service = new TreasuryService(plugin, plugin.api().economyLedger());
        service.refreshRewards();
        registration = plugin.services().register(TreasuryService.class, service, id());
        plugin.commands().register(id(), new TreasuryCommand());
        subsidyTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            TreasuryService current = service;
            if (!active || current == null || !subsidyRunInFlight.compareAndSet(false, true)) return;
            java.util.concurrent.CompletableFuture<Integer> wealthTax = java.util.concurrent.CompletableFuture.completedFuture(0);
            var economyConfig = plugin.configs().get("economy.yml");
            if (economyConfig.getBoolean("taxes.wealth.enabled", false)) {
                try {
                    String currency = economyConfig.getString("taxes.wealth.currency", "coins")
                            .toLowerCase(java.util.Locale.ROOT);
                    BigDecimal minimum = new BigDecimal(economyConfig.getString("taxes.wealth.minimum-balance", "10000"));
                    int intervalHours = economyConfig.getInt("taxes.wealth.interval-hours", 24);
                    int batchSize = economyConfig.getInt("taxes.wealth.batch-size", 100);
                    wealthTax = current.processWealthTax(currency, minimum, intervalHours, batchSize);
                } catch (RuntimeException invalidConfig) {
                    wealthTax = java.util.concurrent.CompletableFuture.failedFuture(invalidConfig);
                }
            }
            current.processDueSubsidies().thenCombine(current.processDueProjects(1),
                    (subsidies, projects) -> new int[]{subsidies, projects})
                    .thenCombine(wealthTax, (payments, taxed) -> new int[]{payments[0], payments[1], taxed})
                    .whenComplete((counts, failure) -> {
                        subsidyRunInFlight.set(false);
                        if (!active) return;
                        if (failure != null) plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Treasury payment/project/wealth-tax scheduler failed.", failure);
                        else {
                            if (counts[0] > 0) plugin.getLogger().info("Treasury recurring subsidies processed: " + counts[0]);
                            if (counts[1] > 0) plugin.getLogger().info("Treasury projects resolved/funded: " + counts[1]);
                            if (counts[2] > 0) plugin.getLogger().info("Treasury wealth tax assessments charged: " + counts[2]);
                        }
                    });
        }, 20L * 60L, 20L * 60L);
    }

    @Override
    public void disable() {
        active = false;
        HandlerList.unregisterAll(this);
        if (subsidyTask != null) {
            subsidyTask.cancel();
            subsidyTask = null;
        }
        if (registration != null) {
            registration.close();
            registration = null;
        }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    public TreasuryService service() { return service; }

    @EventHandler
    public void onRewardJoin(PlayerJoinEvent event) {
        if (active && service != null) service.triggerRewards(event.getPlayer().getUniqueId(), "JOIN", "*");
    }

    @EventHandler(ignoreCancelled = true)
    public void onRewardBlockBreak(BlockBreakEvent event) {
        if (active && service != null) service.triggerRewards(event.getPlayer().getUniqueId(),
                "BLOCK_BREAK", event.getBlock().getType().name());
    }

    @EventHandler
    public void onRewardMobKill(EntityDeathEvent event) {
        Player killer = event.getEntity().getKiller();
        if (active && service != null && killer != null) {
            service.triggerRewards(killer.getUniqueId(), "MOB_KILL", event.getEntity().getType().name());
        }
    }

    private void open(Player player) {
        service.balances().whenComplete((balances, failure) -> plugin.runSync(() -> {
            if (failure != null) {
                error(player, failure);
                return;
            }
            new TreasuryMenu(player, balances).open();
        }));
    }

    private void openBudgets(Player player) {
        service.budgets().whenComplete((budgets, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else new BudgetMenu(player, budgets).open();
        }));
    }

    private void deposit(Player player, String currency) {
        plugin.menus().input().prompt(player, "Cantidad a depositar en " + currency, raw -> {
            BigDecimal amount;
            try {
                amount = new BigDecimal(raw);
                if (amount.signum() <= 0) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                open(player);
                return;
            }
            String operationId = "treasury-deposit:" + UUID.randomUUID();
            service.deposit(player.getUniqueId(), currency, amount, operationId)
                    .whenComplete((result, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(player, failure);
                        else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
                            player.sendMessage(Component.text("No tienes saldo suficiente para este depósito.", NamedTextColor.RED));
                        } else {
                            player.sendMessage(Component.text("Depósito procesado (" + result + "): "
                                    + plugin.api().economy().format(currency, amount) + " | ID: " + operationId, NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                    "treasury.deposit", currency, "SUCCESS", amount.toPlainString() + " | " + operationId);
                        }
                        open(player);
                    }));
        }, () -> open(player));
    }

    private void openProjects(Player player) {
        service.projects().whenComplete((projects, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else new ProjectMenu(player, projects).open();
        }));
    }

    private void createProject(Player player) {
        plugin.menus().input().prompt(player, "Nombre de la propuesta", name ->
                plugin.menus().input().prompt(player, "Moneda (" + plugin.api().economy().defaultCurrency() + ")", currency ->
                        plugin.menus().input().prompt(player, "Coste solicitado", rawCost ->
                                plugin.menus().input().prompt(player, "Duración de votación en horas (1-720)", rawHours ->
                                        plugin.menus().input().prompt(player, "Descripción", description -> {
                                            try {
                                                BigDecimal cost = new BigDecimal(rawCost);
                                                int hours = Integer.parseInt(rawHours);
                                                service.createProject(player.getUniqueId(), player.getName(),
                                                        player.hasPermission("sourcecore.economy.treasury.admin"),
                                                        name, description, currency.toLowerCase(java.util.Locale.ROOT),
                                                        cost, null, hours, 2).whenComplete((project, failure) -> plugin.runSync(() -> {
                                                    if (failure != null) error(player, failure);
                                                    else {
                                                        player.sendMessage(Component.text("Propuesta creada #" + project.id(), NamedTextColor.GREEN));
                                                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                                                "treasury.project.create", Long.toString(project.id()), "SUCCESS", project.name());
                                                    }
                                                    openProjects(player);
                                                }));
                                            } catch (NumberFormatException invalid) {
                                                player.sendMessage(Component.text("Coste u horas inválidos.", NamedTextColor.RED));
                                                openProjects(player);
                                            }
                                        }, () -> openProjects(player)),
                                () -> openProjects(player)), () -> openProjects(player)),
                        () -> openProjects(player)), () -> openProjects(player));
    }

    private void voteProject(Player player, long id) {
        plugin.menus().input().prompt(player, "Voto para la propuesta #" + id + ": escribe yes o no", raw -> {
            if (!raw.equalsIgnoreCase("yes") && !raw.equalsIgnoreCase("no")
                    && !raw.equalsIgnoreCase("si")) {
                player.sendMessage(Component.text("Voto inválido. Usa yes o no.", NamedTextColor.RED));
                openProjects(player);
                return;
            }
            boolean yes = raw.equalsIgnoreCase("yes") || raw.equalsIgnoreCase("si");
            service.voteProject(player.getUniqueId(), id, yes).whenComplete((changed, failure) -> plugin.runSync(() -> {
                if (failure != null) error(player, failure);
                else player.sendMessage(Component.text(changed ? "Voto registrado." : "La votación está cerrada.",
                        changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                openProjects(player);
            }));
        }, () -> openProjects(player));
    }

    private void openRewards(Player player) {
        service.rewards().whenComplete((rewards, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else new RewardMenu(player, rewards).open();
        }));
    }

    private void openSubsidies(Player player) {
        service.subsidies().whenComplete((subsidies, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else new SubsidyMenu(player, subsidies).open();
        }));
    }

    private void createSubsidy(Player player) {
        plugin.menus().input().prompt(player, "Nombre del subsidio", name ->
                plugin.menus().input().prompt(player, "Tipo de destino: PLAYER o COMPANY", rawType ->
                        plugin.menus().input().prompt(player, "UUID del jugador o ID de empresa", target ->
                                plugin.menus().input().prompt(player, "Moneda", currency ->
                                        plugin.menus().input().prompt(player, "Cantidad por ciclo", rawAmount ->
                                                plugin.menus().input().prompt(player, "Intervalo en minutos (60-43200)", rawInterval ->
                                                        plugin.menus().input().prompt(player, "ID de presupuesto (0 = sin límite)", rawBudget -> {
                                                            try {
                                                                BigDecimal amount = new BigDecimal(rawAmount);
                                                                int interval = Integer.parseInt(rawInterval);
                                                                long budget = rawBudget.isBlank() ? 0L : Long.parseLong(rawBudget);
                                                                service.createSubsidy(name, rawType, target,
                                                                        currency.toLowerCase(java.util.Locale.ROOT),
                                                                        amount, interval, budget).whenComplete((created, failure) -> plugin.runSync(() -> {
                                                                    if (failure != null) error(player, failure);
                                                                    else {
                                                                        player.sendMessage(Component.text("Subsidio creado #" + created.id(), NamedTextColor.GREEN));
                                                                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                                                                "treasury.subsidy.create", Long.toString(created.id()),
                                                                                "SUCCESS", created.name() + " " + created.amount() + " " + created.currency());
                                                                    }
                                                                    openSubsidies(player);
                                                                }));
                                                            } catch (NumberFormatException invalid) {
                                                                player.sendMessage(Component.text("Cantidad, intervalo o presupuesto inválido.", NamedTextColor.RED));
                                                                openSubsidies(player);
                                                            }
                                                        }, () -> openSubsidies(player)),
                                                () -> openSubsidies(player)), () -> openSubsidies(player)),
                                        () -> openSubsidies(player)), () -> openSubsidies(player)),
                                () -> openSubsidies(player)), () -> openSubsidies(player));
    }

    private void createBudget(Player player) {
        plugin.menus().input().prompt(player, "Nombre del presupuesto", name ->
                plugin.menus().input().prompt(player, "Cantidad asignada (" + plugin.api().economy().defaultCurrency() + ")", raw -> {
                    BigDecimal amount;
                    try {
                        amount = new BigDecimal(raw);
                        if (amount.signum() <= 0) throw new NumberFormatException();
                    } catch (NumberFormatException invalid) {
                        player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                        openBudgets(player);
                        return;
                    }
                    String currency = plugin.api().economy().defaultCurrency();
                    service.createBudget(name, currency, amount).whenComplete((budget, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(player, failure);
                        else {
                            player.sendMessage(Component.text("Presupuesto creado: " + budget.name()
                                    + " (#" + budget.id() + ")", NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                    "treasury.budget.create", Long.toString(budget.id()), "SUCCESS",
                                    budget.name() + " " + budget.allocated() + " " + budget.currency());
                        }
                        openBudgets(player);
                    }));
                }, () -> openBudgets(player)), () -> openBudgets(player));
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
        String message = cause.getMessage();
        plugin.getLogger().warning("Treasury operation failed: " + (message == null ? cause.getClass().getSimpleName() : message));
        sender.sendMessage(Component.text("No se pudo completar la operación de tesorería: "
                + (message == null ? "error interno" : message), NamedTextColor.RED));
    }

    private final class TreasuryCommand extends SimpleCommand {
        private TreasuryCommand() {
            super(plugin, "treasury", "sourcecore.economy.treasury.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args[0].equalsIgnoreCase("balance")) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(Component.text("Usa /treasury balances desde consola.", NamedTextColor.YELLOW));
                    return;
                }
                open(player);
                return;
            }
            if (args[0].equalsIgnoreCase("deposit") && (args.length == 3 || args.length == 4)) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(Component.text("Solo un jugador puede depositar fondos.", NamedTextColor.RED));
                    return;
                }
                BigDecimal amount;
                try { amount = new BigDecimal(args[2]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    return;
                }
                String currency = args[1].toLowerCase(java.util.Locale.ROOT);
                String operationId = args.length == 4 ? args[3] : "treasury-deposit:" + UUID.randomUUID();
                service.deposit(player.getUniqueId(), currency, amount, operationId)
                        .whenComplete((result, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(player, failure);
                            else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                player.sendMessage(Component.text("No tienes saldo suficiente para depositar.", NamedTextColor.RED));
                            } else {
                                player.sendMessage(Component.text("Depósito procesado (" + result + "). ID: "
                                        + operationId, NamedTextColor.GREEN));
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "treasury.deposit", currency, "SUCCESS", amount.toPlainString() + " | " + operationId);
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("tax")) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                if (args.length == 3 && args[2].equalsIgnoreCase("exemptions")) {
                    service.taxExemptions().whenComplete((exemptions, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else exemptions.forEach(exemption -> sender.sendMessage(Component.text(
                                "#" + exemption.id() + " " + exemption.subject() + " | " + exemption.kind()
                                        + " | " + exemption.note(), NamedTextColor.YELLOW)));
                    }));
                    return;
                }
                if (args.length == 5 && args[2].equalsIgnoreCase("brackets")) {
                    service.taxBrackets(args[3], args[4].toLowerCase(java.util.Locale.ROOT))
                            .whenComplete((brackets, failure) -> plugin.runSync(() -> {
                                if (failure != null) error(sender, failure);
                                else if (brackets.isEmpty()) sender.sendMessage(Component.text("No hay tramos fiscales configurados.", NamedTextColor.GRAY));
                                else brackets.forEach(bracket -> sender.sendMessage(Component.text(
                                        "#" + bracket.id() + " " + bracket.kind() + " " + bracket.currency()
                                                + " desde " + bracket.minimum() + " al " + bracket.ratePercent() + "%",
                                        NamedTextColor.YELLOW)));
                            }));
                    return;
                }
                if (args.length == 7 && args[2].equalsIgnoreCase("set")) {
                    BigDecimal minimum, rate;
                    try {
                        minimum = new BigDecimal(args[5]);
                        rate = new BigDecimal(args[6]);
                    } catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("Umbral o porcentaje inválido.", NamedTextColor.RED));
                        return;
                    }
                    service.createTaxBracket(args[3], args[4].toLowerCase(java.util.Locale.ROOT), minimum, rate)
                            .whenComplete((bracket, failure) -> plugin.runSync(() -> {
                                if (failure != null) error(sender, failure);
                                else {
                                    sender.sendMessage(Component.text("Tramo fiscal creado #" + bracket.id(), NamedTextColor.GREEN));
                                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                            sender.getName(), "treasury.tax.bracket.create", Long.toString(bracket.id()),
                                            "SUCCESS", bracket.kind() + " " + bracket.currency() + " " + bracket.minimum() + " " + bracket.ratePercent());
                                }
                            }));
                    return;
                }
                if (args.length == 4 && args[2].equalsIgnoreCase("remove")) {
                    long id;
                    try { id = Long.parseLong(args[3]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de tramo inválido.", NamedTextColor.RED));
                        return;
                    }
                    service.deleteTaxBracket(id).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else sender.sendMessage(Component.text(changed ? "Tramo fiscal eliminado." : "Tramo no encontrado.",
                                changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                    }));
                    return;
                }
                if (args.length >= 5 && args[2].equalsIgnoreCase("exempt")) {
                    String note = String.join(" ", java.util.Arrays.copyOfRange(args, 5, args.length));
                    service.createTaxExemption(args[3], args[4], note).whenComplete((exemption, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else {
                            sender.sendMessage(Component.text("Exención fiscal creada #" + exemption.id(), NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), "treasury.tax.exemption.create", Long.toString(exemption.id()),
                                    "SUCCESS", exemption.subject() + " " + exemption.kind());
                        }
                    }));
                    return;
                }
                if (args.length == 4 && args[2].equalsIgnoreCase("unexempt")) {
                    long id;
                    try { id = Long.parseLong(args[3]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de exención inválido.", NamedTextColor.RED));
                        return;
                    }
                    service.deleteTaxExemption(id).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else sender.sendMessage(Component.text(changed ? "Exención retirada." : "Exención no encontrada.",
                                changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                    }));
                    return;
                }
                if (args.length == 6 && args[2].equalsIgnoreCase("calculate")) {
                    String playerName = args[3];
                    String kind = args[4];
                    String currency = args[5].toLowerCase(java.util.Locale.ROOT);
                    plugin.api().economy().player(playerName).thenCompose(target -> {
                        if (target.isEmpty()) return java.util.concurrent.CompletableFuture.failedFuture(
                                new IllegalArgumentException("Jugador no encontrado."));
                        UUID targetId = target.get().uuid();
                        return plugin.api().economy().balance(EconomyAccounts.player(targetId), currency)
                                .thenCompose(balance -> service.computeTax(kind, currency, balance, targetId)
                                        .thenApply(tax -> new Object[]{balance, tax}));
                    }).whenComplete((result, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else sender.sendMessage(Component.text("Impuesto " + kind.toUpperCase(java.util.Locale.ROOT)
                                + " estimado: " + plugin.api().economy().format(currency, (BigDecimal) result[1])
                                + " sobre saldo " + plugin.api().economy().format(currency, (BigDecimal) result[0]),
                                NamedTextColor.GOLD));
                    }));
                    return;
                }
                sender.sendMessage(Component.text("Uso: /treasury tax brackets <kind> <moneda> | set <kind> <moneda> <umbral> <porcentaje> "
                        + "| remove <id> | exemptions | exempt <uuid|*> <kind|*> <nota> | unexempt <id>", NamedTextColor.YELLOW));
                return;
            }
            if (args[0].equalsIgnoreCase("projects")) {
                if (!(sender instanceof Player player)) {
                    service.projects().whenComplete((projects, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else projects.forEach(project -> sender.sendMessage(Component.text(
                                "#" + project.id() + " " + project.name() + " | " + project.status()
                                        + " | " + project.yesVotes() + " sí / " + project.noVotes() + " no"
                                        + " | " + project.cost() + " " + project.currency(), NamedTextColor.YELLOW)));
                    }));
                } else openProjects(player);
                return;
            }
            if (args[0].equalsIgnoreCase("project") && args.length >= 3) {
                if (args[2].equalsIgnoreCase("create")) {
                    if (!(sender instanceof Player player) || args.length < 8) {
                        sender.sendMessage(Component.text("Uso: /treasury project create <nombre> <moneda> <coste> <horas> <descripción...>",
                                NamedTextColor.YELLOW));
                        return;
                    }
                    BigDecimal cost;
                    int hours;
                    try {
                        cost = new BigDecimal(args[5]);
                        hours = Integer.parseInt(args[6]);
                    } catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("Coste u horas inválidos.", NamedTextColor.RED));
                        return;
                    }
                    String description = String.join(" ", java.util.Arrays.copyOfRange(args, 7, args.length));
                    service.createProject(player.getUniqueId(), player.getName(),
                            player.hasPermission("sourcecore.economy.treasury.admin"), args[3],
                            description, args[4].toLowerCase(java.util.Locale.ROOT), cost, null, hours, 2)
                            .whenComplete((project, failure) -> plugin.runSync(() -> {
                                if (failure != null) error(player, failure);
                                else {
                                    player.sendMessage(Component.text("Propuesta creada #" + project.id()
                                            + ". Votación abierta por " + hours + " horas.", NamedTextColor.GREEN));
                                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                            "treasury.project.create", Long.toString(project.id()), "SUCCESS", project.name());
                                    openProjects(player);
                                }
                            }));
                    return;
                }
                if (args[2].equalsIgnoreCase("vote") && args.length == 5) {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage(Component.text("Solo jugadores pueden votar.", NamedTextColor.RED));
                        return;
                    }
                    long id;
                    try { id = Long.parseLong(args[3]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de proyecto inválido.", NamedTextColor.RED));
                        return;
                    }
                    boolean yes;
                    if (args[4].equalsIgnoreCase("yes") || args[4].equalsIgnoreCase("si")) yes = true;
                    else if (args[4].equalsIgnoreCase("no")) yes = false;
                    else {
                        sender.sendMessage(Component.text("Voto válido: yes o no.", NamedTextColor.RED));
                        return;
                    }
                    service.voteProject(player.getUniqueId(), id, yes).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(player, failure);
                        else player.sendMessage(Component.text(changed ? "Voto registrado." : "Proyecto cerrado o no encontrado.",
                                changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                        openProjects(player);
                    }));
                    return;
                }
                if (args[2].equalsIgnoreCase("decide") && args.length == 5) {
                    if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                        sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                        return;
                    }
                    long id;
                    try { id = Long.parseLong(args[3]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de proyecto inválido.", NamedTextColor.RED));
                        return;
                    }
                    boolean approve = args[4].equalsIgnoreCase("approve");
                    if (!approve && !args[4].equalsIgnoreCase("reject")) {
                        sender.sendMessage(Component.text("Decisión válida: approve o reject.", NamedTextColor.RED));
                        return;
                    }
                    UUID actor = sender instanceof Player p ? p.getUniqueId() : null;
                    service.decideProject(id, approve, actor, sender.getName()).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else sender.sendMessage(Component.text(changed ? "Decisión registrada." : "El proyecto ya está cerrado o no existe.",
                                changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                    }));
                    return;
                }
                sender.sendMessage(Component.text("Uso: /treasury project create <nombre> <moneda> <coste> <horas> <descripción...> | vote <id> <yes|no> | decide <id> <approve|reject>",
                        NamedTextColor.YELLOW));
                return;
            }
            if (args[0].equalsIgnoreCase("rewards")) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                service.rewards().whenComplete((rewards, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else if (rewards.isEmpty()) sender.sendMessage(Component.text("No hay recompensas automáticas.", NamedTextColor.GRAY));
                    else rewards.forEach(reward -> sender.sendMessage(Component.text(
                            "#" + reward.id() + " " + reward.name() + " | " + reward.triggerType() + ":"
                                    + reward.triggerKey() + " | " + reward.amount() + " " + reward.currency()
                                    + " | cooldown=" + reward.cooldownSeconds() + "s | "
                                    + (reward.active() ? "ACTIVA" : "PAUSADA"), NamedTextColor.YELLOW)));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("reward") && args.length >= 3) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                if (args[1].equalsIgnoreCase("create") && args.length == 9) {
                    BigDecimal amount;
                    int cooldown;
                    try {
                        amount = new BigDecimal(args[7]);
                        cooldown = Integer.parseInt(args[8]);
                    } catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("Cantidad o cooldown inválido.", NamedTextColor.RED));
                        return;
                    }
                    service.createReward(args[3], args[4], args[5], args[6].toLowerCase(java.util.Locale.ROOT),
                            amount, "automatic treasury reward", cooldown)
                            .whenComplete((reward, failure) -> plugin.runSync(() -> {
                                if (failure != null) error(sender, failure);
                                else {
                                    sender.sendMessage(Component.text("Recompensa creada #" + reward.id(), NamedTextColor.GREEN));
                                    if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                            sender.getName(), "treasury.reward.create", Long.toString(reward.id()),
                                            "SUCCESS", reward.name() + " " + reward.amount() + " " + reward.currency());
                                }
                            }));
                    return;
                }
                if ((args[1].equalsIgnoreCase("enable") || args[1].equalsIgnoreCase("disable")) && args.length == 3) {
                    long id;
                    try { id = Long.parseLong(args[2]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de recompensa inválido.", NamedTextColor.RED));
                        return;
                    }
                    boolean enabled = args[1].equalsIgnoreCase("enable");
                    service.setRewardActive(id, enabled).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else if (!changed) sender.sendMessage(Component.text("Recompensa no encontrada.", NamedTextColor.RED));
                        else {
                            sender.sendMessage(Component.text(enabled ? "Recompensa activada." : "Recompensa pausada.", NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), enabled ? "treasury.reward.enable" : "treasury.reward.disable",
                                    Long.toString(id), "SUCCESS", "changed");
                        }
                    }));
                    return;
                }
                sender.sendMessage(Component.text("Uso: /treasury reward create <nombre> <JOIN|BLOCK_BREAK|MOB_KILL> <clave|*> <moneda> <cantidad> <cooldownSegundos> | enable/disable <id>",
                        NamedTextColor.YELLOW));
                return;
            }
            if (args[0].equalsIgnoreCase("subsidies")) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                service.subsidies().whenComplete((subsidies, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else if (subsidies.isEmpty()) sender.sendMessage(Component.text("No hay subsidios recurrentes.", NamedTextColor.GRAY));
                    else subsidies.forEach(subsidy -> sender.sendMessage(Component.text(
                            "#" + subsidy.id() + " " + subsidy.name() + " | " + subsidy.targetType() + ":"
                                    + subsidy.targetId() + " | " + subsidy.amount() + " " + subsidy.currency()
                                    + " cada " + subsidy.intervalMinutes() + "m | " + (subsidy.active() ? "ACTIVO" : "PAUSADO")
                                    + " | budget=" + subsidy.budgetId()
                                    + (subsidy.lastError() == null ? "" : " | " + subsidy.lastError()),
                            NamedTextColor.YELLOW)));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("subsidy") && args.length >= 3) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                if (args[1].equalsIgnoreCase("create") && (args.length == 9 || args.length == 10)) {
                    BigDecimal amount;
                    int interval;
                    long budgetId = 0;
                    try {
                        amount = new BigDecimal(args[7]);
                        interval = Integer.parseInt(args[8]);
                        if (args.length == 10) budgetId = Long.parseLong(args[9]);
                    } catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("Cantidad, intervalo o presupuesto inválido.", NamedTextColor.RED));
                        return;
                    }
                    service.createSubsidy(args[3], args[4], args[5], args[6].toLowerCase(java.util.Locale.ROOT),
                            amount, interval, budgetId).whenComplete((subsidy, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else {
                            sender.sendMessage(Component.text("Subsidio creado #" + subsidy.id(), NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), "treasury.subsidy.create", Long.toString(subsidy.id()),
                                    "SUCCESS", subsidy.name() + " " + subsidy.amount() + " " + subsidy.currency());
                        }
                    }));
                    return;
                }
                if ((args[1].equalsIgnoreCase("enable") || args[1].equalsIgnoreCase("disable")) && args.length == 3) {
                    long id;
                    try { id = Long.parseLong(args[2]); }
                    catch (NumberFormatException invalid) {
                        sender.sendMessage(Component.text("ID de subsidio inválido.", NamedTextColor.RED));
                        return;
                    }
                    boolean enabled = args[1].equalsIgnoreCase("enable");
                    service.setSubsidyActive(id, enabled).whenComplete((changed, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else if (!changed) sender.sendMessage(Component.text("Subsidio no encontrado.", NamedTextColor.RED));
                        else {
                            sender.sendMessage(Component.text(enabled ? "Subsidio activado." : "Subsidio pausado.", NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), enabled ? "treasury.subsidy.enable" : "treasury.subsidy.disable",
                                    Long.toString(id), "SUCCESS", "changed");
                        }
                    }));
                    return;
                }
                sender.sendMessage(Component.text("Uso: /treasury subsidy create <nombre> <PLAYER|COMPANY> <targetId> <moneda> <cantidad> <intervalMin> [budgetId] | enable/disable <id>",
                        NamedTextColor.YELLOW));
                return;
            }
            if (args[0].equalsIgnoreCase("budgets")) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                if (sender instanceof Player player) openBudgets(player);
                else service.budgets().whenComplete((budgets, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else budgets.forEach(budget -> sender.sendMessage(Component.text(
                            "#" + budget.id() + " " + budget.name() + " | " + budget.remaining()
                                    + "/" + budget.allocated() + " " + budget.currency(), NamedTextColor.YELLOW)));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("budget") && args.length == 5
                    && args[1].equalsIgnoreCase("create")) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                BigDecimal allocation;
                try { allocation = new BigDecimal(args[4]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    return;
                }
                service.createBudget(args[2], args[3].toLowerCase(java.util.Locale.ROOT), allocation)
                        .whenComplete((budget, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else {
                                sender.sendMessage(Component.text("Presupuesto creado #" + budget.id(), NamedTextColor.GREEN));
                                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                        sender.getName(), "treasury.budget.create", Long.toString(budget.id()),
                                        "SUCCESS", budget.name() + " " + budget.allocated() + " " + budget.currency());
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("payout") && args.length >= 4) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                BigDecimal amount;
                try { amount = new BigDecimal(args[3]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    return;
                }
                long budgetId = 0;
                int noteIndex = 4;
                if (args.length >= 5) {
                    try { budgetId = Long.parseLong(args[4]); noteIndex = 5; }
                    catch (NumberFormatException ignored) { }
                }
                String parsedNote = args.length > noteIndex ? String.join(" ", java.util.Arrays.copyOfRange(args, noteIndex, args.length))
                        : "admin payout";
                String parsedOperationId = "treasury-payout:" + UUID.randomUUID();
                if (args.length > noteIndex && args[args.length - 1].startsWith("id:")) {
                    parsedOperationId = args[args.length - 1].substring(3);
                    parsedNote = args.length - 1 > noteIndex
                            ? String.join(" ", java.util.Arrays.copyOfRange(args, noteIndex, args.length - 1))
                            : "admin payout";
                }
                final String note = parsedNote;
                final String operationId = parsedOperationId;
                final long payoutBudgetId = budgetId;
                UUID actor = sender instanceof Player p ? p.getUniqueId()
                        : UUID.nameUUIDFromBytes("SourceCoreConsole".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                service.payout(actor, args[1], args[2].toLowerCase(java.util.Locale.ROOT), amount, payoutBudgetId, note, operationId)
                        .whenComplete((result, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                sender.sendMessage(Component.text("La tesorería no tiene fondos suficientes para el pago.", NamedTextColor.RED));
                            } else {
                                sender.sendMessage(Component.text("Pago de tesorería procesado (" + result + "). ID: " + operationId, NamedTextColor.GREEN));
                                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                        sender.getName(), "treasury.payout", args[1], "SUCCESS",
                                        amount.toPlainString() + " " + args[2] + " | " + note + " | budget=" + payoutBudgetId
                                                + " | operation=" + operationId);
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("collected") && args.length >= 2) {
                if (!sender.hasPermission("sourcecore.economy.treasury.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                long since = System.currentTimeMillis() - 86_400_000L;
                service.collected(args[1].toLowerCase(java.util.Locale.ROOT), since)
                        .whenComplete((amount, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else sender.sendMessage(Component.text("Recaudado en 24h: "
                                    + plugin.api().economy().format(args[1], amount), NamedTextColor.GOLD));
                        }));
                return;
            }
            sender.sendMessage(Component.text("Uso: /treasury | budgets | budget create <nombre> <moneda> <asignación> "
                    + "| deposit <moneda> <cantidad> [operationId] | payout <jugador> <moneda> <cantidad> [budgetId] [nota] [id:operationId] | collected <moneda>", NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("balance", "deposit", "budgets", "budget", "payout", "collected", "subsidies", "subsidy", "rewards", "reward", "projects", "project", "tax"));
            if (args.length == 2 && args[0].equalsIgnoreCase("collected")) {
                return filter(args[1], plugin.api().economy().currencies().stream().map(info -> info.id()).toList());
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("budget")) {
                return filter(args[2], plugin.api().economy().currencies().stream().map(info -> info.id()).toList());
            }
            return List.of();
        }
    }

    private final class TreasuryMenu extends Menu {
        private final Map<String, BigDecimal> balances;

        private TreasuryMenu(Player viewer, Map<String, BigDecimal> balances) {
            super(plugin, viewer, 6);
            this.balances = balances;
        }

        @Override protected Component title() { return Component.text("Tesorería", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (var currency : plugin.api().economy().currencies()) {
                if (slot > 34) break;
                BigDecimal balance = balances.getOrDefault(currency.id(), BigDecimal.ZERO);
                ItemStack item = ItemBuilder.of(Material.GOLD_INGOT)
                        .name(Component.text(currency.name() + " · " + currency.id(), NamedTextColor.GOLD))
                        .lore(List.of(Component.text("Saldo: " + plugin.api().economy().format(currency.id(), balance), NamedTextColor.YELLOW),
                                Component.text("Clic para depositar dinero.", NamedTextColor.GRAY)))
                        .build();
                String id = currency.id();
                set(slot++, item, click -> deposit(viewer, id));
            }
            if (viewer.hasPermission("sourcecore.economy.treasury.admin")) {
                set(40, ItemBuilder.of(Material.WRITABLE_BOOK)
                        .name(Component.text("Presupuestos", NamedTextColor.AQUA))
                        .lore(Component.text("Consultar y crear presupuestos.", NamedTextColor.GRAY)).build(),
                        click -> openBudgets(viewer));
                set(42, ItemBuilder.of(Material.CLOCK)
                        .name(Component.text("Subsidios recurrentes", NamedTextColor.AQUA))
                        .lore(Component.text("Consultar y administrar pagos programados.", NamedTextColor.GRAY)).build(),
                        click -> openSubsidies(viewer));
                set(44, ItemBuilder.of(Material.EMERALD)
                        .name(Component.text("Recompensas automáticas", NamedTextColor.GREEN))
                        .lore(Component.text("Configurar recompensas por actividad.", NamedTextColor.GRAY)).build(),
                        click -> openRewards(viewer));
            }
            set(46, ItemBuilder.of(Material.WRITABLE_BOOK)
                    .name(Component.text("Proyectos comunitarios", NamedTextColor.AQUA))
                    .lore(Component.text("Proponer y votar el uso de fondos.", NamedTextColor.GRAY)).build(),
                    click -> openProjects(viewer));
            closeButton(49);
            fillEmpty();
        }
    }

    private final class BudgetMenu extends Menu {
        private final List<Budget> budgets;

        private BudgetMenu(Player viewer, List<Budget> budgets) {
            super(plugin, viewer, 6);
            this.budgets = budgets;
        }

        @Override protected Component title() { return Component.text("Presupuestos de tesorería", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Budget budget : budgets) {
                if (slot > 43) break;
                set(slot++, ItemBuilder.of(Material.BOOK)
                        .name(Component.text("#" + budget.id() + " · " + budget.name(), NamedTextColor.YELLOW))
                        .lore(List.of(
                                Component.text("Asignado: " + plugin.api().economy().format(budget.currency(), budget.allocated()), NamedTextColor.GRAY),
                                Component.text("Gastado: " + plugin.api().economy().format(budget.currency(), budget.spent()), NamedTextColor.GRAY),
                                Component.text("Disponible: " + plugin.api().economy().format(budget.currency(), budget.remaining()), NamedTextColor.GREEN)))
                        .build(), null);
            }
            set(49, ItemBuilder.of(Material.EMERALD)
                    .name(Component.text("Crear presupuesto", NamedTextColor.GREEN))
                    .build(), click -> createBudget(viewer));
            set(47, ItemBuilder.of(Material.CLOCK)
                    .name(Component.text("Subsidios recurrentes", NamedTextColor.AQUA))
                    .build(), click -> openSubsidies(viewer));
            set(48, ItemBuilder.of(Material.EMERALD)
                    .name(Component.text("Recompensas", NamedTextColor.GREEN))
                    .build(), click -> openRewards(viewer));
            set(46, ItemBuilder.of(Material.WRITABLE_BOOK)
                    .name(Component.text("Proyectos", NamedTextColor.AQUA))
                    .build(), click -> openProjects(viewer));
            set(45, ItemBuilder.of(Material.ARROW)
                    .name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> TreasuryModule.this.open(viewer));
            closeButton(53);
            fillEmpty();
        }
    }
    private final class SubsidyMenu extends Menu {
        private final List<TreasuryService.Subsidy> subsidies;

        private SubsidyMenu(Player viewer, List<TreasuryService.Subsidy> subsidies) {
            super(plugin, viewer, 6);
            this.subsidies = subsidies;
        }

        @Override protected Component title() { return Component.text("Subsidios recurrentes", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (TreasuryService.Subsidy subsidy : subsidies) {
                if (slot > 43) break;
                Material material = subsidy.active() ? Material.CLOCK : Material.GRAY_DYE;
                List<Component> lore = new ArrayList<>();
                lore.add(Component.text(subsidy.targetType() + ": " + subsidy.targetId(), NamedTextColor.GRAY));
                lore.add(Component.text(plugin.api().economy().format(subsidy.currency(), subsidy.amount())
                        + " cada " + subsidy.intervalMinutes() + " minutos", NamedTextColor.YELLOW));
                lore.add(Component.text("Presupuesto: " + (subsidy.budgetId() == 0 ? "sin límite" : "#" + subsidy.budgetId()), NamedTextColor.GRAY));
                lore.add(Component.text("Último pago: " + (subsidy.lastPaid() == 0 ? "pendiente" :
                        java.time.Instant.ofEpochMilli(subsidy.lastPaid()).toString()), NamedTextColor.GRAY));
                if (subsidy.lastError() != null) lore.add(Component.text("Error: " + subsidy.lastError(), NamedTextColor.RED));
                lore.add(Component.text("Clic para " + (subsidy.active() ? "pausar" : "activar"), NamedTextColor.AQUA));
                set(slot++, ItemBuilder.of(material)
                        .name(Component.text("#" + subsidy.id() + " · " + subsidy.name(),
                                subsidy.active() ? NamedTextColor.GREEN : NamedTextColor.GRAY))
                        .lore(lore).build(), click -> service.setSubsidyActive(subsidy.id(), !subsidy.active())
                        .whenComplete((changed, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(viewer, failure);
                            else viewer.sendMessage(Component.text(changed ? "Estado de subsidio actualizado." : "Subsidio no encontrado.",
                                    changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                            openSubsidies(viewer);
                        })));
            }
            set(49, ItemBuilder.of(Material.EMERALD)
                    .name(Component.text("Crear subsidio", NamedTextColor.GREEN)).build(),
                    click -> createSubsidy(viewer));
            set(45, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openBudgets(viewer));
            closeButton(53);
            fillEmpty();
        }
    }

    private final class RewardMenu extends Menu {
        private final List<TreasuryService.Reward> rewards;

        private RewardMenu(Player viewer, List<TreasuryService.Reward> rewards) {
            super(plugin, viewer, 6);
            this.rewards = rewards;
        }

        @Override protected Component title() { return Component.text("Recompensas automáticas", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (TreasuryService.Reward reward : rewards) {
                if (slot > 43) break;
                set(slot++, ItemBuilder.of(reward.active() ? Material.EMERALD : Material.GRAY_DYE)
                        .name(Component.text("#" + reward.id() + " · " + reward.name(),
                                reward.active() ? NamedTextColor.GREEN : NamedTextColor.GRAY))
                        .lore(List.of(
                                Component.text(reward.triggerType() + ": " + reward.triggerKey(), NamedTextColor.YELLOW),
                                Component.text(plugin.api().economy().format(reward.currency(), reward.amount()), NamedTextColor.GOLD),
                                Component.text("Cooldown: " + reward.cooldownSeconds() + "s", NamedTextColor.GRAY),
                                Component.text("Clic para " + (reward.active() ? "pausar" : "activar"), NamedTextColor.AQUA)))
                        .build(), click -> service.setRewardActive(reward.id(), !reward.active())
                        .whenComplete((changed, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(viewer, failure);
                            else viewer.sendMessage(Component.text(changed ? "Estado de recompensa actualizado." : "Recompensa no encontrada.",
                                    changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                            openRewards(viewer);
                        })));
            }
            set(45, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> open(viewer));
            closeButton(53);
            fillEmpty();
        }
    }

    private final class ProjectMenu extends Menu {
        private final List<TreasuryService.Project> projects;

        private ProjectMenu(Player viewer, List<TreasuryService.Project> projects) {
            super(plugin, viewer, 6);
            this.projects = projects;
        }

        @Override protected Component title() { return Component.text("Proyectos comunitarios", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (TreasuryService.Project project : projects) {
                if (slot > 43) break;
                String status = project.status();
                List<Component> lore = List.of(
                        Component.text(project.description(), NamedTextColor.GRAY),
                        Component.text(plugin.api().economy().format(project.currency(), project.cost()), NamedTextColor.GOLD),
                        Component.text("Votos: " + project.yesVotes() + " sí / " + project.noVotes() + " no", NamedTextColor.YELLOW),
                        Component.text("Estado: " + status, NamedTextColor.AQUA),
                        Component.text("Cierra: " + java.time.Instant.ofEpochMilli(project.votingEnds()), NamedTextColor.GRAY),
                        Component.text("Clic para votar", NamedTextColor.GREEN));
                set(slot++, ItemBuilder.of("VOTING".equals(status) ? Material.WRITABLE_BOOK : Material.BOOK)
                        .name(Component.text("#" + project.id() + " · " + project.name(), NamedTextColor.YELLOW))
                        .lore(lore).build(), click -> {
                            if ("VOTING".equals(status) && project.votingEnds() > System.currentTimeMillis()) {
                                voteProject(viewer, project.id());
                            } else {
                                viewer.sendMessage(Component.text("Este proyecto ya no acepta votos.", NamedTextColor.RED));
                            }
                        });
            }
            set(49, ItemBuilder.of(Material.EMERALD)
                    .name(Component.text("Crear propuesta", NamedTextColor.GREEN)).build(),
                    click -> createProject(viewer));
            set(45, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> open(viewer));
            closeButton(53);
            fillEmpty();
        }
    }

}
