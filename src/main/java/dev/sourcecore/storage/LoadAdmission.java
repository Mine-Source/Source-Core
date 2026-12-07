package dev.sourcecore.storage;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Controla las cargas SQLite de pre-login antes de encolarlas. */
final class LoadAdmission {

    private final int capacity;
    private final Set<UUID> inFlight = new HashSet<>();

    LoadAdmission(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("La capacidad debe ser positiva");
        }
        this.capacity = capacity;
    }

    synchronized boolean tryBegin(UUID player, int pendingCount) {
        if (player == null || pendingCount < 0 || inFlight.contains(player)
                || pendingCount >= capacity || inFlight.size() >= capacity - pendingCount) {
            return false;
        }
        return inFlight.add(player);
    }

    synchronized void finish(UUID player) {
        inFlight.remove(player);
    }

    synchronized int inFlightCount() {
        return inFlight.size();
    }
}
