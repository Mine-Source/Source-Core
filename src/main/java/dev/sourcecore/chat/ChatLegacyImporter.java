package dev.sourcecore.chat;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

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

    private ChatLegacyImporter() { }

    public static CompletableFuture<Integer> importIfPresent(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        Path root = plugins.resolve("Source-Chat").normalize();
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
                    "Source-Chat/data.yml is not a regular non-symlink file; import was refused."));
        }
        if (usesNameIdentity(root)) {
            plugin.getLogger().warning("Source-Chat profile import skipped: legacy identity mode is name-based or ambiguous. "
                    + "The original data.yml remains untouched; UUID reconciliation is required.");
            return CompletableFuture.completedFuture(0);
        }

        final byte[] bytes;
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            long size = Files.size(source);
            if (size <= 0 || size > MAX_FILE_BYTES) {
                throw new IOException("Source-Chat/data.yml size is outside the safe import bounds.");
            }
            bytes = Files.readAllBytes(source);
            yaml.loadFromString(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "Source-Chat/data.yml could not be read safely. It was preserved and no chat profiles were imported.", failure);
            return CompletableFuture.failedFuture(failure);
        }

        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            if (yaml.getKeys(false).isEmpty()) return CompletableFuture.completedFuture(0);
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Source-Chat/data.yml has no valid players section; import was refused."));
        }
        if (players.getKeys(false).size() > MAX_PLAYERS) {
            return CompletableFuture.failedFuture(new IllegalStateException("Source-Chat profile count exceeds the safe import bound."));
        }

        List<Ignore> ignores = new ArrayList<>();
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

        return plugin.database().transaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT fingerprint FROM sourcecore_chat_imports WHERE source_key=?")) {
                check.setString(1, sourceKey);
                try (ResultSet row = check.executeQuery()) {
                    if (row.next()) {
                        if (!fingerprint.equals(row.getString(1))) {
                            throw new SQLException("Source-Chat profile file changed after its one-time import; manual reconciliation is required.");
                        }
                        return 0;
                    }
                }
            }
            int imported = 0;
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
            try (PreparedStatement marker = connection.prepareStatement(
                    "INSERT INTO sourcecore_chat_imports(source_key,fingerprint,imported_at,records) VALUES(?,?,?,?)")) {
                marker.setString(1, sourceKey);
                marker.setString(2, fingerprint);
                marker.setLong(3, System.currentTimeMillis());
                marker.setInt(4, imported);
                marker.executeUpdate();
            }
            return imported;
        }).whenComplete((count, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Source-Chat ignore-list import failed. The original data.yml was preserved.", unwrap(failure));
            } else if (count != null && count > 0) {
                plugin.getLogger().info("Imported " + count + " Source-Chat ignore relationships. Legacy data.yml was left untouched.");
            }
        });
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
