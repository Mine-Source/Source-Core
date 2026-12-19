package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.MarketService;
import dev.sourcecore.economy.MarketService.Market;
import dev.sourcecore.economy.MarketService.Product;
import dev.sourcecore.economy.MarketService.PurchaseResult;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** GUI-first server market with transactional stock, tax, and mailbox delivery. */
public final class MarketModule implements Module {
    private final SourceCorePlugin plugin;
    private MarketService service;
    private ServiceRegistry.RegistrationHandle registration;

    public MarketModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "market"; }
    @Override public java.util.Set<String> dependencies() { return java.util.Set.of("economy"); }

    @Override
    public void enable() {
        service = new MarketService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(MarketService.class, service, id());
        plugin.commands().register(id(), new MarketCommand());
    }

    @Override
    public void disable() {
        if (registration != null) {
            registration.close();
            registration = null;
        }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private void openDefault(Player player) {
        service.markets().whenComplete((markets, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else if (markets.isEmpty()) player.sendMessage(Component.text("No hay mercados habilitados.", NamedTextColor.YELLOW));
            else openMarket(player, markets.get(0));
        }));
    }

    private void openMarket(Player player, String marketId) {
        service.markets().whenComplete((markets, failure) -> plugin.runSync(() -> {
            if (failure != null) {
                error(player, failure);
                return;
            }
            Market market = markets.stream().filter(value -> value.id().equalsIgnoreCase(marketId)).findFirst().orElse(null);
            if (market == null) {
                player.sendMessage(Component.text("Mercado no encontrado o deshabilitado.", NamedTextColor.RED));
                return;
            }
            openMarket(player, market);
        }));
    }

    private void openMarket(Player player, Market market) {
        if (market.permission() != null && !market.permission().isBlank()
                && !player.hasPermission(market.permission())) {
            player.sendMessage(Component.text("No tienes permiso para acceder a este mercado.", NamedTextColor.RED));
            return;
        }
        service.products(market.id()).whenComplete((products, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else new MarketMenu(player, market, products).open();
        }));
    }

    private void promptBuy(Player player, Product product) {
        if (!hasProductPermission(player, product)) {
            player.sendMessage(Component.text("No tienes permiso para comprar este producto.", NamedTextColor.RED));
            return;
        }
        plugin.menus().input().prompt(player, "Cantidad a comprar (1-64)", raw -> {
            int quantity;
            try {
                quantity = Integer.parseInt(raw);
                if (quantity < 1 || quantity > 64) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                openMarket(player, product.marketId());
                return;
            }
            buy(player, product, quantity, "market-buy:" + UUID.randomUUID());
        }, () -> openMarket(player, product.marketId()));
    }

    private boolean hasProductPermission(Player player, Product product) {
        return (product.marketPermission() == null || product.marketPermission().isBlank()
                || player.hasPermission(product.marketPermission()))
                && (product.permission() == null || product.permission().isBlank()
                || player.hasPermission(product.permission()));
    }

    private void buy(Player player, Product product, int quantity, String operationId) {
        if (!hasProductPermission(player, product)) {
            player.sendMessage(Component.text("No tienes permiso para comprar este producto.", NamedTextColor.RED));
            return;
        }
        final String serializedItem;
        try {
            serializedItem = service.prepareItemData(product);
        } catch (RuntimeException invalidItem) {
            error(player, invalidItem);
            return;
        }
        service.buyPrepared(player.getUniqueId(), product, quantity, serializedItem, operationId, true)
                .whenComplete((result, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else showPurchaseResult(player, result, operationId);
                    openMarket(player, product.marketId());
                }));
    }

    private void showPurchaseResult(Player player, PurchaseResult result, String operationId) {
        if (result.result() == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
            player.sendMessage(Component.text("No tienes saldo suficiente. Total: "
                    + plugin.api().economy().format(result.currency(), result.total()), NamedTextColor.RED));
            return;
        }
        player.sendMessage(Component.text("Compra procesada (" + result.result() + "): "
                + result.quantity() + "x " + result.productName() + " | Total: "
                + plugin.api().economy().format(result.currency(), result.total())
                + " | ID: " + operationId + ". Los objetos se enviaron al buzón.", NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                "market.purchase", Integer.toString(result.quantity()), "SUCCESS",
                result.productName() + " | " + result.total() + " " + result.currency() + " | " + operationId);
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
        String message = cause.getMessage();
        plugin.getLogger().warning("Market operation failed: " + (message == null ? cause.getClass().getSimpleName() : message));
        sender.sendMessage(Component.text("No se pudo completar la operación del mercado: "
                + (message == null ? "error interno" : message), NamedTextColor.RED));
    }

    private final class MarketCommand extends SimpleCommand {
        private MarketCommand() {
            super(plugin, "market", "sourcecore.economy.market.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                if (args.length >= 1 && args[0].equalsIgnoreCase("create")) {
                    createMarket(sender, args);
                } else if (args.length >= 1 && args[0].equalsIgnoreCase("product")) {
                    productAdmin(sender, args);
                } else sender.sendMessage(Component.text("El mercado se utiliza dentro del juego.", NamedTextColor.YELLOW));
                return;
            }
            if (args.length == 0) {
                openDefault(player);
                return;
            }
            if (args[0].equalsIgnoreCase("buy") && (args.length == 3 || args.length == 4)) {
                int productId, quantity;
                try {
                    productId = Integer.parseInt(args[1]);
                    quantity = Integer.parseInt(args[2]);
                } catch (NumberFormatException invalid) {
                    player.sendMessage(Component.text("ID o cantidad inválidos.", NamedTextColor.RED));
                    return;
                }
                String operationId = args.length == 4 ? args[3] : "market-buy:" + UUID.randomUUID();
                service.product(productId).whenComplete((product, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else buy(player, product, quantity, operationId);
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("create")) {
                createMarket(sender, args);
                return;
            }
            if (args[0].equalsIgnoreCase("product")) {
                productAdmin(sender, args);
                return;
            }
            if (args[0].equalsIgnoreCase("open") && args.length == 2) {
                openMarket(player, args[1]);
                return;
            }
            openMarket(player, args[0]);
        }

        private void createMarket(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.economy.market.admin")) {
                sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                return;
            }
            if (args.length != 4) {
                sender.sendMessage(Component.text("Uso: /market create <id> <nombre> <moneda>", NamedTextColor.YELLOW));
                return;
            }
            service.createMarket(args[1], args[2], args[3].toLowerCase(Locale.ROOT))
                    .whenComplete((market, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else {
                            sender.sendMessage(Component.text("Mercado creado: " + market.id(), NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), "market.create", market.id(), "SUCCESS", market.name());
                        }
                    }));
        }

        private void productAdmin(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.economy.market.admin")) {
                sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                return;
            }
            if (args.length == 3 && args[1].equalsIgnoreCase("remove")) {
                int id;
                try { id = Integer.parseInt(args[2]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("ID de producto inválido.", NamedTextColor.RED));
                    return;
                }
                service.deactivateProduct(id).whenComplete((changed, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else sender.sendMessage(Component.text(changed ? "Producto desactivado." : "Producto no encontrado.",
                            changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                }));
                return;
            }
            if (args.length < 7 || !args[1].equalsIgnoreCase("add")) {
                sender.sendMessage(Component.text("Uso: /market product add <mercado> <material> <precio> <stock|-1> <nombre...> | remove <id>",
                        NamedTextColor.YELLOW));
                return;
            }
            BigDecimal price;
            int stock;
            try {
                price = new BigDecimal(args[4]);
                stock = Integer.parseInt(args[5]);
            } catch (NumberFormatException invalid) {
                sender.sendMessage(Component.text("Precio o stock inválido.", NamedTextColor.RED));
                return;
            }
            String name = String.join(" ", java.util.Arrays.copyOfRange(args, 6, args.length));
            service.createProduct(args[2], args[3], name, price, stock)
                    .whenComplete((id, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else {
                            sender.sendMessage(Component.text("Producto creado #" + id, NamedTextColor.GREEN));
                            if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                    sender.getName(), "market.product.create", Integer.toString(id), "SUCCESS", name);
                        }
                    }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("open", "buy", "create", "product"));
            if (args.length == 2 && args[0].equalsIgnoreCase("product")) return filter(args[1], List.of("add", "remove"));
            return List.of();
        }
    }

    private final class MarketMenu extends Menu {
        private final Market market;
        private final List<Product> products;

        private MarketMenu(Player viewer, Market market, List<Product> products) {
            super(plugin, viewer, 6);
            this.market = market;
            this.products = products;
        }

        @Override protected Component title() { return Component.text(market.name(), NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Product product : products) {
                if (slot > 43) break;
                Material material = Material.matchMaterial(product.material());
                if (material == null || !material.isItem() || material.isAir()) material = Material.BARRIER;
                String stock = product.stock() < 0 ? "Ilimitado" : Integer.toString(product.stock());
                BigDecimal discount = product.discountPercent().add(product.marketDiscountPercent());
                String currencyId = product.marketCurrency();
                var currencyInfo = currencyId == null ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                        : plugin.api().economy().currency(currencyId);
                int decimals = currencyInfo.map(info -> info.decimals()).orElse(2);
                BigDecimal finalPrice = discount.signum() < 0 || discount.compareTo(BigDecimal.valueOf(100)) > 0
                        ? BigDecimal.ZERO
                        : product.buyPrice().multiply(BigDecimal.valueOf(100).subtract(discount))
                                .divide(BigDecimal.valueOf(100), decimals, java.math.RoundingMode.HALF_UP);
                String priceText = currencyInfo.isPresent()
                        ? plugin.api().economy().format(currencyId, finalPrice)
                        : finalPrice.toPlainString() + " " + (currencyId == null ? "?" : currencyId);
                ItemStack icon = ItemBuilder.of(material)
                        .name(Component.text(product.name() == null ? "Producto" : product.name(), NamedTextColor.YELLOW))
                        .lore(List.of(
                                Component.text(finalPrice.signum() <= 0 ? "Precio no válido"
                                        : "Precio: " + priceText, NamedTextColor.GOLD),
                                Component.text("Stock: " + stock, NamedTextColor.GRAY),
                                Component.text("Impuesto adicional: " + product.marketTaxPercent() + "%", NamedTextColor.GRAY),
                                Component.text("Clic para comprar.", NamedTextColor.GREEN)))
                        .build();
                set(slot++, icon, click -> promptBuy(viewer, product));
            }
            closeButton(49);
            fillEmpty();
        }
    }
}
