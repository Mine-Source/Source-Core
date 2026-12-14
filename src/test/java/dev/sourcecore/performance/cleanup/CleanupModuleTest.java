package dev.sourcecore.performance.cleanup;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanupModuleTest {

    private static final UUID OVERWORLD = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID NETHER = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void nullWorldSelectionIncludesEveryWorld() {
        assertTrue(CleanupModule.matchesWorld(null, OVERWORLD));
        assertTrue(CleanupModule.matchesWorld(null, NETHER));
    }

    @Test
    void selectedWorldMatchesItsUuid() {
        assertTrue(CleanupModule.matchesWorld(NETHER, NETHER));
    }

    @Test
    void selectedWorldExcludesOtherWorlds() {
        assertFalse(CleanupModule.matchesWorld(NETHER, OVERWORLD));
    }
}
