package dev.sourcecore.storage;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;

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
    private final Map<UUID, PlayerData> cache = new ConcurrentHashMap<>();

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
        cache.put(uuid, data);
        return true;
    }

    /** Garantiza datos en caché (si la carga previa falló) y registra primera conexión. */
    public PlayerData ensure(Player player) {
        PlayerData data = cache.computeIfAbsent(player.getUniqueId(), id -> new PlayerData(id, player.getName()));
        data.name(player.getName());
        if (data.firstJoin() == 0L) {
            data.firstJoin(System.currentTimeMillis());
        }
        return data;
    }

    public CompletableFuture<Void> save(PlayerData data) {
        return repository.save(data).exceptionally(ex -> {
            plugin.getLogger().log(Level.WARNING, "No se pudieron guardar los datos de " + data.name(), ex);
            return null;
        });
    }

    /** Guarda tras un cambio de preferencia. */
    public void changed(PlayerData data) {
        save(data);
    }

    public void handleQuit(Player player) {
        PlayerData data = cache.remove(player.getUniqueId());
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
