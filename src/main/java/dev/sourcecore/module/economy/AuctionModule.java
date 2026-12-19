package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.economy.AuctionService;
import dev.sourcecore.economy.AuctionBidCoordinator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * Legacy Auction House runtime with read-side browsing and crash-aware escrow-backed bidding.
 * Listing creation, buy-now, cancellation and expiry settlement remain disabled until their
 * item-removal and mailbox-delivery workflows have equivalent durable recovery guarantees.
 */
public final class AuctionModule implements Module {
    private final SourceCorePlugin plugin;
    private AuctionService service;
    private ServiceRegistry.RegistrationHandle registration;
    private AuctionBidCoordinator bids;

    public AuctionModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "auction-house"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new AuctionService(plugin);
        registration = plugin.services().register(AuctionService.class, service, id());
        bids = new AuctionBidCoordinator(plugin);
        bids.recover().whenComplete((count, failure) -> {
            if (failure != null) plugin.getLogger().severe("No se pudieron recuperar todas las pujas pendientes: " + failure.getMessage());
            else if (count != null && count > 0) plugin.getLogger().info("Operaciones de puja recuperadas: " + count);
        });
        plugin.commands().register(id(), new AuctionCommand(plugin, service, bids));
    }

    @Override
    public void reload() {
        if (bids != null) bids.reloadSettings();
    }

    @Override
    public void disable() {
        if (registration != null) { registration.close(); registration = null; }
        service = null;
        bids = null;
    }

    private static final class AuctionCommand extends SimpleCommand {
        private final AuctionService auctions;
        private final AuctionBidCoordinator bids;

        AuctionCommand(SourceCorePlugin plugin, AuctionService auctions, AuctionBidCoordinator bids) {
            super(plugin, "ah", "sourcecore.economy.auction.use", "auctionhouse");
            this.auctions = auctions;
            this.bids = bids;
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length >= 1 && args[0].equalsIgnoreCase("gui")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                String category = args.length > 1 ? args[1] : null;
                String sort = args.length > 2 ? args[2] : "ending";
                if (args.length > 3) {
                    sender.sendMessage(Component.text("Uso: /ah gui [categoría] [ending|newest|price_asc|price_desc]"));
                    return;
                }
                auctions.browse(category, sort, 50).whenComplete((list, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline()) return;
                    if (failure != null) sender.sendMessage(Component.text("No se pudo cargar el catálogo de subastas."));
                    else new AuctionMenu(plugin, player, list).open();
                }));
                return;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                String category = args.length > 1 ? args[1] : null;
                auctions.browse(category, "ending", 10).whenComplete((list, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) {
                                plugin.getLogger().warning("No se pudieron consultar las subastas: " + failure.getMessage());
                                sender.sendMessage(Component.text("No se pudo consultar la casa de subastas."));
                                return;
                            }
                            sender.sendMessage(Component.text("Casa de subastas (" + list.size() + ")"));
                            if (list.isEmpty()) {
                                sender.sendMessage(Component.text("No hay publicaciones activas."));
                                return;
                            }
                            for (AuctionService.Listing item : list) {
                                BigDecimal shown = item.currentBid() == null ? item.startPrice() : item.currentBid();
                                sender.sendMessage(Component.text("#" + item.id() + " " + item.amount()
                                        + "x " + item.itemName() + " — " + shown
                                        + " " + item.currency() + " (" + item.type() + ")"));
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("view") && args.length == 2) {
                long id = parseListingId(args[1]);
                if (id <= 0L) { sender.sendMessage(Component.text("ID inválido.")); return; }
                auctions.find(id).whenComplete((item, failure) -> plugin.runSync(() -> {
                    if (failure != null || item == null) {
                        sender.sendMessage(Component.text("No se encontró esa publicación."));
                        return;
                    }
                    sender.sendMessage(Component.text("Subasta #" + item.id() + " " + item.itemName()));
                    sender.sendMessage(Component.text("Vendedor: " + item.sellerName()));
                    sender.sendMessage(Component.text("Cantidad: " + item.amount() + " | Categoría: " + item.category()));
                    sender.sendMessage(Component.text("Tipo: " + item.type() + " | Estado: " + item.state()));
                    sender.sendMessage(Component.text("Precio inicial: " + item.startPrice() + " " + item.currency()));
                    if (item.currentBid() != null)
                        sender.sendMessage(Component.text("Puja actual: " + item.currentBid() + " " + item.currency()));
                    if (item.buyNow() != null)
                        sender.sendMessage(Component.text("Compra directa: " + item.buyNow() + " " + item.currency()));
                    sender.sendMessage(Component.text("Pujas: " + item.bidCount()));
                    sender.sendMessage(Component.text("/ah favorite " + item.id() + " — guardar/quitar favorito"));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("bid") && args.length == 3) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                long id;
                BigDecimal amount;
                try {
                    id = Long.parseLong(args[1]);
                    amount = new BigDecimal(args[2]);
                } catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("ID o cantidad inválidos."));
                    return;
                }
                if (id <= 0 || amount.signum() <= 0) {
                    sender.sendMessage(Component.text("ID o cantidad inválidos."));
                    return;
                }
                bids.bid(player.getUniqueId(), player.getName(), id, amount).whenComplete((applied, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) {
                                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "auction.bid", Long.toString(id), "FAILURE", cause.getMessage());
                                sender.sendMessage(Component.text("No se pudo realizar la puja: " + cause.getMessage()));
                            } else if (Boolean.TRUE.equals(applied)) {
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "auction.bid", Long.toString(id), "SUCCESS", "amount=" + amount.toPlainString());
                                sender.sendMessage(Component.text("Puja registrada correctamente."));
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("favorite") && args.length == 2) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int id = parseInt(args[1]);
                if (id <= 0) { sender.sendMessage(Component.text("ID inválido.")); return; }
                auctions.toggleFavorite(player.getUniqueId(), id).whenComplete((added, failure) ->
                        plugin.runSync(() -> {
                            if (failure == null && plugin.audit() != null) plugin.audit().record(player.getUniqueId(),
                                    player.getName(), "auction.favorite", Long.toString(id), "SUCCESS",
                                    added ? "added" : "removed");
                            sender.sendMessage(Component.text(failure == null
                                    ? (added ? "Subasta añadida a favoritos." : "Subasta quitada de favoritos.")
                                    : "No se pudo actualizar el favorito."));
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("review") && args.length == 1) {
                if (!sender.hasPermission("sourcecore.economy.auction.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso para revisar operaciones de subasta.", NamedTextColor.RED));
                    return;
                }
                bids.manualReview(50).whenComplete((operations, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo consultar la cola de revisión.", org.bukkit.ChatColor.RED));
                        return;
                    }
                    sender.sendMessage(Component.text("Operaciones de subasta en revisión manual (" + operations.size() + "):"));
                    for (var operation : operations) {
                        sender.sendMessage(Component.text(operation.operationId() + " | subasta #" + operation.auctionId()
                                + " | actor " + operation.actor() + " | " + operation.amount() + " "
                                + operation.currency() + " | escrow " + operation.escrowId()
                                + " | previous " + operation.previousEscrowId() + " | " + operation.state()
                                + (operation.lastError() == null ? "" : " | " + operation.lastError())));
                    }
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("favorites")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                if (args.length == 2 && args[1].equalsIgnoreCase("gui")) {
                    auctions.favorites(player.getUniqueId(), 50).whenComplete((list, failure) -> plugin.runSync(() -> {
                        if (!player.isOnline()) return;
                        if (failure != null) sender.sendMessage(Component.text("No se pudieron consultar tus favoritos."));
                        else new AuctionMenu(plugin, player, list).open();
                    }));
                    return;
                }
                if (args.length != 1) {
                    sender.sendMessage(Component.text("Uso: /ah favorites [gui]"));
                    return;
                }
                auctions.favorites(player.getUniqueId(), 20).whenComplete((list, failure) ->
                        plugin.runSync(() -> {
                            if (!player.isOnline()) return;
                            if (failure != null) {
                                sender.sendMessage(Component.text("No se pudieron consultar tus favoritos."));
                                return;
                            }
                            sender.sendMessage(Component.text("Tus subastas favoritas (" + list.size() + ")"));
                            for (AuctionService.Listing item : list) {
                                BigDecimal shown = item.currentBid() == null ? item.startPrice() : item.currentBid();
                                sender.sendMessage(Component.text("#" + item.id() + " " + item.amount()
                                        + "x " + item.itemName() + " — " + shown
                                        + " " + item.currency()));
                            }
                        }));
                return;
            }
            sender.sendMessage(Component.text("Uso: /ah [list [categoría]|gui [categoría] [sort]|view <id>|bid <id> <cantidad>|favorite <id>|favorites [gui]|review]"));
        }

        private static final class AuctionMenu extends PagedMenu<AuctionService.Listing> {
            private final List<AuctionService.Listing> entries;

            private AuctionMenu(SourceCorePlugin plugin, Player viewer, List<AuctionService.Listing> entries) {
                super(plugin, viewer);
                this.entries = List.copyOf(entries);
            }

            @Override protected Component title() {
                return Component.text("SourceCore - Subastas");
            }

            @Override protected List<AuctionService.Listing> entries() { return entries; }
            @Override protected boolean searchable() { return true; }
            @Override protected String searchText(AuctionService.Listing item) {
                return item.itemName() + " " + item.material() + " " + item.sellerName() + " " + item.category();
            }

            @Override protected ItemStack icon(AuctionService.Listing item) {
                Material material = item.material() == null ? null : Material.matchMaterial(item.material());
                if (material == null || !material.isItem() || material.isAir()) material = Material.CHEST;
                BigDecimal shown = item.currentBid() == null ? item.startPrice() : item.currentBid();
                return ItemBuilder.of(material)
                        .name(Component.text("#" + item.id() + " " + item.itemName()))
                        .amount(Math.max(1, Math.min(64, item.amount())))
                        .lore(List.of(
                                Component.text("Vendedor: " + item.sellerName()),
                                Component.text("Cantidad: " + item.amount()),
                                Component.text("Precio: " + shown + " " + item.currency()),
                                Component.text("Pujas: " + item.bidCount()),
                                Component.text("Categoría: " + item.category()),
                                Component.text("Clic izquierdo: ver detalles"),
                                Component.text("Clic derecho: favorito")))
                        .build();
            }

            @Override protected void onSelect(AuctionService.Listing item, MenuItem.MenuClick click) {
                if (click.isLeft()) {
                    viewer.closeInventory();
                    viewer.performCommand("ah view " + item.id());
                } else if (click.isRight()) {
                    viewer.performCommand("ah favorite " + item.id());
                }
            }

            @Override protected java.util.function.Supplier<Menu> parent() { return () -> null; }
        }

        private long parseListingId(String value) {
            try {
                long parsed = Long.parseLong(value);
                return parsed > 0 ? parsed : -1L;
            } catch (NumberFormatException ignored) {
                return -1L;
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("list", "gui", "view", "bid", "favorite", "favorites", "review"));
            if (args.length == 2 && args[0].equalsIgnoreCase("favorites")) return filter(args[1], List.of("gui"));
            if (args.length == 2 && (args[0].equalsIgnoreCase("list") || args[0].equalsIgnoreCase("gui")))
                return filter(args[1], List.of("all", "blocks", "weapons", "armor", "tools", "food", "misc"));
            if (args.length == 3 && args[0].equalsIgnoreCase("gui"))
                return filter(args[2], List.of("ending", "newest", "price_asc", "price_desc"));
            return List.of();
        }
    }
}
