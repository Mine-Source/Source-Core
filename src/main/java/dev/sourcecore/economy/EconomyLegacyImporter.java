package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.storage.Database;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;

/**
 * One-time, read-only importer for the legacy Source-Economy SQLite database.
 *
 * Imports the currency registry, player directory, account balances, transaction journal, tax rules,
 * pending item delivery state, analytics and every known economy-domain table into isolated SourceCore tables.
 * The legacy database is opened read-only and is never altered or deleted.
 */
public final class EconomyLegacyImporter {
    private static final Set<String> CORE_TABLES = Set.of("currencies", "balances", "transactions", "audit", "players", "tax_brackets", "tax_exemptions", "pending_items", "mailbox_receipts", "item_operations", "analytics", "alerts", "notifications", "meta", "treasury_budgets", "treasury_projects", "treasury_votes", "subsidies", "rewards", "reward_cooldowns", "markets", "market_categories", "market_products", "market_limits", "auctions", "auction_bids", "auction_favorites", "bazaar_products", "bazaar_orders", "bazaar_trades", "traders", "trader_bindings", "trader_offers", "trader_uses", "trade_log", "pshops", "pshop_items", "pshop_managers", "bank_accounts", "bank_members", "companies", "company_members", "company_products", "company_ledger", "holdings", "stock_orders", "stock_trades", "stock_history", "stock_index", "dividends", "payroll_log", "vault_items", "vault_pages", "showcases");
    private static final String SOURCE_KEY_PREFIX = "legacy-economy:";

    private EconomyLegacyImporter() {
    }

    public static void importIfPresent(SourceCorePlugin plugin) throws Exception {
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        if (plugins == null) return;

        Path current = plugins.resolve("Source-Economy").resolve("data").resolve("economy.db");
        Path previous = plugins.resolve("EconomyCore").resolve("data").resolve("economy.db");
        Path source = selectSource(current, previous);
        if (source == null) return;

        String sourceKey = SOURCE_KEY_PREFIX + source.toRealPath();
        Database target = plugin.database();

        try (Connection legacy = openReadOnly(source)) {
            verifyLegacyDatabase(legacy);
            legacy.setAutoCommit(false); // One stable SQLite read snapshot for fingerprint and import.
            String fingerprint = logicalFingerprint(legacy);
            String existingFingerprint = target.supply(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT fingerprint FROM sourcecore_economy_imports WHERE source_key=?")) {
                    statement.setString(1, sourceKey);
                    try (ResultSet result = statement.executeQuery()) {
                        return result.next() ? result.getString(1) : null;
                    }
                }
            }).join();

            if (existingFingerprint != null) {
                if (!existingFingerprint.equals(fingerprint)) {
                    throw new SQLException("Legacy Source-Economy core balances or journal changed after import. "
                            + "SourceCore will not start with potentially stale balances; reconcile the source before retrying.");
                }
                plugin.getLogger().info("La importación de Source-Economy ya está registrada; no se duplicarán saldos ni transacciones.");
                legacy.rollback();
                return;
            }

            Counts counts = target.transaction(destination -> {
                ensureDestinationIsEmpty(destination);
                int currencyCount = importCurrencies(legacy, destination);
                int playerCount = importPlayers(legacy, destination);
                int balanceCount = importBalances(legacy, destination);
                int transactionCount = importTransactions(legacy, destination);
                int auditCount = importAudit(legacy, destination);
                int taxBracketCount = importTaxBrackets(legacy, destination);
                int taxExemptionCount = importTaxExemptions(legacy, destination);
                int pendingCount = importPendingItems(legacy, destination);
                int receiptCount = importMailboxReceipts(legacy, destination);
                int itemOperationCount = importItemOperations(legacy, destination);
                int analyticsCount = importAnalytics(legacy, destination);
                int alertCount = importAlerts(legacy, destination);
                int notificationCount = importNotifications(legacy, destination);
                int domainRows = importDomainTables(legacy, destination);
                inventoryRemainingTables(legacy, destination);
                try (PreparedStatement marker = destination.prepareStatement(
                        "INSERT INTO sourcecore_economy_imports"
                                + "(source_key,fingerprint,imported_at,currencies,balances,transactions,audit_rows,players,tax_brackets,tax_exemptions,"
                                + "pending_items,mailbox_receipts,item_operations,analytics,alerts,notifications,domain_rows)"
                                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    marker.setString(1, sourceKey);
                    marker.setString(2, fingerprint);
                    marker.setLong(3, System.currentTimeMillis());
                    marker.setInt(4, currencyCount);
                    marker.setInt(5, balanceCount);
                    marker.setInt(6, transactionCount);
                    marker.setInt(7, auditCount);
                    marker.setInt(8, playerCount);
                    marker.setInt(9, taxBracketCount);
                    marker.setInt(10, taxExemptionCount);
                    marker.setInt(11, pendingCount);
                    marker.setInt(12, receiptCount);
                    marker.setInt(13, itemOperationCount);
                    marker.setInt(14, analyticsCount);
                    marker.setInt(15, alertCount);
                    marker.setInt(16, notificationCount);
                    marker.setInt(17, domainRows);
                    marker.executeUpdate();
                }
                return new Counts(currencyCount, playerCount, balanceCount, transactionCount,
                        auditCount, taxBracketCount, taxExemptionCount, pendingCount, receiptCount,
                        itemOperationCount, analyticsCount, alertCount, notificationCount, domainRows);
            }).join();
            legacy.rollback();
            plugin.getLogger().info("Importación inicial de Source-Economy completada: "
                    + counts.currencies() + " monedas, " + counts.balances() + " saldos, "
                    + counts.transactions() + " transacciones, " + counts.auditRows() + " registros de auditoría, "
                    + counts.players() + " perfiles, " + counts.taxBrackets() + " tramos fiscales, "
                    + counts.pendingItems() + " entregas pendientes, " + counts.itemOperations()
                    + " operaciones de objetos y " + counts.domainRows() + " filas de módulos heredados.");
            plugin.getLogger().info("Todos los datos de los dominios heredados se copiaron a tablas SourceCore namespaced. "
                    + "La base antigua permanece intacta como respaldo de recuperación.");
        } catch (java.util.concurrent.CompletionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            if (cause instanceof Exception exception) throw exception;
            throw new SQLException("Source-Economy import failed.", cause);
        }
    }

    private static Path selectSource(Path current, Path previous) throws IOException {
        boolean hasCurrent = Files.exists(current, LinkOption.NOFOLLOW_LINKS);
        boolean hasPrevious = Files.exists(previous, LinkOption.NOFOLLOW_LINKS);
        if (!hasCurrent && !hasPrevious) return null;
        if (hasCurrent && hasPrevious) {
            if (Files.isSymbolicLink(current) || Files.isSymbolicLink(previous)
                    || !Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(previous, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Legacy economy database path is not a regular file.");
            }
            if (!fingerprint(current).equals(fingerprint(previous))) {
                throw new IOException("Both Source-Economy and EconomyCore databases exist and differ. "
                        + "Automatic import is blocked to avoid choosing the wrong source.");
            }
        }
        Path selected = hasCurrent ? current : previous;
        if (Files.isSymbolicLink(selected) || !Files.isRegularFile(selected, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Legacy economy database is not a regular file: " + selected);
        }
        return selected.toRealPath();
    }

    private static Connection openReadOnly(Path source) throws Exception {
        Class<?> driverClass = Class.forName("dev.sourcecore.lib.sqlite.JDBC", true, EconomyLegacyImporter.class.getClassLoader());
        Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
        Properties properties = new Properties();
        properties.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        Connection connection = driver.connect("jdbc:sqlite:" + source.toAbsolutePath(), properties);
        if (connection == null) throw new SQLException("SQLite JDBC refused the legacy database URL.");
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA query_only=ON");
            statement.execute("PRAGMA busy_timeout=5000");
        } catch (SQLException ex) {
            try { connection.close(); } catch (SQLException closeFailure) { ex.addSuppressed(closeFailure); }
            throw ex;
        }
        return connection;
    }

    private static void verifyLegacyDatabase(Connection legacy) throws SQLException {
        try (Statement statement = legacy.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA integrity_check")) {
            if (!result.next() || !"ok".equalsIgnoreCase(result.getString(1)) || result.next()) {
                throw new SQLException("Legacy Source-Economy database failed PRAGMA integrity_check.");
            }
        }
        for (String table : Set.of("currencies", "balances", "transactions", "audit", "players", "tax_brackets", "tax_exemptions",
                "pending_items", "mailbox_receipts", "item_operations", "analytics", "alerts", "notifications", "treasury_budgets", "treasury_projects", "treasury_votes", "subsidies", "rewards", "reward_cooldowns", "markets", "market_categories", "market_products", "market_limits", "auctions", "auction_bids", "auction_favorites", "bazaar_products", "bazaar_orders", "bazaar_trades", "traders", "trader_bindings", "trader_offers", "trader_uses", "trade_log", "pshops", "pshop_items", "pshop_managers", "bank_accounts", "bank_members", "companies", "company_members", "company_products", "company_ledger", "holdings", "stock_orders", "stock_trades", "stock_history", "stock_index", "dividends", "payroll_log", "vault_items", "vault_pages", "showcases")) {
            if (!tableExists(legacy, table)) {
                throw new SQLException("Legacy Source-Economy database is missing required table: " + table);
            }
        }
    }

    private static void ensureDestinationIsEmpty(Connection destination) throws SQLException {
        long currencies = count(destination, "sourcecore_economy_currencies");
        long accounts = count(destination, "sourcecore_economy_accounts");
        long transactions = count(destination, "sourcecore_economy_transactions");
        if (currencies != 0 || accounts != 0 || transactions != 0) {
            throw new SQLException("SourceCore economy tables already contain data but no legacy import marker exists. "
                    + "Automatic import is blocked; manual reconciliation is required.");
        }
    }

    private static int importCurrencies(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        int defaults = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT id,name,symbol,decimals,start_balance,transferable,is_default,color FROM currencies ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_currencies"
                             + "(id,name,symbol,decimals,start_balance,transferable,is_default,updated_at,color)"
                             + " VALUES(?,?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                String id = required(rows.getString("id"), "currency id").toLowerCase(Locale.ROOT);
                String name = required(rows.getString("name"), "currency name");
                String symbol = required(rows.getString("symbol"), "currency symbol");
                int decimals = rows.getInt("decimals");
                String startBalance = decimal(rows.getString("start_balance"), "currency start balance").toPlainString();
                boolean transferable = rows.getInt("transferable") != 0;
                boolean isDefault = rows.getInt("is_default") != 0;
                String color = rows.getString("color");
                if (color == null || color.isBlank()) color = "&e";
                if (!id.matches("[a-z0-9_-]{1,24}") || name.length() > 32 || symbol.length() > 6 || color.length() > 32
                        || decimals < 0 || decimals > 8) {
                    throw new SQLException("Invalid legacy currency definition: " + id);
                }
                if (isDefault) defaults++;
                insert.setString(1, id);
                insert.setString(2, name);
                insert.setString(3, symbol);
                insert.setInt(4, decimals);
                insert.setString(5, startBalance);
                insert.setInt(6, transferable ? 1 : 0);
                insert.setInt(7, isDefault ? 1 : 0);
                insert.setLong(8, System.currentTimeMillis());
                insert.setString(9, color);
                insert.executeUpdate();
                count++;
            }
        }
        if (count == 0 || defaults != 1) {
            throw new SQLException("Legacy currency registry must contain currencies and exactly one default currency.");
        }
        return count;
    }

    private static int importPlayers(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT uuid,name,first_seen,last_seen FROM players ORDER BY uuid");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO player_data(uuid,name,name_lower,first_join,last_seen) VALUES(?,?,?,?,?) "
                             + "ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,name_lower=excluded.name_lower,"
                             + "first_join=CASE WHEN player_data.first_join=0 THEN excluded.first_join ELSE player_data.first_join END,"
                             + "last_seen=MAX(player_data.last_seen,excluded.last_seen)")) {
            while (rows.next()) {
                String uuid = required(rows.getString("uuid"), "player UUID");
                try { uuid = java.util.UUID.fromString(uuid).toString(); }
                catch (IllegalArgumentException invalid) { throw new SQLException("Invalid legacy player UUID: " + uuid, invalid); }
                String name = required(rows.getString("name"), "player name");
                long firstSeen = Math.max(0L, rows.getLong("first_seen"));
                long lastSeen = Math.max(firstSeen, rows.getLong("last_seen"));
                insert.setString(1, uuid);
                insert.setString(2, name);
                insert.setString(3, name.toLowerCase(Locale.ROOT));
                insert.setLong(4, firstSeen);
                insert.setLong(5, lastSeen);
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importTaxBrackets(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,kind,currency,min_amount,rate FROM tax_brackets ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_tax_brackets(id,kind,currency,min_amount,rate) VALUES(?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setLong(1, rows.getLong("id"));
                insert.setString(2, required(rows.getString("kind"), "tax bracket kind").toUpperCase(Locale.ROOT));
                insert.setString(3, required(rows.getString("currency"), "tax bracket currency").toLowerCase(Locale.ROOT));
                insert.setString(4, decimal(rows.getString("min_amount"), "tax bracket threshold").toPlainString());
                insert.setString(5, decimal(rows.getString("rate"), "tax bracket rate").toPlainString());
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importTaxExemptions(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,subject,kind,note FROM tax_exemptions ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_tax_exemptions(id,subject,kind,note) VALUES(?,?,?,?)")) {
            while (rows.next()) {
                insert.setLong(1, rows.getLong("id"));
                insert.setString(2, required(rows.getString("subject"), "tax exemption subject"));
                insert.setString(3, required(rows.getString("kind"), "tax exemption kind").toUpperCase(Locale.ROOT));
                insert.setString(4, safeText(rows.getString("note")));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importBalances(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT owner_type,owner_id,currency,amount FROM balances ORDER BY owner_type,owner_id,currency");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_accounts(account_id,currency_id,balance,balance_sort,updated_at)"
                             + " VALUES(?,?,?,?,?)");
             PreparedStatement archiveSystem = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_legacy_balances(owner_type,owner_id,currency_id,balance)"
                             + " VALUES(?,?,?,?)");
             PreparedStatement currencyExists = destination.prepareStatement(
                     "SELECT 1 FROM sourcecore_economy_currencies WHERE id=?")) {
            while (rows.next()) {
                String ownerType = required(rows.getString("owner_type"), "balance owner type").toUpperCase(Locale.ROOT);
                String ownerId = required(rows.getString("owner_id"), "balance owner id");
                String currency = required(rows.getString("currency"), "balance currency").toLowerCase(Locale.ROOT);
                currencyExists.setString(1, currency);
                try (ResultSet known = currencyExists.executeQuery()) {
                    if (!known.next()) throw new SQLException("Legacy balance references unknown currency: " + currency);
                }
                String amount = decimal(rows.getString("amount"), "account balance").toPlainString();
                if (ownerType.equals("SYSTEM")) {
                    archiveSystem.setString(1, ownerType);
                    archiveSystem.setString(2, ownerId);
                    archiveSystem.setString(3, currency);
                    archiveSystem.setString(4, amount);
                    archiveSystem.executeUpdate();
                } else {
                    insert.setString(1, accountId(ownerType, ownerId));
                    insert.setString(2, currency);
                    insert.setString(3, amount);
                    insert.setString(4, EconomyCurrencyRegistry.balanceSortKey(new java.math.BigDecimal(amount)));
                    insert.setLong(5, System.currentTimeMillis());
                    insert.executeUpdate();
                }
                count++;
            }
        }
        return count;
    }

    private static int importTransactions(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT id,ts,type,from_type,from_id,to_type,to_id,currency,amount,fee,tax,note FROM transactions ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_transactions"
                             + "(operation_id,from_account,to_account,currency_id,amount,reason,created_at,"
                             + "operation_type,fee,tax,legacy_id) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                String id = required(rows.getString("id"), "transaction id");
                String operationId = "legacy:tx:" + id;
                String from = accountId(required(rows.getString("from_type"), "transaction source type"),
                        required(rows.getString("from_id"), "transaction source id"));
                String to = accountId(required(rows.getString("to_type"), "transaction destination type"),
                        required(rows.getString("to_id"), "transaction destination id"));
                String currency = required(rows.getString("currency"), "transaction currency").toLowerCase(Locale.ROOT);
                String amount = decimal(rows.getString("amount"), "transaction amount").toPlainString();
                String fee = decimal(rows.getString("fee"), "transaction fee").toPlainString();
                String tax = decimal(rows.getString("tax"), "transaction tax").toPlainString();
                String note = rows.getString("note");
                String type = rows.getString("type");
                insert.setString(1, operationId);
                insert.setString(2, from);
                insert.setString(3, to);
                insert.setString(4, currency);
                insert.setString(5, amount);
                insert.setString(6, note == null ? "Legacy transaction" : note);
                insert.setLong(7, Math.max(0L, rows.getLong("ts")));
                insert.setString(8, type == null ? "LEGACY" : type);
                insert.setString(9, fee);
                insert.setString(10, tax);
                insert.setString(11, "transactions:" + id);
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importAudit(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,ts,actor,action,target,detail FROM audit ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_audit(legacy_id,created_at,actor,action,target,detail)"
                             + " VALUES(?,?,?,?,?,?)")) {
            while (rows.next()) {
                String id = required(rows.getString("id"), "audit id");
                insert.setString(1, "audit:" + id);
                insert.setLong(2, Math.max(0L, rows.getLong("ts")));
                insert.setString(3, safeText(rows.getString("actor")));
                insert.setString(4, safeText(rows.getString("action")));
                insert.setString(5, safeText(rows.getString("target")));
                insert.setString(6, safeText(rows.getString("detail")));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importPendingItems(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT id,owner,item_data,amount,source,ts,delivery_key,claim_token,claim_amount,claim_baseline,claimed_at "
                             + "FROM pending_items ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_pending_items"
                             + "(id,owner,item_data,amount,source,ts,delivery_key,claim_token,claim_amount,claim_baseline,claimed_at)"
                             + " VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setLong(1, rows.getLong("id"));
                insert.setString(2, rows.getString("owner"));
                insert.setString(3, rows.getString("item_data"));
                insert.setInt(4, rows.getInt("amount"));
                insert.setString(5, rows.getString("source"));
                insert.setLong(6, rows.getLong("ts"));
                insert.setString(7, rows.getString("delivery_key"));
                insert.setString(8, rows.getString("claim_token"));
                insert.setInt(9, rows.getInt("claim_amount"));
                insert.setInt(10, rows.getInt("claim_baseline"));
                insert.setLong(11, rows.getLong("claimed_at"));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importMailboxReceipts(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT operation_id,owner,payload_hash,amount,source,created FROM mailbox_receipts ORDER BY operation_id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_mailbox_receipts(operation_id,owner,payload_hash,amount,source,created)"
                             + " VALUES(?,?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setString(1, rows.getString("operation_id"));
                insert.setString(2, rows.getString("owner"));
                insert.setString(3, rows.getString("payload_hash"));
                insert.setInt(4, rows.getInt("amount"));
                insert.setString(5, rows.getString("source"));
                insert.setLong(6, rows.getLong("created"));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importItemOperations(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT operation_id,owner,payload_hash,amount,baseline,source,state,created "
                             + "FROM item_operations ORDER BY operation_id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_item_operations"
                             + "(operation_id,owner,payload_hash,amount,baseline,source,state,created) VALUES(?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setString(1, rows.getString("operation_id"));
                insert.setString(2, rows.getString("owner"));
                insert.setString(3, rows.getString("payload_hash"));
                insert.setInt(4, rows.getInt("amount"));
                insert.setInt(5, rows.getInt("baseline"));
                insert.setString(6, rows.getString("source"));
                insert.setString(7, rows.getString("state"));
                insert.setLong(8, rows.getLong("created"));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importAnalytics(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery(
                     "SELECT ts,currency,supply,players,banks,companies,treasury,escrow,tx_count,tx_volume,accounts "
                             + "FROM analytics ORDER BY ts,currency");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_analytics"
                             + "(ts,currency,supply,players,banks,companies,treasury,escrow,tx_count,tx_volume,accounts)"
                             + " VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                for (int i = 1; i <= 11; i++) {
                    Object value = rows.getObject(i);
                    if (value == null) insert.setObject(i, null);
                    else insert.setObject(i, value);
                }
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importAlerts(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,ts,level,kind,message,ack FROM alerts ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_alerts(id,ts,level,kind,message,ack) VALUES(?,?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setLong(1, rows.getLong("id"));
                insert.setLong(2, rows.getLong("ts"));
                insert.setString(3, rows.getString("level"));
                insert.setString(4, rows.getString("kind"));
                insert.setString(5, rows.getString("message"));
                insert.setInt(6, rows.getInt("ack"));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importNotifications(Connection legacy, Connection destination) throws SQLException {
        int count = 0;
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT id,uuid,ts,key,args FROM notifications ORDER BY id");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_notifications(id,uuid,ts,key,args) VALUES(?,?,?,?,?)")) {
            while (rows.next()) {
                insert.setLong(1, rows.getLong("id"));
                insert.setString(2, rows.getString("uuid"));
                insert.setLong(3, rows.getLong("ts"));
                insert.setString(4, rows.getString("key"));
                insert.setString(5, rows.getString("args"));
                insert.executeUpdate();
                count++;
            }
        }
        return count;
    }

    private static int importDomainTables(Connection legacy, Connection destination) throws SQLException {
        List<String> tables = List.of("treasury_budgets", "treasury_projects", "treasury_votes", "subsidies", "rewards", "reward_cooldowns", "markets", "market_categories", "market_products", "market_limits", "auctions", "auction_bids", "auction_favorites", "bazaar_products", "bazaar_orders", "bazaar_trades", "traders", "trader_bindings", "trader_offers", "trader_uses", "trade_log", "pshops", "pshop_items", "pshop_managers", "bank_accounts", "bank_members", "companies", "company_members", "company_products", "company_ledger", "holdings", "stock_orders", "stock_trades", "stock_history", "stock_index", "dividends", "payroll_log", "vault_items", "vault_pages", "showcases");
        int total = 0;
        for (String table : tables) {
            total += copyDomainTable(legacy, destination, table);
        }
        return total;
    }

    /** Copies a complete legacy domain table with its exact column values into its namespaced table. */
    private static int copyDomainTable(Connection legacy, Connection destination, String table) throws SQLException {
        if (!table.matches("[A-Za-z0-9_]+")) throw new SQLException("Invalid legacy domain table name.");
        try (Statement query = legacy.createStatement();
             ResultSet rows = query.executeQuery("SELECT * FROM \"" + table + "\" ORDER BY rowid")) {
            java.sql.ResultSetMetaData metadata = rows.getMetaData();
            int columns = metadata.getColumnCount();
            StringBuilder insertSql = new StringBuilder("INSERT INTO \"sourcecore_economy_")
                    .append(table).append("\" (");
            for (int i = 1; i <= columns; i++) {
                String name = metadata.getColumnLabel(i);
                if (!name.matches("[A-Za-z0-9_]+")) throw new SQLException("Invalid column in legacy table " + table);
                if (i > 1) insertSql.append(',');
                insertSql.append('"').append(name).append('"');
            }
            insertSql.append(") VALUES(").append("?,".repeat(Math.max(0, columns - 1))).append("?)");
            try (PreparedStatement insert = destination.prepareStatement(insertSql.toString())) {
                int count = 0;
                while (rows.next()) {
                    for (int i = 1; i <= columns; i++) insert.setObject(i, rows.getObject(i));
                    insert.executeUpdate();
                    count++;
                }
                return count;
            }
        }
    }

    private static void inventoryRemainingTables(Connection legacy, Connection destination) throws SQLException {
        try (Statement query = legacy.createStatement();
             ResultSet tables = query.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name");
             PreparedStatement insert = destination.prepareStatement(
                     "INSERT INTO sourcecore_economy_legacy_inventory(table_name,row_count,status,recorded_at)"
                             + " VALUES(?,?,?,?)")) {
            while (tables.next()) {
                String table = tables.getString(1);
                if (!table.matches("[A-Za-z0-9_]+")) continue;
                long rows = countQuoted(legacy, table);
                insert.setString(1, table);
                insert.setLong(2, rows);
                String status = table.equals("meta") ? "REFERENCE_ONLY"
                        : CORE_TABLES.contains(table) ? "IMPORTED_TO_SOURCECORE" : "PENDING_DOMAIN_MIGRATION";
                insert.setString(3, status);
                insert.setLong(4, System.currentTimeMillis());
                insert.executeUpdate();
            }
        }
    }

    private static String accountId(String ownerType, String ownerId) throws SQLException {
        String type = ownerType.toLowerCase(Locale.ROOT);
        String prefix = switch (type) {
            case "player" -> "player";
            case "bank" -> "bank";
            case "company" -> "company";
            case "treasury" -> "treasury";
            case "escrow" -> "escrow";
            case "system" -> "system";
            default -> "legacy_" + type.replaceAll("[^a-z0-9_-]", "_");
        };
        String id;
        if (type.equals("player")) {
            try {
                id = java.util.UUID.fromString(ownerId).toString();
            } catch (IllegalArgumentException invalidUuid) {
                throw new SQLException("Invalid legacy player UUID: " + ownerId, invalidUuid);
            }
        } else {
            id = ownerId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,100}")
                    ? ownerId
                    : Base64.getUrlEncoder().withoutPadding().encodeToString(ownerId.getBytes(StandardCharsets.UTF_8));
        }
        String result = prefix + ":" + id;
        if (result.length() > 128) throw new SQLException("Legacy account identifier exceeds SourceCore limit.");
        return result;
    }

    private static boolean tableExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            statement.setString(1, name);
            try (ResultSet result = statement.executeQuery()) { return result.next(); }
        }
    }

    private static long count(Connection connection, String table) throws SQLException {
        if (!table.matches("[A-Za-z0-9_]+")) throw new SQLException("Invalid table identifier.");
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private static long countQuoted(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private static String required(String value, String field) throws SQLException {
        if (value == null || value.isBlank()) throw new SQLException("Legacy economy database contains an empty " + field + ".");
        return value.trim();
    }

    private static String safeText(String value) { return value == null ? "" : value; }

    private static java.math.BigDecimal decimal(String value, String field) throws SQLException {
        if (value == null || value.isBlank()) return java.math.BigDecimal.ZERO;
        try { return new java.math.BigDecimal(value); }
        catch (NumberFormatException ex) { throw new SQLException("Invalid " + field + " in legacy economy database.", ex); }
    }


    private static String logicalFingerprint(Connection legacy) throws SQLException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digestQuery(digest, legacy, "SELECT id,name,symbol,decimals,start_balance,transferable,is_default,color FROM currencies ORDER BY id");
            digestQuery(digest, legacy, "SELECT uuid,name,first_seen,last_seen FROM players ORDER BY uuid");
            digestQuery(digest, legacy, "SELECT id,kind,currency,min_amount,rate FROM tax_brackets ORDER BY id");
            digestQuery(digest, legacy, "SELECT id,subject,kind,note FROM tax_exemptions ORDER BY id");
            digestQuery(digest, legacy, "SELECT owner_type,owner_id,currency,amount FROM balances ORDER BY owner_type,owner_id,currency");
            digestQuery(digest, legacy, "SELECT id,ts,type,from_type,from_id,to_type,to_id,currency,amount,fee,tax,note FROM transactions ORDER BY id");
            digestQuery(digest, legacy, "SELECT id,ts,actor,action,target,detail FROM audit ORDER BY id");
            digestQuery(digest, legacy, "SELECT id,owner,item_data,amount,source,ts,delivery_key,claim_token,claim_amount,claim_baseline,claimed_at FROM pending_items ORDER BY id");
            digestQuery(digest, legacy, "SELECT operation_id,owner,payload_hash,amount,source,created FROM mailbox_receipts ORDER BY operation_id");
            digestQuery(digest, legacy, "SELECT operation_id,owner,payload_hash,amount,baseline,source,state,created FROM item_operations ORDER BY operation_id");
            digestQuery(digest, legacy, "SELECT ts,currency,supply,players,banks,companies,treasury,escrow,tx_count,tx_volume,accounts FROM analytics ORDER BY ts,currency");
            digestQuery(digest, legacy, "SELECT id,ts,level,kind,message,ack FROM alerts ORDER BY id");
            digestQuery(digest, legacy, "SELECT id,uuid,ts,key,args FROM notifications ORDER BY id");
            for (String table : List.of("treasury_budgets", "treasury_projects", "treasury_votes", "subsidies", "rewards", "reward_cooldowns", "markets", "market_categories", "market_products", "market_limits", "auctions", "auction_bids", "auction_favorites", "bazaar_products", "bazaar_orders", "bazaar_trades", "traders", "trader_bindings", "trader_offers", "trader_uses", "trade_log", "pshops", "pshop_items", "pshop_managers", "bank_accounts", "bank_members", "companies", "company_members", "company_products", "company_ledger", "holdings", "stock_orders", "stock_trades", "stock_history", "stock_index", "dividends", "payroll_log", "vault_items", "vault_pages", "showcases")) {
                digestQuery(digest, legacy, "SELECT * FROM \"" + table + "\" ORDER BY rowid");
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available.", impossible);
        }
    }

    private static void digestQuery(MessageDigest digest, Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            int columns = rows.getMetaData().getColumnCount();
            while (rows.next()) {
                for (int column = 1; column <= columns; column++) {
                    String value = rows.getString(column);
                    byte[] bytes = (value == null ? "\\u0000" : value).getBytes(StandardCharsets.UTF_8);
                    digest.update((byte) (bytes.length >>> 24));
                    digest.update((byte) (bytes.length >>> 16));
                    digest.update((byte) (bytes.length >>> 8));
                    digest.update((byte) bytes.length);
                    digest.update(bytes);
                }
            }
        }
    }

    private static String fingerprint(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, file);
            Path wal = file.resolveSibling(file.getFileName() + "-wal");
            if (Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS)) updateDigest(digest, wal);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available.", impossible);
        }
    }

    private static void updateDigest(MessageDigest digest, Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
        }
    }

    private record Counts(int currencies, int players, int balances, int transactions, int auditRows,
                          int taxBrackets, int taxExemptions, int pendingItems, int mailboxReceipts,
                          int itemOperations, int analytics, int alerts, int notifications, int domainRows) {
    }
}
