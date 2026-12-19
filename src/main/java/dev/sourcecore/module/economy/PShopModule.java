package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.PShopService;
import dev.sourcecore.economy.PShopService.Listing;
import dev.sourcecore.economy.PShopService.PurchaseResult;
import dev.sourcecore.economy.PShopService.Shop;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.UUID;

/** Read/import-compatible player shops with safe transactional stock purchases. */
public final class PShopModule implements Module {
    private final SourceCorePlugin plugin;
    private PShopService service;
    private PShopListingListener listingListener;
    private ServiceRegistry.RegistrationHandle registration;

    public PShopModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "player-shops"; }
    @Override public java.util.Set<String> dependencies() { return java.util.Set.of("economy"); }

    @Override
    public void enable() {
        service = new PShopService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(PShopService.class, service, id());
        listingListener = new PShopListingListener(service);
        Bukkit.getPluginManager().registerEvents(listingListener, plugin);
        for (Player online : Bukkit.getOnlinePlayers()) service.recoverPlayer(online);
        plugin.commands().register(id(), new PShopCommand());
    }

    @Override
    public void disable() {
        if (registration != null) {
            registration.close();
            registration = null;
        }
        plugin.commands().unregisterAll(id());
        if (listingListener != null) {
            listingListener.unregister();
            listingListener = null;
        }
        service = null;
    }

    private void openShops(Player player) {
        service.shops().whenComplete((shops, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else if (shops.isEmpty()) player.sendMessage(Component.text("No hay tiendas de jugadores abiertas.", NamedTextColor.YELLOW));
            else new ShopsMenu(player, shops).open();
        }));
    }

    private void openShop(Player player, int shopId) {
        service.listings(shopId).whenComplete((listings, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else if (listings.isEmpty()) player.sendMessage(Component.text("Esta tienda no tiene stock disponible.", NamedTextColor.YELLOW));
            else new ShopItemsMenu(player, shopId, listings).open();
        }));
    }

    private void promptBuy(Player player, Listing listing) {
        if (listing.owner().equals(player.getUniqueId().toString())) {
            player.sendMessage(Component.text("No puedes comprar tus propios productos.", NamedTextColor.RED));
            return;
        }
        plugin.menus().input().prompt(player, "Cantidad a comprar (1-64)", raw -> {
            int quantity;
            try {
                quantity = Integer.parseInt(raw);
                if (quantity < 1 || quantity > 64) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                openShop(player, listing.shopId());
                return;
            }
            buy(player, listing, quantity, "pshop-buy:" + UUID.randomUUID());
        }, () -> openShop(player, listing.shopId()));
    }

    private void buy(Player player, Listing listing, int quantity, String operationId) {
        if (listing.owner().equals(player.getUniqueId().toString())) {
            player.sendMessage(Component.text("No puedes comprar tus propios productos.", NamedTextColor.RED));
            return;
        }
        final String serializedItem;
        try {
            serializedItem = service.prepareItemData(listing);
        } catch (RuntimeException invalidItem) {
            error(player, invalidItem);
            return;
        }
        service.buyPrepared(player.getUniqueId(), listing, quantity, serializedItem, operationId)
                .whenComplete((result, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else showPurchase(player, result, operationId);
                    openShop(player, listing.shopId());
                }));
    }

    private void showPurchase(Player player, PurchaseResult result, String operationId) {
        if (result.result() == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
            player.sendMessage(Component.text("Saldo insuficiente. Total: "
                    + plugin.api().economy().format(result.currency(), result.total()), NamedTextColor.RED));
            return;
        }
        player.sendMessage(Component.text("Compra procesada: " + result.quantity() + "x " + result.itemName()
                + " en " + result.shopName() + " | Total: "
                + plugin.api().economy().format(result.currency(), result.total())
                + " | ID: " + operationId + ". Recibirás los objetos en el buzón.", NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                "pshop.purchase", Integer.toString(result.quantity()), "SUCCESS",
                result.itemName() + " | " + result.total() + " " + result.currency() + " | " + operationId);
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
        String message = cause.getMessage();
        plugin.getLogger().warning("Player-shop operation failed: "
                + (message == null ? cause.getClass().getSimpleName() : message));
        sender.sendMessage(Component.text("No se pudo completar la operación: "
                + (message == null ? "error interno" : message), NamedTextColor.RED));
    }

    private final class PShopCommand extends SimpleCommand {
        private PShopCommand() {
            super(plugin, "pshop", "sourcecore.economy.pshop.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Las tiendas de jugadores se utilizan dentro del juego.", NamedTextColor.YELLOW));
                return;
            }
            if (args.length == 0) {
                openShops(player);
                return;
            }
            if (args[0].equalsIgnoreCase("edit") && args.length >= 3) {
                if (!sender.hasPermission("sourcecore.economy.pshop.manage")) {
                    player.sendMessage(Component.text("No tienes permiso para administrar tu tienda.", NamedTextColor.RED));
                    return;
                }
                String name = args[1];
                String description = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                service.updateOwnerShop(player.getUniqueId(), name, description, null)
                        .whenComplete((updated, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(player, failure);
                            else if (Boolean.TRUE.equals(updated)) {
                                player.sendMessage(Component.text("Nombre y descripción de tu tienda actualizados.", NamedTextColor.GREEN));
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "pshop.shop.edit", name, "SUCCESS", description);
                            } else player.sendMessage(Component.text("No tienes una tienda que editar.", NamedTextColor.YELLOW));
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("open") && args.length == 1) {
                if (!sender.hasPermission("sourcecore.economy.pshop.manage")) {
                    player.sendMessage(Component.text("No tienes permiso para administrar tu tienda.", NamedTextColor.RED));
                    return;
                }
                service.updateOwnerShop(player.getUniqueId(), null, null, true)
                        .whenComplete((updated, failure) -> plugin.runSync(() -> {
                            if (failure != null) error(player, failure);
                            else if (Boolean.TRUE.equals(updated)) {
                                player.sendMessage(Component.text("Tu tienda está abierta.", NamedTextColor.GREEN));
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "pshop.shop.open", "own-shop", "SUCCESS", "opened");
                            } else player.sendMessage(Component.text("Primero crea una publicación con /pshop list <precio>.", NamedTextColor.YELLOW));
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("close") && args.length == 1) {
                if (service.isInventoryLocked(player.getUniqueId())) {
                    player.sendMessage(Component.text("Espera a que termine la operación de inventario.", NamedTextColor.RED));
                    return;
                }
                if (!sender.hasPermission("sourcecore.economy.pshop.manage")) {
                    player.sendMessage(Component.text("No tienes permiso para administrar tu tienda.", NamedTextColor.RED));
                    return;
                }
                service.closeOwnerShop(player.getUniqueId()).whenComplete((closed, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                "pshop.shop.close", "own-shop", "FAILURE", failure.getClass().getSimpleName());
                        error(player, failure);
                    } else {
                        if (closed && plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                "pshop.shop.close", "own-shop", "SUCCESS", "closed");
                        player.sendMessage(Component.text(closed ? "Tu tienda fue cerrada." : "No tienes una tienda abierta.",
                                closed ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                    }
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("list") && (args.length == 2 || args.length == 3)) {
                if (!sender.hasPermission("sourcecore.economy.pshop.manage")) {
                    player.sendMessage(Component.text("No tienes permiso para crear publicaciones.", NamedTextColor.RED));
                    return;
                }
                BigDecimal price;
                try { price = new BigDecimal(args[1]); }
                catch (NumberFormatException invalid) {
                    player.sendMessage(Component.text("Precio inválido.", NamedTextColor.RED));
                    return;
                }
                String currency = args.length == 3 ? args[2].toLowerCase(java.util.Locale.ROOT)
                        : plugin.api().economy().defaultCurrency();
                service.createListing(player, price, currency).whenComplete((listingId, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else {
                        player.sendMessage(Component.text("Publicación creada #" + listingId
                                + ". El stack completo de tu mano fue transferido a la tienda.", NamedTextColor.GREEN));
                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                "pshop.listing.create", Integer.toString(listingId), "SUCCESS",
                                price + " " + currency);
                    }
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("buy") && (args.length == 3 || args.length == 4)) {
                int listingId, quantity;
                try {
                    listingId = Integer.parseInt(args[1]);
                    quantity = Integer.parseInt(args[2]);
                } catch (NumberFormatException invalid) {
                    player.sendMessage(Component.text("ID o cantidad inválidos.", NamedTextColor.RED));
                    return;
                }
                String operationId = args.length == 4 ? args[3] : "pshop-buy:" + UUID.randomUUID();
                service.listing(listingId).whenComplete((listing, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else buy(player, listing, quantity, operationId);
                }));
                return;
            }
            try {
                openShop(player, Integer.parseInt(args[0]));
            } catch (NumberFormatException invalid) {
                openShops(player);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("buy", "list", "close", "open", "edit"));
            return List.of();
        }
    }

    private final class ShopsMenu extends Menu {
        private final List<Shop> shops;

        private ShopsMenu(Player viewer, List<Shop> shops) {
            super(plugin, viewer, 6);
            this.shops = shops;
        }

        @Override protected Component title() { return Component.text("Tiendas de jugadores", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Shop shop : shops) {
                if (slot > 43) break;
                Material icon = shop.icon() == null ? null : Material.matchMaterial(shop.icon());
                if (icon == null || !icon.isItem() || icon.isAir()) icon = Material.CHEST;
                set(slot++, ItemBuilder.of(icon)
                        .name(Component.text(shop.name() == null ? "Tienda" : shop.name(), NamedTextColor.YELLOW))
                        .lore(List.of(
                                Component.text("Propietario: " + (shop.ownerName() == null ? "Desconocido" : shop.ownerName()), NamedTextColor.GRAY),
                                Component.text(shop.description() == null ? "" : shop.description(), NamedTextColor.DARK_GRAY),
                                Component.text("Moneda: " + shop.currency(), NamedTextColor.GOLD),
                                Component.text("Clic para abrir", NamedTextColor.GREEN)))
                        .build(), click -> openShop(viewer, shop.id()));
            }
            closeButton(49);
            fillEmpty();
        }
    }

    private final class ShopItemsMenu extends Menu {
        private final int shopId;
        private final List<Listing> listings;

        private ShopItemsMenu(Player viewer, int shopId, List<Listing> listings) {
            super(plugin, viewer, 6);
            this.shopId = shopId;
            this.listings = listings;
        }

        @Override protected Component title() { return Component.text("Catálogo de tienda", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Listing listing : listings) {
                if (slot > 43) break;
                Material material = listing.material() == null ? null : Material.matchMaterial(listing.material());
                if (material == null || !material.isItem() || material.isAir()) material = Material.BARRIER;
                boolean currencyValid = listing.currency() != null
                        && plugin.api().economy().currency(listing.currency()).isPresent();
                String priceText = currencyValid ? plugin.api().economy().format(listing.currency(), listing.price())
                        : listing.price().toPlainString() + " " + (listing.currency() == null ? "?" : listing.currency());
                set(slot++, ItemBuilder.of(material)
                        .name(Component.text(listing.itemName() == null ? "Producto" : listing.itemName(), NamedTextColor.YELLOW))
                        .lore(List.of(
                                Component.text("Precio: " + priceText, NamedTextColor.GOLD),
                                Component.text("Stock: " + listing.stock(), NamedTextColor.GRAY),
                                Component.text("Vendidos: " + listing.sold(), NamedTextColor.GRAY),
                                Component.text("Propietario: " + (listing.ownerName() == null ? "Desconocido" : listing.ownerName()), NamedTextColor.DARK_GRAY),
                                Component.text("Clic para comprar", NamedTextColor.GREEN)))
                        .build(), click -> promptBuy(viewer, listing));
            }
            set(45, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openShops(viewer));
            closeButton(53);
            fillEmpty();
        }
    }
}
