package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.games.MiniGame;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Una partida en curso: participantes, estado original, bloques modificados y puntuaciones. */
public final class GameSession {

    private final SourceGamesRuntime plugin;
    private final String matchId = UUID.randomUUID().toString();
    private final Arena arena;
    private final MiniGame game;
    private final Map<UUID, PlayerSnapshot> snapshots = new LinkedHashMap<>();
    private final Set<UUID> alive = new LinkedHashSet<>();
    private final Map<UUID, Integer> scores = new HashMap<>();
    private final Map<Location, BlockData> changes = new LinkedHashMap<>();
    /** Último punto seguro de cada jugador (spawn o destino de teletransporte). */
    private final Map<UUID, Location> lastSafe = new HashMap<>();
    /** Teletransportes propios de la partida (se permiten aunque salgan de la arena). */
    private final Set<UUID> internalTp = new HashSet<>();
    private long startNanos;
    private BukkitTask fallCheck;
    private int elapsed;
    private boolean running;

    public GameSession(SourceGamesRuntime plugin, Arena arena) {
        this.plugin = plugin;
        this.arena = arena;
        this.game = plugin.games().create(arena.gameId(), this);
    }

    public Arena arena() { return arena; }
    public MiniGame game() { return game; }
    public boolean isRunning() { return running; }
    public int elapsed() { return elapsed; }

    /** Inicia la partida. entries: jugador -> estado original (capturado al inscribirse). */
    public void start(Map<UUID, PlayerSnapshot> entries) {
        running = true;
        startNanos = System.nanoTime();
        arena.setBusy(true);
        resetMap = plugin.games().config(arena.gameId()).getBoolean("reset-map", false);
        if (resetMap) {
            arena.setDirty(true);
            plugin.arenas().save();
        }
        List<Player> players = new ArrayList<>();
        for (Map.Entry<UUID, PlayerSnapshot> e : entries.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null) continue;
            snapshots.put(e.getKey(), e.getValue());
            alive.add(e.getKey());
            p.setMetadata("sourcegames:active-session", new FixedMetadataValue(plugin.core(), matchId));
            players.add(p);
        }
        int index = 0;
        for (Player p : players) {
            Location spawn = arena.spawn(index++);
            p.teleport(spawn);
            p.setAllowFlight(false);
            p.setFlying(false);
            lastSafe.put(p.getUniqueId(), spawn);
            game.prepare(p);
        }
        game.onStart();
        fallCheck = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::checkFalls, 5L, 5L);
    }

    /** Llamado cada segundo por EventManager. */
    public void tick() {
        if (!running) return;
        if (arena.world() == null || Bukkit.getWorld(arena.world()) == null) {
            cancel("world");
            return;
        }
        elapsed++;
        game.onSecond(elapsed);
        if (!running) return;
        if (alive.isEmpty()) {
            cancel("empty");
            return;
        }
        int max = arena.durationSeconds() > 0 ? arena.durationSeconds() : game.maxDurationSeconds();
        if (elapsed >= max) {
            List<UUID> winners = game.onTimeLimit();
            if (winners.isEmpty()) cancel("timeout");
            else finish(winners);
        }
    }

    public void eliminate(Player p) {
        if (!running || !alive.remove(p.getUniqueId())) return;
        plugin.messages().send(p, "eliminated", "game", game.plainName());
        plugin.sounds().play(p, "eliminated");
        p.setGameMode(GameMode.SPECTATOR);
        p.removeMetadata("sourcegames:active-session", plugin.core());
        Location back = plugin.lobbyFor(arena);
        p.teleport(back != null ? back : arena.spawn(0));
        if (game.endsWhenOneLeft() && alive.size() <= 1) {
            finishSoon(List.copyOf(alive));
        }
    }

    public void finish(List<UUID> winners) {
        close(winners, false, "finish");
    }

    public void finishSoon(List<UUID> winners) {
        List<UUID> copy = List.copyOf(winners);
        Bukkit.getScheduler().runTask(plugin.core(), () -> finish(copy));
    }

    public void cancel(String reason) {
        close(List.of(), true, reason);
    }

    /** Este juego regenera el mapa al terminar (reset-map en games/<juego>.yml). */
    private boolean resetMap;

    private void close(List<UUID> winners, boolean cancelled, String reason) {
        if (!running) return;
        running = false;
        if (fallCheck != null) fallCheck.cancel();
        // La limpieza del minijuego nunca debe impedir restaurar inventarios, estados o bloques.
        // Un error de un minijuego no puede dejar jugadores atrapados ni la arena bloqueada.
        try {
            game.onCleanup();
        } catch (Throwable ex) {
            plugin.getLogger().severe("Error limpiando el minijuego " + game.id()
                    + "; se continuará con la restauración: " + ex);
        }

        List<UUID> participants = new ArrayList<>(snapshots.keySet());
        for (UUID participant : participants) {
            Player online = Bukkit.getPlayer(participant);
            if (online != null) online.removeMetadata("sourcegames:active-session", plugin.core());
        }
        Map<UUID, Integer> finalScores = new HashMap<>(scores);
        try {
            restoreAll();
        } catch (Throwable ex) {
            plugin.getLogger().severe("Error restaurando el estado de la partida " + game.id()
                    + "; se intentará restaurar individualmente a los jugadores: " + ex);
            // Respaldo de seguridad: aunque falle la restauración del mapa, no se retienen
            // inventarios, armadura, experiencia ni modos de juego de los participantes.
            for (Map.Entry<UUID, PlayerSnapshot> entry : new ArrayList<>(snapshots.entrySet())) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player == null) continue;
                try {
                    entry.getValue().restore(player);
                    plugin.pending().remove(entry.getKey());
                } catch (Throwable restoreError) {
                    plugin.getLogger().severe("No se pudo restaurar al jugador " + entry.getKey()
                            + "; su respaldo queda pendiente: " + restoreError);
                }
            }
            // No reutilizar ninguna arena hasta recuperar el journal: la escritura puede haber
            // quedado incompleta y no debe mezclarse con nuevas partidas.
            plugin.blockRecovery("falló la restauración de la sesión " + game.id());
            arena.setBusy(true);
            arena.setResetting(true);
        }
        plugin.events().onSessionClosed(new MatchResult(
                matchId, game.id(), game.plainName(), List.copyOf(winners), List.copyOf(participants),
                finalScores, cancelled, reason, elapsed, elapsedMillis()));
    }

    private void restoreAll() {
        Map<Location, BlockData> unrestored = new java.util.LinkedHashMap<>();
        for (Map.Entry<Location, BlockData> entry : changes.entrySet()) {
            Location loc = entry.getKey();
            org.bukkit.World live = loc.getWorld() == null ? null : Bukkit.getWorld(loc.getWorld().getName());
            if (live != null) {
                live.getBlockAt(loc).setBlockData(entry.getValue(), false);
            } else {
                unrestored.put(loc, entry.getValue());
            }
        }
        changes.clear();

        boolean deferMapRestore = false;
        if (unrestored.isEmpty()) {
            if (!plugin.journal().clearSession()) {
                // No reutilizar otras arenas mientras el journal anterior siga en disco.
                arena.setBusy(true);
                arena.setResetting(true);
                deferMapRestore = true;
            }
        } else {
            plugin.getLogger().warning(unrestored.size() + " bloques de un mundo descargado quedan pendientes de restaurar.");
            arena.setBusy(true);
            arena.setResetting(true);
            plugin.journal().saveNow(unrestored, () -> {
                if (resetMap) {
                    restoreMapWhenSafe();
                } else {
                    arena.setDirty(false);
                    arena.setResetting(false);
                    arena.setBusy(false);
                    plugin.arenas().save();
                }
            });
            deferMapRestore = true;
        }

        for (Map.Entry<UUID, PlayerSnapshot> entry : snapshots.entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null) continue; // se restaurará al volver a entrar (PendingStore)
            PlayerSnapshot snap = entry.getValue();
            snap.restore(p);
            afterMatch(p, snap);
            plugin.pending().remove(entry.getKey());
        }
        snapshots.clear();
        alive.clear();
        scores.clear();
        if (!deferMapRestore) {
            if (resetMap) {
                plugin.maps().restore(arena, plugin.isShuttingDown(), null);
            } else {
                arena.setBusy(false);
            }
        }
    }

    /**
     * No restaurar millones de bloques sincrónicamente durante onDisable. El flag dirty ya está
     * persistido y el arranque siguiente hará la restauración después del journal.
     */
    private void restoreMapWhenSafe() {
        if (plugin.isShuttingDown()) {
            arena.setDirty(true);
            arena.setResetting(true);
            arena.setBusy(true);
            plugin.arenas().save();
        } else {
            plugin.maps().restore(arena, false, null);
        }
    }

    /** Guarda el estado previo de una posición (para colocaciones). */
    public void recordData(org.bukkit.Location loc, BlockData data) {
        changes.putIfAbsent(loc.clone(), data.clone());
        plugin.journal().sessionChanged(changes);
    }

    public void recordBlock(Block block) {
        changes.putIfAbsent(block.getLocation(), block.getBlockData().clone());
        plugin.journal().sessionChanged(changes);
    }

    public int addScore(UUID id, int delta) {
        return scores.merge(id, delta, Integer::sum);
    }

    public int score(UUID id) {
        return scores.getOrDefault(id, 0);
    }

    /** Devuelve al jugador con más puntos, o lista vacía si hay empate. */
    public List<UUID> topScorers() {
        int max = Integer.MIN_VALUE;
        for (UUID id : snapshots.keySet()) max = Math.max(max, score(id));
        List<UUID> top = new ArrayList<>();
        for (UUID id : snapshots.keySet()) {
            if (score(id) == max) top.add(id);
        }
        return top.size() == 1 ? top : List.of();
    }

    public boolean isAlive(UUID id) { return alive.contains(id); }
    public boolean isParticipant(UUID id) { return snapshots.containsKey(id); }
    public List<UUID> aliveIds() { return List.copyOf(alive); }
    public int aliveCount() { return alive.size(); }

    /**
     * Destino al terminar (config match.return-to):
     * original: vuelve a su posición original si estaba fuera de la arena; si no (o estaba dentro),
     *           aplica match.fallback (lobby general, o ejecuta match.command como el jugador).
     * lobby:    lobby general.
     * spawn:    spawn del servidor.
     */
    private void afterMatch(Player p, PlayerSnapshot snap) {
        String mode = plugin.getConfig().getString("match.return-to", "original").toLowerCase(java.util.Locale.ROOT);
        switch (mode) {
            case "lobby" -> goTo(p, plugin.globalLobby());
            case "spawn" -> p.teleport(Bukkit.getWorlds().get(0).getSpawnLocation());
            default -> {
                Location home = snap.location();
                boolean outside = home != null && home.getWorld() != null && !arena.contains(home);
                if (!outside) fallback(p);
            }
        }
    }

    private void fallback(Player p) {
        String mode = plugin.getConfig().getString("match.fallback", "lobby").toLowerCase(java.util.Locale.ROOT);
        if ("command".equals(mode)) {
            String cmd = plugin.getConfig().getString("match.command", "spawn").trim();
            if (cmd.startsWith("/")) cmd = cmd.substring(1);
            if (!cmd.isEmpty()) {
                p.performCommand(cmd);
                return;
            }
        }
        goTo(p, plugin.globalLobby());
    }

    private void goTo(Player p, Location target) {
        if (target == null) {
            plugin.messages().send(p, "match.no-lobby");
            return;
        }
        p.teleport(target);
    }

    public long elapsedMillis() {
        return startNanos == 0 ? 0 : (System.nanoTime() - startNanos) / 1_000_000L;
    }

    /** Teletransporte propio de la partida: el listener no lo bloquea. */
    public void teleportInternal(Player p, Location to) {
        internalTp.add(p.getUniqueId());
        try {
            p.teleport(to);
        } finally {
            internalTp.remove(p.getUniqueId());
        }
    }

    public boolean isInternalTeleport(UUID id) {
        return internalTp.contains(id);
    }

    /** Marca el último punto seguro del jugador (al teletransportarse). */
    public void markSafe(UUID id, Location where) {
        lastSafe.put(id, where.clone());
    }

    /**
     * Caídas: en el mundo de la arena se aplica onFall. En otro mundo (teletransporte entre mapas),
     * si el jugador cae al vacío vuelve a su último punto seguro.
     */
    private void checkFalls() {
        if (!running) return;
        for (UUID id : new ArrayList<>(alive)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !p.isOnline()) continue;
            Location l = p.getLocation();
            if (l.getWorld() == null) continue;
            if (l.getWorld().getName().equals(arena.world())) {
                if (l.getY() < arena.floorY() - 1) {
                    game.onFall(p);
                    continue;
                }
                Block below = l.getWorld().getBlockAt(l.getBlockX(), l.getBlockY() - 1, l.getBlockZ());
                if (arena.isHazard(below)) game.onHazard(p);
            } else if (l.getY() < l.getWorld().getMinHeight() - 5) {
                p.setFallDistance(0f);
                p.setVelocity(new org.bukkit.util.Vector());
                teleportInternal(p, lastSafe.getOrDefault(id, arena.spawn(0)));
            }
        }
        game.onPulse();
    }

}
