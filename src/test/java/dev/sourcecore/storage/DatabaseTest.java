package dev.sourcecore.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {

    @TempDir
    Path tempDir;

    private Database database() {
        Logger logger = Logger.getLogger("SourceCore-DatabaseTest");
        // Estas pruebas provocan excepciones deliberadas; no convertirlas en ruido de WARNING en CI.
        logger.setLevel(Level.OFF);
        return new Database(tempDir.resolve("data.db"), true, 5_000, logger);
    }

    @Test
    void rejectsOperationsBeforeSuccessfulOpen() throws Exception {
        Database database = database();
        try {
            assertThrows(Exception.class,
                    () -> database.supply(Migrations::currentVersion).get(1, TimeUnit.SECONDS));
            database.open();
            assertEquals(Migrations.latestVersion(), database.supply(Migrations::currentVersion)
                    .get(2, TimeUnit.SECONDS));
        } finally {
            database.close();
        }
    }

    @Test
    void rejectsSynchronousOpenFromItsOwnWorkerWithoutDeadlocking() throws Exception {
        Database database = database();
        try {
            database.open();
            CompletableFuture<Void> nestedOpen = database.run(connection -> {
                database.open();
                return null;
            });
            assertThrows(Exception.class, () -> nestedOpen.get(2, TimeUnit.SECONDS));
            assertEquals(Migrations.latestVersion(), database.supply(Migrations::currentVersion)
                    .get(2, TimeUnit.SECONDS));
        } finally {
            database.close();
        }
    }

    @Test
    void opensOnlyOnceAndRejectsSecondOpenWithoutLeakingConnection() throws Exception {
        Database database = database();
        try {
            database.open();
            assertThrows(SQLException.class, database::open);
            assertEquals(Migrations.latestVersion(), database.supply(Migrations::currentVersion)
                    .get(2, TimeUnit.SECONDS));
        } finally {
            database.close();
        }
    }

    @Test
    void refusesOpenAfterClose() {
        Database database = database();
        database.close();
        assertThrows(SQLException.class, database::open);
    }

    @Test
    void transactionRollbackLeavesConnectionUsable() throws Exception {
        Database database = database();
        try {
            database.open();
            CompletableFuture<Void> failed = database.transaction(connection -> {
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("INSERT INTO alerts(created_at,category,severity,message) "
                            + "VALUES (1,'test','warning','must rollback')");
                }
                throw new SQLException("forced rollback");
            });
            assertThrows(Exception.class, () -> failed.get(2, TimeUnit.SECONDS));

            long count = database.supply(connection -> {
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery("SELECT COUNT(*) FROM alerts")) {
                    return result.next() ? result.getLong(1) : -1L;
                }
            }).get(2, TimeUnit.SECONDS);
            assertEquals(0L, count);
        } finally {
            database.close();
        }
    }

    @Test
    void rejectsNestedTransactionWithoutPoisoningConnection() throws Exception {
        Database database = database();
        try {
            database.open();
            CompletableFuture<Void> nested = database.transaction(connection ->
                    database.<Void>transaction(inner -> null).join());
            assertThrows(Exception.class, () -> nested.get(2, TimeUnit.SECONDS));
            assertEquals(Migrations.latestVersion(), database.supply(Migrations::currentVersion)
                    .get(2, TimeUnit.SECONDS));
        } finally {
            database.close();
        }
    }

    @Test
    void rejectsNestedDatabaseSubmissionImmediatelyInsteadOfDeadlockingWorker() throws Exception {
        Database database = database();
        try {
            database.open();
            CompletableFuture<Void> outer = database.run(connection -> {
                database.supply(inner -> null).join();
                return null;
            });
            assertThrows(Exception.class, () -> outer.get(2, TimeUnit.SECONDS));
            assertEquals(Migrations.latestVersion(), database.supply(Migrations::currentVersion)
                    .get(2, TimeUnit.SECONDS));
        } finally {
            database.close();
        }
    }

    @Test
    void closeDrainsAcceptedWritesAndRejectsNewOperations() throws Exception {
        Database database = database();
        database.open();
        var accepted = new java.util.ArrayList<CompletableFuture<Void>>();
        for (int i = 0; i < 64; i++) {
            final int id = i;
            accepted.add(database.run(connection -> {
                try (var statement = connection.prepareStatement(
                        "INSERT INTO alerts(created_at,category,severity,message) VALUES (?,?,?,?)")) {
                    statement.setLong(1, id);
                    statement.setString(2, "test");
                    statement.setString(3, "info");
                    statement.setString(4, "queued-" + id);
                    statement.executeUpdate();
                }
                return null;
            }));
        }
        database.close();
        for (CompletableFuture<Void> future : accepted) {
            future.get(2, TimeUnit.SECONDS);
        }
        assertTrue(database.isClosed());
        assertThrows(Exception.class, () -> database.supply(connection -> null).get(1, TimeUnit.SECONDS));
    }
}
