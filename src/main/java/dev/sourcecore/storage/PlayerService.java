package dev.sourcecore.storage;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Caché de {@link PlayerData} de jugadores conectados con persistencia asíncrona. */
public final class PlayerService {

    private final SourceCorePlugin plugin;
    private final PlayerRepository repository;
    private static final int MAX_PENDING_LOADS = 2048;
    private static final long PENDING_LOAD_TTL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
    record PendingLoad(PlayerData data, long loadedAtNanos) {
    }

    private final Map<UUID, PlayerData> cache = new ConcurrentHashMap<>();
    /** Datos leídos durante pre-login que solo se promueven a la caché al entrar realmente. */
    private final Map<UUID, PendingLoad> pendingLoads = new ConcurrentHashMap<>();
    /** Una sola lectura SQLite por UUID: los intentos simultáneos esperan el mismo resultado. */
    private final Map<UUID, CompletableFuture<Boolean>> inFlightLoads = new ConcurrentHashMap<>();
    /** Reserva cupos ANTES de encolar consultas SQLite; limita también los pre-login aún en vuelo. */
    private final LoadAdmission loadAdmission = new LoadAdmission(MAX_PENDING_LOADS);
    private BukkitTask pendingCleanup;
    private volatile boolean shuttingDown;

    public PlayerService(SourceCorePlugin plugin, PlayerRepository repository) {
        this.plugin = plugin;
        this.repository = repository;
    }

    public PlayerRepository repository() {
        return repository;
    }

    /** Reutiliza una carga válida cuando otro plugin rechazó el intento anterior antes de PlayerJoinEvent. */
    static boolean reusePendingLoad(PendingLoad pending, UUID uuid, String name) {
        if (pending == null || !pending.data().uuid().equals(uuid)) {
            return false;
        }
        pending.data().name(name);
        return true;
    }

    /** Datos en caché o null si el jugador no está conectado. */
    public PlayerData get(UUID uuid) {
        return cache.get(uuid);
    }

    /** Carga bloqueante: usar solo desde hilos asíncronos (AsyncPlayerPreLoginEvent). */
    public boolean loadBlocking(UUID uuid, String name) {
        CompletableFuture<Boolean> loadFuture;
        boolean ownsLoad = false;
        synchronized (this) {
            if (shuttingDown || !plugin.isEnabled()) {
                return false;
            }
            long now = System.nanoTime();
            pendingLoads.entrySet().removeIf(entry ->
                    now - entry.getValue().loadedAtNanos() > PENDING_LOAD_TTL_NANOS);
            // Si otro plugin denegó el intento anterior después de nuestro pre-login,
            // no habrá PlayerJoinEvent: reutilizamos los datos ya leídos.
            PendingLoad existing = pendingLoads.get(uuid);
            if (reusePendingLoad(existing, uuid, name)) {
                return true;
            }

            // Dos handshakes simultáneos del mismo UUID no deben competir ni provocar
            // una falsa detección de duplicado. El segundo espera la misma lectura SQLite.
            loadFuture = inFlightLoads.get(uuid);
            if (loadFuture == null) {
                // La reserva ocurre ANTES de encolar SQLite. pending + in-flight nunca
                // puede superar MAX_PENDING_LOADS.
                if (!loadAdmission.tryBegin(uuid, pendingLoads.size())) {
                    plugin.getLogger().warning("Capacidad de admisión de pre-login agotada; se rechaza temporalmente la conexión de "
                            + name + " (pendientes=" + pendingLoads.size()
                            + ", en vuelo=" + loadAdmission.inFlightCount()
                            + ", máximo=" + MAX_PENDING_LOADS + ").");
                    return false;
                }
                loadFuture = new CompletableFuture<>();
                inFlightLoads.put(uuid, loadFuture);
                ownsLoad = true;
            }
        }

        if (!ownsLoad) {
            try {
                return loadFuture.join();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Falló la carga de pre-login compartida para " + name, ex);
                return false;
            }
        }

        boolean loaded = false;
        try {
            PlayerData data = repository.load(uuid).join().orElse(null);
            if (data == null) {
                data = new PlayerData(uuid, name);
            }
            data.name(name);
            long now = System.nanoTime();
            synchronized (this) {
                if (shuttingDown || !plugin.isEnabled()) {
                    return false;
                }
                pendingLoads.entrySet().removeIf(entry ->
                        now - entry.getValue().loadedAtNanos() > PENDING_LOAD_TTL_NANOS);
                if (pendingLoads.size() >= MAX_PENDING_LOADS) {
                    plugin.getLogger().warning("La cola de promoción de pre-login está llena; se rechaza " + name
                            + " (pendientes=" + pendingLoads.size() + ", máximo=" + MAX_PENDING_LOADS + ").");
                    return false;
                }
                pendingLoads.put(uuid, new PendingLoad(data, now));
                schedulePendingCleanup();
                loaded = true;
            }
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudieron cargar los datos persistentes de " + name
                    + ". Se rechazará el acceso para evitar sobrescribir sus preferencias con valores vacíos.", ex);
            return false;
        } finally {
            synchronized (this) {
                loadAdmission.finish(uuid);
                inFlightLoads.remove(uuid, loadFuture);
            }
            // Despierta todos los handshakes simultáneos con el mismo resultado.
            loadFuture.complete(loaded);
        }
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
        if (data != null) {
            // Un guardado de salida fallido puede conservar datos en caché; descarta la carga duplicada de pre-login.
            pendingLoads.remove(uuid);
        }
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

    public CompletableFuture<Void> handleQuit(Player player) {
        UUID uuid = player.getUniqueId();
        // No eliminar pendingLoads aquí: una reconexión rápida puede completar su pre-login
        // antes de que el servidor procese el PlayerQuitEvent de la sesión anterior.
        // La carga nueva pertenece a la próxima sesión y debe sobrevivir a este quit tardío.
        PlayerData data = cache.get(uuid);
        if (data == null) {
            return CompletableFuture.completedFuture(null);
        }
        data.lastSeen(System.currentTimeMillis());
        data.playtimeTicks(playtimeTicks(player));
        CompletableFuture<Void> future = save(data);
        future.whenComplete((ignored, ex) -> completeQuitSave(uuid, data, 1, ex));
        return future;
    }

    private void completeQuitSave(UUID uuid, PlayerData data, int attempt, Throwable failure) {
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (failure == null) {
                    if (Bukkit.getPlayer(uuid) == null) {
                        cache.remove(uuid, data);
                    }
                    return;
                }
                if (attempt < 3 && plugin.isEnabled() && cache.get(uuid) == data) {
                    long delay = 100L * attempt;
                    try {
                        Bukkit.getScheduler().runTaskLater(plugin, () -> {
                            if (cache.get(uuid) == data) {
                                save(data).whenComplete((ignored, retryFailure) ->
                                        completeQuitSave(uuid, data, attempt + 1, retryFailure));
                            }
                        }, delay);
                    } catch (IllegalPluginAccessException ignored) {
                        // El plugin está apagándose; flushAll() ya espera las escrituras aceptadas.
                    }
                } else if (failure != null) {
                    plugin.getLogger().log(Level.SEVERE,
                            "No se pudo persistir la salida de " + data.name() + " tras " + attempt + " intentos", failure);
                }
            });
        } catch (IllegalPluginAccessException ignored) {
            // El plugin ya está apagándose; no se accede a Bukkit desde el hilo de SQLite.
        }
    }

    /** Guarda y espera las escrituras de salida antes de cerrar SQLite (apagado). */
    public void flushAll() {
        shuttingDown = true;
        List<CompletableFuture<Void>> saves = new ArrayList<>();
        List<PlayerData> finalSnapshots = new ArrayList<>();
        Set<UUID> captured = new HashSet<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            saves.add(handleQuit(player));
            PlayerData data = cache.get(uuid);
            if (data != null && captured.add(uuid)) {
                finalSnapshots.add(data.copy());
            }
        }
        // Incluye también jugadores que ya salieron pero cuyo guardado de quit aún no terminó
        // o falló. En apagado no se puede depender de un callback que programe otro reintento Bukkit.
        for (Map.Entry<UUID, PlayerData> entry : cache.entrySet()) {
            if (captured.add(entry.getKey())) {
                finalSnapshots.add(entry.getValue().copy());
                saves.add(save(entry.getValue()));
            }
        }
        pendingLoads.clear();
        synchronized (this) {
            if (pendingCleanup != null) {
                pendingCleanup.cancel();
                pendingCleanup = null;
            }
        }
        if (!saves.isEmpty()) {
            try {
                CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new)).get(8, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                plugin.getLogger().log(Level.SEVERE, "Se interrumpió el guardado final de jugadores", ex);
            } catch (ExecutionException | TimeoutException ex) {
                plugin.getLogger().log(Level.SEVERE, "No todas las escrituras de jugadores terminaron antes del cierre; se reintentará una vez", ex);
                List<CompletableFuture<Void>> retry = finalSnapshots.stream().map(this::save).toList();
                try {
                    CompletableFuture.allOf(retry.toArray(CompletableFuture[]::new)).get(2, TimeUnit.SECONDS);
                } catch (InterruptedException retryInterrupted) {
                    Thread.currentThread().interrupt();
                    plugin.getLogger().log(Level.SEVERE, "Se interrumpió el reintento final de jugadores", retryInterrupted);
                } catch (ExecutionException | TimeoutException retryFailure) {
                    plugin.getLogger().log(Level.SEVERE, "El reintento final de jugadores también falló", retryFailure);
                }
            }
        }
        cache.clear();
    }

    public static long playtimeTicks(Player player) {
        return player.getStatistic(Statistic.PLAY_ONE_MINUTE);
    }

    /** Busca por nombre: prioriza la entrada en caché con lastSeen más reciente y luego consulta SQLite. */
    public CompletableFuture<Optional<PlayerData>> findByName(String name) {
        if (name == null || name.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        PlayerData newestCached = null;
        for (PlayerData data : cache.values()) {
            if (data.name().equalsIgnoreCase(name)
                    && (newestCached == null || data.lastSeen() > newestCached.lastSeen())) {
                newestCached = data;
            }
        }
        if (newestCached != null) {
            return CompletableFuture.completedFuture(Optional.of(newestCached));
        }
        return repository.findByName(name);
    }
}
