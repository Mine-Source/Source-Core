package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registro en disco de los bloques que una partida cambió (data/pending-blocks.yml).
 * Si el servidor se cae a mitad de partida, al arrancar se restauran. Los bloques de mundos que
 * aún no están cargados se reintentan hasta que el mundo aparezca (o se agotan los intentos y queda
 * avisado en la consola).
 */
public final class BlockJournal {

    private static final int MAX_ATTEMPTS = 40;
    private static final long MAX_JOURNAL_BYTES = 64L * 1024L * 1024L;

    private final SourceGamesRuntime plugin;
    private final File file;
    private List<Map<?, ?>> leftover = new ArrayList<>();
    private Map<Location, BlockData> live;
    private long lastWriteNanos;
    private BukkitTask pendingWrite;
    private BukkitTask recovery;
    private int attempts;
    private boolean recoveryStarted;
    private boolean recoveryFinished;
    private boolean recoveryWarningLogged;
    private Runnable recoveryComplete;

    public BlockJournal(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data/pending-blocks.yml");
    }

    /** La partida avisa cada cambio. Escribe como mucho cada 2 segundos. */
    public synchronized void sessionChanged(Map<Location, BlockData> changes) {
        live = changes;
        if (System.nanoTime() - lastWriteNanos >= 2_000_000_000L) {
            flushNow();
        } else if (pendingWrite == null) {
            pendingWrite = Bukkit.getScheduler().runTaskLater(plugin.core(), () -> {
                pendingWrite = null;
                flushNow();
            }, 40L);
        }
    }

    /** Llamado al cerrar la partida, después de restaurar los bloques. */
    public synchronized boolean clearSession() {
        live = null;
        if (pendingWrite != null) {
            pendingWrite.cancel();
            pendingWrite = null;
        }
        if (!leftover.isEmpty()) {
            save(List.of());
            plugin.blockRecovery("quedaron bloques pendientes de una recuperación anterior");
            return false;
        }
        boolean cleared = delete();
        if (cleared) plugin.markRecoveryReady();
        return cleared;
    }

    /**
     * Persiste bloques cuyo mundo se descargó antes de poder restaurarlos y reintenta
     * su recuperación. El callback se ejecuta solo después de restaurar y borrar el journal.
     */
    public synchronized void saveNow(Map<Location, BlockData> remaining, Runnable onComplete) {
        live = null;
        leftover.addAll(rowsOf(remaining));
        recoveryComplete = onComplete;
        recoveryStarted = true;
        recoveryFinished = false;
        recoveryWarningLogged = false;
        attempts = 0;
        plugin.blockRecovery("hay " + leftover.size() + " bloques pendientes de restauración");
        save(List.of());
        if (recovery != null) recovery.cancel();
        recovery = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::attempt, 1L, 20L * 10);
    }

    /**
     * Al arrancar: carga y restaura el journal antes de permitir nuevas partidas o regenerar mapas.
     * Si el archivo está corrupto o quedan bloques sin restaurar, no se ejecuta el callback:
     * el sistema permanece bloqueado de forma segura y conserva el journal para recuperación.
     */
    public synchronized void startRecovery(Runnable onComplete) {
        if (recoveryStarted) {
            if (recoveryFinished && onComplete != null) onComplete.run();
            else recoveryComplete = onComplete;
            return;
        }
        recoveryStarted = true;
        recoveryComplete = onComplete;
        if (!file.exists()) {
            completeRecovery();
            return;
        }

        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_JOURNAL_BYTES) {
            plugin.getLogger().severe("data/pending-blocks.yml está vacío, no es un archivo o supera 64 MiB. "
                    + "Se conserva y se bloquean los eventos para evitar una recuperación parcial.");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            plugin.getLogger().severe("No se puede leer data/pending-blocks.yml. Se conserva sin modificar y se bloquean los eventos: "
                    + ex.getMessage());
            return;
        }
        if (!yaml.isList("blocks")) {
            plugin.getLogger().severe("data/pending-blocks.yml no contiene una lista 'blocks'. Se conserva y se bloquean los eventos.");
            return;
        }

        leftover = new ArrayList<>(yaml.getMapList("blocks"));
        if (leftover.isEmpty()) {
            if (delete()) {
                completeRecovery();
            } else {
                plugin.getLogger().severe("No se pudo limpiar el journal vacío; los eventos seguirán bloqueados mientras se reintenta la limpieza.");
                recovery = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::attempt, 20L * 3, 20L * 10);
            }
            return;
        }
        plugin.getLogger().warning("Hay " + leftover.size() + " bloques de una partida interrumpida. Se restaurarán antes de iniciar eventos.");
        recovery = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::attempt, 20L * 3, 20L * 10);
    }

    private void completeRecovery() {
        if (recoveryFinished) return;
        recoveryFinished = true;
        recovery = null;
        plugin.markRecoveryReady();
        Runnable callback = recoveryComplete;
        recoveryComplete = null;
        if (callback != null) callback.run();
    }

    private synchronized void flushNow() {
        if (pendingWrite != null) {
            pendingWrite.cancel();
            pendingWrite = null;
        }
        lastWriteNanos = System.nanoTime();
        save(live == null ? List.of() : rowsOf(live));
    }

    private static List<Map<?, ?>> rowsOf(Map<Location, BlockData> changes) {
        List<Map<?, ?>> rows = new ArrayList<>();
        for (Map.Entry<Location, BlockData> e : changes.entrySet()) {
            Location l = e.getKey();
            if (l.getWorld() == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("world", l.getWorld().getName());
            row.put("x", l.getBlockX());
            row.put("y", l.getBlockY());
            row.put("z", l.getBlockZ());
            row.put("data", e.getValue().getAsString());
            rows.add(row);
        }
        return rows;
    }

    private synchronized void attempt() {
        attempts++;
        List<Map<?, ?>> remaining = new ArrayList<>();
        int restored = 0;
        for (Map<?, ?> row : leftover) {
            if (!validRow(row)) {
                remaining.add(row);
                continue;
            }
            World w = Bukkit.getWorld((String) row.get("world"));
            if (w == null) {
                remaining.add(row);
                continue;
            }
            try {
                BlockData data = Bukkit.createBlockData((String) row.get("data"));
                w.getBlockAt(num(row, "x"), num(row, "y"), num(row, "z")).setBlockData(data, false);
                restored++;
            } catch (RuntimeException ex) {
                // Nunca descartar silenciosamente datos que no se pudieron restaurar.
                remaining.add(row);
                if (!recoveryWarningLogged) {
                    plugin.getLogger().severe("Hay bloques pendientes que no se pueden restaurar. Se conserva el journal: " + ex.getMessage());
                    recoveryWarningLogged = true;
                }
            }
        }
        leftover = remaining;
        if (restored > 0) plugin.getLogger().info("Restaurados " + restored + " bloques de una partida interrumpida.");

        if (leftover.isEmpty()) {
            if (delete()) {
                if (recovery != null) recovery.cancel();
                completeRecovery();
            } else if (!recoveryWarningLogged) {
                plugin.getLogger().severe("Los bloques se restauraron, pero no se pudo borrar data/pending-blocks.yml. "
                        + "Los eventos siguen bloqueados y se reintentará la limpieza.");
                recoveryWarningLogged = true;
            }
        } else if (attempts >= MAX_ATTEMPTS && !recoveryWarningLogged) {
            plugin.getLogger().severe(leftover.size() + " bloques siguen pendientes (posiblemente mundo no cargado). "
                    + "Se reintentará cada 10 segundos; los eventos permanecen bloqueados y data/pending-blocks.yml se conserva.");
            recoveryWarningLogged = true;
        }
    }

    private static boolean validRow(Map<?, ?> row) {
        return row != null
                && row.get("world") instanceof String world && !world.isBlank() && world.length() <= 256
                && row.get("data") instanceof String data && !data.isBlank() && data.length() <= 512
                && validCoordinate(row.get("x"))
                && validCoordinate(row.get("y"))
                && validCoordinate(row.get("z"));
    }

    private static boolean validCoordinate(Object value) {
        if (!(value instanceof Number number)) return false;
        double coordinate = number.doubleValue();
        return Double.isFinite(coordinate) && coordinate == Math.rint(coordinate)
                && coordinate >= Integer.MIN_VALUE && coordinate <= Integer.MAX_VALUE;
    }

    /** Escribe la partida actual más lo pendiente de restaurar. Sin nada pendiente, borra el archivo. */
    private void save(List<Map<?, ?>> session) {
        List<Map<?, ?>> all = new ArrayList<>(session);
        all.addAll(leftover);
        if (all.isEmpty()) {
            delete();
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("blocks", all);
        try {
            file.getParentFile().mkdirs();
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            yaml.save(tmp);
            if (tmp.length() <= 0 || tmp.length() > MAX_JOURNAL_BYTES) {
                tmp.delete();
                throw new IOException("pending-blocks.yml supera el límite de 64 MiB");
            }
            try {
                Files.move(tmp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ex) {
            plugin.blockRecovery("no se pudo guardar data/pending-blocks.yml: " + ex.getMessage());
            // Si el journal deja de ser durable durante una partida, detenerla en el siguiente tick
            // para restaurar los cambios en memoria y no seguir modificando el mundo sin respaldo.
            if (!plugin.isShuttingDown() && plugin.events() != null && plugin.events().currentSession() != null) {
                Bukkit.getScheduler().runTask(plugin.core(), () -> {
                    if (plugin.events() != null && plugin.events().currentSession() != null) {
                        plugin.events().adminCancel();
                    }
                });
            }
        }
    }

    private boolean delete() {
        if (!file.exists()) return true;
        if (!file.delete()) {
            plugin.blockRecovery("no se pudo borrar data/pending-blocks.yml");
            return false;
        }
        return true;
    }

    private static int num(Map<?, ?> row, String key) {
        return row.get(key) instanceof Number n ? n.intValue() : 0;
    }
}
