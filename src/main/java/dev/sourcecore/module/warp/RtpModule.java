package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.util.Platform;
import dev.sourcecore.warp.HomeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** Bounded random teleport; never synchronously loads an unloaded chunk. */
public final class RtpModule implements Module, Listener {
    private static final int MAX_ATTEMPTS_HARD_LIMIT = 40;
    private final SourceCorePlugin plugin;
    private final Set<UUID> searching = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> searchTimeouts = new ConcurrentHashMap<>();

    public RtpModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "rtp"; }
    @Override public Set<String> dependencies() { return Set.of("homes"); }

    @Override
    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new RtpCommand());
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
        plugin.commands().unregisterAll(id());
        for (BukkitTask task : searchTimeouts.values()) task.cancel();
        searchTimeouts.clear();
        searching.clear();
        cooldowns.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clearSearch(event.getPlayer().getUniqueId());
        cooldowns.remove(event.getPlayer().getUniqueId());
    }

    private void clearSearch(UUID id) {
        searching.remove(id);
        BukkitTask timeout = searchTimeouts.remove(id);
        if (timeout != null) timeout.cancel();
    }

    private void start(Player player, String requestedWorld) {
        UUID id = player.getUniqueId();
        if (!player.hasPermission("sourcecore.warp.rtp.use")) {
            player.sendMessage(Component.text("No tienes permiso para usar RTP.", NamedTextColor.RED));
            return;
        }
        if (!searching.add(id)) {
            player.sendMessage(Component.text("Ya estás buscando un destino. Usa /rtp cancel.", NamedTextColor.YELLOW));
            return;
        }
        long now = System.currentTimeMillis();
        cooldowns.entrySet().removeIf(entry -> now - entry.getValue() > 86_400_000L);
        int cooldownSeconds = Math.max(0, Math.min(86_400, plugin.configs().get("warps.yml").getInt("rtp.cooldown-seconds", 300)));
        Long last = cooldowns.get(id);
        if (last != null && !player.hasPermission("sourcecore.warp.rtp.bypass")
                && now - last < cooldownSeconds * 1000L) {
            searching.remove(id);
            long remaining = Math.max(1, (cooldownSeconds * 1000L - (now - last) + 999) / 1000);
            player.sendMessage(Component.text("Debes esperar " + remaining + " s antes de volver a usar RTP.", NamedTextColor.RED));
            return;
        }
        World world = requestedWorld == null ? player.getWorld() : Bukkit.getWorld(requestedWorld);
        if (world == null) {
            searching.remove(id);
            player.sendMessage(Component.text("Ese mundo no está disponible.", NamedTextColor.RED));
            return;
        }
        List<String> allowed = plugin.configs().get("warps.yml").getStringList("rtp.enabled-worlds");
        if (allowed.isEmpty()) {
            if (!world.equals(player.getWorld())) {
                searching.remove(id);
                player.sendMessage(Component.text("RTP solo está habilitado en tu mundo actual.", NamedTextColor.RED));
                return;
            }
        } else if (allowed.stream().noneMatch(value -> value.equalsIgnoreCase(world.getName()))) {
            searching.remove(id);
            player.sendMessage(Component.text("RTP no está habilitado en ese mundo.", NamedTextColor.RED));
            return;
        }
        int min = Math.max(0, Math.min(100_000, plugin.configs().get("warps.yml").getInt("rtp.min-radius", 500)));
        int max = Math.max(min + 1, Math.min(100_000, plugin.configs().get("warps.yml").getInt("rtp.max-radius", 5000)));
        int attempts = Math.max(1, Math.min(MAX_ATTEMPTS_HARD_LIMIT,
                plugin.configs().get("warps.yml").getInt("rtp.max-attempts", 20)));
        Location center = world.getSpawnLocation();
        player.sendMessage(Component.text("Buscando un lugar seguro...", NamedTextColor.YELLOW));
        searchTimeouts.put(id, Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (searching.contains(id)) {
                clearSearch(id);
                if (player.isOnline()) player.sendMessage(Component.text("La búsqueda RTP superó el tiempo máximo y fue cancelada.", NamedTextColor.RED));
            }
        }, 20L * 15L));
        search(player, world, center.getX(), center.getZ(), min, max, attempts, 0);
    }

    private void search(Player player, World world, double centerX, double centerZ,
                        int min, int max, int attempts, int attempt) {
        UUID id = player.getUniqueId();
        if (!searching.contains(id) || !player.isOnline() || !plugin.modules().isActive("rtp")) return;
        if (attempt >= attempts) {
            clearSearch(id);
            player.sendMessage(Component.text("No se encontró un destino seguro. Inténtalo de nuevo.", NamedTextColor.RED));
            return;
        }
        double radius = Math.sqrt(min * (double) min + ThreadLocalRandom.current().nextDouble()
                * ((double) max * max - (double) min * min));
        double angle = ThreadLocalRandom.current().nextDouble() * Math.PI * 2.0;
        int x = (int) Math.floor(centerX + radius * Math.cos(angle));
        int z = (int) Math.floor(centerZ + radius * Math.sin(angle));
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        Platform.loadChunkAsync(world, chunkX, chunkZ).whenComplete((loaded, failure) -> plugin.runSync(() -> {
            if (!searching.contains(id) || !player.isOnline() || !plugin.modules().isActive("rtp")) return;
            if (failure != null || !Boolean.TRUE.equals(loaded)) {
                search(player, world, centerX, centerZ, min, max, attempts, attempt + 1);
                return;
            }
            int y = world.getHighestBlockYAt(x, z) + 1;
            Location candidate = new Location(world, x + 0.5, y, z + 0.5, player.getLocation().getYaw(),
                    player.getLocation().getPitch());
            HomeService homes = plugin.services().find(HomeService.class).orElse(null);
            Location safe = homes == null ? null : homes.findSafeLanding(candidate);
            if (safe == null) {
                search(player, world, centerX, centerZ, min, max, attempts, attempt + 1);
                return;
            }
            clearSearch(id);
            boolean accepted = homes.teleportLocation(player, safe, "sourcecore.warp.rtp.use", "rtp.teleport",
                    world.getName() + ":" + x + "," + y + "," + z);
            if (accepted && !player.hasPermission("sourcecore.warp.rtp.bypass")) {
                cooldowns.put(id, System.currentTimeMillis());
            } else if (!accepted && player.isOnline()) {
                player.sendMessage(Component.text("No se pudo iniciar el teletransporte.", NamedTextColor.RED));
            }
        }));
    }

    private final class RtpCommand extends SimpleCommand {
        private RtpCommand() { super(plugin, "rtp", "sourcecore.warp.rtp.use"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Solo los jugadores pueden usar RTP.", NamedTextColor.RED));
                return;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("cancel")) {
                if (searching.contains(player.getUniqueId())) {
                    clearSearch(player.getUniqueId());
                    player.sendMessage(Component.text("Búsqueda cancelada.", NamedTextColor.YELLOW));
                } else {
                    player.sendMessage(Component.text("No tienes una búsqueda activa.", NamedTextColor.GRAY));
                }
                return;
            }
            if (args.length > 1) {
                player.sendMessage(Component.text("Uso: /rtp [mundo] | /rtp cancel", NamedTextColor.YELLOW));
                return;
            }
            start(player, args.length == 1 ? args[0] : null);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) {
                List<String> worlds = plugin.configs().get("warps.yml").getStringList("rtp.enabled-worlds");
                return java.util.stream.Stream.concat(java.util.stream.Stream.of("cancel"), worlds.stream())
                        .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT)))
                        .toList();
            }
            return List.of();
        }
    }
}
