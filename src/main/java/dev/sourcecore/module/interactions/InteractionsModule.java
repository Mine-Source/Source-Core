package dev.sourcecore.module.interactions;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.Platform;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Sentarse con clic derecho en escaleras y losas. Cada asiento es un ArmorStand invisible, marcador,
 * no persistente (nunca se guarda en disco) y se limpia al bajar, desconectarse, morir, teletransportarse,
 * romperse el bloque o apagarse el servidor.
 */
public final class InteractionsModule extends AbstractModule implements Listener {

    /** Posición de asiento: el mundo forma parte de la clave, dos mundos nunca comparten bloqueo. */
    private record SeatPos(UUID world, long pos) {
    }

    private record Seat(UUID stand, Location blockCenter, SeatPos pos) {
    }

    private static final Set<Material> UNSAFE_FLOORS = EnumSet.of(
            Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.POINTED_DRIPSTONE, Material.POWDER_SNOW);
    private static final Set<Material> UNSAFE_SPACE = EnumSet.of(
            Material.FIRE, Material.SOUL_FIRE, Material.WITHER_ROSE, Material.SWEET_BERRY_BUSH,
            Material.POWDER_SNOW, Material.NETHER_PORTAL, Material.END_PORTAL, Material.END_GATEWAY);

    private final NamespacedKey seatKey;
    private final Map<UUID, Seat> seats = new HashMap<>();
    private final Map<String, String> warnedConfigValues = new HashMap<>();
    private final Set<SeatPos> occupied = new HashSet<>();
    private final Set<Material> extra = new HashSet<>();

    public InteractionsModule(SourceCorePlugin plugin) {
        super(plugin, "interactions");
        this.seatKey = new NamespacedKey(plugin, "seat");
    }

    @Override
    protected void start() {
        loadExtra();
        listen(this);
        repeat(this::validateSeats, 10L, 10L);
    }

    @Override
    protected void stop() {
        for (UUID id : new ArrayList<>(seats.keySet())) {
            try {
                release(id, true);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("No se pudo liberar el asiento de " + id + " durante el apagado: " + ex.getMessage());
            }
        }
        seats.clear();
        occupied.clear();
        extra.clear();
    }

    @Override
    public void reload() {
        loadExtra();
    }

    private double boundedDouble(String path, double fallback, double min, double max) {
        Object raw = plugin.configs().get("config.yml").get(path);
        if (raw == null) {
            warnedConfigValues.remove(path);
            return fallback;
        }
        if (!(raw instanceof Number number)) {
            warnConfig(path, raw, "debe ser numérico; se usa " + fallback + ".");
            return fallback;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value)) {
            warnConfig(path, raw, "no es finito; se usa " + fallback + ".");
            return fallback;
        }
        double bounded = Math.max(min, Math.min(max, value));
        if (bounded != value) {
            warnConfig(path, raw, "fuera de rango; se limita a [" + min + ", " + max + "].");
        } else {
            warnedConfigValues.remove(path);
        }
        return bounded;
    }

    private void warnConfig(String path, Object raw, String reason) {
        String signature = String.valueOf(raw) + "|" + reason;
        if (!signature.equals(warnedConfigValues.put(path, signature))) {
            plugin.getLogger().warning("config.yml: '" + path + "' " + reason);
        }
    }

    private void loadExtra() {
        extra.clear();
        for (String name : plugin.configs().get("config.yml").getStringList("interactions.sit.extra-materials")) {
            Material material = Material.matchMaterial(name);
            if (material != null && material.isBlock() && material.isSolid() && !material.isAir()) {
                extra.add(material);
            } else {
                plugin.getLogger().warning("interactions.sit.extra-materials: material inválido '" + name + "'");
            }
        }
    }

    public boolean isSitting(Player player) {
        return seats.containsKey(player.getUniqueId());
    }

    /** Hay espacio libre (no sólido ni líquido) para un jugador sentado: los dos bloques sobre el asiento. */
    private static boolean safeSpace(Block block) {
        return block.isPassable() && !block.isLiquid() && !UNSAFE_SPACE.contains(block.getType());
    }

    private static boolean safeFloor(Block block) {
        return Platform.isSolid(block) && !block.isLiquid() && !UNSAFE_FLOORS.contains(block.getType());
    }

    private static boolean hasRoom(Block seat) {
        Block first = seat.getRelative(BlockFace.UP);
        Block second = first.getRelative(BlockFace.UP);
        return safeSpace(first) && safeSpace(second);
    }

    private boolean seatable(Block block) {
        BlockData data = block.getBlockData();
        if (data instanceof Stairs stairs) {
            return stairs.getHalf() == Bisected.Half.BOTTOM;
        }
        if (data instanceof Slab slab && cfgBool("interactions.sit.slabs", true)) {
            return slab.getType() == Slab.Type.BOTTOM;
        }
        return extra.contains(block.getType()) && Platform.isSolid(block) && !UNSAFE_FLOORS.contains(block.getType());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        Block block = event.getClickedBlock();
        Player player = event.getPlayer();
        if (block == null || !player.hasPermission("sourcecore.sit") || isSitting(player)) {
            return;
        }
        if (cfgBool("interactions.sit.require-sneak", false) && !player.isSneaking()) {
            return;
        }
        if (cfgBool("interactions.sit.require-empty-hand", true) && !player.getInventory().getItemInMainHand().getType().isAir()) {
            return;
        }
        if (!seatable(block) || event.getBlockFace() == BlockFace.DOWN) {
            return;
        }
        if (plugin.configs().get("config.yml").getStringList("interactions.sit.disabled-worlds")
                .contains(block.getWorld().getName())) {
            return;
        }
        double maxDistance = boundedDouble("interactions.sit.max-distance", 3.0, 0.5, 8.0);
        Location center = block.getLocation().add(0.5, 0.0, 0.5);
        if (!player.getWorld().equals(block.getWorld()) || player.getLocation().distanceSquared(center) > maxDistance * maxDistance) {
            return;
        }
        if (player.isInsideVehicle() || player.isFlying() || player.isSleeping() || player.isSwimming()) {
            return;
        }
        SeatPos key = new SeatPos(block.getWorld().getUID(), Chunks.blockKey(block.getX(), block.getY(), block.getZ()));
        if (occupied.contains(key) || !hasRoom(block)) {
            return;
        }
        event.setCancelled(true);
        sit(player, block, key);
    }

    private void sit(Player player, Block block, SeatPos key) {
        if (!occupied.add(key)) {
            return;
        }
        ArmorStand stand = null;
        try {
            double offset = boundedDouble("interactions.sit.y-offset", -0.35, -0.5, 0.5);
            Location location = block.getLocation().add(0.5, 0.5 + offset, 0.5);
            if (block.getBlockData() instanceof Stairs stairs) {
                location.setDirection(stairs.getFacing().getOppositeFace().getDirection());
            } else {
                location.setYaw(player.getLocation().getYaw());
            }
            stand = block.getWorld().spawn(location, ArmorStand.class, as -> {
                as.setInvisible(true);
                as.setMarker(true);
                as.setGravity(false);
                as.setSilent(true);
                as.setInvulnerable(true);
                as.setPersistent(false);
                as.setSmall(true);
                // Safe Cleanup debe reconocer este ArmorStand como entidad auxiliar del propio plugin.
                as.getPersistentDataContainer().set(seatKey, PersistentDataType.BYTE, (byte) 1);
            });
            if (stand == null || !stand.isValid() || !player.isOnline()
                    || !player.getWorld().equals(block.getWorld()) || !seatable(block) || !hasRoom(block)
                    || !stand.addPassenger(player)) {
                if (stand != null) {
                    stand.remove();
                }
                occupied.remove(key);
                return;
            }
            seats.put(player.getUniqueId(), new Seat(stand.getUniqueId(),
                    block.getLocation().add(0.5, 0.0, 0.5), key));
        } catch (RuntimeException ex) {
            occupied.remove(key);
            if (stand != null) {
                try {
                    stand.remove();
                } catch (RuntimeException cleanupError) {
                    ex.addSuppressed(cleanupError);
                }
            }
            plugin.getLogger().log(Level.WARNING, "No se pudo crear un asiento en "
                    + block.getWorld().getName() + " " + block.getX() + " " + block.getY() + " " + block.getZ(), ex);
        }
    }

    /** Elimina el asiento y, si se pide, coloca al jugador en una posición segura sobre el bloque. */
    private void release(UUID playerId, boolean teleportSafe) {
        Seat seat = seats.remove(playerId);
        if (seat == null) {
            return;
        }
        occupied.remove(seat.pos());
        Player player = Bukkit.getPlayer(playerId);
        var entity = Bukkit.getEntity(seat.stand());
        if (entity != null) {
            entity.remove();
        }
        if (teleportSafe && player != null && player.isOnline() && !player.isDead()
                && player.getWorld().equals(seat.blockCenter().getWorld())
                && player.getLocation().distanceSquared(seat.blockCenter()) < 16.0) {
            Location safe = findSafeReleaseLocation(seat.blockCenter(), player);
            if (safe != null) {
                player.teleport(safe, PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
        }
    }

    /**
     * Busca un suelo seguro cerca del asiento. Nunca usa getHighestBlockAt: en cuevas podía
     * teletransportar al jugador hasta la superficie si el bloque del asiento desaparecía.
     */
    private Location findSafeReleaseLocation(Location center, Player player) {
        var world = center.getWorld();
        if (world == null) {
            return null;
        }
        int baseX = center.getBlockX();
        int baseY = center.getBlockY();
        int baseZ = center.getBlockZ();
        int[] verticalOffsets = {0, -1, 1, 2};
        float yaw = player.getLocation().getYaw();
        float pitch = player.getLocation().getPitch();
        for (int radius = 0; radius <= 2; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int blockX = baseX + dx;
                    int blockZ = baseZ + dz;
                    if (!world.isChunkLoaded(blockX >> 4, blockZ >> 4)) {
                        continue;
                    }
                    for (int dy : verticalOffsets) {
                        int floorY = baseY + dy;
                        if (floorY < world.getMinHeight() || floorY + 2 >= world.getMaxHeight()) {
                            continue;
                        }
                        Block floor = world.getBlockAt(blockX, floorY, blockZ);
                        Block feet = floor.getRelative(BlockFace.UP);
                        Block head = feet.getRelative(BlockFace.UP);
                        if (!safeFloor(floor) || !safeSpace(feet) || !safeSpace(head)) {
                            continue;
                        }
                        Location result = feet.getLocation().add(0.5, 0.0, 0.5);
                        if (!world.getWorldBorder().isInside(result)) {
                            continue;
                        }
                        result.setYaw(yaw);
                        result.setPitch(pitch);
                        return result;
                    }
                }
            }
        }
        return null;
    }

    /** Detecta bajadas voluntarias, bloques rotos o asientos eliminados por otros plugins. */
    private void validateSeats() {
        if (seats.isEmpty()) {
            return;
        }
        for (UUID id : new ArrayList<>(seats.keySet())) {
            Seat seat = seats.get(id);
            Player player = Bukkit.getPlayer(id);
            var stand = Bukkit.getEntity(seat.stand());
            boolean invalid = player == null || !player.isOnline() || player.isDead()
                    || stand == null || !stand.isValid() || !stand.getPassengers().contains(player)
                    || !seatable(seat.blockCenter().getBlock());
            if (invalid) {
                boolean near = player != null && player.isOnline() && !player.isDead()
                        && player.getWorld().equals(seat.blockCenter().getWorld())
                        && player.getLocation().distanceSquared(seat.blockCenter()) < 4.0;
                try {
                    release(id, near);
                } catch (RuntimeException ex) {
                    plugin.getLogger().warning("No se pudo liberar el asiento de " + id + ": " + ex.getMessage());
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        // No mover al jugador durante la desconexión: el servidor debe guardar su última ubicación real.
        release(event.getPlayer().getUniqueId(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        release(event.getEntity().getUniqueId(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (isSitting(event.getPlayer())) {
            release(event.getPlayer().getUniqueId(), false);
        }
    }
}
