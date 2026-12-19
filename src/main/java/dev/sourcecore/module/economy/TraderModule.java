package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.TraderService;
import dev.sourcecore.economy.TraderService.Offer;
import dev.sourcecore.economy.TraderService.Trader;
import dev.sourcecore.economy.TraderService.TradeResult;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** GUI-first money-only trader offers. Item and command offers are rejected until journaled handlers exist. */
public final class TraderModule implements Module {
    private final SourceCorePlugin plugin;
    private TraderService service;
    private ServiceRegistry.RegistrationHandle registration;

    public TraderModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "traders"; }
    @Override public java.util.Set<String> dependencies() { return java.util.Set.of("economy"); }

    @Override
    public void enable() {
        service = new TraderService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(TraderService.class, service, id());
        plugin.commands().register(id(), new TraderCommand());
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

    private void openTrader(Player player, String traderId) {
        service.trader(traderId).thenCombine(service.offers(traderId), (trader, offers) ->
                new Object[]{trader, offers}).whenComplete((result, failure) -> plugin.runSync(() -> {
            if (failure != null) error(player, failure);
            else {
                Trader trader = (Trader) result[0];
                if (!trader.enabled()) {
                    player.sendMessage(Component.text("Este comerciante está deshabilitado.", NamedTextColor.RED));
                    return;
                }
                if (trader.permission() != null && !trader.permission().isBlank()
                        && !player.hasPermission(trader.permission())) {
                    player.sendMessage(Component.text("No tienes permiso para usar este comerciante.", NamedTextColor.RED));
                    return;
                }
                @SuppressWarnings("unchecked")
                List<Offer> offers = (List<Offer>) result[1];
                new TraderMenu(player, trader, offers).open();
            }
        }));
    }

    private void promptTrade(Player player, Offer offer, String traderName) {
        if (!supportedOffer(offer)) {
            player.sendMessage(Component.text("Esta oferta requiere objetos o comandos y está desactivada hasta tener un flujo seguro.", NamedTextColor.RED));
            return;
        }
        if (offer.permission() != null && !offer.permission().isBlank()
                && !player.hasPermission(offer.permission())) {
            player.sendMessage(Component.text("No tienes permiso para esta oferta.", NamedTextColor.RED));
            return;
        }
        plugin.menus().input().prompt(player, "Escribe yes para confirmar la oferta #" + offer.id(), raw -> {
            if (!raw.equalsIgnoreCase("yes") && !raw.equalsIgnoreCase("si")) {
                player.sendMessage(Component.text("Operación cancelada.", NamedTextColor.GRAY));
                openTrader(player, offer.traderId());
                return;
            }
            trade(player, offer, traderName, "trader:" + UUID.randomUUID());
        }, () -> openTrader(player, offer.traderId()));
    }

    private void trade(Player player, Offer offer, String traderName, String operationId) {
        service.trader(offer.traderId()).whenComplete((trader, failure) -> plugin.runSync(() -> {
            if (failure != null) {
                error(player, failure);
                return;
            }
            boolean allowed = supportedOffer(offer)
                    && (trader.permission() == null || trader.permission().isBlank() || player.hasPermission(trader.permission()))
                    && (offer.permission() == null || offer.permission().isBlank() || player.hasPermission(offer.permission()));
            service.trade(player.getUniqueId(), offer.id(), operationId, allowed)
                    .whenComplete((result, tradeFailure) -> plugin.runSync(() -> {
                        if (tradeFailure != null) error(player, tradeFailure);
                        else showTrade(player, result, traderName, operationId);
                        openTrader(player, offer.traderId());
                    }));
        }));
    }

    private boolean supportedOffer(Offer offer) {
        return TraderService.isMoneyOnly(offer)
                && (offer.costMoney().signum() == 0 || plugin.api().economy().currency(offer.costCurrency()).isPresent())
                && (offer.resultMoney().signum() == 0 || plugin.api().economy().currency(offer.resultCurrency()).isPresent());
    }

    private void showTrade(Player player, TradeResult result, String traderName, String operationId) {
        if (result.result() == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS) {
            player.sendMessage(Component.text("No tienes fondos suficientes para esta oferta.", NamedTextColor.RED));
            return;
        }
        String cost = result.cost().signum() > 0
                ? plugin.api().economy().format(result.costCurrency(), result.cost()) : "Gratis";
        String reward = result.reward().signum() > 0
                ? plugin.api().economy().format(result.rewardCurrency(), result.reward()) : "Sin pago";
        player.sendMessage(Component.text("Oferta #" + result.offerId() + " de " + traderName
                + " procesada | Coste: " + cost + " | Recompensa neta: " + reward
                + " | ID: " + operationId, NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                "trader.trade", Integer.toString(result.offerId()), "SUCCESS", operationId);
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
        String message = cause.getMessage();
        plugin.getLogger().warning("Trader operation failed: "
                + (message == null ? cause.getClass().getSimpleName() : message));
        sender.sendMessage(Component.text("No se pudo completar la oferta: "
                + (message == null ? "error interno" : message), NamedTextColor.RED));
    }

    private final class TraderCommand extends SimpleCommand {
        private TraderCommand() {
            super(plugin, "trader", "sourcecore.economy.trader.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                if (sender instanceof Player player) {
                    service.traders().whenComplete((traders, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(player, failure);
                        else if (traders.isEmpty()) player.sendMessage(Component.text("No hay comerciantes habilitados.", NamedTextColor.YELLOW));
                        else new TradersMenu(player, traders).open();
                    }));
                } else sender.sendMessage(Component.text("Usa /trader create desde consola o dentro del juego.", NamedTextColor.YELLOW));
                return;
            }
            if (args[0].equalsIgnoreCase("trade") && (args.length == 2 || args.length == 3)) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(Component.text("Solo jugadores pueden comerciar.", NamedTextColor.RED));
                    return;
                }
                int offerId;
                try { offerId = Integer.parseInt(args[1]); }
                catch (NumberFormatException invalid) {
                    player.sendMessage(Component.text("ID de oferta inválido.", NamedTextColor.RED));
                    return;
                }
                String operationId = args.length == 3 ? args[2] : "trader:" + UUID.randomUUID();
                service.offer(offerId).whenComplete((offer, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(player, failure);
                    else trade(player, offer, offer.traderId(), operationId);
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("create")) {
                createTrader(sender, args);
                return;
            }
            if (args[0].equalsIgnoreCase("offer")) {
                manageOffer(sender, args);
                return;
            }
            if (args[0].equalsIgnoreCase("bind") && args.length == 3) {
                if (!sender.hasPermission("sourcecore.economy.trader.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                service.bindNpc(args[1], args[2]).whenComplete((changed, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else sender.sendMessage(Component.text("NPC vinculado al comerciante.", NamedTextColor.GREEN));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("unbind") && args.length == 2) {
                if (!sender.hasPermission("sourcecore.economy.trader.admin")) {
                    sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                    return;
                }
                service.unbindNpc(args[1]).whenComplete((changed, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else sender.sendMessage(Component.text(changed ? "Vinculación retirada." : "Vinculación no encontrada.",
                            changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("enable") || args[0].equalsIgnoreCase("disable")) {
                if (!sender.hasPermission("sourcecore.economy.trader.admin") || args.length != 2) {
                    sender.sendMessage(Component.text("No tienes permiso o la sintaxis es inválida.", NamedTextColor.RED));
                    return;
                }
                boolean enabled = args[0].equalsIgnoreCase("enable");
                service.setTraderEnabled(args[1], enabled).whenComplete((changed, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else sender.sendMessage(Component.text(changed ? "Comerciante actualizado." : "Comerciante no encontrado.",
                            changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                }));
                return;
            }
            if (sender instanceof Player player) openTrader(player, args[0]);
            else sender.sendMessage(Component.text("Uso: /trader <id>", NamedTextColor.YELLOW));
        }

        private void createTrader(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.economy.trader.admin")) {
                sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                return;
            }
            if (args.length < 3 || args.length > 4) {
                sender.sendMessage(Component.text("Uso: /trader create <id> <nombre> [permiso]", NamedTextColor.YELLOW));
                return;
            }
            service.createTrader(args[1], args[2], args.length == 4 ? args[3] : "")
                    .whenComplete((created, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(sender, failure);
                        else sender.sendMessage(Component.text("Comerciante creado: " + args[1], NamedTextColor.GREEN));
                    }));
        }

        private void manageOffer(CommandSender sender, String[] args) {
            if (!sender.hasPermission("sourcecore.economy.trader.admin")) {
                sender.sendMessage(Component.text("No tienes permiso.", NamedTextColor.RED));
                return;
            }
            if (args.length == 10 && args[1].equalsIgnoreCase("add")) {
                BigDecimal cost, reward;
                int maxUses, stock, cooldown;
                try {
                    cost = new BigDecimal(args[3]);
                    reward = new BigDecimal(args[5]);
                    maxUses = Integer.parseInt(args[7]);
                    stock = Integer.parseInt(args[8]);
                    cooldown = Integer.parseInt(args[9]);
                } catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Parámetros numéricos inválidos.", NamedTextColor.RED));
                    return;
                }
                String costCurrency = "-".equals(args[4]) ? "" : args[4].toLowerCase(Locale.ROOT);
                String rewardCurrency = "-".equals(args[6]) ? "" : args[6].toLowerCase(Locale.ROOT);
                service.createMoneyOffer(args[2], cost, costCurrency, reward, rewardCurrency,
                        maxUses, stock, cooldown).whenComplete((id, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else {
                        sender.sendMessage(Component.text("Oferta monetaria creada #" + id, NamedTextColor.GREEN));
                        if (plugin.audit() != null) plugin.audit().record(sender instanceof Player p ? p.getUniqueId() : null,
                                sender.getName(), "trader.offer.create", Integer.toString(id), "SUCCESS", args[2]);
                    }
                }));
                return;
            }
            if (args.length == 3 && (args[1].equalsIgnoreCase("enable") || args[1].equalsIgnoreCase("disable"))) {
                int id;
                try { id = Integer.parseInt(args[2]); }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("ID de oferta inválido.", NamedTextColor.RED));
                    return;
                }
                boolean enabled = args[1].equalsIgnoreCase("enable");
                service.setOfferEnabled(id, enabled).whenComplete((changed, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else sender.sendMessage(Component.text(changed ? "Oferta actualizada." : "Oferta no encontrada.",
                            changed ? NamedTextColor.GREEN : NamedTextColor.RED));
                }));
                return;
            }
            sender.sendMessage(Component.text("Uso: /trader offer add <trader> <coste> <moneda|-> <recompensa> <moneda|-> <maxUsos> <stock|-1> <cooldownSegundos> | enable/disable <id>",
                    NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("trade", "create", "offer", "bind", "unbind", "enable", "disable"));
            if (args.length == 2 && args[0].equalsIgnoreCase("offer")) return filter(args[1], List.of("add", "enable", "disable"));
            return List.of();
        }
    }

    private final class TradersMenu extends Menu {
        private final List<Trader> traders;

        private TradersMenu(Player viewer, List<Trader> traders) {
            super(plugin, viewer, 6);
            this.traders = traders;
        }

        @Override protected Component title() { return Component.text("Comerciantes", NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Trader trader : traders) {
                if (slot > 43) break;
                Material icon = trader.icon() == null ? null : Material.matchMaterial(trader.icon());
                if (icon == null || !icon.isItem() || icon.isAir()) icon = Material.EMERALD;
                set(slot++, ItemBuilder.of(icon)
                        .name(Component.text(trader.name() == null ? trader.id() : trader.name(), NamedTextColor.YELLOW))
                        .lore(List.of(Component.text("Clic para ver ofertas", NamedTextColor.GREEN))).build(),
                        click -> openTrader(viewer, trader.id()));
            }
            closeButton(49);
            fillEmpty();
        }
    }

    private final class TraderMenu extends Menu {
        private final Trader trader;
        private final List<Offer> offers;

        private TraderMenu(Player viewer, Trader trader, List<Offer> offers) {
            super(plugin, viewer, 6);
            this.trader = trader;
            this.offers = offers;
        }

        @Override protected Component title() { return Component.text(trader.name() == null ? trader.id() : trader.name(), NamedTextColor.GOLD); }

        @Override
        protected void build() {
            int slot = 10;
            for (Offer offer : offers) {
                if (slot > 43) break;
                boolean supported = supportedOffer(offer);
                boolean costCurrencyValid = offer.costMoney().signum() == 0
                        || offer.costCurrency() != null && plugin.api().economy().currency(offer.costCurrency()).isPresent();
                boolean rewardCurrencyValid = offer.resultMoney().signum() == 0
                        || offer.resultCurrency() != null && plugin.api().economy().currency(offer.resultCurrency()).isPresent();
                String cost = offer.costMoney().signum() > 0 && costCurrencyValid
                        ? plugin.api().economy().format(offer.costCurrency(), offer.costMoney()) : "Gratis/Moneda no disponible";
                String reward = offer.resultMoney().signum() > 0 && rewardCurrencyValid
                        ? plugin.api().economy().format(offer.resultCurrency(), offer.resultMoney()) : "Sin pago/Moneda no disponible";
                set(slot++, ItemBuilder.of(supported ? Material.EMERALD : Material.BARRIER)
                        .name(Component.text("Oferta #" + offer.id(), supported ? NamedTextColor.GREEN : NamedTextColor.RED))
                        .lore(List.of(
                                Component.text("Coste: " + cost, NamedTextColor.GOLD),
                                Component.text("Recompensa: " + reward, NamedTextColor.AQUA),
                                Component.text("Stock global: " + (offer.globalStock() < 0 ? "Ilimitado" : offer.globalStock()), NamedTextColor.GRAY),
                                Component.text("Usos máximos: " + (offer.maxUses() == 0 ? "Ilimitados" : offer.maxUses()), NamedTextColor.GRAY),
                                Component.text(supported ? "Clic para comerciar" : "Oferta desactivada por seguridad", supported ? NamedTextColor.GREEN : NamedTextColor.RED)))
                        .build(), click -> {
                            if (supported) promptTrade(viewer, offer, trader.name());
                            else viewer.sendMessage(Component.text("Esta oferta requiere soporte de inventario/comandos aún no habilitado.", NamedTextColor.RED));
                        });
            }
            set(45, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> service.traders().whenComplete((items, failure) -> plugin.runSync(() -> {
                        if (failure != null) error(viewer, failure);
                        else new TradersMenu(viewer, items).open();
                    })));
            closeButton(53);
            fillEmpty();
        }
    }
}
