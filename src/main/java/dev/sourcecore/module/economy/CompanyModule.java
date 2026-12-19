package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.CompanyService;
import dev.sourcecore.economy.CompanyService.Company;
import dev.sourcecore.economy.EconomyLedger;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Company management migrated onto the unified SourceCore economy and database. */
public final class CompanyModule implements Module {
    private final SourceCorePlugin plugin;
    private CompanyService service;
    private ServiceRegistry.RegistrationHandle registration;
    private boolean active;

    public CompanyModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "company"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        active = true;
        service = new CompanyService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(CompanyService.class, service, id());
        plugin.commands().register(id(), new CompanyCommand());
    }

    @Override
    public void disable() {
        active = false;
        if (registration != null) { registration.close(); registration = null; }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private void list(CommandSender sender) {
        service.list().whenComplete((companies, failure) -> plugin.runSync(() -> {
            if (!active) return;
            if (failure != null) { error(sender, failure); return; }
            if (companies.isEmpty()) { sender.sendMessage("No hay empresas registradas."); return; }
            sender.sendMessage("§6Empresas disponibles:");
            for (Company company : companies) {
                sender.sendMessage("§e" + company.ticker() + " §7- §f" + company.name()
                        + " §8[" + company.id() + "] §7" + company.industry());
            }
        }));
    }

    private void info(CommandSender sender, String id) {
        service.get(id).thenCombine(service.balance(id), (company, balance) -> new Object[]{company, balance})
                .whenComplete((data, failure) -> plugin.runSync(() -> {
                    if (!active) return;
                    if (failure != null) { error(sender, failure); return; }
                    Company company = (Company) data[0];
                    BigDecimal balance = (BigDecimal) data[1];
                    if (company == null) { sender.sendMessage("§cEmpresa no encontrada."); return; }
                    sender.sendMessage("§6" + company.name() + " §7(" + company.ticker() + ")");
                    sender.sendMessage("§7Industria: §f" + company.industry());
                    sender.sendMessage("§7Moneda: §f" + company.currency() + " §7| Saldo: §a"
                            + plugin.api().economy().format(company.currency(), balance));
                    sender.sendMessage("§7Acciones: §f" + company.totalShares() + " §7| Precio: §f" + company.price());
                }));
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        plugin.getLogger().warning("Company operation failed: " + cause.getMessage());
        sender.sendMessage("§cNo se pudo completar la operación: " + cause.getMessage());
    }

    private final class CompanyCommand extends SimpleCommand {
        private CompanyCommand() { super(plugin, "company", "sourcecore.economy.company", "companies"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) { list(sender); return; }
            if (args[0].equalsIgnoreCase("create")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                if (args.length < 3) { sender.sendMessage("§eUso: /company create <nombre> <ticker>"); return; }
                String name = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length - 1));
                service.create(player.getUniqueId(), player.getName(), name, args[args.length - 1])
                        .whenComplete((id, failure) -> plugin.runSync(() -> {
                            if (!active) return;
                            if (failure != null) error(player, failure);
                            else {
                                player.sendMessage("§aEmpresa creada: §e" + id);
                                info(player, id);
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("info") && args.length == 2) { info(sender, args[1]); return; }
            if (args[0].equalsIgnoreCase("mine")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                service.mine(player.getUniqueId()).whenComplete((companies, failure) -> plugin.runSync(() -> {
                    if (!active) return;
                    if (failure != null) error(player, failure);
                    else for (Company company : companies) player.sendMessage("§e" + company.ticker() + " §7- §f" + company.name());
                }));
                return;
            }
            if ((args[0].equalsIgnoreCase("deposit") || args[0].equalsIgnoreCase("withdraw")) && args.length == 3) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                BigDecimal amount;
                try { amount = new BigDecimal(args[2]); }
                catch (NumberFormatException invalid) { sender.sendMessage("§cCantidad inválida."); return; }
                boolean withdrawal = args[0].equalsIgnoreCase("withdraw");
                var operation = withdrawal
                        ? service.withdraw(player.getUniqueId(), player.getName(), args[1], amount, false)
                        : service.deposit(player.getUniqueId(), player.getName(), args[1], amount, false);
                operation.whenComplete((result, failure) -> plugin.runSync(() -> {
                    if (!active) return;
                    if (failure != null) error(player, failure);
                    else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS)
                        player.sendMessage("§cSaldo insuficiente.");
                    else player.sendMessage("§aOperación completada: " + result);
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("members") && args.length == 2) {
                service.members(args[1]).whenComplete((members, failure) -> plugin.runSync(() -> {
                    if (!active) return;
                    if (failure != null) error(sender, failure);
                    else {
                        sender.sendMessage("§6Miembros de " + args[1] + ":");
                        for (var member : members) sender.sendMessage("§e" + member.name() + " §7- §f" + member.role());
                    }
                }));
                return;
            }
            sender.sendMessage("§eUso: /company [list|mine|create|info|members|deposit|withdraw]");
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("list", "mine", "create", "info", "members", "deposit", "withdraw"));
            if (args.length == 2 && List.of("info", "members", "deposit", "withdraw").contains(args[0].toLowerCase(java.util.Locale.ROOT))) {
                return List.of();
            }
            return List.of();
        }
    }
}
