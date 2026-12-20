package dev.sourcecore.chat;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Read-only, idempotent importer for UUID-keyed SourceChat ignore lists.
 * Name-derived identities are deliberately not guessed or mapped to online UUIDs.
 */
public final class ChatLegacyImporter {
    private static final long MAX_FILE_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_PLAYERS = 100_000;
    private static final int MAX_IGNORES_PER_PLAYER = 10_000;
    private static final int MAX_TOTAL_IGNORES = 500_000;

    private record Ignore(UUID owner, UUID ignored) { }
    private record LegacyNick(UUID owner, String nickname) { }
    private record LegacyChatPreferences(UUID owner, String name, boolean mentions, boolean sounds, boolean chat, boolean privateMessages) { }
    private record LegacyChatFormat(String id, String permission, int priority, List<String> worlds, String pattern) { }
    private static final java.util.regex.Pattern SAFE_NICK = java.util.regex.Pattern.compile("^[\\p{L}\\p{N}_ ]{3,16}$");

    private ChatLegacyImporter() { }

    /**
     * Imports SourceChat's ordered MiniMessage chat.format profiles without overwriting
     * administrator-defined SourceCore profiles or modifying the legacy config.yml.
     */
    public static void importChatFormatsConfig(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;
        Path root = plugins.resolve("SourceChat").normalize();
        Path source = root.resolve("config.yml").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            plugin.getLogger().warning("SourceChat chat format import skipped: config.yml is not a regular file.");
            return;
        }
        try {
            long size = Files.size(source);
            if (size <= 0 || size > 2L * 1024L * 1024L) {
                plugin.getLogger().warning("SourceChat chat format import skipped: config.yml exceeds safe size bounds.");
                return;
            }
            byte[] bytes = Files.readAllBytes(source);
            YamlConfiguration legacy = new YamlConfiguration();
            legacy.loadFromString(new String(bytes, StandardCharsets.UTF_8));
            List<LegacyChatFormat> formats = new ArrayList<>();
            List<Map<?, ?>> configured = legacy.getMapList("chat.formats");
            for (int index = 0; index < Math.min(100, configured.size()); index++) {
                Map<?, ?> entry = configured.get(index);
                Object rawPattern = entry.get("format");
                if (!(rawPattern instanceof String pattern) || !validChatFormat(pattern)) continue;
                Object rawPermission = entry.get("permission");
                String permission = rawPermission == null ? "" : bounded(String.valueOf(rawPermission), 128);
                formats.add(new LegacyChatFormat("sourcechat-config-" + index, permission, 0, List.of(), pattern));
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes);
            Path formatDirectory = root.resolve("formats").normalize();
            if (formatDirectory.startsWith(root) && !Files.isSymbolicLink(formatDirectory)
                    && Files.isDirectory(formatDirectory, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.list(formatDirectory)) {
                    for (Path file : stream.filter(candidate ->
                                    candidate.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".yml"))
                            .sorted().limit(100).toList()) {
                        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                        String fileName = file.getFileName().toString();
                        String id = fileName.substring(0, fileName.length() - 4);
                        if (!id.matches("[A-Za-z0-9_-]{1,32}")) continue;
                        long fileSize = Files.size(file);
                        if (fileSize <= 0 || fileSize > 256L * 1024L) continue;
                        byte[] fileBytes = Files.readAllBytes(file);
                        digest.update(fileName.getBytes(StandardCharsets.UTF_8));
                        digest.update(fileBytes);
                        YamlConfiguration profile = new YamlConfiguration();
                        try {
                            profile.loadFromString(new String(fileBytes, StandardCharsets.UTF_8));
                        } catch (InvalidConfigurationException malformed) {
                            plugin.getLogger().warning("Skipping malformed SourceChat format profile " + fileName + ".");
                            continue;
                        }
                        String pattern = profile.getString("format", "");
                        if (!validChatFormat(pattern)) continue;
                        String permission = bounded(profile.getString("permission", ""), 128);
                        List<String> worlds = profile.getStringList("worlds").stream()
                                .filter(world -> world != null && !world.isBlank() && world.length() <= 64)
                                .limit(32).toList();
                        int priority = Math.max(-10_000, Math.min(10_000, profile.getInt("priority", 10)));
                        formats.add(new LegacyChatFormat("sourcechat-file-" + id, permission, priority, worlds, pattern));
                    }
                }
            }
            if (formats.isEmpty()) return;

            YamlConfiguration target = plugin.configs().get("chat.yml");
            ConfigurationSection existing = target.getConfigurationSection("format.profiles");
            if (existing != null && !existing.getKeys(false).isEmpty()) return;

            int imported = 0;
            for (LegacyChatFormat format : formats) {
                String base = "format.profiles." + format.id();
                target.set(base + ".permission", format.permission());
                target.set(base + ".priority", format.priority());
                target.set(base + ".worlds", format.worlds());
                target.set(base + ".format", format.pattern());
                imported++;
            }
            if (imported > 0) {
                plugin.configs().save("chat.yml");
                plugin.getLogger().info("Imported " + imported
                        + " ordered SourceChat chat format profiles (config.yml and formats/) into chat.yml; legacy files were preserved.");
            }

            String sourceKey = "chat-format:" + source.toRealPath();
            String fingerprint = HexFormat.of().formatHex(digest.digest());
            int importedCount = imported;
            plugin.database().transaction(connection -> {
                try (PreparedStatement marker = connection.prepareStatement(
                        "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?) "
                                + "ON CONFLICT(source_key) DO UPDATE SET fingerprint=excluded.fingerprint,"
                                + "imported_at=excluded.imported_at,records=excluded.records")) {
                    marker.setString(1, sourceKey);
                    marker.setString(2, fingerprint);
                    marker.setLong(3, System.currentTimeMillis());
                    marker.setInt(4, importedCount);
                    marker.executeUpdate();
                }
                return null;
            }).exceptionally(failure -> {
                plugin.getLogger().log(Level.WARNING, "Could not record SourceChat chat format import fingerprint.", unwrap(failure));
                return null;
            });
        } catch (IOException | InvalidConfigurationException | NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.WARNING,
                    "SourceChat chat format config could not be imported safely; original config.yml and formats/ were preserved.", failure);
        }
    }

    private static boolean validChatFormat(String pattern) {
        return pattern != null && !pattern.isBlank() && pattern.length() <= 2048
                && (pattern.contains("<player>") || pattern.contains("{player}"))
                && (pattern.contains("<message>") || pattern.contains("{message}"));
    }

    /** Imports SourceChat commands/*.yml into one bounded SourceCore command registry configuration. */
    /**
     * Imports the legacy multilingual offense dictionary into the shared chat filter.
     * Existing SourceCore entries are preserved and the legacy plugin files remain untouched.
     */
    public static void importFilterWordsConfig(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;
        Path root = plugins.resolve("SourceChat").normalize();
        Path directory = root.resolve("filters").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !directory.startsWith(root) || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Path offenseFile = directory.resolve("offense.yml").normalize();
        if (!offenseFile.startsWith(directory) || Files.isSymbolicLink(offenseFile)
                || !Files.isRegularFile(offenseFile, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (Files.size(offenseFile) <= 0 || Files.size(offenseFile) > 1_048_576L) return;
            YamlConfiguration offense = new YamlConfiguration();
            offense.loadFromString(Files.readString(offenseFile, StandardCharsets.UTF_8));
            if (!offense.getBoolean("enabled", true)) return;

            Set<String> whitelist = new LinkedHashSet<>();
            for (String word : offense.getStringList("word-whitelist")) {
                if (word != null && !word.isBlank()) whitelist.add(word.trim().toLowerCase(Locale.ROOT));
            }
            Set<String> words = new LinkedHashSet<>();
            addFilterWords(words, offense.getStringList("words"), whitelist, 500);

            List<String> languages = offense.getStringList("languages");
            for (String rawLanguage : languages.stream().limit(20).toList()) {
                if (rawLanguage == null) continue;
                String language = rawLanguage.trim().toLowerCase(Locale.ROOT);
                if (!language.matches("[a-z]{2}")) continue;
                Path pack = directory.resolve("languages").resolve(language + ".yml").normalize();
                if (!pack.startsWith(directory) || Files.isSymbolicLink(pack)
                        || !Files.isRegularFile(pack, LinkOption.NOFOLLOW_LINKS)) continue;
                long size = Files.size(pack);
                if (size <= 0 || size > 512L * 1024L) continue;
                YamlConfiguration languageConfig = new YamlConfiguration();
                try {
                    languageConfig.loadFromString(Files.readString(pack, StandardCharsets.UTF_8));
                } catch (InvalidConfigurationException malformed) {
                    plugin.getLogger().warning("Skipping malformed SourceChat offense dictionary: " + language + ".");
                    continue;
                }
                addFilterWords(words, languageConfig.getStringList("words"), whitelist, 1000);
            }
            if (words.isEmpty()) return;

            YamlConfiguration target = plugin.configs().get("chat.yml");
            List<String> merged = new ArrayList<>(target.getStringList("blocked-words"));
            Set<String> unique = new LinkedHashSet<>();
            for (String value : merged) {
                if (value != null && !value.isBlank() && value.length() <= 64) unique.add(value.trim());
            }
            int before = unique.size();
            for (String word : words) {
                if (unique.size() >= 6000) break;
                unique.add(word);
            }
            if (unique.size() == before) return;
            target.set("blocked-words", List.copyOf(unique));
            target.set("max-blocked-words", Math.max(1, Math.min(6000,
                    target.getInt("max-blocked-words", 6000))));
            plugin.configs().save("chat.yml");
            plugin.getLogger().info("Imported " + (unique.size() - before)
                    + " SourceChat offense dictionary entries into SourceCore chat.yml; legacy files were preserved.");
        } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Could not import SourceChat offense dictionaries; existing SourceCore filter settings were preserved.", failure);
        }
    }

    private static void addFilterWords(Set<String> target, List<String> values,
                                       Set<String> whitelist, int limit) {
        if (values == null) return;
        int added = 0;
        for (String raw : values) {
            if (added >= limit || target.size() >= 6000) return;
            if (raw == null) continue;
            String word = raw.trim().toLowerCase(Locale.ROOT);
            if (word.length() < 3 || word.length() > 64
                    || word.chars().anyMatch(Character::isISOControl)
                    || whitelist.contains(word)) continue;
            if (target.add(word)) added++;
        }
    }

    public static void importCustomCommands(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;
        Path root = plugins.resolve("SourceChat").normalize();
        Path directory = root.resolve("commands").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !directory.startsWith(root) || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            YamlConfiguration target = plugin.configs().get("custom-commands.yml");
            ConfigurationSection existing = target.getConfigurationSection("commands");
            if (existing != null && !existing.getKeys(false).isEmpty()) return;
            boolean legacyEnabled = true;
            Path legacyConfigPath = root.resolve("config.yml").normalize();
            if (legacyConfigPath.startsWith(root) && !Files.isSymbolicLink(legacyConfigPath)
                    && Files.isRegularFile(legacyConfigPath, LinkOption.NOFOLLOW_LINKS)
                    && Files.size(legacyConfigPath) <= 2L * 1024L * 1024L) {
                YamlConfiguration legacyConfig = new YamlConfiguration();
                try {
                    legacyConfig.loadFromString(new String(Files.readAllBytes(legacyConfigPath), StandardCharsets.UTF_8));
                    legacyEnabled = legacyConfig.getBoolean("custom-commands.enabled", true);
                } catch (InvalidConfigurationException malformed) {
                    plugin.getLogger().warning("SourceChat config.yml is malformed; custom commands retain the SourceCore enabled default.");
                }
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int imported = 0;
            try (var stream = Files.list(directory)) {
                for (Path file : stream.filter(candidate ->
                                candidate.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".yml"))
                        .sorted().limit(100).toList()) {
                    if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    String fileName = file.getFileName().toString();
                    long size = Files.size(file);
                    if (size <= 0 || size > 256L * 1024L) continue;
                    byte[] bytes = Files.readAllBytes(file);
                    digest.update(fileName.getBytes(StandardCharsets.UTF_8));
                    digest.update(bytes);
                    YamlConfiguration legacy = new YamlConfiguration();
                    try {
                        legacy.loadFromString(new String(bytes, StandardCharsets.UTF_8));
                    } catch (InvalidConfigurationException malformed) {
                        plugin.getLogger().warning("Skipping malformed SourceChat custom command file " + fileName + ".");
                        continue;
                    }
                    ConfigurationSection commands = legacy.getConfigurationSection("commands");
                    if (commands == null) continue;
                    for (String rawName : commands.getKeys(false)) {
                        if (imported >= 500) break;
                        String name = rawName.toLowerCase(java.util.Locale.ROOT);
                        if (!name.matches("[A-Za-z0-9_-]{1,32}")) continue;
                        ConfigurationSection command = commands.getConfigurationSection(rawName);
                        if (command == null) continue;
                        String base = "commands." + name;
                        if (target.contains(base)) continue;
                        target.set(base + ".enabled", command.getBoolean("enabled", true));
                        target.set(base + ".aliases", command.getStringList("aliases").stream()
                                .filter(alias -> alias != null && alias.matches("[A-Za-z0-9_-]{1,32}"))
                                .limit(10).toList());
                        target.set(base + ".description", bounded(command.getString("description", "Comando personalizado"), 256));
                        target.set(base + ".permission", bounded(command.getString("permission", ""), 128));
                        target.set(base + ".cooldown", Math.max(0, Math.min(3600, command.getInt("cooldown", 2))));
                        List<String> messages = command.isList("message") ? command.getStringList("message")
                                : command.contains("message") ? List.of(command.getString("message", "")) : List.of();
                        target.set(base + ".message", messages.stream().filter(value -> value != null && !value.isBlank())
                                .limit(50).map(value -> bounded(value, 2048)).toList());
                        target.set(base + ".actionbar", bounded(command.getString("actionbar", ""), 2048));
                        target.set(base + ".sound", bounded(command.getString("sound", ""), 128));
                        ConfigurationSection title = command.getConfigurationSection("title");
                        if (title != null) {
                            target.set(base + ".title.title", bounded(title.getString("title", ""), 2048));
                            target.set(base + ".title.subtitle", bounded(title.getString("subtitle", ""), 2048));
                            target.set(base + ".title.fade-in", Math.max(0, Math.min(200, title.getInt("fade-in", 10))));
                            target.set(base + ".title.stay", Math.max(0, Math.min(1200, title.getInt("stay", 50))));
                            target.set(base + ".title.fade-out", Math.max(0, Math.min(200, title.getInt("fade-out", 20))));
                        }
                        ConfigurationSection book = command.getConfigurationSection("book");
                        if (book != null) {
                            target.set(base + ".book.title", bounded(book.getString("title", "Libro"), 64));
                            target.set(base + ".book.author", bounded(book.getString("author", "SourceCore"), 64));
                            target.set(base + ".book.pages", book.getStringList("pages").stream().limit(50)
                                    .map(value -> bounded(value, 1500)).toList());
                        }
                        List<String> safePlayerActions = command.getStringList("run").stream()
                                .filter(value -> value != null && !value.isBlank())
                                .filter(value -> !value.trim().toLowerCase(java.util.Locale.ROOT).startsWith("[console]"))
                                .limit(10).map(value -> bounded(value, 256)).toList();
                        target.set(base + ".run", safePlayerActions);
                        imported++;
                    }
                }
            }
            if (imported == 0) return;
            target.set("enabled", legacyEnabled);
            target.set("allow-player-actions", true);
            target.set("allow-console-actions", false);
            plugin.configs().save("custom-commands.yml");
            plugin.getLogger().info("Imported " + imported
                    + " SourceChat custom commands; console actions and command overrides were not migrated.");
            String sourceKey = "custom-commands:" + directory.toRealPath();
            String fingerprint = HexFormat.of().formatHex(digest.digest());
            int importedCount = imported;
            plugin.database().transaction(connection -> {
                recordImport(connection, sourceKey, fingerprint, System.currentTimeMillis(), importedCount);
                return null;
            }).exceptionally(failure -> {
                plugin.getLogger().log(Level.WARNING, "Could not record SourceChat custom command import fingerprint.", unwrap(failure));
                return null;
            });
        } catch (IOException | NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.WARNING,
                    "SourceChat custom commands could not be imported safely; the original commands/ directory was preserved.", failure);
        }
    }

    /** Imports safe private welcome fields from SourceChat motd.profiles. Console commands, images and toast payloads are deliberately not executed. */
    public static void importMotdConfig(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;
        Path root = plugins.resolve("SourceChat").normalize();
        Path source = root.resolve("config.yml").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            long size = Files.size(source);
            if (size <= 0 || size > 2L * 1024L * 1024L) return;
            byte[] bytes = Files.readAllBytes(source);
            YamlConfiguration legacy = new YamlConfiguration();
            legacy.loadFromString(new String(bytes, StandardCharsets.UTF_8));
            ConfigurationSection profiles = legacy.getConfigurationSection("motd.profiles");
            if (profiles == null || profiles.getKeys(false).isEmpty()) return;

            YamlConfiguration target = plugin.configs().get("motd.yml");
            ConfigurationSection existing = target.getConfigurationSection("profiles");
            if (existing != null && !existing.getKeys(false).isEmpty()) return;
            target.set("animation-seconds", Math.max(1, Math.min(30, legacy.getInt("fx.animation-seconds", 5))));
            int imported = 0;
            for (String id : profiles.getKeys(false).stream().limit(100).toList()) {
                if (!id.matches("[A-Za-z0-9_-]{1,32}")) continue;
                ConfigurationSection profile = profiles.getConfigurationSection(id);
                if (profile == null) continue;
                String base = "profiles." + id;
                target.set(base + ".priority", Math.max(-10_000, Math.min(10_000, profile.getInt("priority", 0))));
                target.set(base + ".permission", bounded(profile.getString("permission", ""), 128));
                target.set(base + ".messages", profile.getStringList("messages").stream()
                        .filter(value -> value != null && !value.isBlank()).limit(100)
                        .map(value -> bounded(value, 2048)).toList());
                ConfigurationSection title = profile.getConfigurationSection("title");
                if (title != null) {
                    target.set(base + ".title.title", bounded(title.getString("title", ""), 2048));
                    target.set(base + ".title.subtitle", bounded(title.getString("subtitle", ""), 2048));
                    target.set(base + ".title.fade-in", Math.max(0, Math.min(1200, title.getInt("fade-in", 10))));
                    target.set(base + ".title.stay", Math.max(0, Math.min(1200, title.getInt("stay", 50))));
                    target.set(base + ".title.fade-out", Math.max(0, Math.min(1200, title.getInt("fade-out", 20))));
                }
                target.set(base + ".actionbar", bounded(profile.getString("actionbar", ""), 2048));
                ConfigurationSection boss = profile.getConfigurationSection("bossbar");
                if (boss != null) {
                    target.set(base + ".bossbar.text", bounded(boss.getString("text", ""), 2048));
                    target.set(base + ".bossbar.color", bounded(boss.getString("color", "PURPLE"), 32));
                    target.set(base + ".bossbar.overlay", bounded(boss.getString("overlay", "PROGRESS"), 32));
                    target.set(base + ".bossbar.seconds", Math.max(1, Math.min(120, boss.getInt("seconds", 6))));
                }
                target.set(base + ".sound", bounded(profile.getString("sound", ""), 128));
                target.set(base + ".toast.icon", bounded(profile.getString("toast.icon", "PLAYER_HEAD"), 64));
                target.set(base + ".toast.frame", bounded(profile.getString("toast.frame", "goal"), 32));
                target.set(base + ".toast.title", bounded(profile.getString("toast.title", ""), 512));
                target.set(base + ".toast.description", bounded(profile.getString("toast.description", ""), 512));
                target.set(base + ".commands", profile.getStringList("commands").stream()
                        .filter(value -> value != null && !value.isBlank()).limit(20)
                        .map(value -> bounded(value, 128)).toList());
                imported++;
            }
            if (imported == 0) return;
            plugin.configs().save("motd.yml");
            plugin.getLogger().info("Imported " + imported
                    + " SourceChat MOTD profiles into motd.yml; player commands remain disabled by default and image payloads were not imported.");
            String sourceKey = "motd:" + source.toRealPath();
            String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            int importedCount = imported;
            plugin.database().transaction(connection -> {
                recordImport(connection, sourceKey, fingerprint, System.currentTimeMillis(), importedCount);
                return null;
            }).exceptionally(failure -> {
                plugin.getLogger().log(Level.WARNING, "Could not record SourceChat MOTD import fingerprint.", unwrap(failure));
                return null;
            });
        } catch (IOException | InvalidConfigurationException | NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.WARNING, "SourceChat MOTD profiles could not be imported safely; config.yml was preserved.", failure);
        }
    }

    /**
     * One-time, non-destructive import of SourceChat join/quit profiles from config.yml.
     * Existing SourceCore profiles win; the bundled default profile is replaced only while pristine.
     */
    public static void importJoinQuitConfig(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;
        Path root = plugins.resolve("SourceChat").normalize();
        Path source = root.resolve("config.yml").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            plugin.getLogger().warning("SourceChat config import skipped: config.yml is not a regular file.");
            return;
        }
        try {
            long size = Files.size(source);
            if (size <= 0 || size > 2L * 1024L * 1024L) {
                plugin.getLogger().warning("SourceChat config import skipped: config.yml exceeds safe size bounds.");
                return;
            }
            byte[] bytes = Files.readAllBytes(source);
            YamlConfiguration legacy = new YamlConfiguration();
            legacy.loadFromString(new String(bytes, StandardCharsets.UTF_8));
            ConfigurationSection profiles = legacy.getConfigurationSection("joinquit.profiles");
            if (profiles == null || profiles.getKeys(false).isEmpty()) return;

            YamlConfiguration target = plugin.configs().get("joinquit.yml");
            ConfigurationSection bundledDefault = plugin.configs().defaultsOf("joinquit.yml")
                    .getConfigurationSection("profiles.default");
            ConfigurationSection currentDefault = target.getConfigurationSection("profiles.default");
            boolean pristineDefault = bundledDefault != null && currentDefault != null
                    && bundledDefault.getValues(true).equals(currentDefault.getValues(true));
            int imported = 0;
            for (String id : profiles.getKeys(false)) {
                if (!id.matches("[A-Za-z0-9_-]{1,32}")) continue;
                String targetPath = "profiles." + id;
                if (!target.contains(targetPath)) {
                    Object value = legacy.get("joinquit.profiles." + id);
                    if (value instanceof java.util.Map<?, ?>) {
                        target.set(targetPath, value);
                        imported++;
                    }
                } else if (id.equalsIgnoreCase("default") && pristineDefault) {
                    Object value = legacy.get("joinquit.profiles." + id);
                    if (value instanceof java.util.Map<?, ?>) {
                        target.set(targetPath, value);
                        imported++;
                        pristineDefault = false;
                    }
                }
            }
            if (imported > 0) {
                plugin.configs().save("joinquit.yml");
                plugin.getLogger().info("Imported " + imported
                        + " SourceChat join/quit profiles into joinquit.yml; original config.yml was preserved.");
            }
            String sourceKey = "joinquit:" + source.toRealPath();
            String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            int importedCount = imported;
            plugin.database().transaction(connection -> {
                try (PreparedStatement marker = connection.prepareStatement(
                        "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?) "
                                + "ON CONFLICT(source_key) DO UPDATE SET fingerprint=excluded.fingerprint,"
                                + "imported_at=excluded.imported_at,records=excluded.records")) {
                    marker.setString(1, sourceKey);
                    marker.setString(2, fingerprint);
                    marker.setLong(3, System.currentTimeMillis());
                    marker.setInt(4, importedCount);
                    marker.executeUpdate();
                }
                return null;
            }).exceptionally(failure -> {
                plugin.getLogger().log(Level.WARNING, "Could not record SourceChat join/quit import fingerprint.", unwrap(failure));
                return null;
            });
        } catch (IOException | InvalidConfigurationException | NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.WARNING,
                    "SourceChat join/quit config could not be imported safely; original config.yml was preserved.", failure);
        }
    }

    public static CompletableFuture<Integer> importIfPresent(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        Path root = plugins.resolve("SourceChat").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        Path source = root.resolve("data.yml").normalize();
        if (!source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "SourceChat/data.yml is not a regular non-symlink file; import was refused."));
        }
        if (usesNameIdentity(root)) {
            plugin.getLogger().warning("SourceChat profile import skipped: legacy identity mode is name-based or ambiguous. "
                    + "The original data.yml remains untouched; UUID reconciliation is required.");
            return CompletableFuture.completedFuture(0);
        }

        final byte[] bytes;
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            long size = Files.size(source);
            if (size <= 0 || size > MAX_FILE_BYTES) {
                throw new IOException("SourceChat/data.yml size is outside the safe import bounds.");
            }
            bytes = Files.readAllBytes(source);
            yaml.loadFromString(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "SourceChat/data.yml could not be read safely. It was preserved and no chat profiles were imported.", failure);
            return CompletableFuture.failedFuture(failure);
        }

        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            if (yaml.getKeys(false).isEmpty()) return CompletableFuture.completedFuture(0);
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "SourceChat/data.yml has no valid players section; import was refused."));
        }
        if (players.getKeys(false).size() > MAX_PLAYERS) {
            return CompletableFuture.failedFuture(new IllegalStateException("SourceChat profile count exceeds the safe import bound."));
        }

        List<Ignore> ignores = new ArrayList<>();
        List<LegacyNick> nicknames = new ArrayList<>();
        List<LegacyChatPreferences> chatPreferences = new ArrayList<>();
        for (String rawOwner : players.getKeys(false)) {
            UUID owner;
            try {
                owner = UUID.fromString(rawOwner);
            } catch (IllegalArgumentException nameDerivedOrInvalidKey) {
                // Never map a legacy name key to a currently online UUID.
                continue;
            }
            ConfigurationSection profile = players.getConfigurationSection(rawOwner);
            if (profile == null) continue;
            boolean mentions = profile.getBoolean("mentions", true);
            boolean sounds = profile.getBoolean("sounds", true);
            boolean chat = profile.getBoolean("chat", true);
            boolean privateMessages = profile.getBoolean("messages", true);
            if (!mentions || !sounds || !chat || !privateMessages) {
                String legacyName = bounded(profile.getString("name", owner.toString()), 64);
                if (legacyName.isBlank()) legacyName = owner.toString();
                chatPreferences.add(new LegacyChatPreferences(owner, legacyName, mentions, sounds, chat, privateMessages));
            }
            String legacyNick = profile.getString("nick");
            if (legacyNick != null && !legacyNick.isBlank()) {
                try {
                    String plainNick = PlainTextComponentSerializer.plainText()
                            .serialize(MiniMessage.miniMessage().deserialize(legacyNick)).trim();
                    if (SAFE_NICK.matcher(plainNick).matches()) nicknames.add(new LegacyNick(owner, plainNick));
                } catch (RuntimeException malformedNickname) {
                    plugin.getLogger().warning("Skipping malformed legacy nickname for profile " + rawOwner + ".");
                }
            }
            List<?> rawIgnores = profile.getList("ignored", List.of());
            if (rawIgnores == null) continue;
            if (rawIgnores.size() > MAX_IGNORES_PER_PLAYER) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "Ignore list exceeds the safe per-player import bound for " + rawOwner + "."));
            }
            for (Object rawIgnored : rawIgnores) {
                if (rawIgnored == null) continue;
                try {
                    UUID ignored = UUID.fromString(String.valueOf(rawIgnored));
                    if (!owner.equals(ignored)) {
                        ignores.add(new Ignore(owner, ignored));
                        if (ignores.size() > MAX_TOTAL_IGNORES) {
                            throw new IllegalStateException("Total legacy ignore records exceed the safe import bound.");
                        }
                    }
                } catch (IllegalArgumentException invalidUuid) {
                    plugin.getLogger().warning("Skipping invalid legacy ignore UUID in profile " + rawOwner + ".");
                }
            }
        }

        final String sourceKey;
        final String fingerprint;
        try {
            sourceKey = source.toRealPath().toString();
            fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException failure) {
            return CompletableFuture.failedFuture(failure);
        }

        if (ignores.isEmpty() && nicknames.isEmpty() && chatPreferences.isEmpty()) return CompletableFuture.completedFuture(0);
        return plugin.database().transaction(connection -> {
            String nicknameSourceKey = sourceKey + "#nicknames";
            String preferencesSourceKey = sourceKey + "#preferences";
            boolean ignoreImportNeeded = true;
            boolean nicknameImportNeeded = true;
            boolean preferencesImportNeeded = true;
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT source_key,fingerprint FROM sourcecore_chat_imports WHERE source_key IN (?,?,?)")) {
                check.setString(1, sourceKey);
                check.setString(2, nicknameSourceKey);
                check.setString(3, preferencesSourceKey);
                try (ResultSet rows = check.executeQuery()) {
                    while (rows.next()) {
                        if (!fingerprint.equals(rows.getString("fingerprint"))) continue;
                        if (sourceKey.equals(rows.getString("source_key"))) ignoreImportNeeded = false;
                        if (nicknameSourceKey.equals(rows.getString("source_key"))) nicknameImportNeeded = false;
                        if (preferencesSourceKey.equals(rows.getString("source_key"))) preferencesImportNeeded = false;
                    }
                }
            }
            if (!ignoreImportNeeded && !nicknameImportNeeded && !preferencesImportNeeded) return 0;
            int imported = 0;
            if (ignoreImportNeeded) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_chat_ignores(owner_uuid,ignored_uuid,created_at) VALUES(?,?,?)")) {
                    long now = System.currentTimeMillis();
                    for (Ignore ignore : ignores) {
                        insert.setString(1, ignore.owner().toString());
                        insert.setString(2, ignore.ignored().toString());
                        insert.setLong(3, now);
                        insert.addBatch();
                    }
                    int[] results = insert.executeBatch();
                    for (int result : results) {
                        if (result > 0 || result == Statement.SUCCESS_NO_INFO) imported++;
                    }
                }
            }
            int importedNicknames = 0;
            if (nicknameImportNeeded) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_chat_nicknames(owner_uuid,nickname,nickname_lower,updated_at) VALUES(?,?,?,?)")) {
                    long now = System.currentTimeMillis();
                    for (LegacyNick nickname : nicknames) {
                        insert.setString(1, nickname.owner().toString());
                        insert.setString(2, nickname.nickname());
                        insert.setString(3, nickname.nickname().toLowerCase(java.util.Locale.ROOT));
                        insert.setLong(4, now);
                        insert.addBatch();
                    }
                    int[] results = insert.executeBatch();
                    for (int result : results) {
                        if (result > 0 || result == Statement.SUCCESS_NO_INFO) importedNicknames++;
                    }
                }
            }
            int importedChatPreferences = 0;
            if (preferencesImportNeeded) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO player_data(uuid,name,name_lower,mentions,sounds,chat_enabled,private_messages_enabled) "
                                + "VALUES(?,?,?,?,?,?,?)")) {
                    for (LegacyChatPreferences preference : chatPreferences) {
                        insert.setString(1, preference.owner().toString());
                        insert.setString(2, preference.name());
                        insert.setString(3, preference.name().toLowerCase(java.util.Locale.ROOT));
                        insert.setInt(4, preference.mentions() ? 1 : 0);
                        insert.setInt(5, preference.sounds() ? 1 : 0);
                        insert.setInt(6, preference.chat() ? 1 : 0);
                        insert.setInt(7, preference.privateMessages() ? 1 : 0);
                        insert.addBatch();
                    }
                    int[] results = insert.executeBatch();
                    for (int result : results) {
                        if (result > 0 || result == Statement.SUCCESS_NO_INFO) importedChatPreferences++;
                    }
                }
            }
            long importedAt = System.currentTimeMillis();
            if (ignoreImportNeeded) {
                recordImport(connection, sourceKey, fingerprint, importedAt, imported);
            }
            if (nicknameImportNeeded) {
                recordImport(connection, nicknameSourceKey, fingerprint, importedAt, importedNicknames);
            }
            if (preferencesImportNeeded) {
                recordImport(connection, preferencesSourceKey, fingerprint, importedAt, importedChatPreferences);
            }
            return imported + importedNicknames + importedChatPreferences;
        }).whenComplete((count, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "SourceChat ignore-list import failed. The original data.yml was preserved.", unwrap(failure));
            } else if (count != null && count > 0) {
                plugin.getLogger().info("Imported " + count + " SourceChat ignore relationships, nicknames and/or chat preferences. Legacy data.yml was left untouched.");
            }
        });
    }

    /** Imports text-only legacy mail. Item attachments remain in the untouched legacy file. */
    public static CompletableFuture<Integer> importMailIfPresent(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return CompletableFuture.completedFuture(0);
        Path root = plugins.resolve("SourceChat").normalize();
        Path source = root.resolve("mail.yml").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "SourceChat/mail.yml is not a regular non-symlink file; import was refused."));
        }
        if (usesNameIdentity(root)) {
            plugin.getLogger().warning("SourceChat mail import skipped because legacy player identities are name-derived or ambiguous.");
            return CompletableFuture.completedFuture(0);
        }

        final byte[] bytes;
        final List<LegacyMail> messages = new ArrayList<>();
        int skippedAttachments = 0;
        try {
            long size = Files.size(source);
            if (size <= 0 || size > MAX_FILE_BYTES) throw new IOException("SourceChat/mail.yml exceeds safe size bounds.");
            bytes = Files.readAllBytes(source);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(bytes, StandardCharsets.UTF_8));
            Object raw = yaml.get("messages");
            if (!(raw instanceof List<?> rows)) {
                if (yaml.getKeys(false).isEmpty()) return CompletableFuture.completedFuture(0);
                throw new IOException("SourceChat/mail.yml has no valid messages list.");
            }
            if (rows.size() > MAX_PLAYERS) throw new IOException("SourceChat mail count exceeds the safe import bound.");
            for (Object value : rows) {
                if (!(value instanceof java.util.Map<?, ?> row)) continue;
                Object attachment = row.get("attachment");
                Object state = row.get("attachment-state");
                String attachmentState = state == null ? "" : String.valueOf(state);
                if (attachment instanceof String encoded && !encoded.isBlank()
                        || !attachmentState.isBlank() && !attachmentState.equals("claimed")
                        && !attachmentState.equals("aborted")) {
                    skippedAttachments++;
                    continue;
                }
                try {
                    String legacyId = UUID.fromString(String.valueOf(row.get("id"))).toString();
                    UUID sender = UUID.fromString(String.valueOf(row.get("sender-id")));
                    UUID recipient = UUID.fromString(String.valueOf(row.get("recipient-id")));
                    String senderName = bounded(String.valueOf(row.get("sender")), 16);
                    String recipientName = bounded(String.valueOf(row.get("recipient")), 16);
                    String subject = String.valueOf(row.get("subject"));
                    if (subject.length() > 64 || subject.chars().anyMatch(Character::isISOControl)) continue;
                    String body = bounded(String.valueOf(row.get("body")), 500);
                    long created = Long.parseLong(String.valueOf(row.get("created-at")));
                    if (created < 0) continue;
                    String message = subject.isBlank() ? body : "[" + subject + "] " + body;
                    if (message.length() > 600) continue;
                    boolean read = Boolean.parseBoolean(String.valueOf(row.get("read")));
                    boolean deletedBySender = Boolean.parseBoolean(String.valueOf(row.get("sender-deleted")));
                    messages.add(new LegacyMail(legacyId, sender, senderName, recipient, recipientName,
                            message, created, read, deletedBySender));
                } catch (RuntimeException invalid) {
                    plugin.getLogger().warning("Skipping malformed text-only SourceChat mail record.");
                }
            }
        } catch (IOException | InvalidConfigurationException failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "SourceChat/mail.yml could not be read safely. The original mailbox was preserved.", failure);
            return CompletableFuture.failedFuture(failure);
        }

        final String sourceKey;
        final String fingerprint;
        try {
            sourceKey = "mail:" + source.toRealPath();
            fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException failure) {
            return CompletableFuture.failedFuture(failure);
        }
        final int skipped = skippedAttachments;
        if (messages.isEmpty()) {
            if (skipped > 0) plugin.getLogger().warning(skipped
                    + " SourceChat mail records with item attachments or incomplete attachment transactions remain only in legacy mail.yml.");
            return CompletableFuture.completedFuture(0);
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT fingerprint FROM sourcecore_chat_imports WHERE source_key=?")) {
                check.setString(1, sourceKey);
                try (ResultSet row = check.executeQuery()) {
                    if (row.next() && fingerprint.equals(row.getString(1))) return 0;
                }
            }
            int imported = 0;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_chat_mail(sender_uuid,sender_name,recipient_uuid,recipient_name,message,"
                            + "created_at,read_at,deleted_by_sender,legacy_source,legacy_id) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                for (LegacyMail mail : messages) {
                    insert.setString(1, mail.sender().toString());
                    insert.setString(2, mail.senderName());
                    insert.setString(3, mail.recipient().toString());
                    insert.setString(4, mail.recipientName());
                    insert.setString(5, mail.message());
                    insert.setLong(6, mail.createdAt());
                    if (mail.read()) insert.setLong(7, mail.createdAt());
                    else insert.setNull(7, java.sql.Types.BIGINT);
                    insert.setInt(8, mail.deletedBySender() ? 1 : 0);
                    insert.setString(9, sourceKey);
                    insert.setString(10, mail.legacyId());
                    insert.addBatch();
                }
                for (int result : insert.executeBatch()) {
                    if (result > 0 || result == Statement.SUCCESS_NO_INFO) imported++;
                }
            }
            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?) "
                            + "ON CONFLICT(source_key) DO UPDATE SET fingerprint=excluded.fingerprint,"
                            + "imported_at=excluded.imported_at,records=sourcecore_chat_imports.records+excluded.records")) {
                marker.setString(1, sourceKey);
                marker.setString(2, fingerprint);
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, imported);
                marker.executeUpdate();
            }
            return imported;
        }).whenComplete((count, failure) -> {
            if (failure != null) plugin.getLogger().log(Level.SEVERE,
                    "SourceChat text-mail import failed; original mail.yml was preserved.", unwrap(failure));
            else {
                if (count != null && count > 0) plugin.getLogger().info(
                        "Imported " + count + " legacy SourceChat text mails; attachment-bearing mails were not altered or imported.");
                if (skipped > 0) plugin.getLogger().warning(skipped
                        + " SourceChat mail records with item attachments or incomplete attachment transactions remain only in legacy mail.yml.");
            }
        });
    }

    /**
     * Imports only committed item attachments from SourceChat's two-phase mail escrow.
     * PREPARED/MARKED/claim-in-flight entries are deliberately left untouched in the
     * legacy file because the matching playerdata marker may still be authoritative.
     */
    public static CompletableFuture<Integer> importMailAttachmentsIfPresent(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return CompletableFuture.completedFuture(0);
        Path root = plugins.resolve("SourceChat").normalize();
        Path source = root.resolve("mail.yml").normalize();
        if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !source.startsWith(root) || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "SourceChat/mail.yml is not a regular non-symlink file; attachment import was refused."));
        }
        if (usesNameIdentity(root)) {
            plugin.getLogger().warning("SourceChat attachment import skipped because legacy player identity is name-based or ambiguous.");
            return CompletableFuture.completedFuture(0);
        }

        final byte[] fileBytes;
        final String legacySource;
        final String markerKey;
        final String fingerprint;
        final List<LegacyAttachmentMail> attachments = new ArrayList<>();
        int skipped = 0;
        try {
            long size = Files.size(source);
            if (size <= 0 || size > MAX_FILE_BYTES) throw new IOException("SourceChat/mail.yml exceeds safe size bounds.");
            fileBytes = Files.readAllBytes(source);
            legacySource = "mail:" + source.toRealPath();
            markerKey = "mail-attachments:" + source.toRealPath();
            fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(fileBytes));

            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(fileBytes, StandardCharsets.UTF_8));
            Object raw = yaml.get("messages");
            if (!(raw instanceof List<?> rows)) {
                if (yaml.getKeys(false).isEmpty()) return CompletableFuture.completedFuture(0);
                throw new IOException("SourceChat/mail.yml has no valid messages list.");
            }
            if (rows.size() > MAX_PLAYERS) throw new IOException("SourceChat mail count exceeds the safe import bound.");

            for (Object value : rows) {
                if (!(value instanceof java.util.Map<?, ?> row)) continue;
                Object rawAttachment = row.get("attachment");
                Object rawState = row.get("attachment-state");
                String state = rawState == null ? "" : String.valueOf(rawState);
                if (!(rawAttachment instanceof String encoded) || encoded.isBlank() || !state.equals("committed")) {
                    if (rawAttachment instanceof String encodedValue && !encodedValue.isBlank()
                            || !state.isBlank() && !state.equals("claimed") && !state.equals("aborted")) skipped++;
                    continue;
                }
                try {
                    UUID legacyId = UUID.fromString(String.valueOf(row.get("id")));
                    UUID sender = UUID.fromString(String.valueOf(row.get("sender-id")));
                    UUID recipient = UUID.fromString(String.valueOf(row.get("recipient-id")));
                    String senderName = bounded(String.valueOf(row.get("sender")), 16);
                    String recipientName = bounded(String.valueOf(row.get("recipient")), 16);
                    String subject = String.valueOf(row.get("subject"));
                    String body = bounded(String.valueOf(row.get("body")), 500);
                    if (subject.length() > 64 || subject.chars().anyMatch(Character::isISOControl)) {
                        throw new IllegalArgumentException("Legacy mail subject exceeds safe bounds.");
                    }
                    long created = Long.parseLong(String.valueOf(row.get("created-at")));
                    if (created < 0) throw new IllegalArgumentException("Legacy mail timestamp is invalid.");
                    byte[] itemBytes = Base64.getDecoder().decode(encoded);
                    if (itemBytes.length == 0 || itemBytes.length > 65_536) {
                        throw new IllegalArgumentException("Legacy mail attachment exceeds the 64 KiB limit.");
                    }
                    ItemStack item = ItemStack.deserializeBytes(itemBytes);
                    if (item == null || item.getType().isAir() || item.getAmount() < 1 || item.getAmount() > 127) {
                        throw new IllegalArgumentException("Legacy mail attachment has an invalid item or amount.");
                    }
                    String message = subject.isBlank() ? body : "[" + subject + "] " + body;
                    if (message.length() > 600) throw new IllegalArgumentException("Legacy mail body exceeds safe bounds.");
                    boolean read = Boolean.parseBoolean(String.valueOf(row.get("read")));
                    boolean deletedBySender = Boolean.parseBoolean(String.valueOf(row.get("sender-deleted")));
                    attachments.add(new LegacyAttachmentMail(legacyId.toString(), sender, senderName, recipient,
                            recipientName, message, created, read, deletedBySender, itemBytes, item.getAmount()));
                } catch (RuntimeException malformed) {
                    skipped++;
                    plugin.getLogger().warning("Skipping malformed or unsupported committed SourceChat mail attachment; original mail.yml remains untouched.");
                }
            }
        } catch (IOException | InvalidConfigurationException | NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "SourceChat/mail.yml could not be read safely. Original mail and attachments were preserved.", failure);
            return CompletableFuture.failedFuture(failure);
        }

        final int skippedRecords = skipped;
        if (attachments.isEmpty()) {
            if (skippedRecords > 0) plugin.getLogger().warning(skippedRecords
                    + " SourceChat attachment/nonterminal records remain untouched in legacy mail.yml.");
            return CompletableFuture.completedFuture(0);
        }
        return plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT fingerprint FROM sourcecore_chat_imports WHERE source_key=?")) {
                check.setString(1, markerKey);
                try (ResultSet row = check.executeQuery()) {
                    if (row.next() && fingerprint.equals(row.getString(1))) return 0;
                }
            }

            int imported = 0;
            for (LegacyAttachmentMail mail : attachments) {
                try (PreparedStatement insertMail = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_chat_mail(sender_uuid,sender_name,recipient_uuid,recipient_name,"
                                + "message,created_at,read_at,deleted_by_sender,legacy_source,legacy_id) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                    insertMail.setString(1, mail.sender().toString());
                    insertMail.setString(2, mail.senderName());
                    insertMail.setString(3, mail.recipient().toString());
                    insertMail.setString(4, mail.recipientName());
                    insertMail.setString(5, mail.message());
                    insertMail.setLong(6, mail.createdAt());
                    if (mail.read()) insertMail.setLong(7, mail.createdAt());
                    else insertMail.setNull(7, java.sql.Types.BIGINT);
                    insertMail.setInt(8, mail.deletedBySender() ? 1 : 0);
                    insertMail.setString(9, legacySource);
                    insertMail.setString(10, mail.legacyId());
                    insertMail.executeUpdate();
                }

                long mailId;
                try (PreparedStatement lookup = connection.prepareStatement(
                        "SELECT id FROM sourcecore_chat_mail WHERE legacy_source=? AND legacy_id=?")) {
                    lookup.setString(1, legacySource);
                    lookup.setString(2, mail.legacyId());
                    try (ResultSet row = lookup.executeQuery()) {
                        if (!row.next()) throw new SQLException("Could not resolve imported SourceChat mail identity.");
                        mailId = row.getLong(1);
                    }
                }

                try (PreparedStatement insertAttachment = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_chat_mail_attachments(mail_id,legacy_source,legacy_id,item_data,"
                                + "item_amount,state,imported_at) VALUES(?,?,?,?,?,'AVAILABLE',?)")) {
                    insertAttachment.setLong(1, mailId);
                    insertAttachment.setString(2, legacySource);
                    insertAttachment.setString(3, mail.legacyId());
                    insertAttachment.setBytes(4, mail.itemData());
                    insertAttachment.setInt(5, mail.itemAmount());
                    insertAttachment.setLong(6, System.currentTimeMillis());
                    imported += insertAttachment.executeUpdate();
                }
            }

            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?) "
                            + "ON CONFLICT(source_key) DO UPDATE SET fingerprint=excluded.fingerprint,"
                            + "imported_at=excluded.imported_at,records=sourcecore_chat_imports.records+excluded.records")) {
                marker.setString(1, markerKey);
                marker.setString(2, fingerprint);
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, imported);
                marker.executeUpdate();
            }
            return imported;
        }).whenComplete((count, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "SourceChat committed-attachment import failed; the legacy mailbox was preserved.", unwrap(failure));
            } else if (count != null) {
                plugin.getLogger().info("Imported " + count + " committed SourceChat mail attachments into SourceCore; original mail.yml was left untouched.");
            }
            if (skippedRecords > 0) plugin.getLogger().warning(skippedRecords
                    + " SourceChat mail attachments or interrupted escrow transactions remain in the original mail.yml for manual/recovery reconciliation.");
        });
    }

    private record LegacyAttachmentMail(String legacyId, UUID sender, String senderName, UUID recipient,
                                        String recipientName, String message, long createdAt, boolean read,
                                        boolean deletedBySender, byte[] itemData, int itemAmount) { }

    private record LegacyMail(String legacyId, UUID sender, String senderName, UUID recipient, String recipientName,
                              String message, long createdAt, boolean read, boolean deletedBySender) { }

    private static void recordImport(java.sql.Connection connection, String sourceKey,
                                     String fingerprint, long importedAt, int records) throws SQLException {
        try (PreparedStatement marker = connection.prepareStatement(
                "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?) "
                        + "ON CONFLICT(source_key) DO UPDATE SET fingerprint=excluded.fingerprint,"
                        + "imported_at=excluded.imported_at,records=excluded.records")) {
            marker.setString(1, sourceKey);
            marker.setString(2, fingerprint);
            marker.setLong(3, importedAt);
            marker.setInt(4, records);
            marker.executeUpdate();
        }
    }

    private static String bounded(String value, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Legacy mail field outside safe bounds.");
        }
        return value;
    }

    private static boolean usesNameIdentity(Path root) {
        Path config = root.resolve("config.yml").normalize();
        if (!config.startsWith(root)) return true;
        if (!Files.exists(config, LinkOption.NOFOLLOW_LINKS)) return !Bukkit.getOnlineMode();
        if (Files.isSymbolicLink(config) || !Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) return true;
        try {
            if (Files.size(config) > 1_048_576L) return true;
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(Files.readString(config, StandardCharsets.UTF_8));
            String mode = yaml.getString("identity.mode", "auto");
            if (mode == null) return true;
            return switch (mode.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "uuid" -> false;
                case "name" -> true;
                case "auto" -> !Bukkit.getOnlineMode();
                default -> true;
            };
        } catch (IOException | InvalidConfigurationException failure) {
            return true;
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
