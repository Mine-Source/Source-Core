package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.economy.AuctionService;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * Initial safe migration slice of the legacy Auction House: browse imported listings,
 * inspect a listing and manage favorites. Financial/item mutations remain disabled
 * until the escrow and mailbox saga recovery implementation is complete.
 */
public final class AuctionModule implements Module {
    private final SourceCorePlugin plugin;
    private AuctionService service;

    public AuctionModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "auction-house"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new AuctionService(plugin);
        plugin.commands().register(id(), new AuctionCommand(plugin, service));
    }

    @Override
    public void disable() {
        service = null;
    }

    private static final class AuctionCommand extends SimpleCommand {
        private final AuctionService auctions;

        AuctionCommand(SourceCorePlugin plugin, AuctionService auctions) {
            super(plugin, "ah", "sourcecore.economy.auction.use", "auctionhouse");
            this.auctions = auctions;
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                String category = args.length > 1 ? args[1] : null;
                auctions.browse(category, "ending", 10).whenComplete((list, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) {
                                plugin.getLogger().warning("No se pudieron consultar las subastas: " + failure.getMessage());
                                sender.sendMessage(Component.text("No se pudo consultar la casa de subastas."));
                                return;
                            }
                            sender.sendMessage(Component.text("§dCasa de subastas §7(" + list.size() + ")"));
                            if (list.isEmpty()) {
                                sender.sendMessage(Component.text("§7No hay publicaciones activas."));
                                return;
                            }
                            for (AuctionService.Listing item : list) {
                                BigDecimal shown = item.currentBid() == null ? item.startPrice() : item.currentBid();
                                sender.sendMessage(Component.text("§f#" + item.id() + " §e" + item.amount()
                                        + "x " + item.itemName() + " §7— §a" + shown
                                        + " " + item.currency() + " §8(" + item.type() + ")"));
                            }
                        }));
                return;
            }
            if (args[0].equalsIgnoreCase("view") && args.length == 2) {
                int id = parseInt(args[1]);
                if (id <= 0) { sender.sendMessage(Component.text("§cID inválido.")); return; }
                auctions.find(id).whenComplete((item, failure) -> plugin.runSync(() -> {
                    if (failure != null || item == null) {
                        sender.sendMessage(Component.text("§cNo se encontró esa publicación."));
                        return;
                    }
                    sender.sendMessage(Component.text("§dSubasta #" + item.id() + " §f" + item.itemName()));
                    sender.sendMessage(Component.text("§7Vendedor: §f" + item.sellerName()));
                    sender.sendMessage(Component.text("§7Cantidad: §f" + item.amount() + " §7| Categoría: §f" + item.category()));
                    sender.sendMessage(Component.text("§7Tipo: §f" + item.type() + " §7| Estado: §f" + item.state()));
                    sender.sendMessage(Component.text("§7Precio inicial: §a" + item.startPrice() + " " + item.currency()));
                    if (item.currentBid() != null)
                        sender.sendMessage(Component.text("§7Puja actual: §a" + item.currentBid() + " " + item.currency()));
                    if (item.buyNow() != null)
                        sender.sendMessage(Component.text("§7Compra directa: §a" + item.buyNow() + " " + item.currency()));
                    sender.sendMessage(Component.text("§7Pujas: §f" + item.bidCount()));
                    sender.sendMessage(Component.text("§e/ah favorite " + item.id() + " §7— guardar/quitar favorito"));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("favorite") && args.length == 2) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                int id = parseInt(args[1]);
                if (id <= 0) { sender.sendMessage(Component.text("§cID inválido.")); return; }
                auctions.toggleFavorite(player.getUniqueId(), id).whenComplete((added, failure) ->
                        plugin.runSync(() -> sender.sendMessage(Component.text(failure == null
                                ? (added ? "§aSubasta añadida a favoritos." : "§eSubasta quitada de favoritos.")
                                : "§cNo se pudo actualizar el favorito."))));
                return;
            }
            if (args[0].equalsIgnoreCase("favorites")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                auctions.favorites(player.getUniqueId(), 20).whenComplete((list, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) {
                                sender.sendMessage(Component.text("§cNo se pudieron consultar tus favoritos."));
                                return;
                            }
                            sender.sendMessage(Component.text("§dTus subastas favoritas §7(" + list.size() + ")"));
                            for (AuctionService.Listing item : list) {
                                BigDecimal shown = item.currentBid() == null ? item.startPrice() : item.currentBid();
                                sender.sendMessage(Component.text("§f#" + item.id() + " §e" + item.amount()
                                        + "x " + item.itemName() + " §7— §a" + shown
                                        + " " + item.currency()));
                            }
                        }));
                return;
            }
            sender.sendMessage(Component.text("§7Uso: /ah [list [categoría]|view <id>|favorite <id>|favorites]"));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("list", "view", "favorite", "favorites"));
            if (args.length == 2 && args[0].equalsIgnoreCase("list"))
                return filter(args[1], List.of("all", "blocks", "weapons", "armor", "tools", "food", "misc"));
            return List.of();
        }
    }
}
