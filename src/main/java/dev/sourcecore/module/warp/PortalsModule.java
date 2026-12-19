package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.gui.MenuItem;
import dev.sourcecore.gui.PagedMenu;
import dev.sourcecore.warp.HomeService;
import dev.sourcecore.warp.WarpPaymentCoordinator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.HandlerList;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * Safe region portals. Imported command/fill/effect metadata is retained but never executed by this
 * module until an explicit allowlisted command/effect implementation is available.
 */
public final class PortalsModule implements Module {
    private static final int MAX_PORTALS = 1000;
    private static final int MAX_PLAYER_THROTTLES = 16_384;
    private static final int MAX_COOLDOWN_ENTRIES = 16_384;
    private static final int MAX_IN_FLIGHT = 4_096;
    private record Portal(String name, String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                          String destType, String destRef, String destWorld, Double destX, Double destY, Double destZ,
                          Float destYaw, Float destPitch, boolean enabled, int cooldown, String permission,
                          String cost, String costCurrency, boolean particles, boolean insecure, String fillType,
                          String fillMaterial, String particle, String particleMode, int particleCount,
                          String soundEnter, String soundArrive, float soundVolume, float soundPitch, String commands) {
        boolean contains(String worldName, int x, int y, int z) {
            return world.equalsIgnoreCase(worldName) && x >= minX && x <= maxX
                    && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
        boolean overlaps(Portal other) {
            return world.equalsIgnoreCase(other.world)
                    && minX <= other.maxX && maxX >= other.minX
                    && minY <= other.maxY && maxY >= other.minY
                    && minZ <= other.maxZ && maxZ >= other.minZ;
        }
        boolean valid() {
            if (name == null || !name.matches("[a-z0-9_-]{2,32}") || world == null || world.isBlank()
                    || world.length() > 64 || minX > maxX || minY > maxY || minZ > maxZ
                    || minY < -4096 || maxY > 4096
                    || Math.abs((long) minX) > 30_000_000L || Math.abs((long) maxX) > 30_000_000L
                    || Math.abs((long) minZ) > 30_000_000L || Math.abs((long) maxZ) > 30_000_000L
                    || cooldown < 0 || cooldown > 86400 || permission == null || permission.length() > 128
                    || (!permission.isBlank() && !permission.matches("[A-Za-z0-9_.*:-]{1,128}"))
                    || costCurrency == null || !costCurrency.matches("[a-z0-9_-]{1,32}")
                    || (destRef != null && destRef.length() > 128)
                    || (destWorld != null && destWorld.length() > 64)
                    || (commands != null && commands.length() > 8192)
                    || (fillType != null && fillType.length() > 32)
                    || (fillMaterial != null && fillMaterial.length() > 64)
                    || (particle != null && particle.length() > 64)
                    || (particleMode != null && particleMode.length() > 32)
                    || (soundEnter != null && soundEnter.length() > 64)
                    || (soundArrive != null && soundArrive.length() > 64)) return false;
            try {
                long volume = Math.multiplyExact(Math.multiplyExact((long) maxX - minX + 1L,
                        (long) maxY - minY + 1L), (long) maxZ - minZ + 1L);
                if (volume <= 0 || volume > 100_000_000L) return false;
                BigDecimal price = new BigDecimal(cost == null || cost.isBlank() ? "0" : cost);
                if (price.signum() < 0 || price.compareTo(new BigDecimal("1000000000000")) > 0) return false;
            } catch (RuntimeException invalid) {
                return false;
            }
            String type = destType == null ? "" : destType.toUpperCase(Locale.ROOT);
            if (!List.of("NONE", "SPAWN", "WORLD_SPAWN", "LOCATION", "WARP", "PLAYER_WARP").contains(type)) return false;
            if (("WARP".equals(type) || "PLAYER_WARP".equals(type))
                    && (destRef == null || !key(destRef).matches("[a-z0-9_-]{2,32}"))) return false;
            if ("LOCATION".equals(type) && (destWorld == null || destWorld.isBlank()
                    || destX == null || destY == null || destZ == null || destYaw == null || destPitch == null
                    || !Double.isFinite(destX) || !Double.isFinite(destY) || !Double.isFinite(destZ)
                    || Math.abs(destX) > 30_000_000 || Math.abs(destZ) > 30_000_000
                    || destY < -4096 || destY > 4096
                    || !Float.isFinite(destYaw) || !Float.isFinite(destPitch))) return false;
            return true;
        }
    }

    private record Destination(String world, double x, double y, double z, float yaw, float pitch, String label, String permission) { }

    private final SourceCorePlugin plugin;
    private final Map<String, Portal> portals = new java.util.concurrent.ConcurrentSkipListMap<>();
    private volatile Map<String, List<Portal>> portalsByWorld = Map.of();
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final java.util.Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> playerThrottle = new ConcurrentHashMap<>();
    private Listener listener;
    private final AtomicLong cacheGeneration = new AtomicLong();
    private volatile boolean active;

    public PortalsModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "portals"; }
    @Override public java.util.Set<String> dependencies() { return java.util.Set.of("homes"); }

    @Override
    public void enable() {
        active = true;
        listener = new PortalListener();
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        plugin.commands().register(id(), new PortalCommand());
        refresh();
    }

    @Override
    public void disable() {
        active = false;
        cacheGeneration.incrementAndGet();
        if (listener != null) HandlerList.unregisterAll(listener);
        listener = null;
        plugin.commands().unregisterAll(id());
        portals.clear();
        portalsByWorld = Map.of();
        cooldowns.clear();
        inFlight.clear();
        playerThrottle.clear();
    }

    private void refresh() {
        refresh(null);
    }

    private void refresh(Runnable afterRefresh) {
        long generation = cacheGeneration.incrementAndGet();
        plugin.database().supply(connection -> {
            List<Portal> loaded = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT name,world,min_x,min_y,min_z,max_x,max_y,max_z,dest_type,dest_ref,dest_world,"
                            + "dest_x,dest_y,dest_z,dest_yaw,dest_pitch,enabled,cooldown,permission,cost,cost_currency,"
                            + "particles,insecure,fill_type,fill_material,particle,particle_mode,particle_count,"
                            + "sound_enter,sound_arrive,sound_volume,sound_pitch,commands FROM sourcecore_warp_portals ORDER BY name LIMIT 1001");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    try {
                        int enabledFlag = rows.getInt(17), particleFlag = rows.getInt(22), insecureFlag = rows.getInt(23);
                        if ((enabledFlag != 0 && enabledFlag != 1) || (particleFlag != 0 && particleFlag != 1)
                                || (insecureFlag != 0 && insecureFlag != 1)) {
                            plugin.getLogger().severe("Skipping portal row with invalid boolean flags; source row is preserved.");
                            continue;
                        }
                        Portal portal = new Portal(rows.getString(1), rows.getString(2),
                                rows.getInt(3), rows.getInt(4), rows.getInt(5),
                                rows.getInt(6), rows.getInt(7), rows.getInt(8),
                                rows.getString(9), rows.getString(10), rows.getString(11),
                                nullableDouble(rows, 12), nullableDouble(rows, 13), nullableDouble(rows, 14),
                                nullableFloat(rows, 15), nullableFloat(rows, 16),
                                enabledFlag == 1, rows.getInt(18), rows.getString(19),
                                rows.getString(20), rows.getString(21), particleFlag == 1,
                                insecureFlag == 1, rows.getString(24), rows.getString(25),
                                rows.getString(26), rows.getString(27), rows.getInt(28),
                                rows.getString(29), rows.getString(30), rows.getFloat(31), rows.getFloat(32),
                                rows.getString(33));
                        if (!portal.valid() || !validFee(portal)) {
                            plugin.getLogger().severe("Skipping invalid portal or fee configuration '" + portal.name()
                                    + "'; database row is preserved and requires administrator correction.");
                            continue;
                        }
                        if (portal.enabled() && loaded.stream().anyMatch(existing -> existing.enabled() && portal.overlaps(existing))) {
                            plugin.getLogger().severe("Skipping overlapping portal '" + portal.name()
                                    + "'; its database row is preserved and requires administrator correction.");
                            continue;
                        }
                        loaded.add(portal);
                    } catch (RuntimeException corrupt) {
                        plugin.getLogger().log(Level.SEVERE, "Skipping corrupt portal row; source data remains preserved.", corrupt);
                    }
                }
            }
            if (loaded.size() > MAX_PORTALS) {
                plugin.getLogger().severe("Portal table exceeds the runtime limit of " + MAX_PORTALS
                        + "; only the first " + MAX_PORTALS + " sorted entries are activated. Source rows are preserved.");
                return loaded.subList(0, MAX_PORTALS);
            }
            return loaded;
        }).whenComplete((loaded, failure) -> {
            if (!active || generation != cacheGeneration.get()) return;
            if (failure != null) plugin.getLogger().log(Level.SEVERE, "Could not load region portals.", failure);
            else {
                portals.clear();
                for (Portal portal : loaded) portals.put(key(portal.name()), portal);
                rebuildIndex();
            }
            if (afterRefresh != null && active && generation == cacheGeneration.get()) plugin.runSync(afterRefresh);
        });
    }

    private void rebuildIndex() {
        Map<String, List<Portal>> grouped = new HashMap<>();
        for (Portal portal : portals.values()) {
            grouped.computeIfAbsent(key(portal.world()), ignored -> new ArrayList<>()).add(portal);
        }
        Map<String, List<Portal>> snapshot = new HashMap<>();
        grouped.forEach((world, entries) -> {
            entries.sort(Comparator.comparing(portal -> key(portal.name())));
            java.util.Set<String> ambiguous = new java.util.HashSet<>();
            for (int i = 0; i < entries.size(); i++) {
                for (int j = i + 1; j < entries.size(); j++) {
                    Portal left = entries.get(i), right = entries.get(j);
                    if (left.overlaps(right)) {
                        ambiguous.add(key(left.name()));
                        ambiguous.add(key(right.name()));
                    }
                }
            }
            if (!ambiguous.isEmpty()) {
                plugin.getLogger().severe("Overlapping imported portal regions in world " + world
                        + " were disabled at runtime: " + String.join(", ", ambiguous)
                        + ". Source records are preserved; correct the regions with the administrator.");
            }
            snapshot.put(world, entries.stream().filter(portal -> !ambiguous.contains(key(portal.name()))).toList());
        });
        portalsByWorld = Map.copyOf(snapshot);
    }

    private static Double nullableDouble(ResultSet rows, int index) throws SQLException {
        double value = rows.getDouble(index);
        return rows.wasNull() ? null : value;
    }

    private static Float nullableFloat(ResultSet rows, int index) throws SQLException {
        float value = rows.getFloat(index);
        return rows.wasNull() ? null : value;
    }

    private static String key(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private final class PortalListener implements Listener {
        @EventHandler(ignoreCancelled = true)
        public void onMove(PlayerMoveEvent event) {
            if (!active || event instanceof PlayerTeleportEvent || event.getTo() == null || portals.isEmpty()) return;
            Location from = event.getFrom(), to = event.getTo();
            if (from.getWorld() == null || to.getWorld() == null) return;
            if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY()
                    && from.getBlockZ() == to.getBlockZ() && from.getWorld().equals(to.getWorld())) return;
            Portal destination = portalAt(to);
            if (destination == null) return;
            Portal previous = portalAt(from);
            if (previous != null && key(previous.name()).equals(key(destination.name()))) return;
            trigger(event.getPlayer(), destination);
        }
    }

    private Portal portalAt(Location location) {
        if (location.getWorld() == null) return null;
        int x = location.getBlockX(), y = location.getBlockY(), z = location.getBlockZ();
        for (Portal portal : portalsByWorld.getOrDefault(key(location.getWorld().getName()), List.of())) {
            if (portal.enabled() && portal.contains(location.getWorld().getName(), x, y, z)) return portal;
        }
        return null;
    }

    private void trigger(Player player, Portal portal) {
        if (!active || !player.isOnline()) return;
        long now = System.currentTimeMillis();
        if (playerThrottle.size() > 1024) playerThrottle.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        if (cooldowns.size() > 4096) cooldowns.entrySet().removeIf(entry -> entry.getValue() <= now);
        String cooldownKey = player.getUniqueId() + ":" + key(portal.name());
        if (playerThrottle.size() >= MAX_PLAYER_THROTTLES && !playerThrottle.containsKey(player.getUniqueId())) return;
        if (cooldowns.size() >= MAX_COOLDOWN_ENTRIES && !cooldowns.containsKey(cooldownKey)) return;
        if (inFlight.size() >= MAX_IN_FLIGHT && !inFlight.contains(cooldownKey)) return;
        if (now - playerThrottle.getOrDefault(player.getUniqueId(), 0L) < 500L) return;
        if (now < cooldowns.getOrDefault(cooldownKey, 0L)) return;
        String permission = portal.permission() == null ? "" : portal.permission().trim();
        if (!permission.isBlank() && !player.hasPermission(permission)) return;
        if (!inFlight.add(cooldownKey)) return;
        playerThrottle.put(player.getUniqueId(), now);
        playPortalEffects(portal, player.getLocation(), portal.soundEnter());
        resolveDestination(portal).whenComplete((destination, failure) -> plugin.runSync(() -> {
            if (!active || !player.isOnline()) { inFlight.remove(cooldownKey); return; }
            if (failure != null || destination == null) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("El destino de este portal no está disponible.", NamedTextColor.RED));
                return;
            }
            World world = Bukkit.getWorld(destination.world());
            if (world == null) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("El mundo del portal no está cargado.", NamedTextColor.RED));
                return;
            }
            Destination resolved = destination;
            String destinationType = portal.destType() == null ? "NONE" : portal.destType().toUpperCase(Locale.ROOT);
            if ("WORLD_SPAWN".equals(destinationType)) {
                Location spawn = world.getSpawnLocation();
                resolved = new Destination(world.getName(), spawn.getX(), spawn.getY(), spawn.getZ(),
                        spawn.getYaw(), spawn.getPitch(), "spawn", null);
            }
            if (resolved.permission() != null && !resolved.permission().isBlank()
                    && !player.hasPermission(resolved.permission())) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("No tienes permiso para usar el destino del portal.", NamedTextColor.RED));
                return;
            }
            final Destination target = resolved;
            HomeService homes = plugin.services().find(HomeService.class).orElse(null);
            if (homes == null) { inFlight.remove(cooldownKey); return; }
            BigDecimal cost;
            try { cost = new BigDecimal(portal.cost() == null ? "0" : portal.cost()); }
            catch (NumberFormatException invalid) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("El precio del portal es inválido.", NamedTextColor.RED));
                return;
            }
            if (cost.signum() < 0 || cost.compareTo(new BigDecimal("1000000000000")) > 0) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("El precio del portal está fuera de rango.", NamedTextColor.RED));
                return;
            }
            if (cost.signum() == 0) {
                teleport(player, portal, target, world, homes, null);
                return;
            }
            String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
            currency = currency == null ? null : currency.trim().toLowerCase(Locale.ROOT);
            if (currency == null || !currency.matches("[a-z0-9_-]{1,32}") || !currency.equals(portal.costCurrency())) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("La moneda del portal no coincide con la moneda configurada.", NamedTextColor.RED));
                return;
            }
            var info = plugin.api().economy().currency(currency);
            if (info.isEmpty()) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("La moneda del portal no está disponible.", NamedTextColor.RED));
                return;
            }
            try { cost = cost.setScale(info.get().decimals(), RoundingMode.UNNECESSARY); }
            catch (ArithmeticException invalidPrecision) {
                inFlight.remove(cooldownKey);
                player.sendActionBar(Component.text("El precio del portal supera la precisión de la moneda.", NamedTextColor.RED));
                return;
            }
            WarpPaymentCoordinator payments = plugin.services().find(WarpPaymentCoordinator.class).orElse(null);
            if (payments == null) { inFlight.remove(cooldownKey); return; }
            final String currencyId = currency;
            final BigDecimal amount = cost;
            payments.preparePortal(player.getUniqueId(), key(portal.name()), amount, currencyId)
                    .whenComplete((operationId, prepareFailure) -> plugin.runSync(() -> {
                        if (prepareFailure != null) {
                            inFlight.remove(cooldownKey);
                            player.sendActionBar(Component.text("No se pudo reservar el pago del portal.", NamedTextColor.RED));
                            return;
                        }
                        if (!active || !player.isOnline()) {
                            payments.refund(operationId, "player/module unavailable before portal teleport");
                            inFlight.remove(cooldownKey);
                            return;
                        }
                        payments.markTeleporting(operationId).whenComplete((ignored, markFailure) -> plugin.runSync(() -> {
                            if (markFailure != null || !active || !player.isOnline()) {
                                payments.refund(operationId, "could not begin portal teleport");
                                inFlight.remove(cooldownKey);
                                return;
                            }
                            teleport(player, portal, target, world, homes, operationId, payments);
                        }));
                    }));
        }));
    }

    /** Small, bounded cosmetic effects only; imported commands and block fills are never executed. */
    private void recordDestinationVisit(Portal portal, UUID playerId) {
        String type = portal.destType() == null ? "" : portal.destType().toUpperCase(Locale.ROOT);
        String destinationKey = key(portal.destRef());
        if (!"WARP".equals(type) && !"PLAYER_WARP".equals(type)) return;
        plugin.database().transaction(connection -> {
            if ("WARP".equals(type)) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_warp_server_warps SET visits=visits+1 "
                                + "WHERE name_key=? AND lower(visibility)='public' AND cooldown=0 AND max_uses=0 "
                                + "AND CAST(COALESCE(cost,'0') AS NUMERIC)=0")) {
                    update.setString(1, destinationKey);
                    if (update.executeUpdate() != 1) return false;
                }
                try (PreparedStatement usage = connection.prepareStatement(
                        "INSERT INTO sourcecore_warp_server_uses(warp_name,player_uuid,uses) VALUES(?,?,1) "
                                + "ON CONFLICT(warp_name,player_uuid) DO UPDATE SET uses=uses+1")) {
                    usage.setString(1, destinationKey);
                    usage.setString(2, playerId.toString());
                    usage.executeUpdate();
                }
                return true;
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_warp_player_warps SET visits=visits+1 "
                            + "WHERE name_key=? AND is_public=1 AND active=1 AND suspended=0 AND cooldown=0 AND max_uses=0 "
                            + "AND CAST(COALESCE(price,'0') AS NUMERIC)=0")) {
                update.setString(1, destinationKey);
                return update.executeUpdate() == 1;
            }
        }).whenComplete((recorded, failure) -> {
            if (failure != null || !Boolean.TRUE.equals(recorded)) {
                plugin.getLogger().warning("Could not record a successful portal-routed warp visit for "
                        + portal.name() + " -> " + destinationKey + "; destination statistics may be stale.");
            }
        });
    }

    /**
     * Executes only the non-escalating legacy portal command types. Imported CONSOLE/OP commands remain
     * inert by design: they require a separately configurable allowlist and cannot inherit console privileges.
     */
    private void runPortalCommands(Player player, Portal portal) {
        String raw = portal.commands();
        if (raw == null || raw.isBlank() || !player.isOnline()) return;
        String[] lines = raw.split("\\R", 11);
        int executed = 0;
        for (String line : lines) {
            if (executed >= 10 || line == null || line.isBlank()) break;
            int separator = line.indexOf('|');
            if (separator <= 0 || separator == line.length() - 1) continue;
            String type = line.substring(0, separator).trim().toUpperCase(Locale.ROOT);
            String command = line.substring(separator + 1).trim();
            if (command.startsWith("/")) command = command.substring(1).trim();
            if (command.isEmpty() || command.length() > 256
                    || command.chars().anyMatch(ch -> Character.isISOControl(ch))) continue;
            if (!"PLAYER".equals(type) && !"MESSAGE".equals(type)) continue;
            String worldName = player.getWorld().getName();
            if (!player.getName().matches("[A-Za-z0-9_.-]{1,24}")
                    || !worldName.matches("[A-Za-z0-9_.-]{1,64}")
                    || !portal.name().matches("[a-z0-9_-]{2,32}")) continue;
            command = command.replace("<player>", player.getName())
                    .replace("<uuid>", player.getUniqueId().toString())
                    .replace("<world>", worldName)
                    .replace("<portal>", portal.name())
                    .replace("<x>", Integer.toString(player.getLocation().getBlockX()))
                    .replace("<y>", Integer.toString(player.getLocation().getBlockY()))
                    .replace("<z>", Integer.toString(player.getLocation().getBlockZ()));
            if (command.matches("(?s).*<[^>]{1,64}>.*")) continue;
            try {
                if ("MESSAGE".equals(type)) {
                    player.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(command));
                } else {
                    Bukkit.dispatchCommand(player, command);
                }
                executed++;
            } catch (RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "Player-scoped portal command failed for '" + portal.name() + "'.", failure);
            }
        }
    }

    private void playPortalEffects(Portal portal, Location location, String soundName) {
        if (location == null || location.getWorld() == null) return;
        if (soundName != null && !soundName.isBlank()) {
            try {
                Sound sound = Sound.valueOf(soundName.trim().toUpperCase(Locale.ROOT));
                float volume = Float.isFinite(portal.soundVolume())
                        ? Math.max(0f, Math.min(2f, portal.soundVolume())) : 1f;
                float pitch = Float.isFinite(portal.soundPitch())
                        ? Math.max(0.5f, Math.min(2f, portal.soundPitch())) : 1f;
                location.getWorld().playSound(location, sound, volume, pitch);
            } catch (IllegalArgumentException ignored) {
                // Unknown legacy sound names are retained but ignored safely.
            }
        }
        if (portal.particles() && portal.particle() != null && !portal.particle().isBlank()) {
            try {
                Particle particle = Particle.valueOf(portal.particle().trim().toUpperCase(Locale.ROOT));
                int count = Math.max(1, Math.min(64, portal.particleCount()));
                location.getWorld().spawnParticle(particle, location, count, 0.25, 0.35, 0.25, 0.01);
            } catch (IllegalArgumentException ignored) {
                // Unknown or data-requiring particle types are ignored; no imported metadata is executed.
            }
        }
    }

    private CompletableFuture<Destination> resolveDestination(Portal portal) {
        return isPortalCurrent(portal).thenCompose(valid -> valid ? resolveDestinationCurrent(portal)
                : CompletableFuture.completedFuture(null));
    }

    private CompletableFuture<Boolean> isPortalCurrent(Portal portal) {
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT world,min_x,min_y,min_z,max_x,max_y,max_z,dest_type,dest_ref,dest_world,"
                            + "dest_x,dest_y,dest_z,dest_yaw,dest_pitch,enabled,cooldown,permission,cost,cost_currency "
                            + "FROM sourcecore_warp_portals WHERE lower(name)=?")) {
                query.setString(1, key(portal.name()));
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next() || row.getInt(16) != 1) return false;
                    return Objects.equals(portal.world(), row.getString(1))
                            && portal.minX() == row.getInt(2) && portal.minY() == row.getInt(3)
                            && portal.minZ() == row.getInt(4) && portal.maxX() == row.getInt(5)
                            && portal.maxY() == row.getInt(6) && portal.maxZ() == row.getInt(7)
                            && Objects.equals(portal.destType(), row.getString(8))
                            && Objects.equals(portal.destRef(), row.getString(9))
                            && Objects.equals(portal.destWorld(), row.getString(10))
                            && same(portal.destX(), nullableDouble(row, 11))
                            && same(portal.destY(), nullableDouble(row, 12))
                            && same(portal.destZ(), nullableDouble(row, 13))
                            && same(portal.destYaw(), nullableFloat(row, 14))
                            && same(portal.destPitch(), nullableFloat(row, 15))
                            && portal.cooldown() == row.getInt(17)
                            && Objects.equals(portal.permission(), row.getString(18))
                            && Objects.equals(portal.cost(), row.getString(19))
                            && Objects.equals(portal.costCurrency(), row.getString(20));
                }
            }
        });
    }

    private boolean validFee(Portal portal) {
        try {
            BigDecimal amount = new BigDecimal(portal.cost() == null ? "0" : portal.cost());
            if (amount.signum() == 0) return true;
            var currency = plugin.api().economy().currency(portal.costCurrency());
            if (currency.isEmpty()) return false;
            amount.setScale(currency.get().decimals(), RoundingMode.UNNECESSARY);
            return amount.signum() > 0 && amount.compareTo(new BigDecimal("1000000000000")) <= 0;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean same(Double left, Double right) {
        return left == null ? right == null : right != null && Double.compare(left, right) == 0;
    }

    private static boolean same(Float left, Float right) {
        return left == null ? right == null : right != null && Float.compare(left, right) == 0;
    }

    private CompletableFuture<Destination> resolveDestinationCurrent(Portal portal) {
        String type = portal.destType() == null ? "NONE" : portal.destType().toUpperCase(Locale.ROOT);
        if ("LOCATION".equals(type)) {
            if (portal.destWorld() == null || portal.destX() == null || portal.destY() == null || portal.destZ() == null
                    || portal.destYaw() == null || portal.destPitch() == null) return CompletableFuture.completedFuture(null);
            return CompletableFuture.completedFuture(new Destination(portal.destWorld(), portal.destX(), portal.destY(),
                    portal.destZ(), portal.destYaw(), portal.destPitch(), portal.name(), null));
        }
        if ("WORLD_SPAWN".equals(type) || "NONE".equals(type)) {
            String world = portal.destWorld() == null || portal.destWorld().isBlank() ? portal.world() : portal.destWorld();
            return CompletableFuture.completedFuture(new Destination(world, 0, 0, 0, 0, 0, "world-spawn", null));
        }
        if ("SPAWN".equals(type)) {
            String preferred = portal.destRef() != null && !portal.destRef().isBlank()
                    ? key(portal.destRef())
                    : portal.destWorld() != null && !portal.destWorld().isBlank()
                    ? "world:" + key(portal.destWorld()) : "global";
            return plugin.database().supply(connection -> {
                List<String> candidates = new ArrayList<>();
                candidates.add(preferred);
                if (!"global".equals(preferred)) candidates.add("global");
                if (portal.destWorld() != null && !portal.destWorld().isBlank()) {
                    candidates.add("world:" + key(portal.destWorld()));
                    candidates.add(key(portal.destWorld()));
                }
                for (String spawnKey : candidates) {
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT world,x,y,z,yaw,pitch FROM sourcecore_warp_spawns WHERE spawn_key=?")) {
                        query.setString(1, spawnKey);
                        try (ResultSet row = query.executeQuery()) {
                            if (row.next()) return new Destination(row.getString(1), row.getDouble(2), row.getDouble(3),
                                    row.getDouble(4), row.getFloat(5), row.getFloat(6), "spawn", null);
                        }
                    }
                }
                String fallbackWorld = portal.destWorld() == null || portal.destWorld().isBlank()
                        ? portal.world() : portal.destWorld();
                return new Destination(fallbackWorld, 0, 0, 0, 0, 0, "spawn-fallback", null);
            });
        }
        if ("WARP".equals(type)) {
            return plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT name,world,x,y,z,yaw,pitch,cost,cost_currency,permission,visibility,cooldown,max_uses "
                                + "FROM sourcecore_warp_server_warps WHERE name_key=?")) {
                    query.setString(1, key(portal.destRef()));
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return null;
                        BigDecimal destinationCost = new BigDecimal(row.getString(8) == null ? "0" : row.getString(8));
                        if (destinationCost.signum() != 0) return null;
                        String visibility = row.getString(11) == null ? "PUBLIC" : row.getString(11);
                        if (!"PUBLIC".equalsIgnoreCase(visibility) || row.getInt(12) != 0 || row.getInt(13) != 0) return null;
                        return new Destination(row.getString(2), row.getDouble(3), row.getDouble(4), row.getDouble(5),
                                row.getFloat(6), row.getFloat(7), row.getString(1), row.getString(10));
                    }
                }
            });
        }
        if ("PLAYER_WARP".equals(type)) {
            return plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT name,world,x,y,z,yaw,pitch,price,is_public,active,suspended,cooldown,max_uses "
                                + "FROM sourcecore_warp_player_warps WHERE name_key=?")) {
                    query.setString(1, key(portal.destRef()));
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next() || row.getInt(9) != 1 || row.getInt(10) != 1 || row.getInt(11) != 0
                                || row.getInt(12) > 0 || row.getInt(13) > 0) return null;
                        BigDecimal destinationCost = new BigDecimal(row.getString(8) == null ? "0" : row.getString(8));
                        if (destinationCost.signum() != 0) return null;
                        return new Destination(row.getString(2), row.getDouble(3), row.getDouble(4), row.getDouble(5),
                                row.getFloat(6), row.getFloat(7), row.getString(1), null);
                    }
                }
            });
        }
        return CompletableFuture.completedFuture(null);
    }

    private void teleport(Player player, Portal portal, Destination destination, World world, HomeService homes,
                          String operationId) {
        teleport(player, portal, destination, world, homes, operationId, null);
    }

    private void teleport(Player player, Portal portal, Destination destination, World world, HomeService homes,
                          String operationId, WarpPaymentCoordinator payments) {
        homes.teleportLocationAsync(player,
                new Location(world, destination.x(), destination.y(), destination.z(), destination.yaw(), destination.pitch()),
                "sourcecore.warp.portal.use", "portal.teleport", destination.label())
                .whenComplete((moved, failure) -> {
                    if (Boolean.TRUE.equals(moved) && failure == null) {
                        recordDestinationVisit(portal, player.getUniqueId());
                        if (operationId != null && payments != null) {
                            payments.markTeleported(operationId).thenCompose(ignored -> payments.settle(operationId))
                                    .whenComplete((ignored, settleFailure) -> {
                                        if (settleFailure != null) plugin.getLogger().log(Level.SEVERE,
                                                "Portal teleport succeeded but payment settlement is pending recovery: " + operationId,
                                                settleFailure);
                                    });
                        }
                        plugin.runSync(() -> {
                            cooldowns.put(player.getUniqueId() + ":" + key(portal.name()),
                                    System.currentTimeMillis() + portal.cooldown() * 1000L);
                            playPortalEffects(portal, new Location(world, destination.x(), destination.y(),
                                    destination.z(), destination.yaw(), destination.pitch()), portal.soundArrive());
                            runPortalCommands(player, portal);
                            inFlight.remove(player.getUniqueId() + ":" + key(portal.name()));
                        });
                    } else if (operationId != null && payments != null) {
                        payments.refund(operationId, "portal safe teleport failed")
                                .exceptionally(refundFailure -> {
                                    plugin.getLogger().log(Level.SEVERE, "Could not refund failed portal payment.", refundFailure);
                                    return null;
                                });
                    }
                    plugin.runSync(() -> inFlight.remove(player.getUniqueId() + ":" + key(portal.name())));
                });
    }

    private final class PortalCommand extends SimpleCommand {
        private PortalCommand() { super(plugin, "portal", "sourcecore.warp.portal.admin"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 1 && (args[0].equalsIgnoreCase("gui") || args[0].equalsIgnoreCase("menu"))) {
                if (sender instanceof Player player) new PortalMenu(player).open();
                else sender.sendMessage(Component.text("El menú solo puede abrirse dentro del juego.", NamedTextColor.RED));
                return;
            }
            if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
                List<String> names = portals.values().stream().map(Portal::name).sorted().toList();
                sender.sendMessage(Component.text(names.isEmpty() ? "No hay portales." : "Portales: " + String.join(", ", names),
                        NamedTextColor.YELLOW));
                return;
            }
            if (args.length == 9 && args[0].equalsIgnoreCase("create")) {
                create(sender, args);
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
                delete(sender, args[1]);
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("enable")) {
                setEnabled(sender, args[1], true);
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("disable")) {
                setEnabled(sender, args[1], false);
                return;
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("permission")) {
                update(sender, args[1], "permission", args[2]);
                return;
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("cooldown")) {
                update(sender, args[1], "cooldown", args[2]);
                return;
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("price")) {
                updatePrice(sender, args[1], args[2]);
                return;
            }
            if (args.length >= 4 && args[0].equalsIgnoreCase("commands")) {
                updatePortalCommands(sender, args);
                return;
            }
            if (args.length >= 3 && args.length <= 9 && args[0].equalsIgnoreCase("destination")) {
                setDestination(sender, args);
                return;
            }
            sender.sendMessage(Component.text("Uso: /portal list | create <nombre> <mundo> <minX> <minY> <minZ> <maxX> <maxY> <maxZ> | destination ... | permission <nombre> <permiso> | cooldown <nombre> <segundos> | price <nombre> <cantidad> | commands <nombre> add <PLAYER|MESSAGE> <texto> / remove <índice> / clear | enable/disable <nombre> | delete <nombre>",
                    NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("gui", "list", "create", "delete", "destination", "permission", "cooldown", "price", "commands", "enable", "disable"));
            if (args.length == 3 && args[0].equalsIgnoreCase("commands"))
                return filter(args[2], List.of("add", "remove", "clear"));
            if (args.length == 4 && args[0].equalsIgnoreCase("commands") && args[2].equalsIgnoreCase("add"))
                return filter(args[3], List.of("PLAYER", "MESSAGE"));
            if (args.length == 2 && !args[0].equalsIgnoreCase("create")) {
                return filter(args[1], portals.values().stream().map(Portal::name).toList());
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("destination")) {
                return filter(args[2], List.of("spawn", "worldspawn", "location", "warp", "playerwarp", "none"));
            }
            return List.of();
        }
    }

    private final class PortalMenu extends PagedMenu<Portal> {
        private PortalMenu(Player viewer) { super(plugin, viewer); }

        @Override protected Component title() {
            return Component.text("SourceCore - Portales", NamedTextColor.DARK_AQUA);
        }

        @Override protected List<Portal> entries() {
            return List.copyOf(portals.values());
        }

        @Override protected boolean searchable() { return true; }

        @Override protected String searchText(Portal portal) {
            return portal.name() + " " + portal.world() + " " + portal.destType() + " "
                    + (portal.destRef() == null ? "" : portal.destRef());
        }

        @Override protected ItemStack icon(Portal portal) {
            String destination = portal.destType() == null ? "NONE" : portal.destType();
            return ItemBuilder.of(portal.enabled() ? org.bukkit.Material.END_PORTAL_FRAME : org.bukkit.Material.BARRIER)
                    .name(Component.text(portal.name(), portal.enabled() ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .lore(List.of(
                            Component.text("Mundo: " + portal.world(), NamedTextColor.GRAY),
                            Component.text("Destino: " + destination, NamedTextColor.GRAY),
                            Component.text("Precio: " + portal.cost() + " " + portal.costCurrency(), NamedTextColor.GRAY),
                            Component.text("Cooldown: " + portal.cooldown() + "s", NamedTextColor.GRAY),
                            Component.text("Clic izquierdo: activar/desactivar", NamedTextColor.YELLOW)))
                    .glow(portal.enabled()).build();
        }

        @Override protected void onSelect(Portal portal, MenuItem.MenuClick click) {
            if (!click.isLeft()) return;
            setEnabled(viewer, portal.name(), !portal.enabled(), this::refresh);
        }

        @Override protected java.util.function.Supplier<Menu> parent() { return () -> null; }
    }

    private void create(CommandSender sender, String[] args) {
        String name = key(args[1]);
        String world = args[2];
        World regionWorld = Bukkit.getWorld(world);
        if (!name.matches("[a-z0-9_-]{2,32}") || regionWorld == null) {
            sender.sendMessage(Component.text("Nombre o mundo inválido.", NamedTextColor.RED));
            return;
        }
        int[] bounds = new int[6];
        try { for (int i = 0; i < 6; i++) bounds[i] = Integer.parseInt(args[i + 3]); }
        catch (NumberFormatException invalid) {
            sender.sendMessage(Component.text("Coordenadas inválidas.", NamedTextColor.RED));
            return;
        }
        int minX = Math.min(bounds[0], bounds[3]), minY = Math.min(bounds[1], bounds[4]), minZ = Math.min(bounds[2], bounds[5]);
        int maxX = Math.max(bounds[0], bounds[3]), maxY = Math.max(bounds[1], bounds[4]), maxZ = Math.max(bounds[2], bounds[5]);
        long volume;
        try {
            long dx = (long) maxX - minX + 1L, dy = (long) maxY - minY + 1L, dz = (long) maxZ - minZ + 1L;
            volume = Math.multiplyExact(Math.multiplyExact(dx, dy), dz);
        } catch (ArithmeticException overflow) {
            volume = Long.MAX_VALUE;
        }
        if (volume <= 0 || volume > 1_000_000L || minY < regionWorld.getMinHeight()
                || maxY >= regionWorld.getMaxHeight()
                || Math.abs((long) minX) > 30_000_000L || Math.abs((long) maxX) > 30_000_000L
                || Math.abs((long) minZ) > 30_000_000L || Math.abs((long) maxZ) > 30_000_000L) {
            sender.sendMessage(Component.text("Región fuera de los límites permitidos.", NamedTextColor.RED));
            return;
        }
        String portalCurrency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
        portalCurrency = portalCurrency == null ? null : portalCurrency.trim().toLowerCase(Locale.ROOT);
        if (portalCurrency == null || !portalCurrency.matches("[a-z0-9_-]{1,32}")) {
            sender.sendMessage(Component.text("La moneda de warps no está configurada correctamente.", NamedTextColor.RED));
            return;
        }
        for (Portal existing : portals.values()) {
            boolean overlaps = existing.enabled() && existing.world().equalsIgnoreCase(world)
                    && existing.minX() <= maxX && existing.maxX() >= minX
                    && existing.minY() <= maxY && existing.maxY() >= minY
                    && existing.minZ() <= maxZ && existing.maxZ() >= minZ;
            if (overlaps) {
                sender.sendMessage(Component.text("La región se solapa con el portal '" + existing.name()
                        + "'. Ajusta las coordenadas para evitar activaciones ambiguas.", NamedTextColor.RED));
                return;
            }
        }
        Portal portal = new Portal(name, world, minX, minY, minZ, maxX, maxY, maxZ, "WORLD_SPAWN", "",
                world, null, null, null, null, null, true, 3, "", "0", portalCurrency,
                false, false, "NONE", "", "", "EDGES", 1, "", "", 1f, 1f, "");
        save(sender, portal, false);
    }

    private void setDestination(CommandSender sender, String[] args) {
        Portal old = portals.get(key(args[1]));
        if (old == null) { sender.sendMessage(Component.text("Portal inexistente.", NamedTextColor.RED)); return; }
        String type = args[2].toUpperCase(Locale.ROOT);
        Portal updated;
        try {
            switch (type) {
                case "NONE" -> {
                    if (args.length != 3) throw new IllegalArgumentException();
                    updated = withDestination(old, "NONE", "", null, null, null, null, null, null);
                }
                case "SPAWN" -> {
                    if (args.length != 3 && args.length != 4) throw new IllegalArgumentException();
                    String spawnWorld = args.length == 4 ? args[3] : old.world();
                    if (Bukkit.getWorld(spawnWorld) == null) throw new IllegalArgumentException();
                    updated = withDestination(old, "SPAWN", "", spawnWorld, null, null, null, null, null);
                }
                case "WORLDSPAWN" -> {
                    if (args.length != 4 || Bukkit.getWorld(args[3]) == null) throw new IllegalArgumentException();
                    updated = withDestination(old, "WORLD_SPAWN", "", args[3], null, null, null, null, null);
                }
                case "WARP", "PLAYERWARP" -> {
                    if (args.length != 4) throw new IllegalArgumentException();
                    updated = withDestination(old, type.equals("WARP") ? "WARP" : "PLAYER_WARP",
                            key(args[3]), null, null, null, null, null, null);
                }
                case "LOCATION" -> {
                    if (args.length != 9) throw new IllegalArgumentException();
                    String world = args[3];
                    double x = Double.parseDouble(args[4]), y = Double.parseDouble(args[5]), z = Double.parseDouble(args[6]);
                    float yaw = Float.parseFloat(args[7]), pitch = Float.parseFloat(args[8]);
                    if (Bukkit.getWorld(world) == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                            || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000 || y < -4096 || y > 4096
                            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) throw new IllegalArgumentException();
                    updated = withDestination(old, "LOCATION", "", world, x, y, z, yaw, pitch);
                }
                default -> throw new IllegalArgumentException();
            }
        } catch (RuntimeException invalid) {
            sender.sendMessage(Component.text("Destino inválido. Revisa el tipo y sus argumentos.", NamedTextColor.RED));
            return;
        }
        save(sender, updated, true);
    }

    private static Portal withDestination(Portal p, String type, String ref, String world,
                                           Double x, Double y, Double z, Float yaw, Float pitch) {
        return new Portal(p.name(), p.world(), p.minX(), p.minY(), p.minZ(), p.maxX(), p.maxY(), p.maxZ(),
                type, ref, world, x, y, z, yaw, pitch, p.enabled(), p.cooldown(), p.permission(), p.cost(),
                p.costCurrency(), p.particles(), p.insecure(), p.fillType(), p.fillMaterial(), p.particle(),
                p.particleMode(), p.particleCount(), p.soundEnter(), p.soundArrive(), p.soundVolume(), p.soundPitch(), p.commands());
    }

    private void updatePrice(CommandSender sender, String name, String rawAmount) {
        Portal old = portals.get(key(name));
        if (old == null) { sender.sendMessage(Component.text("Portal inexistente.", NamedTextColor.RED)); return; }
        BigDecimal amount;
        try { amount = new BigDecimal(rawAmount); }
        catch (NumberFormatException invalid) {
            sender.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
            return;
        }
        if (amount.signum() < 0 || amount.compareTo(new BigDecimal("1000000000000")) > 0) {
            sender.sendMessage(Component.text("Precio fuera de rango.", NamedTextColor.RED));
            return;
        }
        String currency = plugin.configs().get("warps.yml").getString("economy.currency", "coins");
        currency = currency == null ? null : currency.trim().toLowerCase(Locale.ROOT);
        var info = currency == null ? java.util.Optional.<dev.sourcecore.api.SourceCoreApi.CurrencyInfo>empty()
                : plugin.api().economy().currency(currency);
        if (info.isEmpty()) { sender.sendMessage(Component.text("Moneda no disponible.", NamedTextColor.RED)); return; }
        try { amount = amount.setScale(info.get().decimals(), RoundingMode.UNNECESSARY); }
        catch (ArithmeticException invalid) { sender.sendMessage(Component.text("Precisión de precio inválida.", NamedTextColor.RED)); return; }
        Portal updated = new Portal(old.name(), old.world(), old.minX(), old.minY(), old.minZ(), old.maxX(), old.maxY(),
                old.maxZ(), old.destType(), old.destRef(), old.destWorld(), old.destX(), old.destY(), old.destZ(),
                old.destYaw(), old.destPitch(), old.enabled(), old.cooldown(), old.permission(), amount.toPlainString(),
                currency, old.particles(), old.insecure(), old.fillType(), old.fillMaterial(), old.particle(),
                old.particleMode(), old.particleCount(), old.soundEnter(), old.soundArrive(), old.soundVolume(),
                old.soundPitch(), old.commands());
        save(sender, updated, true);
    }

    private void updatePortalCommands(CommandSender sender, String[] args) {
        Portal old = portals.get(key(args[1]));
        if (old == null) {
            sender.sendMessage(Component.text("Portal inexistente.", NamedTextColor.RED));
            return;
        }
        String action = args[2].toLowerCase(Locale.ROOT);
        List<String> commands = new ArrayList<>();
        if (old.commands() != null && !old.commands().isBlank())
            commands.addAll(List.of(old.commands().split("\\R")));
        switch (action) {
            case "add" -> {
                if (args.length < 5) {
                    sender.sendMessage(Component.text("Uso: /portal commands <portal> add <PLAYER|MESSAGE> <texto/comando>", NamedTextColor.YELLOW));
                    return;
                }
                String type = args[3].toUpperCase(Locale.ROOT);
                if (!"PLAYER".equals(type) && !"MESSAGE".equals(type)) {
                    sender.sendMessage(Component.text("Solo se permiten comandos PLAYER y mensajes MESSAGE; CONSOLE/OP permanecen bloqueados.", NamedTextColor.RED));
                    return;
                }
                String value = String.join(" ", java.util.Arrays.copyOfRange(args, 4, args.length)).trim();
                if (value.startsWith("/")) value = value.substring(1).trim();
                if (value.isEmpty() || value.length() > 256 || value.chars().anyMatch(Character::isISOControl)) {
                    sender.sendMessage(Component.text("El comando o mensaje está vacío o supera los límites.", NamedTextColor.RED));
                    return;
                }
                if (commands.size() >= 10) {
                    sender.sendMessage(Component.text("Cada portal admite un máximo de 10 comandos.", NamedTextColor.RED));
                    return;
                }
                commands.add(type + "|" + value);
            }
            case "remove" -> {
                if (args.length != 4) {
                    sender.sendMessage(Component.text("Uso: /portal commands <portal> remove <índice>", NamedTextColor.YELLOW));
                    return;
                }
                int index;
                try { index = Integer.parseInt(args[3]) - 1; }
                catch (NumberFormatException invalid) {
                    sender.sendMessage(Component.text("Índice inválido.", NamedTextColor.RED));
                    return;
                }
                if (index < 0 || index >= commands.size()) {
                    sender.sendMessage(Component.text("Índice fuera de rango.", NamedTextColor.RED));
                    return;
                }
                commands.remove(index);
            }
            case "clear" -> {
                if (args.length != 3) {
                    sender.sendMessage(Component.text("Uso: /portal commands <portal> clear", NamedTextColor.YELLOW));
                    return;
                }
                commands.clear();
            }
            default -> {
                sender.sendMessage(Component.text("Acciones: add, remove, clear.", NamedTextColor.YELLOW));
                return;
            }
        }
        String serialized = String.join("\n", commands);
        Portal updated = new Portal(old.name(), old.world(), old.minX(), old.minY(), old.minZ(),
                old.maxX(), old.maxY(), old.maxZ(), old.destType(), old.destRef(), old.destWorld(),
                old.destX(), old.destY(), old.destZ(), old.destYaw(), old.destPitch(), old.enabled(),
                old.cooldown(), old.permission(), old.cost(), old.costCurrency(), old.particles(),
                old.insecure(), old.fillType(), old.fillMaterial(), old.particle(), old.particleMode(),
                old.particleCount(), old.soundEnter(), old.soundArrive(), old.soundVolume(),
                old.soundPitch(), serialized);
        save(sender, updated, true);
    }

    private void update(CommandSender sender, String name, String field, String value) {
        Portal old = portals.get(key(name));
        if (old == null) { sender.sendMessage(Component.text("Portal inexistente.", NamedTextColor.RED)); return; }
        Portal updated;
        if ("permission".equals(field)) {
            if (value.length() > 128) { sender.sendMessage(Component.text("Permiso demasiado largo.", NamedTextColor.RED)); return; }
            updated = new Portal(old.name(), old.world(), old.minX(), old.minY(), old.minZ(), old.maxX(), old.maxY(),
                    old.maxZ(), old.destType(), old.destRef(), old.destWorld(), old.destX(), old.destY(), old.destZ(),
                    old.destYaw(), old.destPitch(), old.enabled(), old.cooldown(), value, old.cost(), old.costCurrency(),
                    old.particles(), old.insecure(), old.fillType(), old.fillMaterial(), old.particle(), old.particleMode(),
                    old.particleCount(), old.soundEnter(), old.soundArrive(), old.soundVolume(), old.soundPitch(), old.commands());
        } else {
            int seconds;
            try { seconds = Integer.parseInt(value); }
            catch (NumberFormatException invalid) { sender.sendMessage(Component.text("Cooldown inválido.", NamedTextColor.RED)); return; }
            if (seconds < 0 || seconds > 86400) { sender.sendMessage(Component.text("Cooldown fuera de rango.", NamedTextColor.RED)); return; }
            updated = new Portal(old.name(), old.world(), old.minX(), old.minY(), old.minZ(), old.maxX(), old.maxY(),
                    old.maxZ(), old.destType(), old.destRef(), old.destWorld(), old.destX(), old.destY(), old.destZ(),
                    old.destYaw(), old.destPitch(), old.enabled(), seconds, old.permission(), old.cost(), old.costCurrency(),
                    old.particles(), old.insecure(), old.fillType(), old.fillMaterial(), old.particle(), old.particleMode(),
                    old.particleCount(), old.soundEnter(), old.soundArrive(), old.soundVolume(), old.soundPitch(), old.commands());
        }
        save(sender, updated, true);
    }

    private void setEnabled(CommandSender sender, String name, boolean enabled) {
        setEnabled(sender, name, enabled, null);
    }

    private void setEnabled(CommandSender sender, String name, boolean enabled, Runnable afterSave) {
        Portal old = portals.get(key(name));
        if (old == null) { sender.sendMessage(Component.text("Portal inexistente.", NamedTextColor.RED)); return; }
        Portal updated = new Portal(old.name(), old.world(), old.minX(), old.minY(), old.minZ(), old.maxX(), old.maxY(),
                old.maxZ(), old.destType(), old.destRef(), old.destWorld(), old.destX(), old.destY(), old.destZ(),
                old.destYaw(), old.destPitch(), enabled, old.cooldown(), old.permission(), old.cost(), old.costCurrency(),
                old.particles(), old.insecure(), old.fillType(), old.fillMaterial(), old.particle(), old.particleMode(),
                old.particleCount(), old.soundEnter(), old.soundArrive(), old.soundVolume(), old.soundPitch(), old.commands());
        save(sender, updated, true, afterSave);
    }

    private void delete(CommandSender sender, String name) {
        String portalKey = key(name);
        if (inFlight.stream().anyMatch(value -> value.endsWith(":" + portalKey))) {
            sender.sendMessage(Component.text("No se puede eliminar mientras hay un teletransporte en proceso.", NamedTextColor.RED));
            return;
        }
        plugin.database().transaction(connection -> {
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_warp_payment_operations WHERE target_type='PORTAL' AND warp_name=? "
                            + "AND state NOT IN ('SETTLED','REFUNDED') LIMIT 1")) {
                pending.setString(1, portalKey);
                try (ResultSet row = pending.executeQuery()) { if (row.next()) return false; }
            }
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_warp_portals WHERE lower(name)=?")) {
                delete.setString(1, portalKey);
                return delete.executeUpdate() == 1;
            }
        }).whenComplete((deleted, failure) -> plugin.runSync(() -> {
            if (failure != null) sender.sendMessage(Component.text("No se pudo eliminar el portal.", NamedTextColor.RED));
            else if (!Boolean.TRUE.equals(deleted)) sender.sendMessage(Component.text(
                    "Portal inexistente o con pagos pendientes; resuelve los pagos antes de eliminarlo.", NamedTextColor.RED));
            else {
                cooldowns.keySet().removeIf(value -> value.endsWith(":" + portalKey));
                refresh();
                sender.sendMessage(Component.text("Portal eliminado.", NamedTextColor.GREEN));
                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player
                                ? player.getUniqueId() : null, sender.getName(),
                        "portal.delete", portalKey, "SUCCESS", "deleted");
            }
        }));
    }

    private void save(CommandSender sender, Portal portal, boolean update) {
        save(sender, portal, update, null);
    }

    private void save(CommandSender sender, Portal portal, boolean update, Runnable afterSave) {
        if (!portal.valid() || !validFee(portal)) {
            sender.sendMessage(Component.text("La configuración del portal o su moneda/precio contiene valores inválidos.", NamedTextColor.RED));
            return;
        }
        String portalKey = key(portal.name());
        if (update && inFlight.stream().anyMatch(value -> value.endsWith(":" + portalKey))) {
            sender.sendMessage(Component.text("No se puede editar mientras hay un teletransporte en proceso.", NamedTextColor.RED));
            return;
        }
        plugin.database().transaction(connection -> {
            if (!update) {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_warp_portals")) {
                    try (ResultSet row = count.executeQuery()) {
                        if (row.next() && row.getInt(1) >= MAX_PORTALS) {
                            throw new SQLException("Portal limit reached.");
                        }
                    }
                }
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_portals WHERE lower(name)=?")) {
                    exists.setString(1, key(portal.name()));
                    try (ResultSet row = exists.executeQuery()) {
                        if (row.next()) throw new SQLException("Portal already exists.");
                    }
                }
                try (PreparedStatement overlap = connection.prepareStatement(
                        "SELECT name FROM sourcecore_warp_portals WHERE enabled=1 AND lower(world)=lower(?) "
                                + "AND min_x<=? AND max_x>=? AND min_y<=? AND max_y>=? "
                                + "AND min_z<=? AND max_z>=? LIMIT 1")) {
                    overlap.setString(1, portal.world());
                    overlap.setInt(2, portal.maxX()); overlap.setInt(3, portal.minX());
                    overlap.setInt(4, portal.maxY()); overlap.setInt(5, portal.minY());
                    overlap.setInt(6, portal.maxZ()); overlap.setInt(7, portal.minZ());
                    try (ResultSet row = overlap.executeQuery()) {
                        if (row.next()) throw new SQLException("Portal region overlaps existing portal " + row.getString(1) + ".");
                    }
                }
            }
            if (update) {
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_portals WHERE lower(name)=?")) {
                    exists.setString(1, key(portal.name()));
                    try (ResultSet row = exists.executeQuery()) {
                        if (!row.next()) throw new SQLException("Portal no longer exists.");
                    }
                }
                if (portal.enabled()) {
                    try (PreparedStatement overlap = connection.prepareStatement(
                            "SELECT name FROM sourcecore_warp_portals WHERE enabled=1 AND lower(world)=lower(?) "
                                    + "AND lower(name)<>? AND min_x<=? AND max_x>=? AND min_y<=? AND max_y>=? "
                                    + "AND min_z<=? AND max_z>=? LIMIT 1")) {
                        overlap.setString(1, portal.world()); overlap.setString(2, key(portal.name()));
                        overlap.setInt(3, portal.maxX()); overlap.setInt(4, portal.minX());
                        overlap.setInt(5, portal.maxY()); overlap.setInt(6, portal.minY());
                        overlap.setInt(7, portal.maxZ()); overlap.setInt(8, portal.minZ());
                        try (ResultSet row = overlap.executeQuery()) {
                            if (row.next()) throw new SQLException("Portal region overlaps enabled portal " + row.getString(1) + ".");
                        }
                    }
                }
                try (PreparedStatement pending = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_warp_payment_operations WHERE target_type='PORTAL' AND warp_name=? "
                                + "AND state NOT IN ('SETTLED','REFUNDED') LIMIT 1")) {
                    pending.setString(1, key(portal.name()));
                    try (ResultSet row = pending.executeQuery()) {
                        if (row.next()) throw new SQLException("Portal has unresolved payments; edit is blocked.");
                    }
                }
            }
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO sourcecore_warp_portals(name,world,min_x,min_y,min_z,max_x,max_y,max_z,dest_type,dest_ref,"
                            + "dest_world,dest_x,dest_y,dest_z,dest_yaw,dest_pitch,enabled,cooldown,permission,cost,cost_currency,"
                            + "particles,insecure,fill_type,fill_material,particle,particle_mode,particle_count,sound_enter,sound_arrive,"
                            + "sound_volume,sound_pitch,commands) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                            + "ON CONFLICT(name) DO UPDATE SET world=excluded.world,min_x=excluded.min_x,min_y=excluded.min_y,"
                            + "min_z=excluded.min_z,max_x=excluded.max_x,max_y=excluded.max_y,max_z=excluded.max_z,"
                            + "dest_type=excluded.dest_type,dest_ref=excluded.dest_ref,dest_world=excluded.dest_world,"
                            + "dest_x=excluded.dest_x,dest_y=excluded.dest_y,dest_z=excluded.dest_z,dest_yaw=excluded.dest_yaw,"
                            + "dest_pitch=excluded.dest_pitch,enabled=excluded.enabled,cooldown=excluded.cooldown,"
                            + "permission=excluded.permission,cost=excluded.cost,cost_currency=excluded.cost_currency,"
                            + "particles=excluded.particles,insecure=excluded.insecure,fill_type=excluded.fill_type,"
                            + "fill_material=excluded.fill_material,particle=excluded.particle,particle_mode=excluded.particle_mode,"
                            + "particle_count=excluded.particle_count,sound_enter=excluded.sound_enter,sound_arrive=excluded.sound_arrive,"
                            + "sound_volume=excluded.sound_volume,sound_pitch=excluded.sound_pitch,commands=excluded.commands")) {
                bindPortal(upsert, portal);
                upsert.executeUpdate();
            }
            return null;
        }).whenComplete((ignored, failure) -> plugin.runSync(() -> {
            if (failure != null) sender.sendMessage(Component.text("No se pudo guardar el portal: " + safeFailure(failure), NamedTextColor.RED));
            else {
                refresh(afterSave);
                sender.sendMessage(Component.text("Portal guardado: " + portal.name(), NamedTextColor.GREEN));
                if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player
                                ? player.getUniqueId() : null, sender.getName(),
                        update ? "portal.update" : "portal.create", key(portal.name()), "SUCCESS",
                        "destination=" + portal.destType() + ",enabled=" + portal.enabled()
                                + ",cost=" + portal.cost() + " " + portal.costCurrency());
            }
        }));
    }

    private static void bindPortal(PreparedStatement ps, Portal p) throws SQLException {
        ps.setString(1, p.name()); ps.setString(2, p.world());
        ps.setInt(3, p.minX()); ps.setInt(4, p.minY()); ps.setInt(5, p.minZ());
        ps.setInt(6, p.maxX()); ps.setInt(7, p.maxY()); ps.setInt(8, p.maxZ());
        ps.setString(9, p.destType()); ps.setString(10, p.destRef());
        ps.setString(11, p.destWorld());
        if (p.destX() == null || p.destY() == null || p.destZ() == null
                || p.destYaw() == null || p.destPitch() == null) {
            ps.setNull(12, java.sql.Types.REAL); ps.setNull(13, java.sql.Types.REAL);
            ps.setNull(14, java.sql.Types.REAL); ps.setNull(15, java.sql.Types.REAL);
            ps.setNull(16, java.sql.Types.REAL);
        } else {
            ps.setDouble(12, p.destX()); ps.setDouble(13, p.destY()); ps.setDouble(14, p.destZ());
            ps.setFloat(15, p.destYaw()); ps.setFloat(16, p.destPitch());
        }
        ps.setInt(17, p.enabled() ? 1 : 0); ps.setInt(18, p.cooldown());
        ps.setString(19, p.permission()); ps.setString(20, p.cost()); ps.setString(21, p.costCurrency());
        ps.setInt(22, p.particles() ? 1 : 0); ps.setInt(23, p.insecure() ? 1 : 0);
        ps.setString(24, p.fillType()); ps.setString(25, p.fillMaterial());
        ps.setString(26, p.particle()); ps.setString(27, p.particleMode());
        ps.setInt(28, p.particleCount()); ps.setString(29, p.soundEnter());
        ps.setString(30, p.soundArrive()); ps.setFloat(31, p.soundVolume());
        ps.setFloat(32, p.soundPitch()); ps.setString(33, p.commands());
    }

    private static String safeFailure(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
