package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.reward.RewardService;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.Locale;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.time.LocalTime;

/** Ciclo de eventos: selección, inscripción, cuenta regresiva, partida y siguiente evento. */
public final class EventManager {

    public enum Phase { IDLE, SIGNUP, COUNTDOWN, RUNNING }

    private final SourceGamesRuntime plugin;
    private final Random random = new Random();
    /** Inscritos en espera, con el estado original de cada uno (para restaurarlo si se cancela). */
    private final Map<UUID, PlayerSnapshot> signups = new LinkedHashMap<>();
    private BossBar bar;

    private Phase phase = Phase.IDLE;
    private Arena arena;
    private GameSession session;
    private int timer;
    private int total;
    private int nextIn;
    private BukkitTask task;

    public EventManager(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.bar = buildBar();
        this.nextIn = rollInterval();
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::tick, 20L, 20L);
    }

    public void shutdown() {
        if (task != null) task.cancel();
        GameSession current = session;
        if (current != null) current.cancel("shutdown");
        releaseSignups();
        hideBar();
    }

    private void tick() {
        GameSession current = session;
        if (current != null) {
            try {
                current.tick();
            } catch (RuntimeException ex) {
                plugin.getLogger().severe("Error en el minijuego " + current.arena().gameId() + ": " + ex);
                current.cancel("error");
            }
        }
        switch (phase) {
            case IDLE -> {
                if (scheduleDue()) {
                    Arena due = pickArena();
                    if (due != null) beginSignup(due);
                } else if (plugin.getConfig().getBoolean("events.enabled", false) && --nextIn <= 0) {
                    Arena picked = pickArena();
                    if (picked != null) beginSignup(picked);
                    else nextIn = 60;
                }
            }
            case SIGNUP -> {
                if (--timer <= 0) endSignup();
                else refreshBar();
            }
            case COUNTDOWN -> {
                if (--timer <= 0) startSession();
                else {
                    countdownTick();
                    refreshBar();
                }
            }
            case RUNNING -> refreshBar();
        }
    }

    private String lastScheduled = "";

    /** True una sola vez por minuto cuando la hora actual está en schedule.times. */
    private boolean scheduleDue() {
        if (!SafetyRules.scheduleArmed(plugin.getConfig().getBoolean("events.enabled", false),
                plugin.getConfig().getBoolean("schedule.enabled", false))) return false;
        LocalTime now = LocalTime.now();
        String key = String.format("%02d:%02d", now.getHour(), now.getMinute());
        if (key.equals(lastScheduled) || !plugin.getConfig().getStringList("schedule.times").contains(key)) return false;
        lastScheduled = key;
        return true;
    }

    private Arena pickArena() {
        List<String> ids = new ArrayList<>();
        for (String id : plugin.games().enabledIds()) {
            if (!usable(id).isEmpty()) ids.add(id);
        }
        if (ids.isEmpty()) return null;
        List<Arena> options = usable(ids.get(random.nextInt(ids.size())));
        return options.get(random.nextInt(options.size()));
    }

    /** Arenas listas del minijuego que están en un mundo permitido. */
    private List<Arena> usable(String gameId) {
        List<Arena> out = new ArrayList<>();
        for (Arena a : plugin.arenas().availableFor(gameId)) {
            List<String> worlds = plugin.getConfig().getStringList("events.allowed-worlds");
            if (worlds.isEmpty() || worlds.contains(a.world())) out.add(a);
        }
        return out;
    }

    /** Capacidad real: la de la arena, limitada por events.max-players. */
    private int capacity() {
        return Math.min(arena.maxPlayers(), SafetyRules.boundedInt(
                plugin.getConfig().getInt("events.max-players", 32), 32, 2, 32));
    }

    /** Límite absoluto de jugadores: el número de spawns reales de la arena (nunca se supera). */
    private int hardCap() {
        return arena == null ? 0 : Math.min(arena.spawns().size(), arena.maxPlayers());
    }

    /** Cupo para jugadores normales: el configurado, sin superar los spawns reales. */
    private int normalLimit() {
        return Math.min(capacity(), hardCap());
    }

    private void debug(String msg) {
        if (plugin.getConfig().getBoolean("debug", false)) plugin.getLogger().info("[debug] " + msg);
    }

    private BossBar buildBar() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        BossBar.Color color;
        try {
            color = BossBar.Color.valueOf(c.getString("bossbar.color", "BLUE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            color = BossBar.Color.BLUE;
        }
        BossBar.Overlay overlay = switch (c.getString("bossbar.style", "SOLID").toUpperCase(Locale.ROOT)) {
            case "SEGMENTED_6" -> BossBar.Overlay.NOTCHED_6;
            case "SEGMENTED_10" -> BossBar.Overlay.NOTCHED_10;
            case "SEGMENTED_12" -> BossBar.Overlay.NOTCHED_12;
            case "SEGMENTED_20" -> BossBar.Overlay.NOTCHED_20;
            default -> BossBar.Overlay.PROGRESS;
        };
        return BossBar.bossBar(Component.empty(), 0f, color, overlay);
    }

    /** Aplica el color y estilo de config.yml (bossbar) a la barra (al recargar). */
    public void reloadCosmetics() {
        hideBar();
        bar = buildBar();
    }

    /** Opens sign-ups for a player-selected mode, requiring an enabled mode and a ready arena. */
    public boolean startForGame(String gameId) {
        if (gameId == null || phase != Phase.IDLE || !plugin.isRecoveryReady()) return false;
        String normalized = gameId.trim().toLowerCase(Locale.ROOT);
        if (!plugin.games().exists(normalized) || !plugin.games().isEnabled(normalized)) return false;
        List<Arena> options = usable(normalized);
        if (options.isEmpty()) return false;
        return beginSignup(options.get(random.nextInt(options.size())));
    }

    /** Abre inscripciones. Si requested es null, elige una arena lista al azar. */
    public boolean adminStart(Arena requested) {
        if (phase != Phase.IDLE) return false;
        Arena target = requested != null ? requested : pickArena();
        return target != null && beginSignup(target);
    }

    private boolean beginSignup(Arena a) {
        if (!plugin.isRecoveryReady() || phase != Phase.IDLE || !a.isAvailable() || !plugin.arenas().problems(a).isEmpty()) return false;
        arena = a;
        arena.setBusy(true);
        phase = Phase.SIGNUP;
        debug("inscripciones abiertas en " + a.name());
        total = SafetyRules.boundedInt(plugin.getConfig().getInt("events.signup-seconds", 45), 45, 10, 600);
        timer = total;
        signups.clear();

        String name = plugin.games().plainName(a.gameId());
        plugin.messages().broadcast("announce.global", "game", name);
        for (Player p : Bukkit.getOnlinePlayers()) {
            plugin.messages().title(p, "announce.global-title", "announce.global-subtitle", "game", name);
            plugin.sounds().play(p, "announce");
        }
        showBar();
        refreshBar();
        return true;
    }

    private void endSignup() {
        if (signups.size() < minPlayers()) {
            notifySignups("signup.minimum-not-met");
            resetIdle();
            return;
        }
        phase = Phase.COUNTDOWN;
        timer = SafetyRules.boundedInt(plugin.getConfig().getInt("events.countdown-seconds", 5), 5, 3, 30);
        refreshBar();
    }

    private void countdownTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!signups.containsKey(p.getUniqueId())) continue;
            p.sendActionBar(plugin.messages().get("countdown.action-bar", "seconds", timer));
            plugin.sounds().play(p, "countdown");
        }
    }

    private void startSession() {
        Map<UUID, PlayerSnapshot> entries = new LinkedHashMap<>();
        for (Map.Entry<UUID, PlayerSnapshot> e : signups.entrySet()) {
            if (entries.size() >= hardCap()) break;
            if (Bukkit.getPlayer(e.getKey()) != null) entries.put(e.getKey(), e.getValue());
        }
        if (entries.size() < minPlayers()) {
            notifySignups("signup.minimum-not-met");
            resetIdle();
            return;
        }
        signups.clear();
        phase = Phase.RUNNING;
        debug("partida iniciada con " + entries.size() + " jugadores");
        try {
            session = new GameSession(plugin, arena);
            session.start(entries);
        } catch (RuntimeException ex) {
            plugin.getLogger().severe("No se pudo iniciar el evento: " + ex);
            if (session != null) {
                session.cancel("error");
            } else {
                // Si falla el constructor antes de asignar la sesión, los inscritos ya no están
                // en signups: restaurarlos explícitamente para no dejarlos en el lobby ni perder
                // su inventario/estado en la sesión actual.
                for (Map.Entry<UUID, PlayerSnapshot> entry : entries.entrySet()) {
                    Player player = Bukkit.getPlayer(entry.getKey());
                    if (player != null) entry.getValue().restore(player);
                    plugin.pending().remove(entry.getKey());
                }
                resetIdle();
            }
            return;
        }

        String name = plugin.games().plainName(arena.gameId());
        for (UUID id : entries.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            plugin.messages().send(p, "start.message", "game", name);
            plugin.messages().title(p, "start.title", "start.subtitle", "game", name);
            plugin.sounds().play(p, "start");
        }
        refreshBar();
    }

    public void join(Player p) {
        UUID id = p.getUniqueId();
        if (sessionOf(p) != null || signups.containsKey(id)) {
            plugin.messages().send(p, "signup.already");
            return;
        }
        if (phase != Phase.SIGNUP) {
            plugin.messages().send(p, "signup.closed");
            return;
        }
        boolean full = signups.size() >= normalLimit();
        boolean bypass = full && p.hasPermission("sourcegames.bypass") && signups.size() < hardCap();
        if (full && !bypass) {
            plugin.messages().send(p, "signup.full");
            return;
        }
        PlayerSnapshot snap = PlayerSnapshot.capture(p);
        if (!plugin.pending().save(id, snap)) {
            plugin.messages().send(p, "signup.closed");
            return;
        }
        signups.put(id, snap);
        Location lobby = plugin.lobbyFor(arena);
        if (lobby != null) p.teleport(lobby);
        plugin.messages().send(p, "signup.joined", "game", plainGameName(),
                "count", signups.size(), "max", capacity());
        plugin.sounds().play(p, "signup");
        refreshBar();
    }

    public void leave(Player p) {
        PlayerSnapshot snap = signups.remove(p.getUniqueId());
        if (snap != null) {
            snap.restore(p);
            plugin.pending().remove(p.getUniqueId());
            plugin.messages().send(p, "signup.left");
            refreshBar();
            return;
        }
        GameSession s = sessionOf(p);
        if (s != null) {
            s.eliminate(p);
            return;
        }
        plugin.messages().send(p, "signup.not-enrolled");
    }

    public boolean adminCancel() {
        if (session != null) {
            session.cancel("admin");
            return true;
        }
        if (phase == Phase.SIGNUP || phase == Phase.COUNTDOWN) {
            notifySignups("end.cancelled");
            resetIdle();
            return true;
        }
        return false;
    }

    public void onQuit(Player p) {
        // La inscripción se conserva en pending.yml: al volver se restaura su estado original.
        signups.remove(p.getUniqueId());
        GameSession s = sessionOf(p);
        if (s != null) s.eliminate(p);
    }

    public void onJoin(Player p) {
        plugin.stats().warm(p.getUniqueId());
        GameSession s = session;
        if (s != null && s.isParticipant(p.getUniqueId())) {
            p.setGameMode(GameMode.SPECTATOR);
            Location back = plugin.lobbyFor(s.arena());
            p.teleport(back != null ? back : s.arena().spawn(0));
            plugin.messages().send(p, "eliminated", "game", s.game().plainName());
            return;
        }
        PlayerSnapshot snap = plugin.pending().get(p.getUniqueId());
        if (snap != null) {
            if (plugin.getConfig().getBoolean("session-recovery", true)) {
                try {
                    snap.restore(p);
                } catch (RuntimeException ex) {
                    plugin.blockRecovery("no se pudo restaurar al jugador " + p.getUniqueId() + ": " + ex.getMessage());
                    plugin.getLogger().severe("El snapshot de " + p.getUniqueId() + " se conserva para reintentar.");
                    return;
                }
                Location home = snap.location();
                if (home == null || home.getWorld() == null || plugin.arenas().anyContaining(home) != null) {
                    Location lobby = plugin.globalLobby();
                    if (lobby != null) p.teleport(lobby);
                }
            }
            plugin.pending().remove(p.getUniqueId());
        }
        plugin.rewards().deliverPending(p);
    }

    public GameSession sessionOf(Player p) {
        GameSession s = session;
        return s != null && s.isParticipant(p.getUniqueId()) ? s : null;
    }

    /** Llamado por GameSession al cerrar una partida (ya restaurada). */
    public void onSessionClosed(MatchResult r) {
        Arena closed = arena;
        session = null;
        resetIdle();

        boolean timedGame = "parkour".equals(r.gameId()) || "dropper".equals(r.gameId());
        boolean noFinisher = r.cancelled() && "timeout".equals(r.reason()) && timedGame;
        if (noFinisher) plugin.messages().broadcast("end.no-finisher", "game", r.gameName());

        for (UUID id : r.participants()) {
            Player p = Bukkit.getPlayer(id);
            boolean won = r.winners().contains(id);
            int position = won ? r.winners().indexOf(id) + 1 : 0;
            boolean rewardable = !r.cancelled() && plugin.games().config(r.gameId()).getBoolean("rewards-enabled", true);

            RewardService.Reward reward = rewardable
                    ? plugin.rewards().grant(r.matchId(), r.gameId(), id, nameOf(id), position) : null;
            if (!r.cancelled()) {
                plugin.stats().recordMatch(id, nameOf(id), r.gameId(), r.matchId(), won,
                        r.scores().getOrDefault(id, 0), reward == null ? 0 : reward.points());
            }
            if (p == null) continue;

            if (r.cancelled()) {
                String key = "timeout".equals(r.reason()) ? (timedGame ? "end.no-finisher" : "end.timeout") : "end.cancelled";
                plugin.messages().send(p, key, "game", r.gameName());
                continue;
            }

            int points = reward == null ? 0 : reward.points();
            if (won) plugin.messages().title(p, "end.winner-title", "end.winner-subtitle", "points", points);
            else plugin.messages().title(p, "end.loser-title", "end.loser-subtitle");
            plugin.sounds().play(p, won ? "victory" : "defeat");

            if (reward != null && (reward.money() > 0 || reward.points() > 0)) {
                reward.moneyPayment().whenComplete((paid, failure) -> plugin.core().runSync(() -> {
                    Player online = Bukkit.getPlayer(id);
                    if (online == null) return;
                    if (failure != null) {
                        plugin.getLogger().warning("Could not confirm the SourceGames reward payment for " + id
                                + ": " + failure.getMessage());
                    }
                    int credited = Boolean.TRUE.equals(paid) ? (int) Math.min(Integer.MAX_VALUE, Math.round(reward.money())) : 0;
                    if (credited > 0 || reward.points() > 0) {
                        plugin.messages().send(online, "rewards.received",
                                "amount", credited, "points", reward.points());
                        plugin.sounds().play(online, "reward");
                    }
                }));
            }
        }

        plugin.audit().match(r.gameName() + " | arena=" + (closed == null ? "-" : closed.name())
                + " | " + (r.cancelled() ? "cancelado:" + r.reason() : "terminado")
                + " | ganador=" + (r.winners().isEmpty() ? "-" : nameOf(r.winners().get(0)))
                + " | tiempo=" + TimeFormat.formatMillis(r.millis()) + " | jugadores=" + r.participants().size());
        boolean timed = "parkour".equals(r.gameId()) || "dropper".equals(r.gameId());
        if (timed && !r.cancelled() && !r.winners().isEmpty() && closed != null) {
            String best = nameOf(r.winners().get(0));
            if (closed.offerRecord(best, r.millis())) {
                plugin.arenas().save();
                plugin.messages().broadcast("end.record", "arena", closed.name(),
                        "time", TimeFormat.formatMillis(r.millis()), "player", best);
            }
        }

        if (!r.cancelled() && !r.winners().isEmpty()) {
            plugin.messages().broadcast("end.winner-broadcast",
                    "winner", nameOf(r.winners().get(0)), "game", r.gameName());
        }
    }

    /** Devuelve a los inscritos en espera su estado original y limpia la lista. */
    private void releaseSignups() {
        for (Map.Entry<UUID, PlayerSnapshot> e : signups.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) e.getValue().restore(p);
            plugin.pending().remove(e.getKey());
        }
        signups.clear();
    }

    private void resetIdle() {
        releaseSignups();
        if (arena != null && session == null && !arena.resetting()) arena.setBusy(false);
        phase = Phase.IDLE;
        arena = null;
        nextIn = rollInterval();
        hideBar();
    }

    private void notifySignups(String key) {
        for (UUID id : new ArrayList<>(signups.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) plugin.messages().send(p, key, "game", plainGameName());
        }
    }

    private int minPlayers() {
        return arena == null ? 2 : plugin.games().config(arena.gameId()).getInt("min-players", 2);
    }

    private int rollInterval() {
        int min = SafetyRules.boundedInt(plugin.getConfig().getInt("events.interval-min-minutes", 15), 15, 1, 240);
        int configuredMax = SafetyRules.boundedInt(plugin.getConfig().getInt("events.interval-max-minutes", 30), 30, 1, 720);
        int max = Math.max(min, configuredMax);
        return (min + random.nextInt(max - min + 1)) * 60;
    }

    private static String nameOf(UUID id) {
        OfflinePlayer op = Bukkit.getOfflinePlayer(id);
        String name = op.getName();
        return name == null ? "?" : name;
    }

    // ---- Barra de progreso ----

    private boolean bossbarEnabled() {
        return plugin.getConfig().getBoolean("bossbar.enabled", true);
    }

    private void showBar() {
        if (!bossbarEnabled()) return;
        for (Player p : Bukkit.getOnlinePlayers()) p.showBossBar(bar);
    }

    private void hideBar() {
        for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(bar);
    }

    private void refreshBar() {
        if (!bossbarEnabled() || phase == Phase.IDLE || arena == null) return;
        String name = plainGameName();
        String text;
        float progress;
        switch (phase) {
            case SIGNUP -> {
                text = "Inscripciones · " + name + " · " + signups.size() + "/" + capacity() + " · " + timer + "s";
                progress = total <= 0 ? 0f : (float) timer / total;
            }
            case COUNTDOWN -> {
                text = "Inicio de " + name + " en " + timer + "s";
                progress = 1f;
            }
            default -> {
                GameSession s = session;
                if (s == null) return;
                int max = Math.max(1, arena.durationSeconds() > 0 ? arena.durationSeconds()
                        : plugin.games().config(arena.gameId()).getInt("max-duration-seconds", 240));
                text = name + " · " + participantCount() + " jugando · " + s.elapsed() + "s";
                progress = 1f - (float) s.elapsed() / max;
            }
        }
        bar.name(Component.text(text));
        bar.progress(Math.max(0f, Math.min(1f, progress)));
    }

    // ---- Accesores para GUI y PlaceholderAPI ----

    public Phase phase() { return phase; }
    public Arena currentArena() { return arena; }
    public GameSession currentSession() { return session; }
    public int secondsLeft() { return timer; }
    public int signupCount() { return signups.size(); }
    public int maxPlayers() { return arena == null ? 0 : capacity(); }

    public int participantCount() {
        GameSession s = session;
        return s != null ? s.aliveCount() : signups.size();
    }

    public String plainGameName() {
        return arena == null ? "-" : plugin.games().plainName(arena.gameId());
    }
}
