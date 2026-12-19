package dev.sourcecore.games.games;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Base de todos los minijuegos. Cada uno sólo implementa sus mecánicas: la sesión se encarga
 * de estado, restauración, recompensas y cierre. Los valores por defecto son seguros:
 * sin PvP, sin daño ambiental y sin modificar bloques.
 */
public abstract class MiniGame {

    protected final SourceGamesRuntime plugin;
    protected final GameSession session;
    protected final ConfigurationSection cfg;

    protected MiniGame(SourceGamesRuntime plugin, GameSession session, ConfigurationSection cfg) {
        this.plugin = plugin;
        this.session = session;
        this.cfg = cfg;
    }

    public abstract String id();

    public int minPlayers() { return cfg.getInt("min-players", 2); }
    public int maxPlayers() { return cfg.getInt("max-players", 8); }
    public int maxDurationSeconds() { return cfg.getInt("max-duration-seconds", 240); }
    public boolean rewardsEnabled() { return cfg.getBoolean("rewards-enabled", true); }
    public String displayName() { return cfg.getString("name", id()); }
    public String plainName() { return plugin.messages().plain(displayName()); }

    /** Si true, la partida termina cuando queda un solo jugador vivo. */
    public boolean endsWhenOneLeft() { return true; }

    /** Estado del jugador al empezar o reaparecer (ya teletransportado). */
    public void prepare(Player p) {}

    public void onStart() {}

    public void onSecond(int elapsed) {}

    public void onMove(Player p, PlayerMoveEvent e) {}

    /** PvP: por defecto cancelado. */
    public void onAttack(Player attacker, Player victim, EntityDamageByEntityEvent e) {
        e.setCancelled(true);
    }

    /** Caídas, fuego, asfixia, etc. por defecto cancelado. */
    public void onEnvironmentDamage(Player p, EntityDamageEvent e) {
        e.setCancelled(true);
    }

    /** Romper bloques: sólo si allow-block-break está activado en games/<id>.yml. Se restaura al terminar. */
    public void onBlockBreak(Player p, BlockBreakEvent e) {
        if (!cfg.getBoolean("allow-block-break", false)) {
            e.setCancelled(true);
            return;
        }
        session.recordBlock(e.getBlock());
    }

    /** Poner bloques: sólo si allow-block-place está activado en games/<id>.yml. Se restaura al terminar. */
    public void onBlockPlace(Player p, BlockPlaceEvent e) {
        if (!cfg.getBoolean("allow-block-place", false)) {
            e.setCancelled(true);
            return;
        }
        session.recordData(e.getBlockPlaced().getLocation(), e.getBlockReplacedState().getBlockData());
    }

    public void onDeath(Player p, PlayerDeathEvent e) {
        e.getDrops().clear();
        session.eliminate(p);
    }

    public void onRespawn(Player p, PlayerRespawnEvent e) {
        e.setRespawnLocation(session.arena().spawn(0));
    }

    /** Se llama cuando el jugador cae por debajo del suelo de la arena. */
    public void onFall(Player p) {
        session.eliminate(p);
    }

    /** Ganadores al agotarse el tiempo. Lista vacía = empate o sin ganador. */
    public List<UUID> onTimeLimit() {
        return List.of();
    }

    public void onCleanup() {}

    /** Se llama cada 5 ticks mientras la partida corre (para mecánicas por tiempo, como TNT Run). */
    public void onPulse() {}

    private final Map<UUID, Long> lastHazard = new HashMap<>();

    /** Jugador sobre un bloque peligroso: aplica on-hazard de games/<id>.yml (con pausa de 1 s). */
    public void onHazard(Player p) {
        long now = System.currentTimeMillis();
        Long last = lastHazard.get(p.getUniqueId());
        if (last != null && now - last < 1000L) return;
        lastHazard.put(p.getUniqueId(), now);
        alert(p, "alert.hazard", "hazard");
        applyPenalty(p, cfg.getString("on-hazard", "none"));
    }

    /** Castigo: checkpoint (último punto de control), spawn (inicio), eliminate o none. */
    protected void applyPenalty(Player p, String action) {
        switch (action) {
            case "checkpoint" -> resetTo(p, checkpointFor(p));
            case "spawn" -> resetTo(p, session.arena().spawn(0));
            case "eliminate" -> session.eliminate(p);
            default -> { }
        }
    }

    /** Aviso en la barra de acción con sonido. */
    protected void alert(Player p, String key, String sound, Object... kv) {
        plugin.alerts().actionbar(p, key, sound, kv);
    }

    /** Aviso grande en pantalla con sonido. */
    protected void titled(Player p, String titleKey, String subKey, String sound, Object... kv) {
        plugin.alerts().title(p, titleKey, subKey, sound, kv);
    }

    /** Último punto de control del jugador. Por defecto, el inicio. */
    protected Location checkpointFor(Player p) {
        return session.arena().spawn(0);
    }

    /** Teletransporta y limpia la caída y la velocidad. */
    protected void resetTo(Player p, Location target) {
        p.setFallDistance(0f);
        p.setVelocity(new org.bukkit.util.Vector());
        p.teleport(target);
    }

    protected static boolean sameWorld(Location a, Location b) {
        return a.getWorld() != null && a.getWorld().equals(b.getWorld());
    }
}
