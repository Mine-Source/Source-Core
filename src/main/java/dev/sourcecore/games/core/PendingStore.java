package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Snapshots de jugadores en partida, persistidos para recuperarlos tras un reinicio. */
public final class PendingStore {

    private static final long MAX_PENDING_FILE_BYTES = 32L * 1024L * 1024L;

    private final SourceGamesRuntime plugin;
    private final File file;
    private final YamlConfiguration yaml;
    private boolean healthy = true;

    public PendingStore(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data/pending.yml");
        this.yaml = new YamlConfiguration();
        if (file.exists()) {
            if (!file.isFile() || file.length() <= 0 || file.length() > MAX_PENDING_FILE_BYTES) {
                healthy = false;
                plugin.blockRecovery("data/pending.yml está vacío, no es un archivo o supera 32 MiB; se conserva sin modificar");
                return;
            }
            try {
                yaml.load(file);
            } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
                healthy = false;
                plugin.blockRecovery("data/pending.yml está corrupto; se conserva para recuperación manual: " + ex.getMessage());
            }
        }
    }

    public synchronized boolean save(UUID id, PlayerSnapshot snapshot) {
        if (!healthy) return false;
        ConfigurationSection section = yaml.getConfigurationSection(id.toString());
        if (section == null) section = yaml.createSection(id.toString());
        snapshot.writeTo(section);
        return flush();
    }

    public synchronized boolean isHealthy() { return healthy; }

    public synchronized boolean has(UUID id) {
        return yaml.contains(id.toString());
    }

    /** Lee sin borrar: el snapshot solo se elimina después de restaurarlo correctamente. */
    public synchronized PlayerSnapshot get(UUID id) {
        if (!healthy) return null;
        ConfigurationSection section = yaml.getConfigurationSection(id.toString());
        if (section == null) return null;
        try {
            return PlayerSnapshot.readFrom(section);
        } catch (RuntimeException ex) {
            healthy = false;
            plugin.blockRecovery("no se pudo leer el snapshot de un jugador en pending.yml: " + ex.getMessage());
            return null;
        }
    }

    public synchronized boolean remove(UUID id) {
        if (!healthy) return false;
        ConfigurationSection section = yaml.getConfigurationSection(id.toString());
        if (section == null) return true;
        PlayerSnapshot backup;
        try {
            backup = PlayerSnapshot.readFrom(section);
        } catch (RuntimeException ex) {
            healthy = false;
            plugin.blockRecovery("no se pudo validar el snapshot antes de borrarlo: " + ex.getMessage());
            return false;
        }
        yaml.set(id.toString(), null);
        if (flush()) return true;
        // El archivo anterior conserva el snapshot; mantenerlo también en memoria.
        backup.writeTo(yaml.createSection(id.toString()));
        return false;
    }

    private boolean flush() {
        if (!healthy) return false;
        try {
            if (yaml.getKeys(false).isEmpty()) {
                if (!file.exists() || file.delete()) return true;
                throw new IOException("no se pudo borrar el archivo de snapshots vacío");
            }
            file.getParentFile().mkdirs();
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            yaml.save(tmp);
            if (tmp.length() <= 0 || tmp.length() > MAX_PENDING_FILE_BYTES) {
                tmp.delete();
                throw new IOException("pending.yml supera el límite de 32 MiB");
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            healthy = false;
            plugin.blockRecovery("no se pudo guardar pending.yml: " + ex.getMessage());
            return false;
        }
    }
}
