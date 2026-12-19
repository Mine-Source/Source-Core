package dev.sourcecore.games.listener;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;

/** Dentro de las arenas no aparecen mobs, no hay explosiones, fuego ni cambios de bloque por entidades. */
public final class ArenaGuardListener implements Listener {

    private final SourceGamesRuntime plugin;

    public ArenaGuardListener(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    private boolean inArena(Location loc) {
        return loc != null && plugin.arenas().anyContaining(loc) != null;
    }

    @EventHandler
    public void onSpawn(CreatureSpawnEvent e) {
        if (inArena(e.getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (inArena(e.getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onIgnite(BlockIgniteEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onBurn(BlockBurnEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onSpread(BlockSpreadEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onFade(BlockFadeEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onForm(BlockFormEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onGrow(BlockGrowEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onFlow(BlockFromToEvent e) {
        if (inArena(e.getBlock().getLocation()) || inArena(e.getToBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (pistonTouchesArena(e.getBlock().getLocation(), e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    @EventHandler
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (pistonTouchesArena(e.getBlock().getLocation(), e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    private boolean pistonTouchesArena(Location piston, java.util.List<org.bukkit.block.Block> moved,
                                       org.bukkit.block.BlockFace direction) {
        if (inArena(piston)) return true;
        for (org.bukkit.block.Block block : moved) {
            if (inArena(block.getLocation())
                    || inArena(block.getRelative(direction).getLocation())
                    || inArena(block.getRelative(direction.getOppositeFace()).getLocation())) return true;
        }
        return false;
    }

    @EventHandler
    public void onVehicle(VehicleCreateEvent e) {
        if (inArena(e.getVehicle().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityBlock(EntityChangeBlockEvent e) {
        if (inArena(e.getBlock().getLocation())) e.setCancelled(true);
    }
}
