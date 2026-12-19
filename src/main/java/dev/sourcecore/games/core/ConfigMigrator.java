package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.games.GameRegistry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Actualiza los archivos de configuración sin perder los valores del usuario:
 *  - añade las claves nuevas con su valor por defecto;
 *  - elimina las claves que la versión anterior traía y la nueva ya no (solo esas);
 *  - conserva las claves que el usuario añadió por su cuenta;
 *  - con apply, guarda una copia de seguridad antes de escribir y anota cada cambio en logs/config-changes.log.
 * Se ejecuta al arrancar y también a mano desde el panel o /games admin migrate [preview].
 */
public final class ConfigMigrator {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SourceGamesRuntime plugin;

    public ConfigMigrator(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    /** Migra un archivo al arrancar (aplica los cambios). */
    public void migrate(String path) {
        migrate(path, true);
    }

    /** Migra todos los archivos de configuración. Devuelve una línea por cambio ("archivo: cambio"). */
    public List<String> migrateAll(boolean apply) {
        List<String> all = new ArrayList<>();
        for (String f : new String[]{"config.yml", "menus.yml", "lang/es.yml", "lang/en.yml"}) {
            for (String c : migrate(f, apply)) all.add(f + ": " + c);
        }
        for (String id : GameRegistry.IDS) {
            String f = "games/" + id + ".yml";
            for (String c : migrate(f, apply)) all.add(f + ": " + c);
        }
        return all;
    }

    /**
     * Migra un archivo. Con apply=false solo calcula los cambios (vista previa).
     * Devuelve la lista de cambios.
     */
    public List<String> migrate(String path, boolean apply) {
        List<String> changes = new ArrayList<>();
        File file = new File(plugin.getDataFolder(), path);
        if (!file.exists()) return changes;
        String version = "1.4.4";
        YamlConfiguration defaults = bundled(path);
        if (defaults == null) return changes;

        File schemaFile = new File(plugin.getDataFolder(), "data/schema/" + path.replace('/', '_'));
        YamlConfiguration previous = schemaFile.exists() ? YamlConfiguration.loadConfiguration(schemaFile) : null;
        YamlConfiguration user = new YamlConfiguration();
        try {
            user.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            plugin.getLogger().severe("No se migra " + path + ": YAML corrupto o ilegible. Se conserva sin modificar: "
                    + ex.getMessage());
            return List.of("ERROR: YAML corrupto; archivo conservado sin cambios");
        }

        // Poka-Yoke: al actualizar desde esquemas anteriores, desarmar los eventos automáticos
        // y el control horario/climático. Se conserva el valor previo para que el administrador
        // pueda revisarlo, pero no se inicia actividad ni se altera el mundo sin activación explícita.
        if ("config.yml".equals(path) && user.getInt("config-version", 0) < 3) {
            if (user.getBoolean("events.enabled", true)) {
                user.set("_migration.events-enabled-before-1.4.4", true);
                user.set("events.enabled", false);
                changes.add("events.enabled desactivado por seguridad; valor anterior conservado en _migration");
            }
            if (user.getBoolean("world-control.enabled", true)) {
                user.set("_migration.world-control-enabled-before-1.4.4", true);
                user.set("world-control.enabled", false);
                changes.add("world-control.enabled desactivado por seguridad; valor anterior conservado en _migration");
            }
        }

        // Un valor suelto donde ahora hay una sección (por ejemplo "bossbar: true" en versiones antiguas)
        for (String key : sections(defaults)) {
            Object current = user.get(key);
            if (current != null && !user.isConfigurationSection(key)) {
                user.set(key, null);
                changes.add("reemplazada " + key + " (antes: " + current + ")");
            }
        }

        // Claves nuevas
        for (String key : leaves(defaults)) {
            if (!user.contains(key)) {
                user.set(key, defaults.get(key));
                changes.add("añadida " + key + " = " + defaults.get(key));
            }
        }

        // Claves que la versión anterior traía y la nueva ya no
        if (previous != null) {
            for (String key : leaves(previous)) {
                if (!defaults.contains(key) && user.contains(key)) {
                    Object value = user.get(key);
                    user.set("_obsolete." + key, value);
                    user.set("_obsolete._note", "Claves que la versión " + version
                            + " ya no usa. El plugin las ignora; revísalas y bórralas cuando quieras.");
                    user.set(key, null);
                    changes.add("archivada " + key + " en _obsolete (valor: " + value + ")");
                }
            }
        }

        if (!apply) return changes;

        if (!changes.isEmpty()) {
            try {
                Backups.snapshot(file, new File(plugin.getDataFolder(), "backups"),
                        plugin.getConfig().getInt("backups.keep", 10));
                user.save(file);
                for (String change : changes) log(path, change);
                plugin.getLogger().info("Configuración actualizada: " + path + " (" + changes.size() + " cambios).");
            } catch (IOException ex) {
                plugin.getLogger().warning("No se pudo actualizar " + path + ": " + ex.getMessage());
                return changes;
            }
        }

        try {
            schemaFile.getParentFile().mkdirs();
            defaults.save(schemaFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("No se pudo guardar el esquema de " + path + ": " + ex.getMessage());
        }
        return changes;
    }

    private YamlConfiguration bundled(String path) {
        try (InputStream in = plugin.getResource(path)) {
            if (in == null) return null;
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return null;
        }
    }

    private void log(String file, String change) {
        if (!plugin.getConfig().getBoolean("logs.enabled", true)) return;
        File log = new File(plugin.getDataFolder(), "logs/config-changes.log");
        try {
            log.getParentFile().mkdirs();
            Files.writeString(log.toPath(),
                    LocalDateTime.now().format(STAMP) + " | " + file + " | " + change + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            plugin.getLogger().warning("No se pudo escribir logs/config-changes.log: " + ex.getMessage());
        }
    }

    private static List<String> leaves(ConfigurationSection s) {
        List<String> out = new ArrayList<>();
        for (String k : s.getKeys(true)) {
            if (!s.isConfigurationSection(k)) out.add(k);
        }
        return out;
    }

    private static List<String> sections(ConfigurationSection s) {
        List<String> out = new ArrayList<>();
        for (String k : s.getKeys(true)) {
            if (s.isConfigurationSection(k)) out.add(k);
        }
        return out;
    }
}
