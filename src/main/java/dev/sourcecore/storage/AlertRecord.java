package dev.sourcecore.storage;

/** Alerta persistida en SQLite. */
public record AlertRecord(long id, long createdAt, String category, String severity, String message) {
}
