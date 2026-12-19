package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.EconomyLedger;
import dev.sourcecore.economy.ItemCustodyService;
import dev.sourcecore.economy.TradeService;
import dev.sourcecore.gui.Menu;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/** Bilateral item and money trades using SourceCore's custody journal and canonical ledger. */
public final class TradeModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private TradeService service;
    private ServiceRegistry.RegistrationHandle registration;
    private BukkitTask expiryTask;

    public TradeModule(SourceCorePlugin plugin) { this.plugin = plugin; }
    @Override public String id() { return "trade"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new TradeService(plugin, plugin.api().economyLedger(),
                plugin.services().require(ItemCustodyService.class));
        registration = plugin.services().register(TradeService.class, service, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        expiryTask = Bukkit.getScheduler().runTaskTimer(plugin, service::expire, 200L, 200L);
        plugin.commands().register(id(), new TradeCommand());
    }

    @Override
    public void disable() {
        if (expiryTask != null) { expiryTask.cancel(); expiryTask = null; }
        org.bukkit.event.HandlerList.unregisterAll(this);
        if (registration != null) { registration.close(); registration = null; }
        if (service != null) service.shutdown();
        service = null;
        plugin.commands().unregisterAll(id());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (service != null) service.onQuit(event.getPlayer());
    }

    private final class TradeCommand extends SimpleCommand {
        TradeCommand() { super(plugin, "trade", "sourcecore.economy.trade.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length == 0) {
                player.sendMessage(Component.text("Uso: /trade <jugador> | accept | deny | item [cantidad] | money <cantidad> [moneda] | remove [espacio] | acceptoffer | confirm | cancel",
                        NamedTextColor.YELLOW));
                return;
            }
            switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
                case "accept" -> service.acceptRequest(player);
                case "deny" -> service.denyRequest(player);
                case "item" -> service.offerItem(player, args.length == 1 ? player.getInventory().getItemInMainHand().getAmount() : parseInt(args[1]));
                case "remove" -> {
                    if (args.length > 2) { usage(sender); return; }
                    if (args.length == 1) service.removeItem(player, 0);
                    else {
                        int index = parseInt(args[1]);
                        if (index <= 0) { usage(sender); return; }
                        service.removeItem(player, index);
                    }
                }
                case "acceptoffer", "accept-offer" -> service.acceptOffer(player);
                case "confirm" -> service.confirm(player);
                case "cancel" -> service.cancel(player);
                case "money" -> {
                    if (args.length < 2 || args.length > 3) { usage(sender); return; }
                    BigDecimal amount;
                    try { amount = new BigDecimal(args[1]); } catch (NumberFormatException invalid) { amount = null; }
                    String currency = args.length == 3 ? args[2] : plugin.api().economy().defaultCurrency();
                    service.offerMoney(player, amount, currency);
                }
                default -> {
                    if (args.length != 1) { usage(sender); return; }
                    Player target = Bukkit.getPlayerExact(args[0]);
                    if (target == null) player.sendMessage(Component.text("Ese jugador no está conectado.", NamedTextColor.RED));
                    else service.request(player, target);
                }
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> commands = List.of("accept", "deny", "item", "remove", "money", "acceptoffer", "confirm", "cancel");
                List<String> matched = filter(args[0], commands);
                if (!matched.isEmpty()) return matched;
                String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(java.util.Locale.ROOT).startsWith(prefix))
                        .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("money"))
                return filter(args[1], plugin.api().economy().currencies().stream().map(c -> c.id()).toList());
            return List.of();
        }
    }
}
