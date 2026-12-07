package dev.sourcecore.performance;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Asesor de optimización: lee los archivos de configuración reales del servidor (server.properties,
 * bukkit.yml, spigot.yml y la configuración de Paper) y compara cada opción con una recomendación.
 * Si una opción no existe en el archivo (otra versión o plataforma) simplemente se omite: nunca se
 * inventan valores. Aplicar un cambio exige confirmación y genera una copia de seguridad previa.
 */
public final class OptimizationAdvisor {

    public enum Direction { LOWER_IS_BETTER, HIGHER_IS_BETTER, EQUALS }

    /** Regla de optimización. */
    public record Rule(String id, String file, String path, Direction direction, Object recommended, boolean restart) {
    }

    /** Resultado de comparar una regla con el valor actual del servidor. */
    public record Recommendation(Rule rule, Object current, Object recommended) {
        public String id() {
            return rule.id();
        }

        public String textKey(String part) {
            return "optimize." + rule.id() + "." + part;
        }
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String SPIGOT = "world-settings.default.";
    private static final int MAX_BACKUPS_PER_FILE = 20;

    private OptimizationAdvisor() {
    }

    private static List<Rule> rules(int viewDistance, int simulationDistance) {
        List<Rule> list = new ArrayList<>();
        list.add(new Rule("view-distance", "server.properties", "view-distance", Direction.LOWER_IS_BETTER, viewDistance, true));
        list.add(new Rule("simulation-distance", "server.properties", "simulation-distance", Direction.LOWER_IS_BETTER, simulationDistance, true));
        list.add(new Rule("spawn-monsters", "bukkit.yml", "spawn-limits.monsters", Direction.LOWER_IS_BETTER, 50, true));
        list.add(new Rule("spawn-ambient", "bukkit.yml", "spawn-limits.ambient", Direction.LOWER_IS_BETTER, 5, true));
        list.add(new Rule("mob-spawn-range", "spigot.yml", SPIGOT + "mob-spawn-range", Direction.LOWER_IS_BETTER, 6, true));
        list.add(new Rule("activation-animals", "spigot.yml", SPIGOT + "entity-activation-range.animals", Direction.LOWER_IS_BETTER, 16, true));
        list.add(new Rule("activation-monsters", "spigot.yml", SPIGOT + "entity-activation-range.monsters", Direction.LOWER_IS_BETTER, 24, true));
        list.add(new Rule("activation-villagers", "spigot.yml", SPIGOT + "entity-activation-range.villagers", Direction.LOWER_IS_BETTER, 16, true));
        list.add(new Rule("tracking-animals", "spigot.yml", SPIGOT + "entity-tracking-range.animals", Direction.LOWER_IS_BETTER, 32, true));
        list.add(new Rule("tracking-monsters", "spigot.yml", SPIGOT + "entity-tracking-range.monsters", Direction.LOWER_IS_BETTER, 32, true));
        list.add(new Rule("hopper-check", "spigot.yml", SPIGOT + "ticks-per.hopper-check", Direction.HIGHER_IS_BETTER, 8, true));
        list.add(new Rule("paper-optimize-explosions", "config/paper-world-defaults.yml", "environment.optimize-explosions", Direction.EQUALS, true, true));
        list.add(new Rule("paper-max-collisions", "config/paper-world-defaults.yml", "collisions.max-entity-collisions", Direction.LOWER_IS_BETTER, 2, true));
        list.add(new Rule("paper-redstone", "config/paper-world-defaults.yml", "misc.redstone-implementation", Direction.EQUALS, "ALTERNATE_CURRENT", true));
        return list;
    }

    public static Path serverRoot(SourceCorePlugin plugin) {
        return plugin.getDataFolder().toPath().toAbsolutePath().getParent().getParent();
    }

    /** Lee un valor del archivo; null si el archivo o la clave no existen. */
    static Object read(Path root, String file, String path) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path target = normalizedRoot.resolve(file).normalize();
        if (!target.startsWith(normalizedRoot) || Files.isSymbolicLink(target) || !Files.isRegularFile(target)) {
            return null;
        }
        try {
            if (!target.toRealPath().startsWith(normalizedRoot.toRealPath())) {
                return null;
            }
            if (file.endsWith(".properties")) {
                for (String line : Files.readAllLines(target, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith(path + "=")) {
                        return parseScalar(trimmed.substring(path.length() + 1).trim());
                    }
                }
                return null;
            }
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(target.toFile());
            return yaml.contains(path) ? yaml.get(path) : null;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static Object parseScalar(String text) {
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) {
            return Boolean.parseBoolean(text);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return text;
        }
    }

    /** true si la recomendación procede (el valor actual es peor que el recomendado). */
    static boolean needsChange(Rule rule, Object current) {
        if (current == null) {
            return false;
        }
        Object rec = rule.recommended();
        if (rule.direction() == Direction.EQUALS) {
            return !String.valueOf(current).equalsIgnoreCase(String.valueOf(rec));
        }
        if (!(current instanceof Number cur) || !(rec instanceof Number want)) {
            return false;
        }
        return rule.direction() == Direction.LOWER_IS_BETTER
                ? cur.doubleValue() > want.doubleValue()
                : cur.doubleValue() < want.doubleValue();
    }

    public static List<Recommendation> analyze(SourceCorePlugin plugin) {
        YamlConfiguration perf = plugin.configs().get("performance.yml");
        String profile = perf.getString("profile", "general-purpose");
        int view = perf.getInt("optimization.profiles." + profile + ".view-distance", 8);
        int sim = perf.getInt("optimization.profiles." + profile + ".simulation-distance", 6);
        Path root = serverRoot(plugin);
        List<Recommendation> out = new ArrayList<>();
        for (Rule rule : rules(view, sim)) {
            Object current = read(root, rule.file(), rule.path());
            if (needsChange(rule, current)) {
                Object recommended = rule.recommended();
                if (recommended instanceof String text && current instanceof String cur
                        && cur.equals(cur.toLowerCase(Locale.ROOT))) {
                    recommended = text.toLowerCase(Locale.ROOT);
                }
                out.add(new Recommendation(rule, current, recommended));
            }
        }
        return out;
    }

    /** Número de reglas que se evalúan (para mostrar cobertura). */
    public static int ruleCount() {
        return rules(8, 6).size();
    }

    public static Path backupDir(SourceCorePlugin plugin) {
        return plugin.getDataFolder().toPath().resolve("backups").resolve("server-config");
    }

    /** Conserva como máximo 20 copias por archivo, dejando espacio para la nueva. */
    private static void pruneBackups(Path directory, String prefix) throws IOException {
        try (var files = Files.list(directory)) {
            List<Path> obsolete = files
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(prefix + ".") && name.endsWith(".bak");
                    })
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .skip(MAX_BACKUPS_PER_FILE - 1L)
                    .toList();
            for (Path path : obsolete) {
                Files.deleteIfExists(path);
            }
        }
    }

    /** Aplica una recomendación creando antes una copia de seguridad del archivo. Devuelve la copia. */
    public static Path apply(SourceCorePlugin plugin, Recommendation rec) throws IOException {
        Path root = serverRoot(plugin).toAbsolutePath().normalize();
        Path target = root.resolve(rec.rule().file()).normalize();
        if (!target.startsWith(root) || Files.isSymbolicLink(target) || !Files.isRegularFile(target)) {
            throw new IOException("La ruta de configuración no es válida, es un enlace simbólico o el archivo no existe: "
                    + rec.rule().file());
        }
        Path realRoot = root.toRealPath();
        if (!target.toRealPath().startsWith(realRoot)) {
            throw new IOException("La configuración resuelve fuera de la carpeta del servidor.");
        }

        // La configuración puede haber cambiado mientras el administrador revisaba la vista previa.
        Object current = read(root, rec.rule().file(), rec.rule().path());
        if (current == null || !String.valueOf(current).equals(String.valueOf(rec.current()))) {
            throw new IOException("El valor de " + rec.rule().path()
                    + " cambió desde la vista previa. Vuelve a ejecutar el diagnóstico antes de aplicar.");
        }
        if (!needsChange(rec.rule(), current)) {
            throw new IOException("La recomendación " + rec.id() + " ya no requiere cambios.");
        }

        Path pluginRoot = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path backups = backupDir(plugin).toAbsolutePath().normalize();
        if (!backups.startsWith(pluginRoot)) {
            throw new IOException("La carpeta de copias no está dentro de SourceCore.");
        }
        Files.createDirectories(backups);
        if (!backups.toRealPath().startsWith(pluginRoot.toRealPath())) {
            throw new IOException("La carpeta de copias resuelve fuera de SourceCore.");
        }
        String name = rec.rule().file().replace('/', '_');
        Path backup = backups.resolve(name + "." + LocalDateTime.now().format(STAMP)
                + "-" + UUID.randomUUID().toString().substring(0, 8) + ".bak");
        // Primero conserva la copia actual; la retención se aplica solo después de completar el cambio.

        Files.copy(target, backup);
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".sourcecore.tmp");
        try {
            // Conserva los atributos/permisos del archivo original antes de escribir el temporal.
            Files.copy(target, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            if (rec.rule().file().endsWith(".properties")) {
                List<String> lines = new ArrayList<>(Files.readAllLines(target, StandardCharsets.UTF_8));
                boolean replaced = false;
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).trim().startsWith(rec.rule().path() + "=")) {
                        lines.set(i, rec.rule().path() + "=" + rec.recommended());
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    throw new IOException("Clave no encontrada: " + rec.rule().path());
                }
                Files.write(temporary, lines, StandardCharsets.UTF_8);
            } else {
                YamlConfiguration yaml = new YamlConfiguration();
                // Preserva comentarios de Paper/Bukkit al reescribir una sola opción.
                yaml.options().parseComments(true);
                try {
                    yaml.load(target.toFile());
                } catch (org.bukkit.configuration.InvalidConfigurationException ex) {
                    throw new IOException("YAML inválido: " + ex.getMessage(), ex);
                }
                yaml.set(rec.rule().path(), rec.recommended());
                yaml.save(temporary.toFile());
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            Path restore = null;
            try {
                restore = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".restore.tmp");
                Files.copy(backup, restore, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                try {
                    Files.move(restore, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(restore, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            } finally {
                if (restore != null) {
                    try {
                        Files.deleteIfExists(restore);
                    } catch (IOException cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
            }
            throw failure;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                plugin.getLogger().warning("No se pudo eliminar el temporal de optimización: " + cleanupFailure.getMessage());
            }
        }
        try {
            pruneBackups(backups, name);
        } catch (IOException ex) {
            plugin.getLogger().warning("No se pudieron depurar copias antiguas de " + rec.rule().file()
                    + "; la nueva copia previa sí se conservó: " + ex.getMessage());
        }
        return backup;
    }
}
