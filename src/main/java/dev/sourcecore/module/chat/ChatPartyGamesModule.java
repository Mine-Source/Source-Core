package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.lang.Messenger;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** SourceChat's arena-free Hot Potato and Musical Chairs group games. */
public final class ChatPartyGamesModule implements Module, Listener {
    private static final List<String> KINDS = List.of("hotpotato", "chairs");

    private final SourceCorePlugin plugin;
    private final Set<UUID> alive = new LinkedHashSet<>();
    private final Set<UUID> seated = new LinkedHashSet<>();
    private final List<BukkitTask> tasks = new ArrayList<>();
    private volatile boolean enabled;
    private String kind;
    private UUID gameId;
    private boolean joining;
    private UUID holder;
    private long fuseAt;
    private long passDeadline;
    private boolean music;
    private int chairs;

    public ChatPartyGamesModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-party-games"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new ChatGameCommand());
        plugin.commands().syncPlayers();
    }

    @Override
    public void reload() {
        enabled = plugin.configs().get("party-games.yml").getBoolean("enabled", true);
        if (!enabled) stop(false);
    }

    @Override
    public void disable() {
        stop(false);
        plugin.commands().unregisterAll(id());
        plugin.commands().syncPlayers();
        HandlerList.unregisterAll(this);
    }

    private int setting(String path, int fallback, int min, int max) {
        return Math.max(min, Math.min(max, plugin.configs().get("party-games.yml").getInt(path, fallback)));
    }

    private void later(long ticks, Runnable action) {
        String game = kind;
        final BukkitTask[] reference = new BukkitTask[1];
        reference[0] = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            tasks.remove(reference[0]);
            if (kind != null && kind.equals(game)) action.run();
        }, Math.max(1L, ticks));
        tasks.add(reference[0]);
    }

    private void send(Player player, String key, TagResolver... placeholders) {
        plugin.messenger().send(player, key, placeholders);
    }

    private void broadcast(String key) {
        for (Player player : Bukkit.getOnlinePlayers()) send(player, key);
    }

    private void broadcast(String key, String placeholder, String value) {
        for (Player player : Bukkit.getOnlinePlayers()) send(player, key, Messenger.p(placeholder, value));
    }

    private Component button(Player player, String textKey, String command, String hoverKey) {
        return plugin.messenger().component(player, textKey)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(plugin.messenger().component(player, hoverKey)));
    }

    private void sound(Player player, Sound sound, float pitch) {
        player.playSound(player.getLocation(), sound, 0.8f, pitch);
    }

    boolean active() { return kind != null; }

    boolean start(String requested) {
        if (!enabled || kind != null || !KINDS.contains(requested)) return false;
        if (Bukkit.getOnlinePlayers().isEmpty()) return false;
        kind = requested;
        gameId = UUID.randomUUID();
        joining = true;
        alive.clear();
        seated.clear();
        int seconds = setting("join-seconds", 25, 5, 120);
        for (Player player : Bukkit.getOnlinePlayers()) {
            Component title = plugin.messenger().component(player, "chat.party.title." + requested);
            Component message = plugin.messenger().component(player, "chat.party.announce",
                    Messenger.c("title", title), Messenger.p("seconds", String.valueOf(seconds)));
            player.sendMessage(message.append(Component.space())
                    .append(button(player, "chat.party.join-button", "/chatgame join", "chat.party.join-hover")));
            sound(player, Sound.BLOCK_NOTE_BLOCK_PLING, 1.4f);
        }
        later(seconds * 20L, this::begin);
        return true;
    }

    boolean join(Player player) {
        if (!enabled || kind == null || !joining) {
            send(player, "chat.party.none");
            return false;
        }
        if (player.hasMetadata("sourcegames:active-session") || player.hasMetadata("sourceadmin:vanished")) {
            send(player, "chat.party.in-game");
            return false;
        }
        if (!alive.add(player.getUniqueId())) {
            send(player, "chat.party.already");
            return false;
        }
        sound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.5f);
        send(player, "chat.party.joined", Messenger.p("count", String.valueOf(alive.size())));
        return true;
    }

    private int minPlayers() { return setting("min-players", 3, 2, 50); }

    private void begin() {
        joining = false;
        alive.removeIf(id -> Bukkit.getPlayer(id) == null);
        if (alive.size() < minPlayers()) {
            broadcast("chat.party.cancel", "min", String.valueOf(minPlayers()));
            stop(false);
            return;
        }
        broadcast("chat.party.begin", "count", String.valueOf(alive.size()));
        if ("hotpotato".equals(kind)) potatoStart();
        else chairsRound();
    }

    private void eliminate(UUID id) {
        alive.remove(id);
        seated.remove(id);
        Player player = Bukkit.getPlayer(id);
        if (player != null) {
            send(player, "chat.party.out");
            sound(player, Sound.ENTITY_ITEM_BREAK, 0.8f);
        }
    }

    private void win(UUID id) {
        Player winner = Bukkit.getPlayer(id);
        broadcast("chat.party.win", "player", winner == null ? "?" : winner.getName());
        if (winner != null) {
            sound(winner, Sound.ENTITY_PLAYER_LEVELUP, 1.2f);
            reward(winner);
        }
        stop(false);
    }

    private void reward(Player winner) {
        long reward = Math.max(0L, Math.min(1_000_000L,
                plugin.configs().get("party-games.yml").getLong("reward", 150L)));
        if (reward <= 0) return;
        final String currency;
        try {
            currency = plugin.api().economy().defaultCurrency();
        } catch (RuntimeException unavailable) {
            plugin.getLogger().warning("Party game reward skipped: shared Economy service is unavailable.");
            return;
        }
        if (currency == null || currency.isBlank()) return;
        UUID playerId = winner.getUniqueId();
        String operationId = "chat-party:" + gameId + ":" + playerId;
        BigDecimal amount = BigDecimal.valueOf(reward);
        try {
            plugin.api().economy().initializePlayer(playerId)
                    .thenCompose(ignored -> plugin.api().economy().deposit(
                            EconomyAccounts.player(playerId), currency, amount, operationId, "Chat party game winner"))
                    .whenComplete((result, failure) -> plugin.runSync(() -> {
                        if (failure != null) {
                            plugin.getLogger().warning("Party game reward could not be deposited: "
                                    + failure.getClass().getSimpleName());
                            return;
                        }
                        if (winner.isOnline() && (result == SourceCoreApi.EconomyOperationResult.APPLIED
                                || result == SourceCoreApi.EconomyOperationResult.ALREADY_APPLIED)) {
                            send(winner, "chat.party.reward",
                                    Messenger.p("coins", plugin.api().economy().format(currency, amount)));
                        }
                    }));
        } catch (RuntimeException unavailable) {
            plugin.getLogger().warning("Party game reward skipped: shared Economy service rejected the operation.");
        }
    }

    private void check() {
        alive.removeIf(id -> Bukkit.getPlayer(id) == null);
        if (alive.size() > 1) return;
        if (alive.isEmpty()) {
            broadcast("chat.party.nobody");
            stop(false);
        } else win(alive.iterator().next());
    }

    private void potatoStart() {
        long duration = (8 + ThreadLocalRandom.current().nextInt(13)) * 1000L;
        fuseAt = System.currentTimeMillis() + duration;
        List<UUID> players = new ArrayList<>(alive);
        giveTo(players.get(ThreadLocalRandom.current().nextInt(players.size())));
        potatoTick();
    }

    private void giveTo(UUID id) {
        holder = id;
        int seconds = setting("pass-seconds", 6, 3, 30);
        passDeadline = System.currentTimeMillis() + seconds * 1000L;
        Player current = Bukkit.getPlayer(id);
        if (current == null) return;
        broadcast("chat.party.potato-has", "player", current.getName());
        Component options = Component.empty();
        boolean first = true;
        for (UUID candidateId : alive) {
            Player candidate = Bukkit.getPlayer(candidateId);
            if (candidate == null || candidateId.equals(id)) continue;
            if (!first) options = options.append(Component.text("  "));
            first = false;
            options = options.append(Component.text("[" + candidate.getName() + "]")
                    .clickEvent(ClickEvent.runCommand("/chatgame pass " + candidate.getName()))
                    .hoverEvent(HoverEvent.showText(plugin.messenger().component(current, "chat.party.pass-hover"))));
        }
        current.sendMessage(plugin.messenger().component(current, "chat.party.potato-pass",
                Messenger.p("seconds", String.valueOf(seconds))).append(Component.space()).append(options));
        current.showTitle(Title.title(plugin.messenger().component(current, "chat.party.potato-title"), Component.empty()));
        sound(current, Sound.BLOCK_NOTE_BLOCK_BELL, 1.8f);
    }

    private void potatoTick() {
        later(5L, () -> {
            if (holder == null) return;
            long now = System.currentTimeMillis();
            if (now >= fuseAt || now >= passDeadline) {
                UUID exploded = holder;
                Player victim = Bukkit.getPlayer(exploded);
                broadcast("chat.party.potato-boom", "player", victim == null ? "?" : victim.getName());
                eliminate(exploded);
                holder = null;
                check();
                if (kind == null) return;
                later(40L, () -> {
                    long duration = (8 + ThreadLocalRandom.current().nextInt(13)) * 1000L;
                    fuseAt = System.currentTimeMillis() + duration;
                    List<UUID> remaining = new ArrayList<>(alive);
                    if (remaining.isEmpty()) { check(); return; }
                    giveTo(remaining.get(ThreadLocalRandom.current().nextInt(remaining.size())));
                    potatoTick();
                });
                return;
            }
            potatoTick();
        });
    }

    boolean pass(Player player, String targetName) {
        if (kind == null || !"hotpotato".equals(kind) || joining || holder == null
                || !player.getUniqueId().equals(holder)) {
            send(player, "chat.party.none");
            return false;
        }
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getName().equalsIgnoreCase(targetName)) { target = online; break; }
            }
        }
        if (target == null || target.equals(player) || !alive.contains(target.getUniqueId()) || !player.canSee(target)) {
            plugin.messenger().error(player, "errors.player-not-found", Messenger.p("player", targetName));
            return false;
        }
        sound(target, Sound.BLOCK_NOTE_BLOCK_BELL, 1.6f);
        giveTo(target.getUniqueId());
        return true;
    }

    private void chairsRound() {
        seated.clear();
        chairs = alive.size() - 1;
        music = true;
        broadcast("chat.party.music", "alive", String.valueOf(alive.size()));
        long wait = 60 + ThreadLocalRandom.current().nextInt(100);
        later(wait, () -> {
            music = false;
            int window = setting("sit-seconds", 4, 2, 15);
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(plugin.messenger().component(player, "chat.party.sit",
                        Messenger.p("chairs", String.valueOf(chairs))).append(Component.space())
                        .append(button(player, "chat.party.sit-button", "/chatgame sit", "chat.party.sit-hover")));
                sound(player, Sound.BLOCK_NOTE_BLOCK_PLING, 1.8f);
            }
            later(window * 20L, () -> {
                List<UUID> out = new ArrayList<>();
                for (UUID id : alive) if (!seated.contains(id)) out.add(id);
                for (UUID id : out) {
                    Player player = Bukkit.getPlayer(id);
                    broadcast("chat.party.chairs-out", "player", player == null ? "?" : player.getName());
                    eliminate(id);
                }
                check();
                if (kind != null) later(40L, this::chairsRound);
            });
        });
    }

    boolean sit(Player player) {
        UUID id = player.getUniqueId();
        if (kind == null || !"chairs".equals(kind) || joining || !alive.contains(id)) {
            send(player, "chat.party.none");
            return false;
        }
        if (music) {
            broadcast("chat.party.too-early", "player", player.getName());
            eliminate(id);
            check();
            return false;
        }
        if (seated.contains(id)) return false;
        if (seated.size() >= chairs) {
            send(player, "chat.party.no-chair");
            return false;
        }
        seated.add(id);
        sound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.4f);
        send(player, "chat.party.seated", Messenger.p("n", String.valueOf(seated.size())),
                Messenger.p("chairs", String.valueOf(chairs)));
        return true;
    }

    private void stop(boolean announce) {
        boolean wasActive = kind != null;
        for (BukkitTask task : tasks) task.cancel();
        tasks.clear();
        kind = null;
        gameId = null;
        joining = false;
        alive.clear();
        seated.clear();
        holder = null;
        music = false;
        if (announce && wasActive) broadcast("chat.party.stopped");
    }

    private void stop() { stop(true); }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { quit(event.getPlayer().getUniqueId()); }

    private void quit(UUID id) {
        if (kind == null) return;
        boolean wasAlive = alive.remove(id);
        seated.remove(id);
        if (!wasAlive || joining) return;
        if (id.equals(holder)) {
            holder = null;
            if ("hotpotato".equals(kind) && alive.size() > 1) {
                List<UUID> remaining = new ArrayList<>(alive);
                Collections.shuffle(remaining);
                giveTo(remaining.get(0));
            }
        }
        check();
    }

    private final class ChatGameCommand extends SimpleCommand {
        private ChatGameCommand() { super(plugin, "chatgame", "sourcecore.chat.party.play"); }

        @Override
        protected void run(org.bukkit.command.CommandSender sender, String label, String[] args) {
            if (args.length == 0) { usage(sender); return; }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "party" -> {
                    if (!sender.hasPermission("sourcecore.chat.party.manage")) {
                        plugin.messenger().error(sender, "errors.no-permission");
                        return;
                    }
                    if (args.length != 2 || !start(args[1].toLowerCase(Locale.ROOT))) {
                        usage(sender);
                        return;
                    }
                }
                case "stop" -> {
                    if (!sender.hasPermission("sourcecore.chat.party.manage")) {
                        plugin.messenger().error(sender, "errors.no-permission");
                        return;
                    }
                    if (!active()) send(sender, "chat.party.none");
                    else stop();
                }
                case "join" -> {
                    Player player = requirePlayer(sender);
                    if (player != null) join(player);
                }
                case "pass" -> {
                    Player player = requirePlayer(sender);
                    if (player != null && args.length == 2) pass(player, args[1]);
                    else if (player != null) usage(sender);
                }
                case "sit" -> {
                    Player player = requirePlayer(sender);
                    if (player != null) sit(player);
                }
                default -> usage(sender);
            }
        }

        private void send(org.bukkit.command.CommandSender sender, String key) {
            plugin.messenger().send(sender, key);
        }

        @Override
        protected List<String> complete(org.bukkit.command.CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("party", "join", "pass", "sit", "stop"));
            if (args.length == 2 && args[0].equalsIgnoreCase("party")) return filter(args[1], KINDS);
            if (args.length == 2 && args[0].equalsIgnoreCase("pass")) return onlineNames(sender, args[1]);
            return List.of();
        }
    }
}
