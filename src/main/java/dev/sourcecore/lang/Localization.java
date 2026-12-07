package dev.sourcecore.lang;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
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
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * Servicio de localización centralizado: carga idiomas desde {@code plugins/SourceCore/lang},
 * resuelve claves con fallback, aplica MiniMessage y cachea los mensajes sin placeholders.
 */
public final class Localization {

    public static final String SPANISH = "es_ES";
    public static final String ENGLISH = "en_US";

    /** Categorías del editor de traducciones (primer segmento de la clave). */
    public static final List<String> CATEGORIES = List.of(
            "general", "commands", "errors", "player", "afk", "performance", "entities",
            "protection", "alerts", "gui", "confirm", "notify", "system");

    private static final List<String> BUNDLED = List.of(SPANISH, ENGLISH);

    private final JavaPlugin plugin;
    private final MiniMessage mini = MiniMessage.miniMessage();
    private final Map<String, Map<String, String>> languages = new LinkedHashMap<>();
    private final Map<String, Component> cache = new ConcurrentHashMap<>();
    private volatile String defaultLanguage = SPANISH;

    public Localization(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public Path langDir() {
        try {
            return safeLangRoot();
        } catch (IOException ex) {
            throw new IllegalStateException("La carpeta lang no es segura o no está disponible.", ex);
        }
    }

    /** Carga (y copia desde el JAR si faltan) todos los idiomas. */
    public synchronized void load() {
        cache.clear();
        languages.clear();
        Path root;
        try {
            root = safeLangRoot();
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "La carpeta lang no es segura o no está disponible; se usarán los idiomas incluidos en memoria.", ex);
            languages.put(SPANISH, flatten(bundled(SPANISH)));
            languages.put(ENGLISH, flatten(bundled(ENGLISH)));
            return;
        }
        try (Stream<Path> stream = Files.list(root)) {
            List<Path> files = stream.filter(p -> p.getFileName().toString().endsWith(".yml")).sorted().toList();
            for (Path path : files) {
                String filename = path.getFileName().toString();
                String code = filename.substring(0, filename.length() - 4);
                if (!code.matches("[a-z]{2}_[A-Z]{2}")) {
                    plugin.getLogger().warning("Se ignora un archivo de idioma con código inválido: " + filename);
                    continue;
                }
                if (Files.isSymbolicLink(path) || !Files.isRegularFile(path)) {
                    plugin.getLogger().warning("Archivo de idioma no regular/simbólico; se conservará como .broken si es posible: " + filename);
                    quarantineInvalidLanguage(path, code);
                    continue;
                }
                try {
                    YamlConfiguration yaml = new YamlConfiguration();
                    yaml.load(path.toFile());
                    languages.put(code, flatten(yaml));
                } catch (Exception ex) {
                    plugin.getLogger().log(Level.SEVERE, "Idioma inválido: " + code + "; se conservará el archivo dañado y se restaurará el idioma incluido si corresponde.", ex);
                    quarantineInvalidLanguage(path, code);
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudieron leer los idiomas", ex);
        }
        for (String code : BUNDLED) {
            Path file = root.resolve(code + ".yml");
            if (!Files.exists(file) && !Files.isSymbolicLink(file)) {
                plugin.saveResource("lang/" + code + ".yml", false);
            }
        }
        if (!languages.containsKey(SPANISH)) {
            languages.put(SPANISH, flatten(bundled(SPANISH)));
        }
        if (!languages.containsKey(ENGLISH)) {
            languages.put(ENGLISH, flatten(bundled(ENGLISH)));
        }
    }

    private Path safeLangRoot() throws IOException {
        Path dataDirectory = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path root = dataDirectory.resolve("lang").normalize();
        if (!root.startsWith(dataDirectory)) {
            throw new IOException("La carpeta lang sale del directorio de datos del plugin.");
        }
        if (Files.isSymbolicLink(root)) {
            throw new IOException("La carpeta lang no puede ser un enlace simbólico.");
        }
        Files.createDirectories(root);
        if (Files.isSymbolicLink(root)) {
            throw new IOException("La carpeta lang no puede ser un enlace simbólico.");
        }
        Path realDataDirectory = dataDirectory.toRealPath();
        Path realRoot = root.toRealPath();
        if (!realRoot.startsWith(realDataDirectory)) {
            throw new IOException("La carpeta lang resuelve fuera del directorio de datos del plugin.");
        }
        return root;
    }

    private void quarantineInvalidLanguage(Path path, String code) {
        try {
            Path broken = path.resolveSibling(path.getFileName() + ".broken-" + Long.toUnsignedString(System.nanoTime()));
            Files.move(path, broken);
            plugin.getLogger().warning("Idioma dañado conservado en: " + broken.getFileName());
            if (BUNDLED.contains(code)) {
                plugin.saveResource("lang/" + code + ".yml", false);
            }
        } catch (IOException | IllegalArgumentException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudo conservar/restaurar el idioma dañado: " + code, ex);
        }
    }

    private static Map<String, String> flatten(YamlConfiguration yaml) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String key : yaml.getKeys(true)) {
            if (yaml.isConfigurationSection(key)) {
                continue;
            }
            if (yaml.isList(key)) {
                map.put(key, String.join("\n", yaml.getStringList(key)));
            } else {
                map.put(key, String.valueOf(yaml.get(key)));
            }
        }
        return map;
    }

    private YamlConfiguration bundled(String code) {
        try (InputStream in = plugin.getResource("lang/" + code + ".yml")) {
            if (in == null) {
                return new YamlConfiguration();
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return new YamlConfiguration();
        }
    }

    /** Valores originales de un idioma incluido en el JAR (vacío si no es un idioma incluido). */
    public Map<String, String> bundledDefaults(String code) {
        return flatten(bundled(code));
    }

    public boolean isBundled(String code) {
        return BUNDLED.contains(code);
    }

    public synchronized Set<String> available() {
        return new LinkedHashSet<>(languages.keySet());
    }

    public synchronized boolean exists(String code) {
        return languages.containsKey(code);
    }

    public synchronized void setDefaultLanguage(String code) {
        String normalized = normalize(code);
        this.defaultLanguage = normalized != null && languages.containsKey(normalized) ? normalized : SPANISH;
        cache.clear();
    }

    public String defaultLanguage() {
        return defaultLanguage;
    }

    public synchronized Set<String> keys(String code) {
        Map<String, String> map = languages.get(code);
        return map == null ? Collections.emptySet() : new TreeSet<>(map.keySet());
    }

    public synchronized boolean has(String code, String key) {
        Map<String, String> map = languages.get(code);
        return map != null && map.containsKey(key);
    }

    /** Cadena sin procesar con cadena de fallback: idioma, predeterminado, español, inglés. */
    public synchronized String raw(String code, String key) {
        for (String candidate : new String[]{code, defaultLanguage, SPANISH, ENGLISH}) {
            if (candidate == null) {
                continue;
            }
            Map<String, String> map = languages.get(candidate);
            if (map != null) {
                String value = map.get(key);
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    /** Valor exacto en un idioma, sin fallback. */
    public synchronized String exact(String code, String key) {
        Map<String, String> map = languages.get(code);
        return map == null ? null : map.get(key);
    }

    public Component component(String code, String key, TagResolver... resolvers) {
        String raw = raw(code, key);
        if (raw == null) {
            return Component.text("!" + key + "!");
        }
        if (resolvers.length == 0) {
            String cacheKey = code + '\u0000' + key + '\u0000' + defaultLanguage;
            Component cached = cache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
            Component parsed = parse(raw);
            cache.put(cacheKey, parsed);
            return parsed;
        }
        return parse(raw, resolvers);
    }

    /** Interpreta texto MiniMessage arbitrario (por ejemplo, contenido del administrador). */
    public Component parse(String text, TagResolver... resolvers) {
        try {
            return mini.deserialize(text, resolvers);
        } catch (RuntimeException ex) {
            return Component.text(text);
        }
    }

    public List<String> lines(String code, String key, TagResolver... resolvers) {
        String raw = raw(code, key);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Collections.addAll(out, raw.split("\n"));
        return out;
    }

    /** Categoría del editor de traducciones a la que pertenece una clave (siempre una de {@link #CATEGORIES}). */
    public String categoryOf(String key) {
        if (key.startsWith("gui.entities.") || key.startsWith("gui.chunks.")) {
            return "entities";
        }
        if (key.startsWith("system.first-start") || key.startsWith("gui.settings.pending-warning")
                || key.startsWith("gui.settings.pending-hover") || key.equals("afk.now-afk") || key.equals("afk.no-longer-afk")) {
            return "notify";
        }
        for (String segment : key.split("\\.")) {
            if (segment.equals("confirm") || segment.startsWith("confirm-")) {
                return "confirm";
            }
        }
        int dot = key.indexOf('.');
        String head = dot < 0 ? key : key.substring(0, dot);
        String mapped = switch (head) {
            case "cleanup", "optimize", "diag" -> "performance";
            case "limits" -> "protection";
            case "server", "guide" -> "commands";
            default -> head;
        };
        return CATEGORIES.contains(mapped) ? mapped : "general";
    }

    /** Claves de un idioma de referencia ausentes en {@code code}. */
    public synchronized List<String> missingKeys(String code, String reference) {
        Map<String, String> ref = languages.getOrDefault(reference, Map.of());
        Map<String, String> own = languages.getOrDefault(code, Map.of());
        List<String> missing = new ArrayList<>();
        for (String key : ref.keySet()) {
            if (!own.containsKey(key)) {
                missing.add(key);
            }
        }
        Collections.sort(missing);
        return missing;
    }

    /** Establece una traducción y la guarda en disco. */
    public synchronized void setValue(String code, String key, String value) throws IOException {
        Map<String, String> map = languages.get(code);
        if (map == null) {
            throw new IOException("Idioma desconocido: " + code);
        }
        String previous = map.put(key, value);
        try {
            write(code);
        } catch (IOException ex) {
            if (previous == null) {
                map.remove(key);
            } else {
                map.put(key, previous);
            }
            throw ex;
        }
        cache.clear();
    }

    /** Restaura una clave desde el JAR. Devuelve false si el JAR no la contiene. */
    public synchronized boolean restoreKey(String code, String key) throws IOException {
        String original = bundledDefaults(code).get(key);
        if (original == null) {
            return false;
        }
        setValue(code, key, original);
        return true;
    }

    /** Restaura el archivo completo de un idioma incluido (se conserva una copia .bak). */
    public synchronized boolean restoreFile(String code) throws IOException {
        if (!isBundled(code)) {
            return false;
        }
        Path root = safeLangRoot();
        Path file = root.resolve(code + ".yml").normalize();
        Path backup = root.resolve(code + ".yml.bak");
        if (Files.isSymbolicLink(file) || Files.isSymbolicLink(backup)) {
            throw new IOException("El archivo o backup del idioma no puede ser un enlace simbólico: " + code);
        }
        Path temporary = Files.createTempFile(root, code + ".", ".restore.tmp");
        try {
            try (InputStream resource = plugin.getResource("lang/" + code + ".yml")) {
                if (resource == null) {
                    throw new IOException("No existe el idioma incluido en el JAR: " + code);
                }
                Files.copy(resource, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            YamlConfiguration restored = new YamlConfiguration();
            try {
                restored.load(temporary.toFile());
            } catch (org.bukkit.configuration.InvalidConfigurationException ex) {
                throw new IOException("El idioma incluido en el JAR no es YAML válido: " + code, ex);
            }
            if (Files.exists(file)) {
                Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            moveAtomically(temporary, file);
            languages.put(code, flatten(restored));
            cache.clear();
            return true;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Duplica un idioma con un nuevo código. */
    public synchronized boolean duplicate(String from, String newCode) throws IOException {
        if (!newCode.matches("[a-z]{2}_[A-Z]{2}") || languages.containsKey(newCode) || !languages.containsKey(from)) {
            return false;
        }
        languages.put(newCode, new LinkedHashMap<>(languages.get(from)));
        try {
            write(newCode);
        } catch (IOException ex) {
            languages.remove(newCode);
            throw ex;
        }
        return true;
    }

    /** Elimina un idioma personalizado (los incluidos en el JAR no se pueden eliminar). */
    public synchronized boolean delete(String code) throws IOException {
        if (isBundled(code) || !languages.containsKey(code)) {
            return false;
        }
        Path root = safeLangRoot();
        Path file = root.resolve(code + ".yml").normalize();
        if (!file.startsWith(root) || !root.equals(file.getParent()) || Files.isSymbolicLink(file)) {
            throw new IOException("Ruta de idioma no válida o enlace simbólico: " + code);
        }
        Files.deleteIfExists(file);
        languages.remove(code);
        cache.clear();
        return true;
    }

    /** Copia el idioma a lang/export/. */
    public synchronized Path export(String code) throws IOException {
        if (!languages.containsKey(code)) {
            throw new IOException("Idioma desconocido: " + code);
        }
        Path root = safeLangRoot();
        Path dir = root.resolve("export").normalize();
        if (Files.isSymbolicLink(dir)) {
            throw new IOException("La carpeta de exportación no puede ser un enlace simbólico.");
        }
        Files.createDirectories(dir);
        if (Files.isSymbolicLink(dir) || !dir.toRealPath().startsWith(root.toRealPath())) {
            throw new IOException("La carpeta de exportación resuelve fuera de la carpeta lang.");
        }
        Path source = root.resolve(code + ".yml").normalize();
        Path target = dir.resolve(code + ".yml").normalize();
        if (!source.startsWith(root) || !target.startsWith(dir) || Files.isSymbolicLink(source)
                || Files.isSymbolicLink(target) || !source.toRealPath().startsWith(root.toRealPath())) {
            throw new IOException("La ruta del idioma o de exportación no es segura.");
        }
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    /** Importa lang/import/&lt;code&gt;.yml como idioma, tras validar que es YAML correcto. */
    public synchronized boolean importLanguage(String code) throws IOException {
        if (!code.matches("[a-z]{2}_[A-Z]{2}") || languages.containsKey(code)) {
            return false; // Importar nunca sobrescribe un idioma existente.
        }
        Path langRoot = safeLangRoot();
        Path importDir = langRoot.resolve("import").normalize();
        Path source = importDir.resolve(code + ".yml").normalize();
        if (!source.startsWith(importDir) || Files.isSymbolicLink(importDir) || Files.isSymbolicLink(source)
                || !Files.isRegularFile(source)
                || !importDir.toRealPath().startsWith(langRoot.toRealPath())
                || !source.toRealPath().startsWith(importDir.toRealPath())) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(source.toFile());
        } catch (org.bukkit.configuration.InvalidConfigurationException ex) {
            throw new IOException("YAML inválido: " + ex.getMessage(), ex);
        }
        Map<String, String> previous = languages.put(code, flatten(yaml));
        try {
            write(code);
        } catch (IOException ex) {
            if (previous == null) {
                languages.remove(code);
            } else {
                languages.put(code, previous);
            }
            throw ex;
        }
        cache.clear();
        return true;
    }

    /** Códigos de archivos disponibles en lang/import/. */
    public List<String> importable() {
        try {
            Path root = safeLangRoot();
            Path dir = root.resolve("import").normalize();
            if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir)
                    || !dir.toRealPath().startsWith(root.toRealPath())) {
                return List.of();
            }
            try (Stream<Path> stream = Files.list(dir)) {
                return stream.filter(path -> !Files.isSymbolicLink(path) && Files.isRegularFile(path))
                        .map(path -> path.getFileName().toString())
                        .filter(name -> name.endsWith(".yml"))
                        .map(name -> name.substring(0, name.length() - 4))
                        .filter(code -> code.matches("[a-z]{2}_[A-Z]{2}"))
                        .sorted()
                        .toList();
            }
        } catch (IOException ex) {
            return List.of();
        }
    }

    private void write(String code) throws IOException {
        if (!code.matches("[a-z]{2}_[A-Z]{2}")) {
            throw new IOException("Código de idioma no válido: " + code);
        }
        Map<String, String> values = languages.get(code);
        if (values == null) {
            throw new IOException("Idioma desconocido: " + code);
        }
        Path root = safeLangRoot();
        Path target = root.resolve(code + ".yml").normalize();
        if (!target.startsWith(root) || Files.isSymbolicLink(target)) {
            throw new IOException("Ruta de idioma fuera de la carpeta lang o enlace simbólico: " + code);
        }
        Files.createDirectories(root);
        Path temporary = Files.createTempFile(root, code + ".", ".sourcecore.tmp");
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            for (Map.Entry<String, String> entry : values.entrySet()) {
                yaml.set(entry.getKey(), entry.getValue());
            }
            yaml.save(temporary.toFile());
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

    public static String normalize(String code) {
        if (code == null) {
            return null;
        }
        String[] parts = code.replace('-', '_').split("_");
        if (parts.length == 2) {
            return parts[0].toLowerCase(Locale.ROOT) + "_" + parts[1].toUpperCase(Locale.ROOT);
        }
        return code;
    }
}
