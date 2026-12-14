package dev.sourcecore.performance.cleanup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanupModuleTest {

    @Test
    void nullWorldSelectionIncludesEveryWorld() {
        assertTrue(CleanupModule.matchesWorld(null, "world"));
        assertTrue(CleanupModule.matchesWorld(null, "world_nether"));
    }

    @Test
    void selectedWorldMatchesItsName() {
        assertTrue(CleanupModule.matchesWorld("world_nether", "world_nether"));
    }

    @Test
    void selectedWorldExcludesOtherWorlds() {
        assertFalse(CleanupModule.matchesWorld("world_nether", "world"));
    }

    @Test
    void worldNamesRemainCaseSensitive() {
        assertFalse(CleanupModule.matchesWorld("World", "world"));
    }
}
