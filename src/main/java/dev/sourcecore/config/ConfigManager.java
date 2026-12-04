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
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;

/** Carga, valida, respalda y guarda los archivos YAML de SourceCore. */
public final class ConfigManager {

    public static final List<String> FILES = List.of(
            "config.yml", "modules.yml", "menus.yml", "performance.yml", "limits.yml", "storage.yml");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final JavaPlugin plugin;
    private final Map<String, YamlConfiguration> configs = new ConcurrentHashMap<>();
    private final Map<String, YamlConfiguration> defaults = new ConcurrentHashMap<>();

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** Carga todos los archivos. Si uno es inválido se usa su versión por defecto en memoria. */
    public List<String> loadAll() {
        List<String> errors = new ArrayList<>();
        plugin.getDataFolder().mkdirs();
        for (String name : FILES) {
            File file = new File(plugin.getDataFolder(), name);
            if (!file.exists()) {
                plugin.saveResource(name, false);
            }
            defaults.put(name, loadBundled(name));
            try {
                configs.put(name, loadFile(name));
            } catch (IOException | InvalidConfigurationException ex) {
                errors.add(name + ": " + ex.getMessage());
                plugin.getLogger().log(Level.SEVERE, "Configuración inválida en " + name + ", se usan los valores por defecto", ex);
                YamlConfiguration fallback = loadBundled(name);
                fallback.setDefaults(loadBundled(name));
                configs.put(name, fallback);
            }
        }
        return errors;
    }

    /**
     * Recarga de forma segura: si algún archivo es inválido, no se aplica nada y se devuelven los errores.
     */
    public List<String> reload() {
        List<String> errors = new ArrayList<>();
        Map<String, YamlConfiguration> fresh = new ConcurrentHashMap<>();
        for (String name : FILES) {
            try {
                File file = new File(plugin.getDataFolder(), name);
                if (!file.exists()) {
                    plugin.saveResource(name, false);
                }
                fresh.put(name, loadFile(name));
            } catch (IOException | InvalidConfigurationException ex) {
                errors.add(name + ": " + ex.getMessage());
            }
        }
        if (errors.isEmpty()) {
            configs.putAll(fresh);
        }
        return errors;
    }

    private YamlConfiguration loadFile(String name) throws IOException, InvalidConfigurationException {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.load(new File(plugin.getDataFolder(), name));
        cfg.setDefaults(defaults.getOrDefault(name, loadBundled(name)));
        return cfg;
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
        return plugin.getDataFolder().toPath().resolve("backups");
    }

    /** Guarda un archivo creando antes una copia de seguridad. */
    public void save(String file) throws IOException {
        File target = new File(plugin.getDataFolder(), file);
        backup(file);
        get(file).save(target);
    }

    /** Copia el archivo actual a backups/. Devuelve la copia o null si no existía. */
    public Path backup(String file) throws IOException {
        Path source = plugin.getDataFolder().toPath().resolve(file);
        if (!Files.exists(source)) {
            return null;
        }
        Files.createDirectories(backupDir());
        Path copy = backupDir().resolve(file + "." + LocalDateTime.now().format(STAMP) + ".bak");
        Files.copy(source, copy, StandardCopyOption.REPLACE_EXISTING);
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
        Path dir = backupDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith(file + "."))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
        }
    }

    /** Restaura la copia más reciente y la recarga. Devuelve false si no hay copias. */
    public boolean rollback(String file) throws IOException, InvalidConfigurationException {
        List<Path> backups = listBackups(file);
        if (backups.isEmpty()) {
            return false;
        }
        Path source = plugin.getDataFolder().toPath().resolve(file);
        Files.copy(backups.get(0), source, StandardCopyOption.REPLACE_EXISTING);
        Files.delete(backups.get(0));
        configs.put(file, loadFile(file));
        return true;
    }

    /** Restaura el archivo completo a los valores incluidos en el JAR (con copia previa). */
    public void resetFile(String file) throws IOException, InvalidConfigurationException {
        backup(file);
        plugin.saveResource(file, true);
        configs.put(file, loadFile(file));
    }
}
