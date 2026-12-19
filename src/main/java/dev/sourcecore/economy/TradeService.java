package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bilateral player trading. Negotiation never removes items; final confirmation reserves the
 * offered item through ItemCustodyService and commits both money movements and mailbox deliveries
 * in one SourceCore SQLite transaction.
 *
 * Each participant may offer one item type per trade plus money in one registered currency.
 */
public final class TradeService {
    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;
    private final ItemCustodyService custody;
    private final Map<UUID, UUID> requests = new ConcurrentHashMap<>();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    private static final class Offer {
        private ItemStack item;
        private BigDecimal money = BigDecimal.ZERO;
        private String currency;

        private Offer(String currency) { this.currency = currency; }
    }

    private static final class Session {
        private final String id = UUID.randomUUID().toString();
        private final Player a;
        private final Player b;
        private final Offer offerA;
        private final Offer offerB;
        private boolean acceptedA;
        private boolean acceptedB;
        private boolean locked;
        private boolean confirmedA;
        private boolean confirmedB;
        private boolean finished;
        private long lockedAt;
        private TradeMenu menuA;
        private TradeMenu menuB;

        private Session(Player a, Player b, String currency) {
            this.a = a;
            this.b = b;
            this.offerA = new Offer(currency);
            this.offerB = new Offer(currency);
        }
    }

    public TradeService(SourceCorePlugin plugin, EconomyLedger ledger, ItemCustodyService custody) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.ledger = java.util.Objects.requireNonNull(ledger, "ledger");
        this.custody = java.util.Objects.requireNonNull(custody, "custody");
    }

    public void request(Player from, Player target) {
        if (from == null || target == null || !from.isOnline() || !target.isOnline()
                || from.equals(target)) {
            send(from, "No puedes iniciar ese intercambio.");
            return;
        }
        if (sessions.containsKey(from.getUniqueId()) || sessions.containsKey(target.getUniqueId())
                || requests.containsKey(target.getUniqueId())) {
            send(from, "Uno de los jugadores ya tiene un intercambio o una solicitud pendiente.");
            return;
        }
        if (!withinDistance(from, target)) {
            send(from, "El otro jugador está demasiado lejos.");
            return;
        }
        requests.put(target.getUniqueId(), from.getUniqueId());
        send(from, "Solicitud de intercambio enviada a " + target.getName() + ".");
        send(target, from.getName() + " quiere intercambiar contigo. Usa /trade accept o /trade deny.");
        Bukkit.getScheduler().runTaskLater(plugin, () ->
                requests.remove(target.getUniqueId(), from.getUniqueId()), 600L);
    }

    public void acceptRequest(Player target) {
        UUID requesterId = requests.remove(target.getUniqueId());
        Player requester = requesterId == null ? null : Bukkit.getPlayer(requesterId);
        if (requester == null || !requester.isOnline()) {
            send(target, "No tienes ninguna solicitud de intercambio pendiente.");
            return;
        }
        if (sessions.containsKey(target.getUniqueId()) || sessions.containsKey(requester.getUniqueId())) {
            send(target, "Uno de los jugadores ya está intercambiando.");
            return;
        }
        if (!withinDistance(requester, target)) {
            send(target, "El otro jugador está demasiado lejos.");
            send(requester, "La solicitud expiró porque el otro jugador se alejó.");
            return;
        }
        String currency = plugin.api().economy().defaultCurrency();
        Session session = new Session(requester, target, currency);
        session.menuA = new TradeMenu(session, requester, true);
        session.menuB = new TradeMenu(session, target, false);
        sessions.put(requester.getUniqueId(), session);
        sessions.put(target.getUniqueId(), session);
        session.menuA.open();
        session.menuB.open();
        send(requester, "El intercambio ha comenzado con " + target.getName() + ".");
        send(target, "El intercambio ha comenzado con " + requester.getName() + ".");
    }

    public void denyRequest(Player target) {
        UUID requesterId = requests.remove(target.getUniqueId());
        Player requester = requesterId == null ? null : Bukkit.getPlayer(requesterId);
        if (requester == null) {
            send(target, "No tienes ninguna solicitud pendiente.");
            return;
        }
        send(target, "Solicitud rechazada.");
        send(requester, target.getName() + " rechazó el intercambio.");
    }

    public void offerItem(Player player, int amount) {
        Session session = session(player);
        if (session == null || session.finished || session.locked) {
            send(player, "No tienes un intercambio abierto o las ofertas están bloqueadas.");
            return;
        }
        if (amount <= 0 || amount > 127) {
            send(player, "La cantidad debe estar entre 1 y 127.");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || hand.getAmount() < amount) {
            send(player, "No tienes esa cantidad del objeto en tu mano principal.");
            return;
        }
        Offer offer = offer(session, player);
        if (offer.item != null && !offer.item.isSimilar(hand)) {
            send(player, "Cada participante puede ofrecer un tipo de objeto por intercambio. Retira el objeto actual antes de cambiarlo.");
            return;
        }
        int current = offer.item == null ? 0 : offer.item.getAmount();
        if (current + amount > 127) {
            send(player, "El límite por objeto es 127.");
            return;
        }
        offer.item = hand.clone();
        offer.item.setAmount(current + amount);
        reset(session);
        refresh(session);
        send(player, "Oferta actualizada: " + offer.item.getAmount() + "x " + hand.getType().name() + ".");
    }

    public void removeItem(Player player) {
        Session session = session(player);
        if (session == null || session.finished || session.locked) return;
        offer(session, player).item = null;
        reset(session);
        refresh(session);
    }

    public void offerMoney(Player player, BigDecimal rawAmount, String currencyId) {
        Session session = session(player);
        if (session == null || session.finished || session.locked) {
            send(player, "No tienes un intercambio abierto o las ofertas están bloqueadas.");
            return;
        }
        if (rawAmount == null || rawAmount.signum() < 0 || rawAmount.compareTo(new BigDecimal("1000000000000")) > 0) {
            send(player, "Cantidad de dinero inválida.");
            return;
        }
        CurrencyInfo currency = plugin.api().economy().currency(currencyId).orElse(null);
        if (currency == null || !currency.transferable()) {
            send(player, "La moneda no existe o no permite transferencias.");
            return;
        }
        BigDecimal normalized;
        try {
            normalized = rawAmount.setScale(currency.decimals(), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalid) {
            send(player, "La cantidad supera los decimales permitidos por la moneda.");
            return;
        }
        offer(session, player).money = normalized;
        offer(session, player).currency = currency.id();
        reset(session);
        refresh(session);
        send(player, "Oferta de dinero actualizada: " + plugin.api().economy().format(currency.id(), normalized) + ".");
    }

    public void acceptOffer(Player player) {
        Session session = session(player);
        if (session == null || session.finished || session.locked) return;
        Offer offer = offer(session, player);
        if (offer.money.signum() > 0) {
            plugin.api().economy().balance(EconomyAccounts.player(player.getUniqueId()), offer.currency)
                    .whenComplete((balance, failure) -> plugin.runSync(() -> {
                        if (!player.isOnline() || session.finished || session.locked) return;
                        if (failure != null || balance.compareTo(offer.money) < 0) {
                            send(player, "No tienes saldo suficiente para aceptar tu oferta.");
                            return;
                        }
                        setAccepted(session, player);
                    }));
        } else {
            setAccepted(session, player);
        }
    }

    private void setAccepted(Session session, Player player) {
        if (isA(session, player)) session.acceptedA = true;
        else session.acceptedB = true;
        if (session.acceptedA && session.acceptedB) {
            if (!withinDistance(session.a, session.b)) {
                cancel(session, "El intercambio se canceló porque los jugadores se alejaron.");
                return;
            }
            session.locked = true;
            session.lockedAt = System.currentTimeMillis();
            session.confirmedA = false;
            session.confirmedB = false;
            send(session.a, "Ambos aceptaron. Revisa las ofertas y confirma en " + confirmDelaySeconds() + " segundos.");
            send(session.b, "Ambos aceptaron. Revisa las ofertas y confirma en " + confirmDelaySeconds() + " segundos.");
        } else {
            send(player, "Has aceptado la oferta. Esperando al otro jugador.");
        }
        refresh(session);
    }

    public void confirm(Player player) {
        Session session = session(player);
        if (session == null || session.finished || !session.locked) {
            send(player, "No hay un intercambio listo para confirmar.");
            return;
        }
        if (System.currentTimeMillis() - session.lockedAt < confirmDelayMillis()) {
            send(player, "Espera antes de confirmar el intercambio.");
            return;
        }
        if (!player.isOnline() || !withinDistance(session.a, session.b)) {
            cancel(session, "El intercambio se canceló porque los jugadores se alejaron.");
            return;
        }
        if (isA(session, player)) session.confirmedA = true;
        else session.confirmedB = true;
        refresh(session);
        if (session.confirmedA && session.confirmedB) execute(session);
    }

    public void cancel(Player player) {
        Session session = session(player);
        if (session != null) cancel(session, "Intercambio cancelado.");
        requests.remove(player.getUniqueId());
    }

    public void onQuit(Player player) {
        requests.remove(player.getUniqueId());
        Session session = session(player);
        if (session != null) cancel(session, "Intercambio cancelado porque un participante se desconectó.");
    }

    public void expire() {
        long timeout = Math.max(30L, Math.min(3600L,
                plugin.configs().get("economy.yml").getLong("trade.session-timeout-seconds", 300L))) * 1000L;
        long now = System.currentTimeMillis();
        for (Session session : new java.util.HashSet<>(sessions.values())) {
            if (now - session.createdAt() >= timeout) cancel(session, "El intercambio expiró.");
        }
    }

    private void execute(Session session) {
        if (session.finished) return;
        session.finished = true;
        end(session);
        if (!session.a.isOnline() || !session.b.isOnline() || !withinDistance(session.a, session.b)) {
            close(session);
            send(session.a, "El intercambio ya no es válido.");
            send(session.b, "El intercambio ya no es válido.");
            return;
        }
        ItemOperation opA = null;
        ItemOperation opB = null;
        try {
            if (session.offerA.item != null) {
                if (count(session.a, session.offerA.item) < session.offerA.item.getAmount())
                    throw new IllegalStateException("El primer jugador ya no tiene los objetos ofrecidos.");
                opA = custody.prepareRemoval(session.a, session.offerA.item, session.offerA.item.getAmount(), "trade-offer");
            }
            if (session.offerB.item != null) {
                if (count(session.b, session.offerB.item) < session.offerB.item.getAmount())
                    throw new IllegalStateException("El segundo jugador ya no tiene los objetos ofrecidos.");
                if (opA != null) {
                    custody.complete(session.a, opA).join();
                    opA = null;
                }
                opB = custody.prepareRemoval(session.b, session.offerB.item, session.offerB.item.getAmount(), "trade-offer");
            }
            if (opA != null && opB != null) throw new IllegalStateException("Unexpected dual item reservation state.");
        } catch (RuntimeException | LinkageError failure) {
            if (opA != null) custody.refund(opA);
            if (opB != null) custody.refund(opB);
            close(session);
            send(session.a, "No se pudo reservar el objeto: " + safeMessage(failure));
            send(session.b, "No se pudo reservar el objeto: " + safeMessage(failure));
            return;
        }
        final ItemOperation itemFromA = opA;
        final ItemOperation itemFromB = opB;
        if (itemFromA != null && itemFromB != null) {
            custody.refund(itemFromA);
            custody.refund(itemFromB);
            close(session);
            send(session.a, "No se pudieron asegurar ambos inventarios; el intercambio se canceló.");
            send(session.b, "No se pudieron asegurar ambos inventarios; el intercambio se canceló.");
            return;
        }
        UUID idA = session.a.getUniqueId();
        UUID idB = session.b.getUniqueId();
        Offer a = session.offerA, b = session.offerB;
        String nameA = session.a.getName(), nameB = session.b.getName();
        String summaryA = itemSummary(a.item), summaryB = itemSummary(b.item);
        String operation = "trade:" + session.id;
        plugin.database().transaction(connection -> {
            if (a.money.signum() > 0) {
                EconomyOperationResult result = ledger.transferInTransaction(connection,
                        EconomyAccounts.player(idA), EconomyAccounts.player(idB), a.currency,
                        a.money, operation + ":money-a", "player trade " + nameA + " -> " + nameB);
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS)
                    throw new IllegalStateException(nameA + " no tiene saldo suficiente.");
            }
            if (b.money.signum() > 0) {
                EconomyOperationResult result = ledger.transferInTransaction(connection,
                        EconomyAccounts.player(idB), EconomyAccounts.player(idA), b.currency,
                        b.money, operation + ":money-b", "player trade " + nameB + " -> " + nameA);
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS)
                    throw new IllegalStateException(nameB + " no tiene saldo suficiente.");
            }
            if (itemFromA != null) {
                MailboxService.addWithin(connection, idB, itemFromA.itemData(), itemFromA.amount(),
                        "trade:" + nameA, operation + ":item-a");
                custody.commitWithin(connection, itemFromA);
            }
            if (itemFromB != null) {
                MailboxService.addWithin(connection, idA, itemFromB.itemData(), itemFromB.amount(),
                        "trade:" + nameB, operation + ":item-b");
                custody.commitWithin(connection, itemFromB);
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_trade_log(ts,a,a_name,b,b_name,a_items,b_items,a_money,b_money,currency,status) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,'COMPLETED')")) {
                insert.setLong(1, System.currentTimeMillis());
                insert.setString(2, idA.toString());
                insert.setString(3, nameA);
                insert.setString(4, idB.toString());
                insert.setString(5, nameB);
                insert.setString(6, summaryA);
                insert.setString(7, summaryB);
                insert.setString(8, a.money.toPlainString());
                insert.setString(9, b.money.toPlainString());
                insert.setString(10, a.currency + "/" + b.currency);
                insert.executeUpdate();
            }
            return null;
        }).whenComplete((ignored, failure) -> {
            if (failure != null) {
                if (itemFromA != null) custody.refund(itemFromA);
                if (itemFromB != null) custody.refund(itemFromB);
                plugin.runSync(() -> {
                    close(session);
                    send(session.a, "No se pudo completar el intercambio: " + safeMessage(failure));
                    send(session.b, "No se pudo completar el intercambio: " + safeMessage(failure));
                });
            } else {
                if (itemFromA != null) custody.complete(session.a, itemFromA);
                if (itemFromB != null) custody.complete(session.b, itemFromB);
                plugin.runSync(() -> {
                    close(session);
                    send(session.a, "Intercambio completado con " + nameB + ".");
                    send(session.b, "Intercambio completado con " + nameA + ".");
                });
            }
        });
    }

    private int count(Player player, ItemStack template) {
        int total = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && item.isSimilar(template)) total = Math.addExact(total, item.getAmount());
        }
        return total;
    }

    private long confirmDelayMillis() {
        return Math.max(0L, Math.min(60L,
                plugin.configs().get("economy.yml").getLong("trade.confirm-delay-seconds", 3L))) * 1000L;
    }

    private long confirmDelaySeconds() { return confirmDelayMillis() / 1000L; }

    private boolean withinDistance(Player a, Player b) {
        double max = plugin.configs().get("economy.yml").getDouble("trade.max-distance", 0);
        return max <= 0 || (a.getWorld().equals(b.getWorld()) && a.getLocation().distanceSquared(b.getLocation()) <= max * max);
    }

    private Offer offer(Session session, Player player) {
        return isA(session, player) ? session.offerA : session.offerB;
    }

    private boolean isA(Session session, Player player) {
        return session.a.getUniqueId().equals(player.getUniqueId());
    }

    private Session session(Player player) {
        return player == null ? null : sessions.get(player.getUniqueId());
    }

    private void reset(Session session) {
        session.acceptedA = false;
        session.acceptedB = false;
        session.confirmedA = false;
        session.confirmedB = false;
    }

    private void refresh(Session session) {
        if (session.menuA != null) session.menuA.refresh();
        if (session.menuB != null) session.menuB.refresh();
    }

    private void cancel(Session session, String message) {
        if (session.finished) return;
        session.finished = true;
        end(session);
        close(session);
        send(session.a, message);
        send(session.b, message);
    }

    private void end(Session session) {
        sessions.remove(session.a.getUniqueId(), session);
        sessions.remove(session.b.getUniqueId(), session);
    }

    private void close(Session session) {
        if (session.a.isOnline()) session.a.closeInventory();
        if (session.b.isOnline()) session.b.closeInventory();
    }

    private void send(Player player, String message) {
        if (player != null && player.isOnline()) player.sendMessage(Component.text(message, NamedTextColor.YELLOW));
    }

    private static String itemSummary(ItemStack item) {
        return item == null ? "-" : item.getAmount() + "x " + item.getType().name();
    }

    private static String safeMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    private final class TradeMenu extends Menu {
        private final Session session;
        private final boolean sideA;

        TradeMenu(Session session, Player viewer, boolean sideA) {
            super(plugin, viewer, 6);
            this.session = session;
            this.sideA = sideA;
        }

        @Override protected Component title() {
            return Component.text("Intercambio · " + (sideA ? session.b.getName() : session.a.getName()), NamedTextColor.GOLD);
        }

        @Override protected void build() {
            Offer mine = sideA ? session.offerA : session.offerB;
            Offer theirs = sideA ? session.offerB : session.offerA;
            Player other = sideA ? session.b : session.a;
            set(11, itemIcon(mine.item, "Tu objeto"));
            set(15, itemIcon(theirs.item, "Objeto de " + other.getName()));
            set(29, ItemBuilder.of(Material.GOLD_INGOT).name(Component.text(
                    "Tu dinero: " + plugin.api().economy().format(mine.currency, mine.money), NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Usa /trade money <cantidad> [moneda].", NamedTextColor.GRAY))).build());
            set(33, ItemBuilder.of(Material.EMERALD).name(Component.text(
                    "Dinero del otro: " + plugin.api().economy().format(theirs.currency, theirs.money), NamedTextColor.GREEN)).build());
            if (session.locked) {
                set(39, ItemBuilder.of(Material.ORANGE_CONCRETE).name(Component.text(
                        "Ofertas bloqueadas", NamedTextColor.GOLD))
                        .lore(List.of(Component.text("Espera y revisa ambas ofertas.", NamedTextColor.GRAY))).build());
                boolean ready = System.currentTimeMillis() - session.lockedAt >= confirmDelayMillis();
                set(41, ItemBuilder.of(session.confirmedA == sideA || session.confirmedB && !sideA
                                ? Material.LIME_CONCRETE : ready ? Material.EMERALD_BLOCK : Material.ORANGE_CONCRETE)
                        .name(Component.text(ready ? "Confirmar intercambio" : "Espera para confirmar",
                                ready ? NamedTextColor.GREEN : NamedTextColor.GOLD))
                        .build(), click -> confirm(viewer));
            } else {
                boolean accepted = sideA ? session.acceptedA : session.acceptedB;
                set(39, ItemBuilder.of(accepted ? Material.LIME_CONCRETE : Material.YELLOW_CONCRETE)
                        .name(Component.text(accepted ? "Oferta aceptada" : "Aceptar oferta", NamedTextColor.GREEN))
                        .lore(List.of(Component.text("Ambos jugadores deben aceptar.", NamedTextColor.GRAY)))
                        .build(), click -> acceptOffer(viewer));
            }
            set(43, ItemBuilder.of(Material.BARRIER).name(Component.text("Cancelar", NamedTextColor.RED))
                    .build(), click -> cancel(session, "Intercambio cancelado."));
            set(45, ItemBuilder.of(Material.PAPER).name(Component.text("Añadir objeto", NamedTextColor.AQUA))
                    .lore(List.of(Component.text("Usa /trade item [cantidad] con el objeto en la mano.", NamedTextColor.GRAY)))
                    .build());
        }

        private ItemStack itemIcon(ItemStack item, String title) {
            if (item == null) return ItemBuilder.of(Material.BARRIER).name(Component.text(title + ": ninguno", NamedTextColor.GRAY)).build();
            return ItemBuilder.of(item.getType()).name(Component.text(title + ": " + item.getAmount() + "x", NamedTextColor.YELLOW))
                    .lore(List.of(Component.text(item.getType().name(), NamedTextColor.GRAY))).build();
        }
    }
}
