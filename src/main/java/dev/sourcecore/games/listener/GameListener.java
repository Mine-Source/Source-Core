package dev.sourcecore.games.listener;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.core.GameSession;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Reenvía eventos a la partida del jugador, protege lobbies y arenas, y aplica teletransportes. */
public final class GameListener implements Listener {

    /** Tiempo mínimo entre dos teletransportes del mismo jugador (evita bucles). */
    private static final long WARP_COOLDOWN_MS = 2000L;
    /** Caída en el lobby por debajo de este margen -> vuelve al lobby. */
    private static final double LOBBY_VOID_MARGIN = 12.0;

    private final SourceGamesRuntime plugin;
    private final Map<UUID, Long> warpCooldown = new HashMap<>();

    public GameListener(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    private boolean lobbySafe(Location loc) {
        return plugin.getConfig().getBoolean("lobby.safe", true) && plugin.lobbyAt(loc) != null;
    }

    // ---------- Movimiento ----------

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        GameSession s = plugin.events().sessionOf(p);
        if (s == null) {
            returnToLobbyIfFell(e);
            return;
        }
        if (!s.isAlive(p.getUniqueId())) return;
        if (tryWarp(s, p, e.getTo())) return;
        s.game().onMove(p, e);
    }

    /** Fuera de partida, caer al vacío en un lobby devuelve al jugador al lobby al instante. */
    private void returnToLobbyIfFell(PlayerMoveEvent e) {
        Location to = e.getTo();
        if (to == null || to.getY() >= e.getFrom().getY()) return;
        Location lobby = plugin.lobbyAt(to);
        if (lobby != null && to.getY() < lobby.getY() - LOBBY_VOID_MARGIN) {
            e.getPlayer().setFallDistance(0f);
            e.getPlayer().teleport(lobby);
        }
    }

    /** Si el jugador pisa un teletransporte de la arena, aparece en el destino. */
    private boolean tryWarp(GameSession s, Player p, Location to) {
        if (to == null || s.arena().warps().isEmpty()) return false;
        long now = System.currentTimeMillis();
        Long last = warpCooldown.get(p.getUniqueId());
        if (last != null && now - last < WARP_COOLDOWN_MS) return false;

        for (Arena.Warp w : s.arena().warps()) {
            Location from = w.from();
            if (from.getWorld() == null || !from.getWorld().equals(to.getWorld())) continue;
            double dx = to.getX() - from.getX();
            double dz = to.getZ() - from.getZ();
            double dy = Math.abs(to.getY() - from.getY());
            if (dx * dx + dz * dz <= w.radius() * w.radius() && dy <= 1.5) {
                warpCooldown.put(p.getUniqueId(), now);
                Location target = w.to().clone();
                target.setYaw(to.getYaw());
                target.setPitch(to.getPitch());
                p.setVelocity(new Vector());
                p.setFallDistance(0f);
                s.teleportInternal(p, target);
                s.markSafe(p.getUniqueId(), target);
                plugin.sounds().play(p, "notify");
                return true;
            }
        }
        return false;
    }

    // ---------- Daño, combate y comida ----------

    @EventHandler
    public void onAttack(EntityDamageByEntityEvent e) {
        if (e.isCancelled()) return;
        if (!(e.getEntity() instanceof Player victim)) {
            if (e.getEntity() instanceof org.bukkit.entity.ArmorStand && e.getDamager() instanceof Player dp
                    && restrictedAt(dp, e.getEntity().getLocation())) {
                e.setCancelled(true);
            }
            return;
        }
        Player attacker = attackerOf(e);
        GameSession vs = plugin.events().sessionOf(victim);
        GameSession as = attacker == null ? null : plugin.events().sessionOf(attacker);

        if (vs == null && as == null) {
            if (lobbySafe(victim.getLocation())) e.setCancelled(true);
            return;
        }
        boolean sameMatch = vs != null && vs == as;
        if (!sameMatch
                || !vs.isAlive(victim.getUniqueId())
                || !vs.isAlive(attacker.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        vs.game().onAttack(attacker, victim, e);
    }

    @EventHandler
    public void onEnvironmentDamage(EntityDamageEvent e) {
        if (e instanceof EntityDamageByEntityEvent) return;
        if (!(e.getEntity() instanceof Player p)) return;
        GameSession s = plugin.events().sessionOf(p);
        if (s == null) {
            if (lobbySafe(p.getLocation())) e.setCancelled(true);
            return;
        }
        if (!s.isAlive(p.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        s.game().onEnvironmentDamage(p, e);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        GameSession s = plugin.events().sessionOf(e.getEntity());
        if (s == null) return;
        s.game().onDeath(e.getEntity(), e);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        GameSession s = plugin.events().sessionOf(e.getPlayer());
        if (s == null) return;
        s.game().onRespawn(e.getPlayer(), e);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (plugin.events().sessionOf(p) != null || lobbySafe(p.getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        Player p = e.getPlayer();
        if (plugin.events().sessionOf(p) != null || lobbySafe(p.getLocation())) {
            e.setCancelled(true);
        }
    }

    // ---------- Bloques ----------

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (isAdminBuilder(p)) return;
        GameSession s = plugin.events().sessionOf(p);
        if (s == null) {
            if (protectedHere(e.getBlock().getLocation())) e.setCancelled(true);
            return;
        }
        if (!s.isAlive(p.getUniqueId()) || !s.arena().contains(e.getBlock().getLocation())) {
            e.setCancelled(true);
            return;
        }
        s.game().onBlockBreak(p, e);
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (isAdminBuilder(p)) return;
        GameSession s = plugin.events().sessionOf(p);
        if (s == null) {
            if (protectedHere(e.getBlockPlaced().getLocation())) e.setCancelled(true);
            return;
        }
        if (!s.isAlive(p.getUniqueId()) || !s.arena().contains(e.getBlockPlaced().getLocation())) {
            e.setCancelled(true);
            return;
        }
        s.game().onBlockPlace(p, e);
    }

    /** Arena o lobby protegido (fuera de partida). */
    private boolean protectedHere(Location loc) {
        return plugin.arenas().anyContaining(loc) != null || plugin.inProtectedLobby(loc);
    }

    /** El admin puede construir libremente cuando no está jugando (para armar suelos y arenas). */
    private boolean isAdminBuilder(Player p) {
        return p.hasPermission("sourcecore.games.admin") && plugin.events().sessionOf(p) == null;
    }

    // ---------- Conexión y salida ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        plugin.stats().warm(e.getPlayer().getUniqueId());
        plugin.events().onJoin(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        warpCooldown.remove(e.getPlayer().getUniqueId());
        plugin.events().onQuit(e.getPlayer());
    }

    private static Player attackerOf(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player p) return p;
        if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) return p;
        return null;
    }

    // ---------- Seguridad durante partidas y en lobbies ----------

    /** Bloquea camas, cofres y similares (cambian el punto de reaparición o dan acceso a inventarios). */
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Player p = e.getPlayer();
        if (isAdminBuilder(p)) return;
        boolean inZone = plugin.events().sessionOf(p) != null || lobbySafe(p.getLocation());
        if (!inZone) return;
        Block b = e.getClickedBlock();
        if (Tag.BEDS.isTagged(b.getType()) || b.getType() == Material.RESPAWN_ANCHOR
                || b.getState() instanceof InventoryHolder || workstation(b.getType())) {
            e.setCancelled(true);
        }
    }

    /** Durante una partida solo se permiten los comandos de /games (los admins quedan exentos). */
    @EventHandler
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (p.hasPermission("sourcecore.games.admin") || plugin.events().sessionOf(p) == null) return;
        String root = commandRoot(e.getMessage());
        boolean listedMode = "listed".equalsIgnoreCase(plugin.getConfig().getString("match-commands.mode", "all"));
        boolean denied = lowerList("match-commands.blocked").contains(root)
                || (!listedMode && !lowerList("match-commands.allowed").contains(root));
        if (!denied) return;
        e.setCancelled(true);
        plugin.messages().send(p, "blocked");
    }

    /** Nombre del comando sin barra, en minúsculas y sin prefijo de plugin (plugin:comando). */
    private static String commandRoot(String message) {
        String m = message.startsWith("/") ? message.substring(1) : message;
        String token = m.trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        int colon = token.indexOf(':');
        return colon >= 0 ? token.substring(colon + 1) : token;
    }

    private List<String> lowerList(String path) {
        List<String> out = new ArrayList<>();
        for (String name : plugin.getConfig().getStringList(path)) {
            out.add(name.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /**
     * Un jugador en partida no puede salir de la arena por comandos, plugins, perlas de ender
     * o portales. Solo se permiten los teletransportes de la propia partida y los destinos de warp.
     */
    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        GameSession s = plugin.events().sessionOf(p);
        if (s == null || !s.isRunning() || !s.isAlive(p.getUniqueId())) return;
        if (s.isInternalTeleport(p.getUniqueId())) return;
        Location to = e.getTo();
        // Política fail-closed: durante una partida solo se permiten destinos dentro de la arena
        // o en un warp configurado. No depender de una lista de causas que puede quedar obsoleta
        // cuando Paper/Bukkit o un plugin añadan nuevas formas de teletransporte.
        if (to == null || !s.arena().contains(to)) {
            e.setCancelled(true);
            plugin.messages().send(p, "blocked");
        }
    }

    /** Mesas, yunques, cofre de ender y similares: no se pueden usar dentro de partida o zonas protegidas. */
    private static boolean workstation(Material m) {
        String n = m.name();
        return n.contains("TABLE") || n.contains("ANVIL") || n.equals("ENDER_CHEST")
                || n.equals("GRINDSTONE") || n.equals("LOOM") || n.equals("STONECUTTER");
    }

    /** Un jugador no puede colocar, romper o usar cosas en esa posición (salvo admins fuera de partida). */
    private boolean restrictedAt(Player p, Location loc) {
        if (isAdminBuilder(p)) return false;
        if (plugin.events().sessionOf(p) != null) return true;
        return protectedHere(loc);
    }

    /** Cubos de agua y lava: no pasan por BlockPlace, así que se controlan aparte. */
    @EventHandler
    public void onBucketEmpty(org.bukkit.event.player.PlayerBucketEmptyEvent e) {
        Location at = e.getBlockClicked().getRelative(e.getBlockFace()).getLocation();
        if (restrictedAt(e.getPlayer(), at)) e.setCancelled(true);
    }

    @EventHandler
    public void onBucketFill(org.bukkit.event.player.PlayerBucketFillEvent e) {
        if (restrictedAt(e.getPlayer(), e.getBlockClicked().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onHangingPlace(org.bukkit.event.hanging.HangingPlaceEvent e) {
        if (e.getPlayer() != null && restrictedAt(e.getPlayer(), e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onHangingBreak(org.bukkit.event.hanging.HangingBreakByEntityEvent e) {
        if (e.getRemover() instanceof Player p && restrictedAt(p, e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityPlace(org.bukkit.event.entity.EntityPlaceEvent e) {
        if (e.getPlayer() != null && restrictedAt(e.getPlayer(), e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityInteract(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        org.bukkit.entity.Entity en = e.getRightClicked();
        if ((en instanceof org.bukkit.entity.ItemFrame || en instanceof org.bukkit.entity.ArmorStand)
                && restrictedAt(e.getPlayer(), en.getLocation())) {
            e.setCancelled(true);
        }
    }
}
