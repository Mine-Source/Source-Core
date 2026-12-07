package dev.sourcecore.storage;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Caché de {@link PlayerData} de jugadores conectados con persistencia asíncrona. */
public final class PlayerService {

    private final SourceCorePlugin plugin;
    private final PlayerRepository repository;
    private static final int MAX_PENDING_LOADS = 2048;
    private static final long PENDING_LOAD_TTL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
    private record PendingLoad(PlayerData data, long loadedAtNanos) {
    }

    private final Map<UUID, PlayerData> cache = new ConcurrentHashMap<>();
    /** Datos leídos durante pre-login que solo se promueven a la caché al entrar realmente. */
    private final Map<UUID, PendingLoad> pendingLoads = new ConcurrentHashMap<>();
    private BukkitTask pendingCleanup;

    public PlayerService(SourceCorePlugin plugin, PlayerRepository repository) {
        this.plugin = plugin;
        this.repository = repository;
    }

    public PlayerRepository repository() {
        return repository;
    }

    /** Datos en caché o null si el jugador no está conectado. */
    public PlayerData get(UUID uuid) {
        return cache.get(uuid);
    }

    /** Carga bloqueante: usar solo desde hilos asíncronos (AsyncPlayerPreLoginEvent). */
    public boolean loadBlocking(UUID uuid, String name) {
        PlayerData data;
        try {
            data = repository.load(uuid).join().orElse(null);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudieron cargar los datos persistentes de " + name
                    + ". Se rechazará el acceso para evitar sobrescribir sus preferencias con valores vacíos.", ex);
            return false;
        }
        if (data == null) {
            data = new PlayerData(uuid, name);
        }
        data.name(name);
        long now = System.nanoTime();
        pendingLoads.entrySet().removeIf(entry -> now - entry.getValue().loadedAtNanos() > PENDING_LOAD_TTL_NANOS);
        if (pendingLoads.size() >= MAX_PENDING_LOADS && !pendingLoads.containsKey(uuid)) {
            plugin.getLogger().warning("Cola de cargas de pre-login llena; se rechaza temporalmente la conexión de "
                    + name + " para proteger la memoria y los datos persistentes.");
            return false;
        }
        pendingLoads.put(uuid, new PendingLoad(data, now));
        schedulePendingCleanup();
        return true;
    }

    /** Programa una única limpieza diferida para liberar intentos de conexión que nunca llegaron a entrar. */
    private synchronized void schedulePendingCleanup() {
        if (pendingCleanup != null && !pendingCleanup.isCancelled()) {
            return;
        }
        try {
            pendingCleanup = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                long now = System.nanoTime();
                pendingLoads.entrySet().removeIf(entry -> now - entry.getValue().loadedAtNanos() > PENDING_LOAD_TTL_NANOS);
                synchronized (PlayerService.this) {
                    pendingCleanup = null;
                    if (!pendingLoads.isEmpty()) {
                        schedulePendingCleanup();
                    }
                }
            }, 20L * 60L * 5L);
        } catch (IllegalPluginAccessException ignored) {
            pendingCleanup = null;
        }
    }

    /** Promueve la carga de pre-login a la caché; null significa que no hay datos fiables para esta sesión. */
    public PlayerData ensure(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerData data = cache.get(uuid);
        if (data == null) {
            PendingLoad pending = pendingLoads.remove(uuid);
            if (pending == null || System.nanoTime() - pending.loadedAtNanos() > PENDING_LOAD_TTL_NANOS) {
                return null;
            }
            PlayerData previous = cache.putIfAbsent(uuid, pending.data());
            data = previous == null ? pending.data() : previous;
        }
        data.name(player.getName());
        if (data.firstJoin() == 0L) {
            data.firstJoin(System.currentTimeMillis());
        }
        return data;
    }

    public CompletableFuture<Void> save(PlayerData data) {
        // Registra el fallo sin convertir el future en éxito: los llamadores pueden detectar la pérdida de escritura.
        return repository.save(data).whenComplete((ignored, ex) -> {
            if (ex != null) {
                plugin.getLogger().log(Level.WARNING, "No se pudieron guardar los datos de " + data.name(), ex);
            }
        });
    }

    /** Guarda tras un cambio de preferencia. */
    public void changed(PlayerData data) {
        save(data);
    }

    public void handleQuit(Player player) {
        UUID uuid = player.getUniqueId();
        pendingLoads.remove(uuid);
        PlayerData data = cache.remove(uuid);
        if (data == null) {
            return;
        }
        data.lastSeen(System.currentTimeMillis());
        data.playtimeTicks(playtimeTicks(player));
        save(data);
    }

    /** Guarda y libera a todos los jugadores (apagado). */
    public void flushAll() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            handleQuit(player);
        }
        cache.clear();
        pendingLoads.clear();
        synchronized (this) {
            if (pendingCleanup != null) {
                pendingCleanup.cancel();
                pendingCleanup = null;
            }
        }
    }

    public static long playtimeTicks(Player player) {
        return player.getStatistic(Statistic.PLAY_ONE_MINUTE);
    }

    /** Busca por nombre: primero conectados, luego base de datos. */
    public CompletableFuture<Optional<PlayerData>> findByName(String name) {
        for (PlayerData data : cache.values()) {
            if (data.name().equalsIgnoreCase(name)) {
                return CompletableFuture.completedFuture(Optional.of(data));
            }
        }
        return repository.findByName(name);
    }
}
