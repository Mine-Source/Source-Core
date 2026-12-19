package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.GameMode;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.util.Vector;

/** Sumo: sin daño, sólo empujes. Caer de la plataforma elimina al jugador. */
public final class SumoGame extends MiniGame {

    private final double multiplier;

    public SumoGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        super(plugin, session, cfg);
        this.multiplier = cfg.getDouble("knockback-multiplier", 1.6);
    }

    @Override
    public String id() { return "sumo"; }

    @Override
    public void prepare(Player p) {
        p.setGameMode(GameMode.SURVIVAL);
        p.getInventory().clear();
        p.setFoodLevel(20);
        p.setSaturation(20f);
    }

    @Override
    public void onAttack(Player attacker, Player victim, EntityDamageByEntityEvent e) {
        e.setCancelled(true);
        Vector push = victim.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0);
        if (push.lengthSquared() < 1.0E-4) push = attacker.getLocation().getDirection().setY(0);
        if (push.lengthSquared() < 1.0E-4) return;
        push.normalize().multiply(multiplier).setY(0.4);
        victim.setVelocity(push);
    }
}
