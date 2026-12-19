package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.UUID;

/** Dropper: caer por los obstáculos hasta la zona de aterrizaje (arena.exit). Caer al vacío reinicia en la cima. */
public final class DropperGame extends MiniGame {

    public DropperGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
    }

    @Override
    public String id() { return "dropper"; }

    @Override
    public boolean endsWhenOneLeft() { return false; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        p.setAllowFlight(false);
        p.setFlying(false);
    }

    @Override
    public void onMove(Player p, PlayerMoveEvent e) {
        Location to = e.getTo();
        Location exit = session.arena().exit();
        if (to == null || exit == null || !sameWorld(exit, to)) return;
        if (exit.distanceSquared(to) <= 9 && session.isRunning()) {
            session.finishSoon(List.of(p.getUniqueId()));
        }
    }

    @Override
    public void onFall(Player p) {
        applyPenalty(p, cfg.getString("fall-action", "spawn"));
    }

    @Override
    public List<UUID> onTimeLimit() {
        return List.of();
    }
}
