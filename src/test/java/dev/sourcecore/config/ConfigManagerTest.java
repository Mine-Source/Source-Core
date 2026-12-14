package dev.sourcecore.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfigManagerTest {

    @TempDir
    Path dataFolder;

    private ConfigManager configs;

    @BeforeEach
    void setUp() {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("SourceCore-ConfigManagerTest"));
        when(plugin.getResource(anyString())).thenAnswer(invocation -> {
            String resource = invocation.getArgument(0);
            return ConfigManagerTest.class.getClassLoader().getResourceAsStream(resource);
        });

        configs = new ConfigManager(plugin);
        assertTrue(configs.loadAll().isEmpty(), "Bundled configuration resources should load cleanly.");
    }

    @Test
    void rollbackRestoresLatestBackupEvenWhenRetentionWouldPruneIt() throws Exception {
        configs.get("config.yml").set("backups.keep", 1);
        configs.get("config.yml").set("test.marker", "old");
        configs.save("config.yml");

        configs.get("config.yml").set("test.marker", "new");
        configs.save("config.yml");

        assertEquals(1, configs.listBackups("config.yml").size());
        assertEquals("new", configs.get("config.yml").getString("test.marker"));

        Thread.sleep(10); // Ensure the backup created by rollback sorts after the selected backup.
        assertTrue(configs.rollback("config.yml"));

        assertEquals("old", configs.get("config.yml").getString("test.marker"));
        assertEquals("old", org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(dataFolder.resolve("config.yml").toFile())
                .getString("test.marker"));
        assertTrue(noRollbackTemporariesRemain());
    }

    @Test
    void invalidBackupDoesNotReplaceCurrentConfigurationAndCleansTemporaryFiles() throws Exception {
        configs.get("config.yml").set("test.marker", "current");
        configs.save("config.yml");

        Path invalidBackup = configs.backupDir().resolve("config.yml.99999999-999999-999.bak");
        Files.writeString(invalidBackup, "broken: [");

        assertThrows(InvalidConfigurationException.class, () -> configs.rollback("config.yml"));

        assertEquals("current", configs.get("config.yml").getString("test.marker"));
        assertEquals("current", org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(dataFolder.resolve("config.yml").toFile())
                .getString("test.marker"));
        assertTrue(Files.exists(invalidBackup));
        assertTrue(noRollbackTemporariesRemain());
    }

    @Test
    void rollbackReturnsFalseWhenNoBackupExists() throws Exception {
        assertFalse(configs.rollback("modules.yml"));
    }

    @Test
    void reloadQuarantinesConfigSymlinkWithoutTouchingExternalTarget() throws Exception {
        Path external = dataFolder.getParent().resolve("external-modules-" + java.util.UUID.randomUUID() + ".yml");
        Files.writeString(external, "external.marker: untouched\\n");
        Path local = dataFolder.resolve("modules.yml");
        Files.deleteIfExists(local);
        try {
            Files.createSymbolicLink(local, external);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException ex) {
            org.junit.jupiter.api.Assumptions.abort("Symbolic links are unavailable in this test environment: " + ex);
        }

        var errors = configs.reloadFiles(List.of("modules.yml"));

        assertFalse(errors.isEmpty(), "A symbolic-link configuration must be rejected.");
        assertFalse(Files.isSymbolicLink(local), "The symlink itself should be quarantined.");
        assertTrue(Files.isRegularFile(local), "The bundled configuration should be restored locally.");
        assertEquals("external.marker: untouched\\n", Files.readString(external),
                "The external target must never be modified.");
        try (var entries = Files.list(dataFolder)) {
            assertTrue(entries.anyMatch(p -> p.getFileName().toString().startsWith("modules.yml.broken-")),
                    "The rejected symlink should be preserved as a quarantined entry.");
        }
        Files.deleteIfExists(external);
    }

    @Test
    void backupListingRejectsUnapprovedPaths() {
        assertThrows(java.io.IOException.class, () -> configs.listBackups("../outside.yml"));
    }

    private boolean noRollbackTemporariesRemain() throws Exception {
        try (var backups = Files.list(configs.backupDir());
             var data = Files.list(dataFolder)) {
            boolean noSource = backups.noneMatch(path -> path.getFileName().toString().startsWith("rollback-")
                    && path.getFileName().toString().endsWith(".source.tmp"));
            boolean noTarget = data.noneMatch(path -> path.getFileName().toString().endsWith(".rollback.tmp"));
            return noSource && noTarget;
        }
    }
}
