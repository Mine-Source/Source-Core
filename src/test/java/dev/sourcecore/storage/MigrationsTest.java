package dev.sourcecore.storage;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

class MigrationsTest {

    @Test
    void appliesEveryMigrationAndIsIdempotent() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            Migrations.apply(connection);
            assertEquals(Migrations.latestVersion(), Migrations.currentVersion(connection));

            Migrations.apply(connection);
            assertEquals(Migrations.latestVersion(), Migrations.currentVersion(connection));
            try (var statement = connection.createStatement()) {
                assertTrue(tableExists(statement, "player_data"));
                assertTrue(tableExists(statement, "alerts"));
                assertTrue(indexExists(statement, "idx_player_name_lower"));
                assertTrue(indexExists(statement, "idx_alerts_created"));
            }
        }
    }

    @Test
    void refusesToDowngradeDatabaseWithNewerSchema() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version(version INTEGER NOT NULL)");
            statement.execute("INSERT INTO schema_version(version) VALUES (999)");
            assertThrows(SQLException.class, () -> Migrations.apply(connection));
            assertFalse(tableExists(statement, "player_data"));
        }
    }

    private static boolean tableExists(Statement statement, String name) throws SQLException {
        try (var result = statement.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='" + name + "'")) {
            return result.next();
        }
    }

    private static boolean indexExists(Statement statement, String name) throws SQLException {
        try (var result = statement.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='index' AND name='" + name + "'")) {
            return result.next();
        }
    }
}
