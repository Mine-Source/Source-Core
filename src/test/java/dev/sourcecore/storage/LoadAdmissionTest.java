package dev.sourcecore.storage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LoadAdmissionTest {

    @Test
    void reservesCapacityBeforeDatabaseReadsAndIncludesPendingResults() {
        LoadAdmission admission = new LoadAdmission(3);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        assertTrue(admission.tryBegin(a, 0));
        assertTrue(admission.tryBegin(b, 0));
        assertFalse(admission.tryBegin(c, 1));
        admission.finish(a);
        assertTrue(admission.tryBegin(c, 1));
        assertEquals(2, admission.inFlightCount());
    }

    @Test
    void rejectsDuplicateInFlightPlayerAndReleasesReservation() {
        LoadAdmission admission = new LoadAdmission(2);
        UUID player = UUID.randomUUID();
        assertTrue(admission.tryBegin(player, 0));
        assertFalse(admission.tryBegin(player, 0));
        admission.finish(player);
        assertTrue(admission.tryBegin(player, 0));
    }

    @Test
    void concurrentAdmissionsNeverExceedCapacity() throws Exception {
        int capacity = 64;
        int callers = 512;
        LoadAdmission admission = new LoadAdmission(capacity);
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            UUID id = UUID.randomUUID();
            Thread thread = new Thread(() -> {
                ready.countDown();
                try {
                    start.await();
                    if (admission.tryBegin(id, 0)) {
                        accepted.incrementAndGet();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            threads.add(thread);
            thread.start();
        }
        ready.await();
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(capacity, accepted.get());
        assertEquals(capacity, admission.inFlightCount());
    }

    @Test
    void rejectsInvalidCapacityAndPendingCount() {
        assertThrows(IllegalArgumentException.class, () -> new LoadAdmission(0));
        LoadAdmission admission = new LoadAdmission(4);
        assertFalse(admission.tryBegin(UUID.randomUUID(), -1));
        assertFalse(admission.tryBegin(null, 0));
    }
}
