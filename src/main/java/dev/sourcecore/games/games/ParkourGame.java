package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Parkour Race: el primero en llegar a la meta (arena.exit) gana.
 * Los checkpoints se activan en orden: al tocar uno (con aviso y holograma), la caída vuelve a él.
 * Sin checkpoint alcanzado, la caída vuelve al inicio.
 */
public final class ParkourGame extends MiniGame {

    /** Último checkpoint alcanzado por jugador (Location). */
    private final Map<UUID, Location> checkpoints = new HashMap<>();
    /** Número del último checkpoint alcanzado (1-based). 0 = inicio. */
    private final Map<UUID, Integer> lastCheckpoint = new HashMap<>();

    public ParkourGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
    }

    @Override
    public String id() { return "parkour"; }

    @Override
    public boolean endsWhenOneLeft() { return false; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        p.setAllowFlight(false);
        p.setFlying(false);
        checkpoints.put(p.getUniqueId(), p.getLocation().clone());
        lastCheckpoint.put(p.getUniqueId(), 0);
    }

    @Override
    public void onMove(Player p, PlayerMoveEvent e) {
        Location to = e.getTo();
        if (to == null) return;
        List<Location> cps = session.arena().checkpoints();
        for (int i = 0; i < cps.size(); i++) {
            Location cp = cps.get(i);
            if (!sameWorld(cp, to) || cp.distanceSquared(to) > 4) continue;
            int number = i + 1;
            if (number > lastCheckpoint.getOrDefault(p.getUniqueId(), 0)) {
                lastCheckpoint.put(p.getUniqueId(), number);
                checkpoints.put(p.getUniqueId(), cp.clone());
                titled(p, "alert.checkpoint.title", "alert.checkpoint.subtitle", "checkpoint", "index", number);
            }
        }

        Location exit = session.arena().exit();
        if (exit != null && sameWorld(exit, to) && exit.distanceSquared(to) <= 4 && session.isRunning()) {
            session.finishSoon(List.of(p.getUniqueId()));
        }
    }

    @Override
    public void onFall(Player p) {
        applyPenalty(p, cfg.getString("fall-action", "checkpoint"));
    }

    @Override
    protected void applyPenalty(Player p, String action) {
        if (!"checkpoint".equals(action)) {
            super.applyPenalty(p, action);
            return;
        }
        int number = lastCheckpoint.getOrDefault(p.getUniqueId(), 0);
        resetTo(p, checkpointFor(p));
        alert(p, number == 0 ? "alert.return-start" : "alert.return-checkpoint", "checkpoint", "index", number);
    }

    @Override
    protected Location checkpointFor(Player p) {
        return checkpoints.getOrDefault(p.getUniqueId(), session.arena().spawn(0));
    }

    @Override
    public List<UUID> onTimeLimit() {
        return List.of();
    }
}
