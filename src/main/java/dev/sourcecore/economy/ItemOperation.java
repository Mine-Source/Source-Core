package dev.sourcecore.economy;

import java.util.UUID;

/** Durable intent for an exact inventory removal committed with an economy domain transaction. */
public record ItemOperation(String operationId, UUID owner, String itemData,
                            int amount, int baseline, String source) {
    public ItemOperation {
        if (operationId == null || operationId.isBlank() || operationId.length() > 64
                || owner == null || itemData == null || itemData.isBlank()
                || itemData.length() > 2_000_000 || amount <= 0 || baseline < amount
                || source == null || source.isBlank() || source.length() > 128) {
            throw new IllegalArgumentException("Invalid durable item operation.");
        }
    }
}
