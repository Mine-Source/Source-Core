package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.UUID;
import java.util.Set;

/** TNT Run: el suelo bajo los jugadores desaparece tras un breve retraso. Último en pie gana. */
public final class TntRunGame extends MiniGame {

    private final Set<Location> scheduled = new HashSet<>();
    private final long breakDelay;

    public TntRunGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
        this.breakDelay = cfg.getLong("break-delay-ticks", 10L);
    }

    @Override
    public String id() { return "tntrun"; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        p.setFoodLevel(20);
        p.setSaturation(20f);
    }

    /** Cada 5 ticks, el bloque bajo cada jugador vivo se programa para desaparecer (esté quieto o no). */
    @Override
    public void onPulse() {
        for (UUID id : session.aliveIds()) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            Block below = p.getLocation().clone().subtract(0, 0.2, 0).getBlock();
            if (below.getType().isAir() || !session.arena().contains(below.getLocation())) continue;

            Location key = below.getLocation().toBlockLocation();
            if (!scheduled.add(key)) continue;

            Bukkit.getScheduler().runTaskLater(plugin.core(), () -> {
                scheduled.remove(key);
                if (!session.isRunning()) return;
                Block target = key.getBlock();
                if (!target.getType().isAir()) {
                    session.recordBlock(target);
                    target.setType(Material.AIR, false);
                }
            }, breakDelay);
        }
    }
}
