package dev.sourcecore.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlayerRepositoryTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsAndUpdatesAllPlayerPreferencesWithoutDuplicateRows() throws Exception {
        Database database = new Database(tempDir.resolve("players.db"), true, 5_000,
                Logger.getLogger("SourceCore-PlayerRepositoryTest"));
        try {
            database.open();
            PlayerRepository repository = new PlayerRepository(database);
            UUID uuid = UUID.randomUUID();
            PlayerData data = new PlayerData(uuid, "PlayerOne");
            data.language("es_ES");
            data.ptime(6000L);
            data.ptimeRelative(true);
            data.pweather("clear");
            data.hidePlayers(true);
            data.sounds(false);
            data.notifications(false);
            data.actionbar(false);
            data.firstJoin(100L);
            data.lastSeen(200L);
            data.playtimeTicks(300L);

            repository.save(data).get(2, TimeUnit.SECONDS);
            PlayerData loaded = repository.load(uuid).get(2, TimeUnit.SECONDS).orElseThrow();
            assertEquals("PlayerOne", loaded.name());
            assertEquals("es_ES", loaded.language());
            assertEquals(6000L, loaded.ptime());
            assertTrue(loaded.ptimeRelative());
            assertEquals("clear", loaded.pweather());
            assertTrue(loaded.hidePlayers());
            assertFalse(loaded.sounds());
            assertFalse(loaded.notifications());
            assertFalse(loaded.actionbar());
            assertEquals(100L, loaded.firstJoin());
            assertEquals(200L, loaded.lastSeen());
            assertEquals(300L, loaded.playtimeTicks());

            loaded.name("PlayerRenamed");
            loaded.language("en_US");
            loaded.sounds(true);
            repository.save(loaded).get(2, TimeUnit.SECONDS);

            PlayerData updated = repository.load(uuid).get(2, TimeUnit.SECONDS).orElseThrow();
            assertEquals("PlayerRenamed", updated.name());
            assertEquals("en_US", updated.language());
            assertTrue(updated.sounds());
            long rows = database.supply(connection -> {
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery("SELECT COUNT(*) FROM player_data WHERE uuid='" + uuid + "'")) {
                    return result.next() ? result.getLong(1) : -1L;
                }
            }).get(2, TimeUnit.SECONDS);
            assertEquals(1L, rows);
        } finally {
            database.close();
        }
    }

    @Test
    void saveCapturesSnapshotBeforeReturningToCaller() throws Exception {
        Database database = new Database(tempDir.resolve("snapshot.db"), true, 5_000,
                Logger.getLogger("SourceCore-PlayerRepositoryTest"));
        try {
            database.open();
            PlayerRepository repository = new PlayerRepository(database);
            UUID uuid = UUID.randomUUID();
            PlayerData data = new PlayerData(uuid, "Snapshot");
            data.language("es_ES");
            var saved = repository.save(data);
            data.language("en_US");
            saved.get(2, TimeUnit.SECONDS);
            assertEquals("es_ES", repository.load(uuid).get(2, TimeUnit.SECONDS).orElseThrow().language());
        } finally {
            database.close();
        }
    }
}
