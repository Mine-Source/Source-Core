package dev.sourcecore.performance;

import org.bukkit.event.EventHandler;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityTrackerTest {

    @Test
    void cancelledChunkUnloadDoesNotEvictStillLoadedEntities() throws Exception {
        EventHandler handler = EntityTracker.class
                .getMethod("onChunkUnload", ChunkUnloadEvent.class)
                .getAnnotation(EventHandler.class);

        assertNotNull(handler);
        assertTrue(handler.ignoreCancelled(),
                "A cancelled chunk unload must not remove entities from the tracker.");
    }
}
