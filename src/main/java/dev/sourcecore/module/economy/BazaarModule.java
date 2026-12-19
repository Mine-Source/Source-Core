package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.economy.BazaarService;
import dev.sourcecore.economy.BazaarService.Book;
import dev.sourcecore.economy.BazaarService.Info;
import dev.sourcecore.economy.BazaarService.Order;
import dev.sourcecore.economy.BazaarService.Product;
import dev.sourcecore.economy.BazaarService.PlaceResult;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.gui.MenuItem;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Player-facing Bazaar browser and order management. */
public final class BazaarModule implements Module {
    private final SourceCorePlugin plugin;
    private BazaarService service;

    public BazaarModule(SourceCorePlugin plugin) { this.plugin = plugin; }
    @Override public String id() { return "bazaar"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new BazaarService(plugin, plugin.api().economyLedger(),
                plugin.services().require(dev.sourcecore.economy.ItemCustodyService.class));
        service.seedDefaults().whenComplete((count, failure) -> {
            if (failure != null) plugin.getLogger().warning("Could not seed Bazaar products: " + failure.getMessage());
        });
        plugin.commands().register(id(), new BazaarCommand());
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private void openBrowser(Player player) {
        service.infos().whenComplete((products, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                player.sendMessage(Component.text("No se pudo cargar el Bazaar.", NamedTextColor.RED));
                return;
            }
            new BazaarBrowser(player, products).open();
        }));
    }

    private void openProduct(Player player, List<Info> all, Info info) {
        service.book(info.product().id()).whenComplete((book, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                player.sendMessage(Component.text("No se pudo cargar el libro de órdenes.", NamedTextColor.RED));
                return;
            }
            new BazaarDetail(player, all, info.product(), book).open();
        }));
    }

    private final class BazaarBrowser extends PagedMenu<Info> {
        private final List<Info> all;
        BazaarBrowser(Player player, List<Info> products) {
            super(plugin, player);
            all = List.copyOf(products);
        }
        @Override protected Component title() { return Component.text("Bazaar", NamedTextColor.GOLD); }
        @Override protected List<Info> entries() { return all; }
        @Override protected org.bukkit.inventory.ItemStack icon(Info entry) {
            Material material = Material.matchMaterial(entry.product().material());
            if (material == null) material = Material.BARRIER;
            String ask = entry.bestAsk() == null ? "sin ofertas" : entry.bestAsk().toPlainString();
            String bid = entry.bestBid() == null ? "sin órdenes" : entry.bestBid().toPlainString();
            return ItemBuilder.of(material).name(Component.text(entry.product().name(), NamedTextColor.GOLD))
                    .lore(List.of(Component.text("Venta: " + ask + " " + entry.product().currency(), NamedTextColor.RED),
                            Component.text("Compra: " + bid + " " + entry.product().currency(), NamedTextColor.GREEN),
                            Component.text("Último: " + (entry.lastPrice() == null ? "-" : entry.lastPrice()), NamedTextColor.GRAY),
                            Component.text("Clic para abrir el mercado", NamedTextColor.YELLOW))).build();
        }
        @Override protected void onSelect(Info entry, MenuItem.MenuClick click) {
            openProduct(viewer, all, entry);
        }
        @Override protected Supplier<Menu> parent() { return () -> null; }
        @Override protected boolean searchable() { return true; }
        @Override protected String searchText(Info entry) {
            return entry.product().name() + " " + entry.product().id() + " " + entry.product().category();
        }
        @Override protected void extraButtons() {
            set(51, ItemBuilder.of(Material.BOOK).name(Component.text("Mis órdenes", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Ver y cancelar tus órdenes abiertas.", NamedTextColor.GRAY)))
                    .build(), click -> myOrders(viewer));
            if (viewer.hasPermission("sourcecore.economy.bazaar.admin")) {
                set(49, ItemBuilder.of(Material.BARREL).name(Component.text("Añadir producto", NamedTextColor.GREEN))
                        .lore(List.of(Component.text("Registrar un material en el catálogo.", NamedTextColor.GRAY)))
                        .build(), click -> plugin.menus().input().prompt(viewer,
                            "Material de Minecraft (por ejemplo DIAMOND)", raw -> {
                                Material material = Material.matchMaterial(raw.trim());
                                if (material == null || !material.isItem() || material.isAir()) {
                                    viewer.sendMessage(Component.text("Material inválido.", NamedTextColor.RED));
                                    openBrowser(viewer);
                                    return;
                                }
                                plugin.menus().input().prompt(viewer, "Nombre visible del producto", title -> {
                                    service.addProduct(material.name(), title, "misc",
                                            plugin.api().economy().defaultCurrency()).whenComplete((ignored, failure) ->
                                            plugin.runSync(() -> {
                                                if (!viewer.isOnline()) return;
                                                if (failure != null) viewer.sendMessage(Component.text(
                                                        "No se pudo añadir el producto: " + failure.getMessage(), NamedTextColor.RED));
                                                else viewer.sendMessage(Component.text("Producto añadido al Bazaar.", NamedTextColor.GREEN));
                                                openBrowser(viewer);
                                            }));
                                }, () -> openBrowser(viewer));
                            }, () -> openBrowser(viewer)));
            }
        }
    }

    private final class BazaarDetail extends Menu {
        private final List<Info> all;
        private final Product product;
        private final Book book;

        BazaarDetail(Player player, List<Info> all, Product product, Book book) {
            super(plugin, player, 6);
            this.all = all;
            this.product = product;
            this.book = book;
        }

        @Override protected Component title() {
            return Component.text("Bazaar · " + product.name(), NamedTextColor.GOLD);
        }

        @Override protected void build() {
            Material material = Material.matchMaterial(product.material());
            if (material == null) material = Material.BARRIER;
            set(13, ItemBuilder.of(material).name(Component.text(product.name(), NamedTextColor.GOLD))
                    .lore(List.of(Component.text("Moneda: " + product.currency(), NamedTextColor.GRAY),
                            Component.text("Último: " + (book.lastPrice() == null ? "-" : book.lastPrice()), NamedTextColor.GRAY)))
                    .build());
            set(10, ItemBuilder.of(Material.GOLD_INGOT).name(Component.text("Crear orden de compra", NamedTextColor.GREEN))
                    .lore(List.of(Component.text("Reserva el importe en escrow.", NamedTextColor.GRAY)))
                    .build(), click -> promptOrder("BUY"));
            set(12, ItemBuilder.of(Material.HOPPER).name(Component.text("Crear orden de venta", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Los objetos quedan reservados.", NamedTextColor.GRAY)))
                    .build(), click -> promptOrder("SELL"));
            set(14, ItemBuilder.of(Material.RED_STAINED_GLASS_PANE).name(Component.text("Ofertas de venta", NamedTextColor.RED))
                    .lore(levelLore(book.asks())).build());
            set(15, ItemBuilder.of(Material.LIME_STAINED_GLASS_PANE).name(Component.text("Órdenes de compra", NamedTextColor.GREEN))
                    .lore(levelLore(book.bids())).build());
            set(16, ItemBuilder.of(Material.WRITABLE_BOOK).name(Component.text("Órdenes abiertas", NamedTextColor.AQUA))
                    .lore(List.of(Component.text("Revisar y cancelar.", NamedTextColor.GRAY)))
                    .build(), click -> myOrders(viewer));
            set(19, ItemBuilder.of(Material.GOLD_INGOT).name(Component.text("Comprar al instante", NamedTextColor.GREEN))
                    .lore(List.of(Component.text("Ejecuta contra los vendedores disponibles.", NamedTextColor.GRAY)))
                    .build(), click -> promptMarket("BUY"));
            set(25, ItemBuilder.of(Material.HOPPER).name(Component.text("Vender al instante", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Ejecuta contra las órdenes de compra.", NamedTextColor.GRAY)))
                    .build(), click -> promptMarket("SELL"));
            if (viewer.hasPermission("sourcecore.economy.bazaar.admin")) {
                set(43, ItemBuilder.of(Material.BARRIER).name(Component.text("Retirar del catálogo", NamedTextColor.RED))
                        .lore(List.of(Component.text("Desactiva el producto si no tiene órdenes abiertas.", NamedTextColor.GRAY)))
                        .build(), click -> plugin.menus().input().prompt(viewer,
                            "Escribe RETIRAR para confirmar la desactivación del producto", answer -> {
                                if (!"RETIRAR".equalsIgnoreCase(answer.trim())) {
                                    viewer.sendMessage(Component.text("Acción cancelada.", NamedTextColor.YELLOW));
                                    return;
                                }
                                service.removeProduct(product.id()).whenComplete((removed, failure) ->
                                        plugin.runSync(() -> {
                                            if (!viewer.isOnline()) return;
                                            if (failure != null) viewer.sendMessage(Component.text(
                                                    "No se pudo retirar: " + failure.getMessage(), NamedTextColor.RED));
                                            else viewer.sendMessage(Component.text(Boolean.TRUE.equals(removed)
                                                    ? "Producto desactivado." : "Producto no encontrado.", NamedTextColor.GREEN));
                                            openBrowser(viewer);
                                        }));
                            }, () -> openBrowser(viewer)));
            }
            backButton(45, () -> new BazaarBrowser(viewer, all));
            closeButton(53);
        }

        private List<Component> levelLore(List<BazaarService.Level> levels) {
            java.util.ArrayList<Component> lore = new java.util.ArrayList<>();
            if (levels.isEmpty()) lore.add(Component.text("No hay órdenes.", NamedTextColor.GRAY));
            for (BazaarService.Level level : levels) lore.add(Component.text(
                    level.quantity() + " × " + level.price(), NamedTextColor.GRAY));
            return lore;
        }

        private void promptMarket(String side) {
            plugin.menus().input().prompt(viewer, "Cantidad para " + ("BUY".equals(side) ? "comprar" : "vender")
                    + " " + product.name(), raw -> {
                int quantity;
                try { quantity = Integer.parseInt(raw.trim()); }
                catch (NumberFormatException invalid) { quantity = -1; }
                if (quantity <= 0 || quantity > 1_000_000) {
                    viewer.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    return;
                }
                service.placeMarket(viewer, product.id(), side, quantity).whenComplete((result, failure) ->
                        plugin.runSync(() -> {
                            if (!viewer.isOnline()) return;
                            if (failure != null) {
                                Throwable cause = failure;
                                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                                viewer.sendMessage(Component.text("No se pudo ejecutar la orden: " + cause.getMessage(), NamedTextColor.RED));
                            } else {
                                viewer.sendMessage(Component.text("Orden inmediata: " + result.filled()
                                        + " unidades ejecutadas por " + result.total()
                                        + (result.remaining() > 0 ? " · " + result.remaining() + " devueltas." : "."),
                                        NamedTextColor.GREEN));
                            }
                            service.book(product.id()).whenComplete((updated, error) -> plugin.runSync(() -> {
                                if (viewer.isOnline() && error == null)
                                    new BazaarDetail(viewer, all, product, updated).open();
                            }));
                        }));
            }, () -> openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice())));
        }

        private void promptOrder(String side) {
            plugin.menus().input().prompt(viewer, "Cantidad de " + product.name(), raw -> {
                int quantity;
                try { quantity = Integer.parseInt(raw.trim()); } catch (NumberFormatException ex) { quantity = -1; }
                if (quantity <= 0 || quantity > 1_000_000) {
                    viewer.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                    openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice()));
                    return;
                }
                plugin.menus().input().prompt(viewer, "Precio por unidad (" + product.currency() + ")", priceRaw -> {
                    BigDecimal price;
                    try { price = new BigDecimal(priceRaw.trim()); } catch (NumberFormatException ex) { price = null; }
                    if (price == null || price.signum() <= 0) {
                        viewer.sendMessage(Component.text("Precio inválido.", NamedTextColor.RED));
                        openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice()));
                        return;
                    }
                    service.place(viewer, product.id(), side, quantity, price).whenComplete((result, failure) ->
                            plugin.runSync(() -> {
                                if (!viewer.isOnline()) return;
                                if (failure != null) {
                                    Throwable cause = failure;
                                    while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                                    viewer.sendMessage(Component.text("No se pudo crear la orden: " + cause.getMessage(), NamedTextColor.RED));
                                } else {
                                    viewer.sendMessage(Component.text("Orden #" + result.orderId()
                                            + " · ejecutadas " + result.filled() + "/" + quantity
                                            + " · abiertas " + result.remaining() + " · total " + result.total(),
                                            NamedTextColor.GREEN));
                                }
                                openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice()));
                            }));
                }, () -> openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice())));
            }, () -> openProduct(viewer, all, new Info(product, null, 0, null, 0, book.lastPrice())));
        }
    }

    private void myOrders(Player player) {
        service.myOrders(player.getUniqueId()).whenComplete((orders, failure) -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                player.sendMessage(Component.text("No se pudieron cargar tus órdenes.", NamedTextColor.RED));
                return;
            }
            player.sendMessage(Component.text("Tus órdenes abiertas:", NamedTextColor.GOLD));
            if (orders.isEmpty()) player.sendMessage(Component.text("No tienes órdenes abiertas.", NamedTextColor.GRAY));
            for (Order order : orders) player.sendMessage(Component.text("#" + order.id() + " · "
                    + order.side() + " " + order.product() + " · " + order.remaining()
                    + " · " + order.price() + " · cancelar: /bazaar cancel " + order.id(), NamedTextColor.YELLOW));
        }));
    }

    private final class BazaarCommand extends SimpleCommand {
        BazaarCommand() { super(plugin, "bazaar", "sourcecore.economy.bazaar.use", "bz"); }
        @Override protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args[0].equalsIgnoreCase("gui")) {
                Player player = requirePlayer(sender);
                if (player != null) openBrowser(player);
                return;
            }
            if (args[0].equalsIgnoreCase("cancel") && args.length == 2) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                long id;
                try { id = Long.parseLong(args[1]); } catch (NumberFormatException ex) { id = -1; }
                if (id <= 0) { usage(sender); return; }
                service.cancel(player, id, player.hasPermission("sourcecore.economy.bazaar.admin"))
                        .whenComplete((cancelled, failure) -> plugin.runSync(() -> {
                            if (failure != null) player.sendMessage(Component.text("No se pudo cancelar: " + failure.getMessage(), NamedTextColor.RED));
                            else player.sendMessage(Component.text(Boolean.TRUE.equals(cancelled)
                                    ? "Orden cancelada y activos devueltos." : "La orden ya no está abierta.",
                                    Boolean.TRUE.equals(cancelled) ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("orders") && args.length == 1) {
                Player player = requirePlayer(sender);
                if (player != null) myOrders(player);
                return;
            }
            if (args[0].equalsIgnoreCase("product") && args.length >= 3) {
                if (!sender.hasPermission("sourcecore.economy.bazaar.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso para administrar el Bazaar.", NamedTextColor.RED));
                    return;
                }
                if (args[1].equalsIgnoreCase("remove") && args.length == 3) {
                    service.removeProduct(args[2]).whenComplete((removed, failure) -> plugin.runSync(() -> {
                        if (failure != null) sender.sendMessage(Component.text(
                                "No se pudo retirar el producto: " + failure.getMessage(), NamedTextColor.RED));
                        else sender.sendMessage(Component.text(Boolean.TRUE.equals(removed)
                                ? "Producto desactivado." : "Producto no encontrado.", NamedTextColor.YELLOW));
                    }));
                    return;
                }
                if (args[1].equalsIgnoreCase("add") && args.length >= 3) {
                    Material material = Material.matchMaterial(args[2]);
                    if (material == null || !material.isItem() || material.isAir()) {
                        sender.sendMessage(Component.text("Material inválido.", NamedTextColor.RED));
                        return;
                    }
                    String name = args.length > 3
                            ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length))
                            : material.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
                    service.addProduct(material.name(), name, "misc",
                            plugin.api().economy().defaultCurrency()).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (failure != null) sender.sendMessage(Component.text(
                                "No se pudo guardar el producto: " + failure.getMessage(), NamedTextColor.RED));
                        else sender.sendMessage(Component.text("Producto añadido al Bazaar.", NamedTextColor.GREEN));
                    }));
                    return;
                }
                usage(sender);
                return;
            }
            usage(sender);
        }
    }
}
