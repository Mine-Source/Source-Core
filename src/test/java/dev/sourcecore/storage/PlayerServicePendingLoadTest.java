package dev.sourcecore.storage;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerServicePendingLoadTest {

    @Test
    void retriesReusePendingDataAfterAnotherPluginDeniedThePreviousLogin() {
        UUID uuid = UUID.randomUUID();
        PlayerData data = new PlayerData(uuid, "McOsa");
        PlayerService.PendingLoad pending = new PlayerService.PendingLoad(data, System.nanoTime());

        assertTrue(PlayerService.reusePendingLoad(pending, uuid, "McOsa"));
        assertSame(data, pending.data());
        assertEquals("McOsa", pending.data().name());
    }

    @Test
    void reusedPendingDataTracksTheLatestPlayerName() {
        UUID uuid = UUID.randomUUID();
        PlayerData data = new PlayerData(uuid, "OldName");
        PlayerService.PendingLoad pending = new PlayerService.PendingLoad(data, System.nanoTime());

        assertTrue(PlayerService.reusePendingLoad(pending, uuid, "NewName"));

        assertEquals("NewName", data.name());
    }

    @Test
    void missingOrMismatchedPendingDataIsNotReused() {
        UUID uuid = UUID.randomUUID();
        PlayerData other = new PlayerData(UUID.randomUUID(), "Other");

        assertFalse(PlayerService.reusePendingLoad(null, uuid, "McOsa"));
        assertFalse(PlayerService.reusePendingLoad(
                new PlayerService.PendingLoad(other, System.nanoTime()), uuid, "McOsa"));
        assertEquals("Other", other.name());
    }
}
