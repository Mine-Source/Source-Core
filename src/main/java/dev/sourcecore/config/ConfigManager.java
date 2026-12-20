package dev.sourcecore.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;

/** Carga, valida, respalda y guarda los archivos YAML de SourceCore. */
public final class ConfigManager {

    public static final List<String> FILES = List.of(
            "config.yml", "modules.yml", "menus.yml", "performance.yml", "limits.yml", "storage.yml", "economy.yml", "minions.yml", "warps.yml", "maintenance.yml", "chat.yml", "deaths.yml", "joinquit.yml", "motd.yml", "party-games.yml", "custom-commands.yml", "cosmetics.yml");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final JavaPlugin plugin;
    private final Map<String, YamlConfiguration> configs = new ConcurrentHashMap<>();
    private final Map<String, YamlConfiguration> defaults = new ConcurrentHashMap<>();

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** Carga todos los archivos. Un YAML inválido se conserva y se sustituye por el recurso del JAR. */
    public List<String> loadAll() {
        List<String> errors = new ArrayList<>();
        for (String name : FILES) {
            defaults.put(name, loadBundled(name));
            Path file = null;
            try {
                file = safeConfigPath(name);
                configs.put(name, loadFile(name));
            } catch (IOException | InvalidConfigurationException ex) {
                errors.add(name + ": " + ex.getMessage());
                plugin.getLogger().log(Level.SEVERE, "Configuración inválida en " + name + "; se conservará el archivo y se usarán los valores predeterminados.", ex);
                if (file != null) {
                    try {
                        quarantineAndRestore(name, file);
                    } catch (IOException recoveryFailure) {
                        ex.addSuppressed(recoveryFailure);
                        plugin.getLogger().log(Level.SEVERE, "No se pudo restaurar el archivo de configuración " + name, recoveryFailure);
                    }
                }
                configs.put(name, fallback(name));
            }
        }
        return errors;
    }

    /**
     * Recarga de forma segura: si algún archivo es inválido, no se aplica nada y se devuelven los errores.
     * Los archivos dañados se conservan y se restaura su recurso predeterminado para la siguiente recarga.
     */
    public List<String> reload() {
        List<String> errors = new ArrayList<>();
        Map<String, YamlConfiguration> fresh = new ConcurrentHashMap<>();
        for (String name : FILES) {
            Path file = null;
            try {
                file = safeConfigPath(name);
                fresh.put(name, loadFile(name));
            } catch (IOException | InvalidConfigurationException ex) {
                errors.add(name + ": " + ex.getMessage());
                if (file != null) {
                    try {
                        quarantineAndRestore(name, file);
                    } catch (IOException recoveryFailure) {
                        ex.addSuppressed(recoveryFailure);
                        plugin.getLogger().log(Level.SEVERE, "No se pudo conservar/restaurar " + name, recoveryFailure);
                    }
                }
            }
        }
        if (errors.isEmpty()) {
            configs.putAll(fresh);
        }
        return errors;
    }

    /**
     * Recupera únicamente los archivos afectados por una escritura fallida. Los archivos inválidos
     * vuelven a sus valores incluidos en el JAR, sin que un YAML ajeno impida restaurar los demás.
     */
    public List<String> reloadFiles(Collection<String> files) {
        List<String> errors = new ArrayList<>();
        Map<String, YamlConfiguration> fresh = new LinkedHashMap<>();
        for (String name : new LinkedHashSet<>(files)) {
            if (!FILES.contains(name)) {
                errors.add("Archivo de configuración no permitido: " + name);
                continue;
            }
            Path file = null;
            try {
                file = safeConfigPath(name);
                fresh.put(name, loadFile(name));
            } catch (IOException | InvalidConfigurationException ex) {
                errors.add(name + ": " + ex.getMessage());
                if (file != null) {
                    try {
                        quarantineAndRestore(name, file);
                    } catch (IOException recoveryFailure) {
                        ex.addSuppressed(recoveryFailure);
                        plugin.getLogger().log(Level.SEVERE, "No se pudo conservar/restaurar " + name, recoveryFailure);
                    }
                }
                fresh.put(name, fallback(name));
            }
        }
        configs.putAll(fresh);
        return errors;
    }

    private YamlConfiguration loadFile(String name) throws IOException, InvalidConfigurationException {
        Path file = safeConfigPath(name);
        if (Files.isSymbolicLink(file)
                || (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("El archivo no es regular o es un enlace simbólico: " + name);
        }
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            restoreBundled(name, file);
        }
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("No se pudo crear un archivo de configuración local seguro: " + name);
        }
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.load(file.toFile());
        cfg.setDefaults(bundledDefaults(name));
        return cfg;
    }

    private YamlConfiguration fallback(String name) {
        YamlConfiguration cfg = loadBundled(name);
        cfg.setDefaults(bundledDefaults(name));
        return cfg;
    }

    private Path safeConfigPath(String name) throws IOException {
        requireAllowedFile(name);
        Path root = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Files.createDirectories(root);
        Path target = root.resolve(name).normalize();
        if (!target.startsWith(root) || !root.equals(target.getParent())
                || !target.getParent().toRealPath().startsWith(root.toRealPath())) {
            throw new IOException("Ruta de configuración fuera del directorio de SourceCore: " + name);
        }
        return target;
    }

    private void quarantineAndRestore(String name, Path file) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            Path broken = file.resolveSibling(name + ".broken-" + STAMP.format(LocalDateTime.now())
                    + "-" + UUID.randomUUID().toString().substring(0, 8));
            Files.move(file, broken);
            plugin.getLogger().warning("Configuración dañada conservada en: " + broken.getFileName());
        }
        restoreBundled(name, file);
    }

    private void restoreBundled(String name, Path target) throws IOException {
        if (Files.isSymbolicLink(target)) {
            throw new IOException("No se sobrescribirá un enlace simbólico de configuración: " + name);
        }
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".restore.tmp");
        try {
            try (InputStream resource = plugin.getResource(name)) {
                if (resource == null) {
                    throw new IOException("No existe el recurso predeterminado: " + name);
                }
                Files.copy(resource, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.isSymbolicLink(target)) {
                throw new IOException("La ruta de configuración se convirtió en un enlace simbólico: " + name);
            }
            moveAtomically(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private YamlConfiguration bundledDefaults(String name) {
        return defaults.computeIfAbsent(name, this::loadBundled);
    }

    private YamlConfiguration loadBundled(String name) {
        try (InputStream in = plugin.getResource(name)) {
            if (in == null) {
                return new YamlConfiguration();
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return new YamlConfiguration();
        }
    }

    public YamlConfiguration get(String file) {
        YamlConfiguration cfg = configs.get(file);
        if (cfg == null) {
            throw new IllegalArgumentException("Archivo de configuración desconocido: " + file);
        }
        return cfg;
    }

    /** Configuración incluida en el JAR (valores predeterminados). */
    public YamlConfiguration defaultsOf(String file) {
        return defaults.getOrDefault(file, new YamlConfiguration());
    }

    public Path backupDir() {
        try {
            return safeBackupDir();
        } catch (IOException ex) {
            throw new IllegalStateException("La carpeta de backups no es segura o no está disponible.", ex);
        }
    }

    private Path safeBackupDir() throws IOException {
        Path data = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path directory = data.resolve("backups").normalize();
        if (!directory.startsWith(data) || Files.isSymbolicLink(directory)) {
            throw new IOException("La carpeta de backups está fuera de SourceCore o es un enlace simbólico.");
        }
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory) || !directory.toRealPath().startsWith(data.toRealPath())) {
            throw new IOException("La carpeta de backups resuelve fuera de SourceCore.");
        }
        return directory;
    }

    /** Guarda un archivo creando antes una copia de seguridad. */
    public void save(String file) throws IOException {
        saveAll(List.of(file));
    }

    /**
     * Guarda varios archivos como una operación coordinada: prepara todos los temporales y backups antes de sustituir
     * cualquiera. Si falla una sustitución, restaura los archivos ya sustituidos desde sus backups.
     */
    public void saveAll(Collection<String> files) throws IOException {
        LinkedHashSet<String> unique = new LinkedHashSet<>(files);
        if (unique.isEmpty()) {
            return;
        }
        Path root = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Map<String, Path> backups = new LinkedHashMap<>();
        Map<String, Path> temporaries = new LinkedHashMap<>();
        List<String> replaced = new ArrayList<>();
        try {
            for (String file : unique) {
                if (!FILES.contains(file)) {
                    throw new IOException("Archivo de configuración no permitido: " + file);
                }
                Path target = root.resolve(file).normalize();
                if (!target.startsWith(root)) {
                    throw new IOException("Ruta de configuración fuera de SourceCore: " + file);
                }
                Files.createDirectories(target.getParent());
                if (Files.isSymbolicLink(target)
                        || !target.getParent().toRealPath().startsWith(root.toRealPath())) {
                    throw new IOException("La ruta de configuración resuelve fuera de SourceCore o es un enlace simbólico: " + file);
                }
                Path backup = backup(file);
                if (backup != null) {
                    backups.put(file, backup);
                }
                Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".sourcecore.tmp");
                temporaries.put(file, temporary);
                get(file).save(temporary.toFile());
            }

            for (String file : unique) {
                Path target = root.resolve(file).normalize();
                Path temporary = temporaries.get(file);
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                replaced.add(file);
            }
        } catch (IOException failure) {
            for (int i = replaced.size() - 1; i >= 0; i--) {
                String file = replaced.get(i);
                Path target = root.resolve(file).normalize();
                Path backup = backups.get(file);
                try {
                    if (backup == null) {
                        Files.deleteIfExists(target);
                    } else {
                        Path restore = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".restore.tmp");
                        try {
                            Files.copy(backup, restore, StandardCopyOption.REPLACE_EXISTING);
                            try {
                                Files.move(restore, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                            } catch (AtomicMoveNotSupportedException ex) {
                                Files.move(restore, target, StandardCopyOption.REPLACE_EXISTING);
                            }
                        } finally {
                            Files.deleteIfExists(restore);
                        }
                    }
                } catch (IOException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            for (Throwable rollbackFailure : failure.getSuppressed()) {
                plugin.getLogger().log(Level.SEVERE,
                        "Falló la restauración transaccional de un archivo de configuración; revisa el estado en disco.",
                        rollbackFailure);
            }
            throw failure;
        } finally {
            for (Path temporary : temporaries.values()) {
                deleteTemporary(temporary);
            }
        }
    }

    private void requireAllowedFile(String file) throws IOException {
        if (!FILES.contains(file)) {
            throw new IOException("Archivo de configuración no permitido: " + file);
        }
    }

    private void deleteTemporary(Path temporary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "No se pudo eliminar el archivo temporal " + temporary, ex);
        }
    }

    /** Copia el archivo actual a backups/. Devuelve la copia o null si no existía. */
    public Path backup(String file) throws IOException {
        requireAllowedFile(file);
        Path source = safeConfigPath(file);
        if (Files.isSymbolicLink(source)) {
            throw new IOException("El archivo de configuración no es una ruta local segura: " + file);
        }
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().startsWith(plugin.getDataFolder().toPath().toRealPath())) {
            throw new IOException("El archivo de configuración resuelve fuera de SourceCore: " + file);
        }
        Path directory = safeBackupDir();
        Path copy = directory.resolve(file + "." + LocalDateTime.now().format(STAMP)
                + "-" + UUID.randomUUID().toString().substring(0, 8) + ".bak");
        Files.copy(source, copy);
        prune(file);
        return copy;
    }

    private void prune(String file) throws IOException {
        int keep = Math.max(1, get("config.yml").getInt("backups.keep", 10));
        List<Path> backups = listBackups(file);
        for (int i = keep; i < backups.size(); i++) {
            Files.deleteIfExists(backups.get(i));
        }
    }

    /** Copias de un archivo, de la más reciente a la más antigua. */
    public List<Path> listBackups(String file) throws IOException {
        requireAllowedFile(file);
        Path data = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path dir = data.resolve("backups").normalize();
        if (!dir.startsWith(data)) {
            throw new IOException("La carpeta de backups está fuera de SourceCore.");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !dir.toRealPath().startsWith(data.toRealPath())) {
            throw new IOException("La carpeta de backups resuelve fuera de SourceCore.");
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> !Files.isSymbolicLink(p) && Files.isRegularFile(p)
                            && p.getFileName().toString().startsWith(file + ".")
                            && p.getFileName().toString().endsWith(".bak"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
        }
    }

    /** Restaura la copia más reciente y la recarga. Devuelve false si no hay copias. */
    public boolean rollback(String file) throws IOException, InvalidConfigurationException {
        requireAllowedFile(file);
        List<Path> backups = listBackups(file);
        if (backups.isEmpty()) {
            return false;
        }
        Path selectedBackup = backups.get(0);
        Path directory = safeBackupDir();
        if (Files.isSymbolicLink(selectedBackup)
                || !Files.isRegularFile(selectedBackup, LinkOption.NOFOLLOW_LINKS)
                || !selectedBackup.toRealPath().startsWith(directory.toRealPath())) {
            throw new IOException("El backup seleccionado no es un archivo local seguro: " + selectedBackup.getFileName());
        }
        Path restoreSource = Files.createTempFile(directory, "rollback-" + file + "-", ".source.tmp");
        Path temporary = null;
        try {
            Path dataRoot = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
            Path target = safeConfigPath(file);
            if (Files.isSymbolicLink(target)) {
                throw new IOException("La ruta de restauración no es segura: " + file);
            }
            Files.createDirectories(target.getParent());
            if (!target.getParent().toRealPath().startsWith(dataRoot.toRealPath())) {
                throw new IOException("La ruta de restauración resuelve fuera de SourceCore: " + file);
            }

            // Preserva el backup elegido antes de crear una copia de seguridad del archivo actual:
            // el pruning podría eliminar el backup seleccionado cuando backups.keep sea 1.
            Files.copy(selectedBackup, restoreSource, StandardCopyOption.REPLACE_EXISTING);
            YamlConfiguration restored = new YamlConfiguration();
            restored.load(restoreSource.toFile());
            restored.setDefaults(bundledDefaults(file));

            backup(file);
            temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".rollback.tmp");
            Files.copy(restoreSource, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            configs.put(file, restored);
            try {
                Files.deleteIfExists(selectedBackup);
            } catch (IOException ex) {
                plugin.getLogger().log(Level.WARNING, "La configuración se restauró, pero no se pudo retirar el backup utilizado: " + selectedBackup, ex);
            }
            return true;
        } finally {
            deleteTemporary(restoreSource);
            if (temporary != null) {
                deleteTemporary(temporary);
            }
        }
    }

    /** Restaura el archivo completo a los valores incluidos en el JAR (con copia previa). */
    public void resetFile(String file) throws IOException, InvalidConfigurationException {
        requireAllowedFile(file);
        Path target = safeConfigPath(file);
        if (Files.isSymbolicLink(target)) {
            throw new IOException("No se sobrescribirá un enlace simbólico de configuración: " + file);
        }
        backup(file);
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".reset.tmp");
        try {
            try (InputStream resource = plugin.getResource(file)) {
                if (resource == null) {
                    throw new IOException("No existe el recurso predeterminado: " + file);
                }
                Files.copy(resource, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            YamlConfiguration reset = new YamlConfiguration();
            reset.load(temporary.toFile());
            reset.setDefaults(bundledDefaults(file));
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            configs.put(file, reset);
        } finally {
            deleteTemporary(temporary);
        }
    }
}
