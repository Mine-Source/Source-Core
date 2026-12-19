package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.StocksService;
import dev.sourcecore.economy.StocksService.Company;
import dev.sourcecore.economy.StocksService.Holding;
import dev.sourcecore.economy.StocksService.SellOrder;
import dev.sourcecore.economy.StocksService.TradeResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Share exchange backed by the shared SourceCore company accounts and ledger. */
public final class StocksModule implements Module {
    private final SourceCorePlugin plugin;
    private StocksService service;
    private ServiceRegistry.RegistrationHandle registration;

    public StocksModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "stocks"; }
    @Override public Set<String> dependencies() { return Set.of("economy", "company"); }

    @Override
    public void enable() {
        service = new StocksService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(StocksService.class, service, id());
        plugin.commands().register(id(), new StocksCommand());
    }

    @Override
    public void disable() {
        if (registration != null) { registration.close(); registration = null; }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private final class StocksCommand extends SimpleCommand {
        StocksCommand() { super(plugin, "stocks", "sourcecore.economy.stocks.use", "stock", "bolsa"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || "list".equalsIgnoreCase(args[0])) {
                list(sender);
                return;
            }
            if ("orders".equalsIgnoreCase(args[0]) && args.length == 2) {
                service.sellOrders(args[1], 30).whenComplete((orders, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else {
                        sender.sendMessage(Component.text("Órdenes de venta de " + args[1] + " (" + orders.size() + ")",
                                NamedTextColor.GOLD));
                        for (SellOrder order : orders) sender.sendMessage(Component.text(
                                "#" + order.id() + " " + order.remaining() + " acciones a " + order.price()
                                        + " | vendedor: " + order.ownerName(), NamedTextColor.GRAY));
                    }
                }));
                return;
            }
            if ("portfolio".equalsIgnoreCase(args[0])) {
                Player player = requirePlayer(sender);
                if (player == null || args.length != 1) { usage(sender); return; }
                service.portfolio(player.getUniqueId()).whenComplete((items, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else {
                        sender.sendMessage(Component.text("Tu cartera:", NamedTextColor.GOLD));
                        if (items.isEmpty()) sender.sendMessage(Component.text("No tienes acciones.", NamedTextColor.GRAY));
                        for (Holding item : items) sender.sendMessage(Component.text(
                                item.ticker() + " · " + item.shares() + " acciones · coste medio "
                                        + item.averageCost() + " · precio " + item.price() + " " + item.currency(),
                                NamedTextColor.YELLOW));
                    }
                }));
                return;
            }
            if ("sell".equalsIgnoreCase(args[0]) && args.length == 4) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int quantity = parseInt(args[2]);
                BigDecimal price = parseDecimal(args[3]);
                if (quantity <= 0 || price == null || price.signum() <= 0) { usage(sender); return; }
                service.placeSell(player.getUniqueId(), player.getName(), args[1], quantity, price)
                        .whenComplete((id, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else sender.sendMessage(Component.text("Orden de venta #" + id
                                    + " creada. Las acciones quedaron reservadas.", NamedTextColor.GREEN));
                        }));
                return;
            }
            if ("buy".equalsIgnoreCase(args[0]) && (args.length == 3 || args.length == 4)) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int quantity = parseInt(args[2]);
                BigDecimal max = args.length == 4 ? parseDecimal(args[3]) : null;
                if (quantity <= 0 || (args.length == 4 && (max == null || max.signum() <= 0))) {
                    usage(sender); return;
                }
                service.buy(player.getUniqueId(), player.getName(), args[1], quantity, max)
                        .whenComplete((result, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else reportBuy(sender, args[1], result);
                        }));
                return;
            }
            if ("ipo".equalsIgnoreCase(args[0]) && args.length == 3) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int quantity = parseInt(args[2]);
                if (quantity <= 0) { usage(sender); return; }
                service.buyIpo(player.getUniqueId(), args[1], quantity).whenComplete((result, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else sender.sendMessage(Component.text(result == EconomyOperationResult.INSUFFICIENT_FUNDS
                                    ? "No tienes saldo suficiente para la IPO."
                                    : "Compra IPO procesada: " + quantity + " acciones.", 
                                    result == EconomyOperationResult.INSUFFICIENT_FUNDS ? NamedTextColor.RED : NamedTextColor.GREEN));
                        }));
                return;
            }
            if ("cancel".equalsIgnoreCase(args[0]) && args.length == 2) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                long id;
                try { id = Long.parseLong(args[1]); } catch (NumberFormatException bad) { id = -1; }
                if (id <= 0) { usage(sender); return; }
                boolean admin = player.hasPermission("sourcecore.economy.stocks.admin");
                service.cancel(player.getUniqueId(), id, admin).whenComplete((done, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else sender.sendMessage(Component.text(Boolean.TRUE.equals(done)
                                    ? "Orden cancelada; las acciones restantes regresaron a tu cartera."
                                    : "La orden ya no está abierta.", Boolean.TRUE.equals(done)
                                            ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                        }));
                return;
            }
            if ("setipo".equalsIgnoreCase(args[0]) && args.length == 4) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int shares = parseInt(args[2]);
                BigDecimal price = parseDecimal(args[3]);
                if (shares <= 0 || price == null || price.signum() <= 0) { usage(sender); return; }
                service.configureIpo(player.getUniqueId(), args[1], shares, price,
                        player.hasPermission("sourcecore.economy.stocks.admin"))
                        .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(sender, failure);
                            else sender.sendMessage(Component.text("IPO configurada; las acciones nuevas están disponibles.",
                                    NamedTextColor.GREEN));
                        }));
                return;
            }
            usage(sender);
        }

        private void list(CommandSender sender) {
            service.listed().whenComplete((companies, failure) -> plugin.runSync(() -> {
                if (failure != null) { error(sender, failure); return; }
                sender.sendMessage(Component.text("Bolsa de valores · " + companies.size() + " empresas", NamedTextColor.GOLD));
                for (Company company : companies) {
                    sender.sendMessage(Component.text(company.ticker() + " · " + company.name()
                            + " · " + company.price() + " " + company.currency()
                            + (company.ipoRemaining() > 0 ? " · IPO: " + company.ipoRemaining() : "")
                            + (company.listed() ? "" : " · no cotiza"), NamedTextColor.YELLOW));
                }
                sender.sendMessage(Component.text("Usa /stocks orders <empresa>, buy, sell, ipo, portfolio o cancel.",
                        NamedTextColor.GRAY));
            }));
        }

        private void reportBuy(CommandSender sender, String company, TradeResult result) {
            if (result.result() == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                sender.sendMessage(Component.text("Saldo insuficiente para comprar acciones.", NamedTextColor.RED));
                return;
            }
            sender.sendMessage(Component.text("Compra ejecutada: " + result.filled() + "/" + result.requested()
                    + " acciones de " + company + " | total " + result.total() + " " + result.currency()
                    + " | órdenes cruzadas: " + result.ordersFilled(), NamedTextColor.GREEN));
        }

        private void error(CommandSender sender, Throwable failure) {
            Throwable cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            String message = cause.getMessage();
            plugin.getLogger().warning("Stocks operation failed: " + (message == null ? cause.getClass().getSimpleName() : message));
            sender.sendMessage(Component.text("No se pudo completar la operación: "
                    + (message == null ? "error interno" : message), NamedTextColor.RED));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0],
                    List.of("list", "orders", "buy", "sell", "ipo", "portfolio", "cancel", "setipo"));
            if (args.length == 2 && !args[0].equalsIgnoreCase("portfolio")
                    && !args[0].equalsIgnoreCase("cancel")) {
                return service.listed().thenApply(list -> filter(args[1],
                        list.stream().map(Company::id).toList())).getNow(List.of());
            }
            return List.of();
        }
    }

    private static int parseInt(String raw) {
        try { return Integer.parseInt(raw); } catch (NumberFormatException ex) { return -1; }
    }
    private static BigDecimal parseDecimal(String raw) {
        try { return new BigDecimal(raw); } catch (RuntimeException ex) { return null; }
    }
}
