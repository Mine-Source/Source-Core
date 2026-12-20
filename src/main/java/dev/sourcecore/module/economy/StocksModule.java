package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.economy.StocksService;
import dev.sourcecore.economy.StocksService.Company;
import dev.sourcecore.economy.StocksService.Holding;
import dev.sourcecore.economy.StocksService.SellOrder;
import dev.sourcecore.economy.StocksService.TradeResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Supplier;
import java.util.Set;

/** Share exchange backed by the shared SourceCore company accounts and ledger. */
public final class StocksModule implements Module {
    private final SourceCorePlugin plugin;
    private StocksService service;
    private BukkitTask snapshotTask;
    private BukkitTask priceDiscoveryTask;
    private ServiceRegistry.RegistrationHandle registration;

    public StocksModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "stocks"; }
    @Override public Set<String> dependencies() { return Set.of("economy", "company"); }

    @Override
    public void enable() {
        service = new StocksService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(StocksService.class, service, id());
        long interval = Math.max(1L, Math.min(1440L,
                plugin.configs().get("economy.yml").getLong("stocks.snapshot-minutes", 15L))) * 1200L;
        snapshotTask = Bukkit.getScheduler().runTaskTimer(plugin, service::snapshot, interval, interval);
        priceDiscoveryTask = Bukkit.getScheduler().runTaskTimer(plugin, service::tick, 1200L, 1200L);
        plugin.commands().register(id(), new StocksCommand());
    }

    @Override
    public void disable() {
        if (snapshotTask != null) { snapshotTask.cancel(); snapshotTask = null; }
        if (priceDiscoveryTask != null) { priceDiscoveryTask.cancel(); priceDiscoveryTask = null; }
        if (registration != null) { registration.close(); registration = null; }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private void openBrowser(Player player) {
        service.listed().whenComplete((companies, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                player.sendMessage(Component.text("No se pudo cargar la bolsa de valores.", NamedTextColor.RED));
                return;
            }
            new StocksBrowserMenu(player, companies).open();
        }));
    }

    private void openCompany(Player player, Company company, List<Company> catalogue) {
        new StockDetailMenu(player, company, catalogue).open();
    }

    private final class StocksBrowserMenu extends PagedMenu<Company> {
        private final List<Company> catalogue;

        StocksBrowserMenu(Player player, List<Company> companies) {
            super(plugin, player);
            this.catalogue = List.copyOf(companies);
        }

        @Override protected Component title() {
            return Component.text("Bolsa de valores", NamedTextColor.GOLD);
        }

        @Override protected List<Company> entries() { return catalogue; }

        @Override protected org.bukkit.inventory.ItemStack icon(Company company) {
            String price = plugin.api().economy().format(company.currency(), company.price());
            return ItemBuilder.of(Material.GOLD_BLOCK)
                    .name(Component.text(company.ticker() + " · " + company.name(), NamedTextColor.GOLD))
                    .lore(List.of(
                            Component.text("Precio: " + price, NamedTextColor.YELLOW),
                            Component.text("Acciones emitidas: " + company.totalShares(), NamedTextColor.GRAY),
                            Component.text(company.ipoRemaining() > 0
                                    ? "IPO disponible: " + company.ipoRemaining() : "IPO no disponible", NamedTextColor.GRAY),
                            Component.text("Clic para ver la empresa", NamedTextColor.GREEN)))
                    .build();
        }

        @Override protected void onSelect(Company company, MenuItem.MenuClick click) {
            openCompany(viewer, company, catalogue);
        }

        @Override protected Supplier<Menu> parent() { return () -> null; }

        @Override protected boolean searchable() { return true; }

        @Override protected String searchText(Company company) {
            return company.ticker() + " " + company.name() + " " + company.id();
        }
    }

    private final class StockDetailMenu extends Menu {
        private final Company company;
        private final List<Company> catalogue;

        StockDetailMenu(Player player, Company company, List<Company> catalogue) {
            super(plugin, player, 3);
            this.company = company;
            this.catalogue = catalogue;
        }

        @Override protected Component title() {
            return Component.text(company.ticker() + " · " + company.name(), NamedTextColor.GOLD);
        }

        @Override protected void build() {
            String price = plugin.api().economy().format(company.currency(), company.price());
            set(13, ItemBuilder.of(Material.GOLD_BLOCK)
                    .name(Component.text(company.name(), NamedTextColor.GOLD))
                    .lore(List.of(
                            Component.text("Símbolo: " + company.ticker(), NamedTextColor.GRAY),
                            Component.text("Precio actual: " + price, NamedTextColor.YELLOW),
                            Component.text("Acciones emitidas: " + company.totalShares(), NamedTextColor.GRAY),
                            Component.text("IPO disponible: " + company.ipoRemaining(), NamedTextColor.GRAY)))
                    .build());
            if (company.ipoRemaining() > 0) {
                set(10, ItemBuilder.of(Material.EMERALD)
                        .name(Component.text("Comprar acciones IPO", NamedTextColor.GREEN))
                        .lore(List.of(Component.text("Precio IPO: "
                                + plugin.api().economy().format(company.currency(), company.ipoPrice()), NamedTextColor.GRAY),
                                Component.text("Disponibles: " + company.ipoRemaining(), NamedTextColor.GRAY)))
                        .build(), click -> promptIpo());
            }
            set(11, ItemBuilder.of(Material.GOLD_INGOT)
                    .name(Component.text("Comprar en el mercado", NamedTextColor.GREEN))
                    .lore(List.of(Component.text("Cruza las órdenes de venta más económicas.", NamedTextColor.GRAY),
                            Component.text("Opcionalmente fija un precio máximo.", NamedTextColor.GRAY)))
                    .build(), click -> promptBuyQuantity());
            set(12, ItemBuilder.of(Material.PAPER)
                    .name(Component.text("Crear orden de venta", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Reserva acciones de tu cartera.", NamedTextColor.GRAY),
                            Component.text("Se liberan al cancelar la orden.", NamedTextColor.GRAY)))
                    .build(), click -> promptSellQuantity());
            set(14, ItemBuilder.of(Material.BOOK)
                    .name(Component.text("Libro de órdenes", NamedTextColor.AQUA))
                    .lore(List.of(Component.text("Ver las ofertas de venta activas.", NamedTextColor.GRAY)))
                    .build(), click -> showOrders());
            set(16, ItemBuilder.of(Material.CHEST)
                    .name(Component.text("Mi cartera", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Consultar tus acciones y coste medio.", NamedTextColor.GRAY)))
                    .build(), click -> showPortfolio());
            backButton(18, () -> new StocksBrowserMenu(viewer, catalogue));
            closeButton(26);
        }

        private void promptBuyQuantity() {
            plugin.menus().input().prompt(viewer, "Cantidad de acciones que deseas comprar", raw -> {
                int quantity = parseInt(raw);
                if (quantity <= 0) {
                    viewer.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    openCompany(viewer, company, catalogue);
                    return;
                }
                plugin.menus().input().prompt(viewer, "Precio máximo por acción, o 0 para aceptar el mejor precio", capText -> {
                    BigDecimal cap = parseDecimal(capText);
                    if (cap == null || cap.signum() < 0) {
                        viewer.sendMessage(Component.text("Precio máximo inválido.", NamedTextColor.RED));
                        openCompany(viewer, company, catalogue);
                        return;
                    }
                    service.buy(viewer.getUniqueId(), viewer.getName(), company.id(),
                            quantity, cap.signum() == 0 ? null : cap)
                            .whenComplete((result, failure) -> plugin.runSync(() -> {
                                if (!viewer.isOnline()) return;
                                if (failure != null) {
                                    viewer.sendMessage(Component.text("No se pudo comprar: " + failure.getMessage(), NamedTextColor.RED));
                                } else if (result.result() == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                    viewer.sendMessage(Component.text("Saldo insuficiente.", NamedTextColor.RED));
                                } else {
                                    viewer.sendMessage(Component.text("Compraste " + result.filled() + " de "
                                            + result.requested() + " acciones por " + result.total() + " "
                                            + result.currency() + ".", NamedTextColor.GREEN));
                                }
                                openCompany(viewer, company, catalogue);
                            }));
                }, () -> openCompany(viewer, company, catalogue));
            }, () -> openCompany(viewer, company, catalogue));
        }

        private void promptIpo() {
            plugin.menus().input().prompt(viewer, "Cantidad de acciones IPO", raw -> {
                int quantity = parseInt(raw);
                if (quantity <= 0) {
                    viewer.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    openCompany(viewer, company, catalogue);
                    return;
                }
                service.buyIpo(viewer.getUniqueId(), company.id(), quantity).whenComplete((result, failure) ->
                        plugin.runSync(() -> {
                            if (!viewer.isOnline()) return;
                            if (failure != null) viewer.sendMessage(Component.text("No se pudo comprar la IPO: "
                                    + failure.getMessage(), NamedTextColor.RED));
                            else viewer.sendMessage(Component.text(result == EconomyOperationResult.INSUFFICIENT_FUNDS
                                    ? "Saldo insuficiente." : "Compra IPO procesada.", result == EconomyOperationResult.INSUFFICIENT_FUNDS
                                    ? NamedTextColor.RED : NamedTextColor.GREEN));
                            openCompany(viewer, company, catalogue);
                        }));
            }, () -> openCompany(viewer, company, catalogue));
        }

        private void promptSellQuantity() {
            plugin.menus().input().prompt(viewer, "Cantidad de acciones que deseas vender", raw -> {
                int quantity = parseInt(raw);
                if (quantity <= 0) {
                    viewer.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    openCompany(viewer, company, catalogue);
                    return;
                }
                plugin.menus().input().prompt(viewer, "Precio por acción en " + company.currency(), priceText -> {
                    BigDecimal price = parseDecimal(priceText);
                    if (price == null || price.signum() <= 0) {
                        viewer.sendMessage(Component.text("Precio inválido.", NamedTextColor.RED));
                        openCompany(viewer, company, catalogue);
                        return;
                    }
                    service.placeSell(viewer.getUniqueId(), viewer.getName(), company.id(), quantity, price)
                            .whenComplete((id, failure) -> plugin.runSync(() -> {
                                if (!viewer.isOnline()) return;
                                viewer.sendMessage(Component.text(failure == null
                                        ? "Orden de venta #" + id + " creada; las acciones están reservadas."
                                        : "No se pudo crear la orden: " + failure.getMessage(),
                                        failure == null ? NamedTextColor.GREEN : NamedTextColor.RED));
                                openCompany(viewer, company, catalogue);
                            }));
                }, () -> openCompany(viewer, company, catalogue));
            }, () -> openCompany(viewer, company, catalogue));
        }

        private void showOrders() {
            service.sellOrders(company.id(), 25).whenComplete((orders, failure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (failure != null) {
                    viewer.sendMessage(Component.text("No se pudieron cargar las órdenes.", NamedTextColor.RED));
                    return;
                }
                viewer.sendMessage(Component.text("Órdenes de venta · " + company.ticker(), NamedTextColor.GOLD));
                if (orders.isEmpty()) viewer.sendMessage(Component.text("No hay órdenes activas.", NamedTextColor.GRAY));
                for (SellOrder order : orders) viewer.sendMessage(Component.text("#" + order.id() + " · "
                        + order.remaining() + " acciones · " + order.price() + " " + company.currency()
                        + " · " + order.ownerName(), NamedTextColor.YELLOW));
                viewer.sendMessage(Component.text("Compra con /stocks buy " + company.id() + " <cantidad> [precio-máximo].",
                        NamedTextColor.GRAY));
            }));
        }

        private void showPortfolio() {
            service.portfolio(viewer.getUniqueId()).whenComplete((holdings, failure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (failure != null) {
                    viewer.sendMessage(Component.text("No se pudo cargar tu cartera.", NamedTextColor.RED));
                    return;
                }
                viewer.sendMessage(Component.text("Tu cartera:", NamedTextColor.GOLD));
                for (Holding holding : holdings) viewer.sendMessage(Component.text(holding.ticker() + " · "
                        + holding.shares() + " · precio medio " + holding.averageCost(), NamedTextColor.YELLOW));
            }));
        }
    }

    private final class StocksCommand extends SimpleCommand {
        StocksCommand() { super(plugin, "stocks", "sourcecore.economy.stocks.use", "stock", "bolsa"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || "gui".equalsIgnoreCase(args[0])) {
                Player player = requirePlayer(sender);
                if (player != null && args.length <= 1) openBrowser(player);
                return;
            }
            if ("list".equalsIgnoreCase(args[0])) {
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
                return List.of();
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
