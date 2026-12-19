package dev.sourcecore.cosmetics;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/** Read-only, repeatable migration of the supported SourceCosmetics/SourceChat catalog and player state. */
public final class CosmeticLegacyImporter {
    private static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;
    private static final int MAX_PLAYERS = 100_000;
    private static final int MAX_OWNED_PER_PLAYER = 5000;

    private CosmeticLegacyImporter() { }

    public static void importCatalog(SourceCorePlugin plugin) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) return;
        List<LegacyYaml> sources = new ArrayList<>();
        for (String directory : List.of("SourceCosmetics", "SourceChat")) {
            Path root = plugins.resolve(directory).normalize();
            if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                    || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue;
            Path catalog = root.resolve("cosmetics").normalize();
            if (!catalog.startsWith(root) || Files.isSymbolicLink(catalog)
                    || !Files.isDirectory(catalog, LinkOption.NOFOLLOW_LINKS)) continue;
            for (CosmeticService.Type type : CosmeticService.Type.values()) {
                Path file = catalog.resolve(type.name().toLowerCase(Locale.ROOT) + ".yml");
                LegacyYaml source = readLegacyYaml(plugin, file);
                if (source != null) sources.add(source);
            }
        }
        if (sources.isEmpty()) return;
        String fingerprint = fingerprint(sources);
        var target = plugin.configs().get("cosmetics.yml");
        String previousFingerprint = target.getString("legacy-imports.catalog-fingerprint");
        if (previousFingerprint != null && !previousFingerprint.isBlank()) {
            if (!previousFingerprint.equals(fingerprint)) plugin.getLogger().warning(
                    "Legacy cosmetics catalog changed after the initial import. Automatic re-import was skipped; reconcile catalog changes manually to avoid restoring deliberately removed entries.");
            return;
        }

        int imported = 0;
        for (LegacyYaml source : sources) {
            ConfigurationSection items = source.yaml().getConfigurationSection("items");
            if (items == null) continue;
            String typeName = source.path().getFileName().toString().replace(".yml", "").toLowerCase(Locale.ROOT);
            CosmeticService.Type type;
            try { type = CosmeticService.Type.valueOf(typeName.toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException invalid) { continue; }
            for (String rawId : items.getKeys(false)) {
                String id = rawId.toLowerCase(Locale.ROOT);
                if (!id.matches("[a-z0-9_-]{1,32}") || target.contains("catalog." + typeName + "." + id)) continue;
                ConfigurationSection item = items.getConfigurationSection(rawId);
                if (item == null) continue;
                String value = item.getString("value", "");
                if (value == null || value.isBlank() || value.length() > 256) continue;
                String display = item.getString("name", id);
                if (display == null || display.isBlank()) display = id;
                if (display.length() > 64) display = display.substring(0, 64);
                long price = item.getLong("price", 0L);
                if (price < 0 || price > 1_000_000_000_000L) continue;
                Material icon = Material.matchMaterial(item.getString("icon", "NAME_TAG"));
                if (icon == null || !icon.isItem() || icon.isAir()) icon = Material.NAME_TAG;
                String base = "catalog." + typeName + "." + id + ".";
                target.set(base + "display", display);
                target.set(base + "value", value);
                target.set(base + "price", Long.toString(price));
                target.set(base + "icon", icon.name());
                target.set(base + "enabled", item.getBoolean("enabled", true));
                String subtitle = item.getString("subtitle", "");
                if (subtitle != null && !subtitle.isBlank() && subtitle.length() <= 128) {
                    target.set(base + "subtitle", subtitle);
                }
                String permission = item.getString("permission", "");
                if (permission != null && permission.matches("[a-zA-Z0-9._-]{1,128}")) {
                    target.set(base + "permission", permission);
                }
                imported++;
            }
        }
        target.set("legacy-imports.catalog-fingerprint", fingerprint);
        target.set("legacy-imports.catalog-imported-at", System.currentTimeMillis());
        try {
            plugin.configs().backup("cosmetics.yml");
            plugin.configs().save("cosmetics.yml");
            plugin.getLogger().info("Initial legacy cosmetics catalog import completed: " + imported
                    + " entries. Legacy files were left untouched.");
        } catch (IOException failure) {
            plugin.getLogger().log(Level.SEVERE,
                    "Legacy cosmetics catalog could not be saved. The legacy files were preserved; no player ownership import will be attempted.", failure);
            throw new IllegalStateException("Could not persist imported cosmetics catalog.", failure);
        }
    }

    public static CompletableFuture<Integer> importPlayers(SourceCorePlugin plugin, CosmeticService service) {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null || !Files.isDirectory(plugins, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.completedFuture(0);
        }
        List<LegacyYaml> sources = new ArrayList<>();
        boolean unreadableSource = false;
        for (String directory : List.of("SourceCosmetics", "SourceChat")) {
            Path root = plugins.resolve(directory).normalize();
            if (!root.startsWith(plugins) || Files.isSymbolicLink(root)
                    || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue;
            Path file = root.resolve("data.yml").normalize();
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue;
            if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                unreadableSource = true;
                continue;
            }
            if (legacyUsesNameIdentity(plugin, root)) {
                plugin.getLogger().warning("Legacy cosmetics data in " + directory
                        + " uses name-derived identities. Automatic UUID import is deferred to avoid assigning cosmetics to the wrong account; the legacy file remains untouched.");
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "Legacy cosmetics identity mode requires manual UUID reconciliation."));
            }
            LegacyYaml source = readLegacyYaml(plugin, file);
            if (source != null) sources.add(source);
            else unreadableSource = true;
        }
        if (unreadableSource) return CompletableFuture.failedFuture(new IllegalStateException(
                "A legacy cosmetics data file exists but could not be read safely."));
        if (sources.isEmpty()) return CompletableFuture.completedFuture(0);

        String sourceKey = "sourcecosmetics:player-data:" + sources.stream()
                .map(source -> source.path().toString()).sorted().collect(java.util.stream.Collectors.joining("|"));
        String fingerprint = fingerprint(sources);
        List<LegacyPlayer> players = new ArrayList<>();
        int unresolvedCatalogEntries = 0;
        boolean importTruncated = false;
        for (LegacyYaml source : sources) {
            ConfigurationSection section = source.yaml().getConfigurationSection("players");
            if (section == null) continue;
            int scanned = 0;
            for (String rawUuid : section.getKeys(false)) {
                if (++scanned > MAX_PLAYERS) {
                    plugin.getLogger().warning(source.path().getFileName()
                            + " exceeds the safe player import cap; remaining records stay in the legacy file.");
                    importTruncated = true;
                    break;
                }
                UUID owner;
                try { owner = UUID.fromString(rawUuid); }
                catch (IllegalArgumentException invalid) { continue; }
                ConfigurationSection player = section.getConfigurationSection(rawUuid);
                if (player == null) continue;
                List<String> rawOwned = player.getStringList("owned");
                if (rawOwned.size() > MAX_OWNED_PER_PLAYER) {
                    importTruncated = true;
                    plugin.getLogger().warning("Legacy cosmetics ownership list for " + rawUuid
                            + " exceeds the safe per-player cap; the complete import was deferred.");
                    break;
                }
                List<String> owned = List.copyOf(rawOwned);
                ConfigurationSection equipped = player.getConfigurationSection("equipped");
                List<Owned> ownedItems = new ArrayList<>();
                for (String rawKey : owned) {
                    int separator = rawKey.indexOf(':');
                    if (separator <= 0 || separator == rawKey.length() - 1) continue;
                    CosmeticService.Type type = parseType(rawKey.substring(0, separator));
                    String id = rawKey.substring(separator + 1).toLowerCase(Locale.ROOT);
                    if (type != null) {
                        if (service.item(type, id) != null) ownedItems.add(new Owned(type, id));
                        else unresolvedCatalogEntries++;
                    }
                }
                List<Owned> equippedItems = new ArrayList<>();
                if (equipped != null) {
                    for (String rawType : equipped.getKeys(false)) {
                        CosmeticService.Type type = parseType(rawType);
                        String id = equipped.getString(rawType);
                        if (type != null && id != null) {
                            if (service.item(type, id) == null) {
                                unresolvedCatalogEntries++;
                                continue;
                            }
                            Owned equippedItem = new Owned(type, id.toLowerCase(Locale.ROOT));
                            equippedItems.add(equippedItem);
                            // In the legacy plugin, zero-price items could be equipped without an explicit owned row.
                            // Treat an equipped item as owned so paid legacy selections remain valid after migration too.
                            if (!ownedItems.contains(equippedItem)) ownedItems.add(equippedItem);
                        }
                    }
                }
                if (!ownedItems.isEmpty() || !equippedItems.isEmpty()) {
                    players.add(new LegacyPlayer(owner, ownedItems, equippedItems));
                }
            }
        }

        if (importTruncated) {
            plugin.getLogger().warning("Legacy cosmetics player-data import was deferred because a safe import cap was exceeded. No partial import marker was written; the legacy files remain untouched.");
            return CompletableFuture.failedFuture(new IllegalStateException("Legacy cosmetics data exceeds safe import bounds."));
        }
        if (unresolvedCatalogEntries > 0) {
            plugin.getLogger().warning("Legacy cosmetics ownership import deferred: " + unresolvedCatalogEntries
                    + " owned/equipped entries are missing from the imported catalog. Legacy YAML files remain untouched.");
            return CompletableFuture.failedFuture(new IllegalStateException("Legacy cosmetics catalog reconciliation is required."));
        }
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT fingerprint FROM sourcecore_cosmetics_imports WHERE source_key=?")) {
                query.setString(1, sourceKey);
                try (var row = query.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        }).thenCompose(existing -> {
            if (existing != null) {
                if (!existing.equals(fingerprint)) {
                    plugin.getLogger().warning("Legacy cosmetics player data changed after its one-time import. Automatic re-import was skipped to avoid restoring deleted ownership.");
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Legacy cosmetics source changed after import; manual reconciliation is required."));
                }
                return CompletableFuture.completedFuture(0);
            }
            return plugin.database().transaction(connection -> {
                try (PreparedStatement check = connection.prepareStatement(
                        "SELECT fingerprint FROM sourcecore_cosmetics_imports WHERE source_key=?")) {
                    check.setString(1, sourceKey);
                    try (var row = check.executeQuery()) {
                        if (row.next()) return 0;
                    }
                }
                int imported = 0;
                try (PreparedStatement owned = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_cosmetics_owned(owner_uuid,cosmetic_type,cosmetic_id,created_at) VALUES(?,?,?,?)");
                     PreparedStatement equipped = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_cosmetics_equipped(owner_uuid,cosmetic_type,cosmetic_id,updated_at) VALUES(?,?,?,?)")) {
                    long now = System.currentTimeMillis();
                    for (LegacyPlayer player : players) {
                        for (Owned item : player.owned()) {
                            owned.setString(1, player.owner().toString());
                            owned.setString(2, item.type().name());
                            owned.setString(3, item.id());
                            owned.setLong(4, now);
                            imported += owned.executeUpdate();
                        }
                        for (Owned item : player.equipped()) {
                            equipped.setString(1, player.owner().toString());
                            equipped.setString(2, item.type().name());
                            equipped.setString(3, item.id());
                            equipped.setLong(4, now);
                            equipped.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement marker = connection.prepareStatement(
                        "INSERT INTO sourcecore_cosmetics_imports(source_key,fingerprint,imported_at,players,owned) VALUES(?,?,?,?,?)")) {
                    marker.setString(1, sourceKey);
                    marker.setString(2, fingerprint);
                    marker.setLong(3, System.currentTimeMillis());
                    marker.setInt(4, players.size());
                    marker.setInt(5, imported);
                    marker.executeUpdate();
                }
                return imported;
            });
        }).whenComplete((count, failure) -> {
            if (failure != null) plugin.getLogger().log(Level.SEVERE,
                    "Legacy cosmetics player-data import failed; original YAML files were not modified.", failure);
            else if (count != null && count > 0) plugin.getLogger().info(
                    "Imported " + count + " legacy cosmetics ownership records. Legacy YAML files were left untouched.");
        });
    }

    private static boolean legacyUsesNameIdentity(SourceCorePlugin plugin, Path legacyDirectory) {
        Path config = legacyDirectory.resolve("config.yml").normalize();
        if (!config.startsWith(legacyDirectory)) return true;
        if (!Files.exists(config, LinkOption.NOFOLLOW_LINKS)) return !Bukkit.getOnlineMode(); // Legacy "auto" default.
        if (Files.isSymbolicLink(config) || !Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) return true;
        LegacyYaml yaml = readLegacyYaml(plugin, config);
        if (yaml == null) return true;
        String mode = yaml.yaml().getString("identity.mode", "auto");
        if (mode == null) mode = "auto";
        mode = mode.trim().toLowerCase(Locale.ROOT);
        if (mode.equals("uuid")) return false;
        if (mode.equals("name")) return true;
        if (mode.equals("auto")) return !Bukkit.getOnlineMode();
        return true; // Unknown identity modes must fail closed.
    }

    private record LegacyYaml(Path path, String fingerprint, YamlConfiguration yaml) { }

    private static LegacyYaml readLegacyYaml(SourceCorePlugin plugin, Path file) {
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            byte[] bytes;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes((int) MAX_FILE_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > MAX_FILE_BYTES) {
                plugin.getLogger().warning("Skipping legacy cosmetics file outside the safe size bounds: " + file.getFileName());
                return null;
            }
            String content = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            Path real = file.toRealPath(LinkOption.NOFOLLOW_LINKS);
            return new LegacyYaml(real, java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), yaml);
        } catch (IOException | InvalidConfigurationException | java.security.NoSuchAlgorithmException failure) {
            plugin.getLogger().log(Level.WARNING, "Could not parse legacy cosmetics file " + file.getFileName()
                    + "; it was preserved and skipped.", failure);
            return null;
        }
    }

    private static String fingerprint(List<LegacyYaml> sources) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (LegacyYaml source : sources.stream().sorted(java.util.Comparator.comparing(value -> value.path().toString())).toList()) {
                digest.update(source.path().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                digest.update(source.fingerprint().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Owned(CosmeticService.Type type, String id) { }
    private record LegacyPlayer(UUID owner, List<Owned> owned, List<Owned> equipped) { }

    private static CosmeticService.Type parseType(String raw) {
        if (raw == null) return null;
        try { return CosmeticService.Type.valueOf(raw.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { return null; }
    }

}
