package dev.sourcecore.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/** Migraciones versionadas del esquema SQLite. Nunca se modifican migraciones ya publicadas. */
public final class Migrations {

    public record Migration(int version, List<String> statements) {
    }

    public static final List<Migration> ALL = List.of(
            new Migration(1, List.of(
                    "CREATE TABLE IF NOT EXISTS player_data ("
                            + "uuid TEXT PRIMARY KEY,"
                            + "name TEXT NOT NULL,"
                            + "name_lower TEXT NOT NULL,"
                            + "language TEXT,"
                            + "ptime INTEGER NOT NULL DEFAULT -1,"
                            + "ptime_relative INTEGER NOT NULL DEFAULT 0,"
                            + "pweather TEXT,"
                            + "hide_players INTEGER NOT NULL DEFAULT 0,"
                            + "sounds INTEGER NOT NULL DEFAULT 1,"
                            + "notifications INTEGER NOT NULL DEFAULT 1,"
                            + "actionbar INTEGER NOT NULL DEFAULT 1,"
                            + "first_join INTEGER NOT NULL DEFAULT 0,"
                            + "last_seen INTEGER NOT NULL DEFAULT 0,"
                            + "playtime_ticks INTEGER NOT NULL DEFAULT 0)",
                    "CREATE INDEX IF NOT EXISTS idx_player_name_lower ON player_data(name_lower)")),
            new Migration(2, List.of(
                    "CREATE TABLE IF NOT EXISTS alerts ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "created_at INTEGER NOT NULL,"
                            + "category TEXT NOT NULL,"
                            + "severity TEXT NOT NULL,"
                            + "message TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_alerts_created ON alerts(created_at)")),
            new Migration(3, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_accounts ("
                            + "account_id TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "balance TEXT NOT NULL,"
                            + "updated_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(account_id, currency_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_transactions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "operation_id TEXT NOT NULL UNIQUE,"
                            + "from_account TEXT NOT NULL,"
                            + "to_account TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "amount TEXT NOT NULL,"
                            + "reason TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_account_currency "
                            + "ON sourcecore_economy_transactions(currency_id, from_account, to_account)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_created "
                            + "ON sourcecore_economy_transactions(created_at)")),
            new Migration(4, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_currencies ("
                            + "id TEXT PRIMARY KEY,"
                            + "name TEXT NOT NULL,"
                            + "symbol TEXT NOT NULL,"
                            + "decimals INTEGER NOT NULL,"
                            + "start_balance TEXT NOT NULL,"
                            + "transferable INTEGER NOT NULL,"
                            + "is_default INTEGER NOT NULL,"
                            + "updated_at INTEGER NOT NULL)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_single_default "
                            + "ON sourcecore_economy_currencies(is_default) WHERE is_default=1",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_currency_name "
                            + "ON sourcecore_economy_currencies(name COLLATE NOCASE)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_currency_symbol "
                            + "ON sourcecore_economy_currencies(symbol COLLATE NOCASE)")),
            new Migration(5, List.of(
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN operation_type TEXT NOT NULL DEFAULT 'TRANSFER'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN fee TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN tax TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN legacy_id TEXT",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_legacy_transaction "
                            + "ON sourcecore_economy_transactions(legacy_id) WHERE legacy_id IS NOT NULL",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_audit ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "legacy_id TEXT UNIQUE,"
                            + "created_at INTEGER NOT NULL,"
                            + "actor TEXT NOT NULL,"
                            + "action TEXT NOT NULL,"
                            + "target TEXT NOT NULL,"
                            + "detail TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_audit_created "
                            + "ON sourcecore_economy_audit(created_at)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_imports ("
                            + "source_key TEXT PRIMARY KEY,"
                            + "fingerprint TEXT NOT NULL,"
                            + "imported_at INTEGER NOT NULL,"
                            + "currencies INTEGER NOT NULL,"
                            + "balances INTEGER NOT NULL,"
                            + "transactions INTEGER NOT NULL,"
                            + "audit_rows INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_legacy_balances ("
                            + "owner_type TEXT NOT NULL,"
                            + "owner_id TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "balance TEXT NOT NULL,"
                            + "PRIMARY KEY(owner_type,owner_id,currency_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_legacy_inventory ("
                            + "table_name TEXT PRIMARY KEY,"
                            + "row_count INTEGER NOT NULL,"
                            + "status TEXT NOT NULL,"
                            + "recorded_at INTEGER NOT NULL)")),
            new Migration(6, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_from_history "
                            + "ON sourcecore_economy_transactions(from_account,currency_id,id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_to_history "
                            + "ON sourcecore_economy_transactions(to_account,currency_id,id DESC)")),
            new Migration(7, List.of(
                    "ALTER TABLE sourcecore_economy_currencies ADD COLUMN color TEXT NOT NULL DEFAULT '&e'")),
            new Migration(8, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_tax_brackets ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "kind TEXT NOT NULL,"
                            + "currency TEXT NOT NULL,"
                            + "min_amount TEXT NOT NULL,"
                            + "rate TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_tax_brackets "
                            + "ON sourcecore_economy_tax_brackets(kind,currency)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_tax_exemptions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "subject TEXT NOT NULL,"
                            + "kind TEXT NOT NULL,"
                            + "note TEXT NOT NULL,"
                            + "UNIQUE(subject,kind))")),
            new Migration(9, List.of(
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN players INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN tax_brackets INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN tax_exemptions INTEGER NOT NULL DEFAULT 0")),
            new Migration(10, List.of(
                    "ALTER TABLE sourcecore_economy_accounts ADD COLUMN balance_sort TEXT NOT NULL DEFAULT '00000000000000000000000000000000'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN target_balance TEXT")),
            new Migration(11, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_top "
                            + "ON sourcecore_economy_accounts(currency_id,balance_sort DESC,account_id)")),
            new Migration(12, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pending_items ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT,item_data TEXT,amount INTEGER,"
                            + "source TEXT,ts INTEGER,delivery_key TEXT,claim_token TEXT,"
                            + "claim_amount INTEGER NOT NULL DEFAULT 0,claim_baseline INTEGER NOT NULL DEFAULT 0,"
                            + "claimed_at INTEGER NOT NULL DEFAULT 0)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_delivery "
                            + "ON sourcecore_economy_pending_items(delivery_key) WHERE delivery_key IS NOT NULL",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_claim "
                            + "ON sourcecore_economy_pending_items(claim_token) WHERE claim_token IS NOT NULL",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_owner "
                            + "ON sourcecore_economy_pending_items(owner)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_mailbox_receipts ("
                            + "operation_id TEXT PRIMARY KEY,owner TEXT NOT NULL,payload_hash TEXT NOT NULL,"
                            + "amount INTEGER NOT NULL,source TEXT NOT NULL,created INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_item_operations ("
                            + "operation_id TEXT PRIMARY KEY,owner TEXT NOT NULL,payload_hash TEXT NOT NULL,"
                            + "amount INTEGER NOT NULL,baseline INTEGER NOT NULL,source TEXT NOT NULL,"
                            + "state TEXT NOT NULL,created INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_item_operations "
                            + "ON sourcecore_economy_item_operations(owner,state)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_analytics ("
                            + "ts INTEGER NOT NULL,currency TEXT NOT NULL,supply TEXT,players TEXT,banks TEXT,"
                            + "companies TEXT,treasury TEXT,escrow TEXT,tx_count INTEGER,tx_volume TEXT,accounts INTEGER,"
                            + "PRIMARY KEY(ts,currency))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_alerts ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,level TEXT,kind TEXT,"
                            + "message TEXT,ack INTEGER DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_notifications ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,uuid TEXT,ts INTEGER,key TEXT,args TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_notifications_uuid "
                            + "ON sourcecore_economy_notifications(uuid)")),
            new Migration(13, List.of(
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN pending_items INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN mailbox_receipts INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN item_operations INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN analytics INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN alerts INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN notifications INTEGER NOT NULL DEFAULT 0"))
    );

    private Migrations() {
    }

    public static int latestVersion() {
        return ALL.get(ALL.size() - 1).version();
    }

    public static int currentVersion(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)");
        }
        try (PreparedStatement ps = connection.prepareStatement("SELECT MAX(version) FROM schema_version");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Aplica las migraciones pendientes, cada una dentro de su propia transacción. */
    public static void apply(Connection connection) throws SQLException {
        int current = currentVersion(connection);
        if (current > latestVersion()) {
            throw new SQLException("La base de datos utiliza un esquema más reciente (" + current
                    + ") que el compatible con esta versión de SourceCore (" + latestVersion()
                    + "). Se cancela el inicio para evitar degradar o dañar los datos.");
        }
        boolean previousAutoCommit = connection.getAutoCommit();
        if (!previousAutoCommit) {
            throw new SQLException("Las migraciones no pueden ejecutarse dentro de una transacción existente.");
        }
        Throwable failure = null;
        boolean connectionUsable = true;
        try {
            connection.setAutoCommit(false);
            for (Migration migration : ALL) {
                if (migration.version() <= current) {
                    continue;
                }
                try {
                    for (String sql : migration.statements()) {
                        try (Statement st = connection.createStatement()) {
                            st.execute(sql);
                        }
                    }
                    try (PreparedStatement ps = connection.prepareStatement("INSERT INTO schema_version(version) VALUES (?)")) {
                        ps.setInt(1, migration.version());
                        ps.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException ex) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        if (rollbackFailure != ex) {
                            ex.addSuppressed(rollbackFailure);
                        }
                        // No restauramos autoCommit: JDBC podría confirmar cambios que no se pudieron revertir.
                        connectionUsable = false;
                        try {
                            connection.close();
                        } catch (SQLException closeFailure) {
                            ex.addSuppressed(closeFailure);
                        }
                    }
                    throw ex;
                }
            }
        } catch (SQLException | RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            if (connectionUsable) {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException restoreFailure) {
                    if (failure != null) {
                        if (failure != restoreFailure) {
                            failure.addSuppressed(restoreFailure);
                        }
                    } else {
                        throw restoreFailure;
                    }
                }
            }
        }
    }
}
