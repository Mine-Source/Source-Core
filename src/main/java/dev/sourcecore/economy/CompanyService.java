package dev.sourcecore.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Company accounts and membership migrated from Source-Economy onto SourceCore's
 * shared SQLite transaction executor and canonical economy ledger.
 *
 * This service deliberately owns no connection and never performs Bukkit work
 * on the database worker. All money and company-state mutations share one SQL
 * transaction so a failed transfer cannot leave a partial company operation.
 */
public final class CompanyService {
    private static final String COMPANIES = "sourcecore_economy_companies";
    private static final String MEMBERS = "sourcecore_economy_company_members";
    private static final String LEDGER = "sourcecore_economy_company_ledger";
    private static final String HOLDINGS = "sourcecore_economy_holdings";

    private final SourceCorePlugin plugin;
    private final EconomyLedger ledger;

    public CompanyService(SourceCorePlugin plugin, EconomyLedger ledger) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        this.ledger = java.util.Objects.requireNonNull(ledger, "ledger");
    }

    public record Company(String id, String name, String ticker, String industry, String description,
                          String kind, String ceo, String currency, int totalShares, BigDecimal price,
                          BigDecimal previousPrice, boolean listed, int ipoRemaining,
                          BigDecimal ipoPrice, BigDecimal autoDividendPercent, long createdAt,
                          String icon, boolean active) {
        public boolean isDefault() { return "DEFAULT".equals(kind); }
    }

    public record Member(String companyId, UUID uuid, String name, String role,
                         BigDecimal salary, String flags, long hiredAt) {
        public boolean has(String flag) {
            if ("CEO".equals(role)) return true;
            for (String value : flags.split(",")) if (value.trim().equalsIgnoreCase(flag)) return true;
            return false;
        }
    }

    public record LedgerEntry(long timestamp, String kind, BigDecimal amount, String note) { }
    public record Product(long id, String companyId, String kind, String name, String itemData,
                          String material, BigDecimal price, int stock, String description, String command,
                          int produceAmount, int produceIntervalMinutes, int produceCap,
                          long lastProduce, boolean active) { }
    public record ProductPurchase(EconomyOperationResult result, String name, String currency, BigDecimal total, int quantity) { }


    public CompletableFuture<List<Company>> list() {
        return plugin.database().supply(connection -> {
            List<Company> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT * FROM " + COMPANIES + " WHERE active=1 ORDER BY name COLLATE NOCASE");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(mapCompany(rows));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Company>> mine(UUID player) {
        if (player == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        return plugin.database().supply(connection -> {
            List<Company> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT c.* FROM " + COMPANIES + " c JOIN " + MEMBERS
                            + " m ON m.company=c.id WHERE m.uuid=? AND c.active=1 ORDER BY c.name COLLATE NOCASE")) {
                query.setString(1, player.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapCompany(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Company> get(String id) {
        String key = companyId(id);
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement("SELECT * FROM " + COMPANIES + " WHERE id=?")) {
                query.setString(1, key);
                try (ResultSet row = query.executeQuery()) { return row.next() ? mapCompany(row) : null; }
            }
        });
    }

    public CompletableFuture<List<Member>> members(String companyId) {
        String key = companyId(companyId);
        return plugin.database().supply(connection -> {
            List<Member> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT company,uuid,name,role,salary,flags,hired FROM " + MEMBERS
                            + " WHERE company=? ORDER BY CASE role WHEN 'CEO' THEN 0 WHEN 'DIRECTOR' THEN 1 ELSE 2 END,name COLLATE NOCASE")) {
                query.setString(1, key);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapMember(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<BigDecimal> balance(String companyId) {
        String key = companyId(companyId);
        return get(key).thenCompose(company -> {
            if (company == null || !company.active()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Company does not exist."));
            return plugin.api().economy().balance(EconomyAccounts.company(key), company.currency());
        });
    }

    public CompletableFuture<String> create(UUID owner, String ownerName, String name, String ticker) {
        if (owner == null || ownerName == null || ownerName.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Company owner is required."));
        }
        String safeName = safeText(name, 32);
        String symbol = ticker == null ? "" : ticker.trim().toUpperCase(Locale.ROOT);
        if (safeName.length() < 3 || !symbol.matches("[A-Z]{2,5}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Company name or ticker is invalid."));
        }
        var config = plugin.configs().get("economy.yml");
        BigDecimal creationCost = decimal(config.getString("companies.creation-cost", "5000"), "5000");
        int maxCompanies = Math.max(1, Math.min(20, config.getInt("companies.max-per-player", 3)));
        int shares = Math.max(1, Math.min(1_000_000, config.getInt("companies.initial-shares", 1000)));
        BigDecimal initialPrice = decimal(config.getString("companies.initial-share-price", "10"), "10");
        String id = symbol.toLowerCase(Locale.ROOT);
        String currency = plugin.api().economy().defaultCurrency();
        String operationId = "company-create:" + UUID.randomUUID();
        return plugin.database().transaction(connection -> {
            if (count(connection, "SELECT COUNT(*) FROM " + COMPANIES + " WHERE ceo=? AND active=1", owner.toString()) >= maxCompanies)
                throw new IllegalArgumentException("Company limit reached.");
            if (count(connection, "SELECT COUNT(*) FROM " + COMPANIES + " WHERE id=? OR ticker=? OR name=? COLLATE NOCASE",
                    id, symbol, safeName) > 0) throw new IllegalArgumentException("Company name or ticker already exists.");
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + COMPANIES
                            + "(id,name,ticker,industry,description,kind,ceo,currency,total_shares,price,prev_price,created,icon)"
                            + " VALUES(?,?,?,'General','','PLAYER',?,?,?,?,?,?,?)")) {
                insert.setString(1, id); insert.setString(2, safeName); insert.setString(3, symbol);
                insert.setString(4, owner.toString()); insert.setString(5, currency); insert.setInt(6, shares);
                insert.setString(7, initialPrice.toPlainString()); insert.setString(8, initialPrice.toPlainString());
                insert.setLong(9, now); insert.setString(10, "GOLD_BLOCK"); insert.executeUpdate();
            }
            if (creationCost.signum() > 0) {
                EconomyOperationResult payment = ledger.transferInTransaction(connection,
                        EconomyAccounts.player(owner), EconomyAccounts.treasury(), currency, creationCost,
                        operationId, "company creation: " + safeName);
                if (payment == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new InsufficientFundsException();
            }
            try (PreparedStatement member = connection.prepareStatement(
                    "INSERT INTO " + MEMBERS + "(company,uuid,name,role,salary,flags,hired) VALUES(?,?,?,'CEO','0',?,?)")) {
                member.setString(1, id); member.setString(2, owner.toString()); member.setString(3, ownerName);
                member.setString(4, defaultFlags("CEO")); member.setLong(5, now); member.executeUpdate();
            }
            try (PreparedStatement holding = connection.prepareStatement(
                    "INSERT INTO " + HOLDINGS + "(owner,company,shares,avg_cost) VALUES(?,?,?,?)")) {
                holding.setString(1, owner.toString()); holding.setString(2, id);
                holding.setInt(3, shares); holding.setString(4, initialPrice.toPlainString()); holding.executeUpdate();
            }
            book(connection, id, "CREATION", creationCost.negate(), ownerName);
            return id;
        });
    }

    public CompletableFuture<EconomyOperationResult> deposit(UUID actor, String actorName,
            String id, BigDecimal amount, boolean admin) {
        return move(actor, actorName, id, amount, admin, false);
    }

    public CompletableFuture<EconomyOperationResult> withdraw(UUID actor, String actorName,
            String id, BigDecimal amount, boolean admin) {
        return move(actor, actorName, id, amount, admin, true);
    }

    private CompletableFuture<EconomyOperationResult> move(UUID actor, String actorName, String rawId,
            BigDecimal rawAmount, boolean admin, boolean withdrawal) {
        String id = companyId(rawId);
        if (actor == null || rawAmount == null || rawAmount.signum() <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("A positive amount and actor are required."));
        }
        String operationId = (withdrawal ? "company-withdraw:" : "company-deposit:") + UUID.randomUUID();
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, id);
            requireMember(connection, id, actor, withdrawal ? "FINANCE" : null, admin);
            EconomyOperationResult result = ledger.transferInTransaction(connection,
                    withdrawal ? EconomyAccounts.company(id) : EconomyAccounts.player(actor),
                    withdrawal ? EconomyAccounts.player(actor) : EconomyAccounts.company(id),
                    company.currency(), rawAmount, operationId,
                    (withdrawal ? "company withdrawal: " : "company deposit: ") + company.name());
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) return result;
            book(connection, id, withdrawal ? "WITHDRAW" : "DEPOSIT",
                    withdrawal ? rawAmount.negate() : rawAmount, actorName);
            return result;
        });
    }

    public CompletableFuture<Void> hire(UUID actor, String companyId, UUID target,
            String targetName, String role, BigDecimal salary, boolean admin) {
        String id = companyId(companyId);
        String normalizedRole = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (actor == null || target == null || targetName == null || targetName.isBlank()
                || !List.of("MEMBER", "DIRECTOR").contains(normalizedRole)
                || salary == null || salary.signum() < 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company member details."));
        }
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, id);
            Member inviter = requireMember(connection, id, actor, "HIRE", admin);
            if ("DIRECTOR".equals(normalizedRole) && !"CEO".equals(inviter.role()) && !admin)
                throw new IllegalArgumentException("Only the CEO can appoint a director.");
            if (count(connection, "SELECT COUNT(*) FROM " + MEMBERS + " WHERE company=? AND uuid=?",
                    id, target.toString()) > 0) throw new IllegalArgumentException("Player is already a company member.");
            int maxMembers = Math.max(1, Math.min(500, plugin.configs().get("economy.yml").getInt("companies.max-members", 50)));
            if (count(connection, "SELECT COUNT(*) FROM " + MEMBERS + " WHERE company=?", id) >= maxMembers)
                throw new IllegalArgumentException("Company member limit reached.");
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + MEMBERS + "(company,uuid,name,role,salary,flags,hired) VALUES(?,?,?,?,?,?,?)")) {
                insert.setString(1, id); insert.setString(2, target.toString()); insert.setString(3, safeText(targetName, 32));
                insert.setString(4, normalizedRole); insert.setString(5, normalize(company.currency(), salary).toPlainString());
                insert.setString(6, defaultFlags(normalizedRole)); insert.setLong(7, System.currentTimeMillis()); insert.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Void> fire(UUID actor, String id, UUID target, boolean admin) {
        String key = companyId(id);
        if (actor == null || target == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required."));
        return plugin.database().transaction(connection -> {
            Member manager = requireMember(connection, key, actor, "FIRE", admin);
            Member member = member(connection, key, target);
            if (member == null) return null;
            if ("CEO".equals(member.role())) throw new IllegalArgumentException("The company CEO cannot be removed.");
            if ("DIRECTOR".equals(member.role()) && !"CEO".equals(manager.role()) && !admin)
                throw new IllegalArgumentException("Only the CEO can remove a director.");
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM " + MEMBERS + " WHERE company=? AND uuid=?")) {
                delete.setString(1, key); delete.setString(2, target.toString()); delete.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Void> setRole(UUID actor, String id, UUID target, String role, boolean admin) {
        String key = companyId(id);
        String normalizedRole = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (!List.of("MEMBER", "DIRECTOR", "CEO").contains(normalizedRole))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company role."));
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, key);
            Member manager = requireMember(connection, key, actor, null, admin);
            if (!"CEO".equals(manager.role()) && !admin) throw new IllegalArgumentException("Only the CEO can change roles.");
            Member member = member(connection, key, target);
            if (member == null) throw new IllegalArgumentException("Company member not found.");
            if (target.toString().equals(company.ceo())) throw new IllegalArgumentException("Current CEO must be transferred explicitly.");
            if ("CEO".equals(normalizedRole)) {
                try (PreparedStatement old = connection.prepareStatement(
                        "UPDATE " + MEMBERS + " SET role='DIRECTOR',flags=? WHERE company=? AND uuid=?")) {
                    old.setString(1, defaultFlags("DIRECTOR")); old.setString(2, key); old.setString(3, company.ceo()); old.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + MEMBERS + " SET role='CEO',flags=? WHERE company=? AND uuid=?")) {
                    update.setString(1, defaultFlags("CEO")); update.setString(2, key); update.setString(3, target.toString()); update.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement("UPDATE " + COMPANIES + " SET ceo=? WHERE id=?")) {
                    update.setString(1, target.toString()); update.setString(2, key); update.executeUpdate();
                }
            } else {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + MEMBERS + " SET role=?,flags=? WHERE company=? AND uuid=?")) {
                    update.setString(1, normalizedRole); update.setString(2, defaultFlags(normalizedRole));
                    update.setString(3, key); update.setString(4, target.toString());
                    update.executeUpdate();
                }
            }
            return null;
        });
    }


    public CompletableFuture<Void> setSalary(UUID actor, String id, UUID target,
            BigDecimal rawSalary, boolean admin) {
        String key = companyId(id);
        if (actor == null || target == null || rawSalary == null || rawSalary.signum() < 0
                || rawSalary.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company salary."));
        }
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, key);
            requireMember(connection, key, actor, "SALARY", admin);
            Member employee = member(connection, key, target);
            if (employee == null) throw new IllegalArgumentException("Company member does not exist.");
            BigDecimal salary = normalize(company.currency(), rawSalary);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + MEMBERS + " SET salary=? WHERE company=? AND uuid=?")) {
                update.setString(1, salary.toPlainString());
                update.setString(2, key);
                update.setString(3, target.toString());
                if (update.executeUpdate() != 1) throw new SQLException("Company salary was not updated.");
            }
            return null;
        });
    }

    public CompletableFuture<Void> toggleFlag(UUID actor, String id, UUID target,
            String rawFlag, boolean admin) {
        String key = companyId(id);
        String flag = rawFlag == null ? "" : rawFlag.trim().toUpperCase(Locale.ROOT);
        if (actor == null || target == null
                || !List.of("HIRE", "FIRE", "SALARY", "PRODUCTS", "FINANCE",
                        "DIVIDENDS", "ACCOUNTING", "SELL").contains(flag)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company permission flag."));
        }
        return plugin.database().transaction(connection -> {
            requireCompany(connection, key);
            Member manager = requireMember(connection, key, actor, null, admin);
            if (!"CEO".equals(manager.role()) && !admin)
                throw new IllegalArgumentException("Only the CEO can change member permissions.");
            Member employee = member(connection, key, target);
            if (employee == null || "CEO".equals(employee.role()))
                throw new IllegalArgumentException("Company member cannot be modified.");
            java.util.LinkedHashSet<String> flags = new java.util.LinkedHashSet<>();
            for (String current : employee.flags().split(",")) {
                String normalized = current.trim().toUpperCase(Locale.ROOT);
                if (!normalized.isEmpty()) flags.add(normalized);
            }
            if (!flags.remove(flag)) flags.add(flag);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + MEMBERS + " SET flags=? WHERE company=? AND uuid=?")) {
                update.setString(1, String.join(",", flags));
                update.setString(2, key);
                update.setString(3, target.toString());
                if (update.executeUpdate() != 1) throw new SQLException("Company permissions were not updated.");
            }
            return null;
        });
    }

    public CompletableFuture<Void> disband(UUID actor, String id, boolean admin) {
        String key = companyId(id);
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, key);
            if (!admin && !company.ceo().equals(actor.toString()))
                throw new IllegalArgumentException("Only the CEO can disband this company.");
            if (company.isDefault() && !admin) throw new IllegalArgumentException("Default companies cannot be disbanded.");
            long externalShares = count(connection, "SELECT COUNT(*) FROM " + HOLDINGS
                    + " WHERE company=? AND shares>0 AND owner<>?", key, company.ceo());
            long openOrders = count(connection, "SELECT COUNT(*) FROM sourcecore_economy_stock_orders WHERE product=? AND state='OPEN'", key);
            if (!admin && (externalShares > 0 || openOrders > 0))
                throw new IllegalArgumentException("Company still has external shareholders or open stock orders.");
            BigDecimal balance = balance(connection, EconomyAccounts.company(key), company.currency());
            if (balance.signum() > 0) {
                EconomyOperationResult transfer = ledger.transferInTransaction(connection,
                        EconomyAccounts.company(key), (company.ceo().isBlank() ? EconomyAccounts.treasury() : EconomyAccounts.player(company.ceo())),
                        company.currency(), balance, "company-close:" + UUID.randomUUID(), "company disband: " + company.name());
                if (transfer == EconomyOperationResult.INSUFFICIENT_FUNDS)
                    throw new SQLException("Company balance could not be returned to its CEO.");
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + COMPANIES + " SET active=0,listed=0 WHERE id=?")) {
                update.setString(1, key); update.executeUpdate();
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + MEMBERS + " WHERE company=?")) {
                delete.setString(1, key); delete.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<List<LedgerEntry>> ledger(String id, int requestedLimit) {
        String key = companyId(id);
        int limit = Math.max(1, Math.min(300, requestedLimit));
        return plugin.database().supply(connection -> {
            List<LedgerEntry> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT ts,kind,amount,note FROM " + LEDGER + " WHERE company=? ORDER BY id DESC LIMIT ?")) {
                query.setString(1, key); query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(new LedgerEntry(rows.getLong(1),
                            rows.getString(2), new BigDecimal(rows.getString(3)), rows.getString(4)));
                }
            }
            return List.copyOf(result);
        });
    }



    public CompletableFuture<List<Product>> products(String rawCompanyId, boolean includeInactive) {
        String id = companyId(rawCompanyId);
        return plugin.database().supply(connection -> {
            List<Product> result = new ArrayList<>();
            String sql = "SELECT id,company,kind,name,item_data,material,price,stock,description,command,"
                    + "produce_amount,produce_interval_min,produce_cap,last_produce,active "
                    + "FROM sourcecore_economy_company_products WHERE company=?"
                    + (includeInactive ? "" : " AND active=1") + " ORDER BY kind,name,id LIMIT 500";
            try (PreparedStatement query = connection.prepareStatement(sql)) {
                query.setString(1, id);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) result.add(mapProduct(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Long> addProduct(UUID actor, String rawCompanyId, String rawName,
            String material, BigDecimal rawPrice, int stock, boolean admin) {
        return addProduct(actor, rawCompanyId, rawName, material, "", rawPrice, stock, admin);
    }

    public CompletableFuture<Long> addProduct(UUID actor, String rawCompanyId, String rawName,
            String material, String itemData, BigDecimal rawPrice, int stock, boolean admin) {
        String id = companyId(rawCompanyId);
        String name = safeText(rawName, 64);
        String item = material == null ? "" : material.trim().toUpperCase(Locale.ROOT);
        String serialized = itemData == null ? "" : itemData.trim();
        if (actor == null || name.isBlank() || !item.matches("[A-Z0-9_]{1,64}")
                || serialized.length() > 1_400_000
                || rawPrice == null || rawPrice.signum() <= 0 || rawPrice.compareTo(new BigDecimal("1000000000000")) > 0
                || stock != 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "New company products must start with zero stock; inventory-backed restocking is required."));
        }
        if (!serialized.isEmpty()) {
            try {
                byte[] payload = java.util.Base64.getDecoder().decode(serialized);
                if (payload.length == 0 || payload.length > 1_048_576)
                    throw new IllegalArgumentException("Company product item data is too large.");
            } catch (IllegalArgumentException invalid) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Company product item data is invalid.", invalid));
            }
        }
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, id);
            requireMember(connection, id, actor, "PRODUCTS", admin);
            BigDecimal price = normalize(company.currency(), rawPrice);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_company_products"
                    + "(company,kind,name,item_data,material,price,stock,description,command,"
                    + "produce_amount,produce_interval_min,produce_cap,last_produce,active)"
                    + " VALUES(?,'PRODUCT',?,?,?,?,?,'','',0,0,0,?,1)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, id);
                insert.setString(2, name);
                insert.setString(3, serialized);
                insert.setString(4, item);
                insert.setString(5, price.toPlainString());
                insert.setInt(6, stock);
                insert.setLong(7, System.currentTimeMillis());
                if (insert.executeUpdate() != 1) throw new SQLException("Company product was not created.");
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    if (keys.next()) return keys.getLong(1);
                }
            }
            try (PreparedStatement query = connection.prepareStatement("SELECT last_insert_rowid()")) {
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next()) throw new SQLException("Could not obtain company product ID.");
                    return row.getLong(1);
                }
            }
        });
    }


    /**
     * Restocks a company product only after a tagged, durable inventory reservation.
     * The stock increment and custody COMMITTED row share one SQLite transaction.
     */
    public CompletableFuture<Void> restockProduct(Player player, long productId, ItemOperation operation,
            ItemCustodyService custody, boolean admin) {
        if (player == null || !player.isOnline() || productId <= 0 || operation == null || custody == null
                || !player.getUniqueId().equals(operation.owner())
                || !operation.source().equals("company-restock:" + productId)
                || operation.amount() < 1 || operation.amount() > 100_000) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company restock operation."));
        }
        UUID actorId = player.getUniqueId();
        String actorName = player.getName();
        CompletableFuture<Void> committed = plugin.database().transaction(connection -> {
            String companyId;
            String kind;
            String material;
            int stock;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT company,kind,material,stock,active FROM sourcecore_economy_company_products WHERE id=?")) {
                query.setLong(1, productId);
                try (ResultSet row = query.executeQuery()) {
                    if (!row.next() || row.getInt(5) != 1) throw new IllegalArgumentException("Company product is unavailable.");
                    companyId = row.getString(1);
                    kind = row.getString(2);
                    material = row.getString(3);
                    stock = row.getInt(4);
                }
            }
            if (!"PRODUCT".equalsIgnoreCase(kind)) throw new IllegalArgumentException("Only physical products can be restocked.");
            if (stock < 0 || stock > 1_000_000 - operation.amount())
                throw new IllegalArgumentException("Company product stock limit would be exceeded.");
            requireMember(connection, companyId, actorId, "PRODUCTS", admin);
            if (material == null || material.isBlank()) throw new SQLException("Company product material is missing.");
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_company_products SET stock=stock+? "
                            + "WHERE id=? AND active=1 AND stock=?")) {
                update.setInt(1, operation.amount());
                update.setLong(2, productId);
                update.setInt(3, stock);
                if (update.executeUpdate() != 1) throw new SQLException("Company product stock changed; retry the restock.");
            }
            custody.commitWithin(connection, operation);
            book(connection, companyId, "RESTOCK", BigDecimal.ZERO,
                    actorName + " restocked product #" + productId + " by " + operation.amount());
            return null;
        });
        return committed.handle((ignored, failure) -> {
            if (failure != null) {
                return custody.refund(operation).thenCompose(refunded ->
                        CompletableFuture.<Void>failedFuture(failure));
            }
            return custody.complete(player, operation);
        }).thenCompose(result -> result);
    }

    /** Purchases atomically debit the buyer, credit the company, decrement stock and enqueue delivery. */
    public CompletableFuture<ProductPurchase> buyProduct(UUID buyer, long productId, int quantity,
            String serializedItem, String operationId) {
        if (buyer == null || productId <= 0 || quantity < 1 || quantity > 64
                || serializedItem == null || serializedItem.isBlank() || serializedItem.length() > 1_400_000
                || operationId == null || !operationId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{7,127}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company product purchase."));
        }
        final byte[] payload;
        try {
            payload = java.util.Base64.getDecoder().decode(serializedItem);
            if (payload.length == 0 || payload.length > 1_048_576) throw new IllegalArgumentException("Item payload too large.");
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company product item data.", invalid));
        }
        return plugin.database().transaction(connection -> {
            Product product = loadProduct(connection, productId);
            Company company = requireCompany(connection, product.companyId());
            BigDecimal unit = normalize(company.currency(), product.price());
            BigDecimal total = normalize(company.currency(), unit.multiply(BigDecimal.valueOf(quantity)));
            try (PreparedStatement prior = connection.prepareStatement(
                    "SELECT owner,payload_hash,amount FROM sourcecore_economy_mailbox_receipts WHERE operation_id=?")) {
                prior.setString(1, operationId);
                try (ResultSet row = prior.executeQuery()) {
                    if (row.next()) {
                        String hash = java.util.HexFormat.of().formatHex(
                                java.security.MessageDigest.getInstance("SHA-256").digest(serializedItem.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        if (!buyer.toString().equals(row.getString(1)) || !hash.equals(row.getString(2))
                                || quantity != row.getInt(3)) {
                            throw new SQLException("Company purchase idempotency key conflicts with another delivery.");
                        }
                        return new ProductPurchase(EconomyOperationResult.ALREADY_APPLIED,
                                product.name(), company.currency(), total, quantity);
                    }
                }
            }
            if (!product.active()) throw new IllegalArgumentException("Company product is no longer available.");
            EconomyOperationResult payment = ledger.transferInTransaction(connection,
                    EconomyAccounts.player(buyer), EconomyAccounts.company(company.id()), company.currency(),
                    total, operationId, "company product purchase: " + product.name());
            if (payment == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                return new ProductPurchase(payment, product.name(), company.currency(), total, quantity);
            }
            if (product.stock() >= 0) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_company_products SET stock=stock-? "
                                + "WHERE id=? AND active=1 AND stock>=?")) {
                    update.setInt(1, quantity);
                    update.setLong(2, productId);
                    update.setInt(3, quantity);
                    if (update.executeUpdate() != 1) throw new IllegalArgumentException("Not enough product stock.");
                }
            }
            MailboxService.addWithin(connection, buyer, serializedItem, quantity,
                    "company:" + company.id() + ":" + product.name(), operationId);
            book(connection, company.id(), "SALE", total, "product " + product.id() + " x" + quantity);
            return new ProductPurchase(payment, product.name(), company.currency(), total, quantity);
        }).thenApply(result -> {
            if (result.result() != EconomyOperationResult.INSUFFICIENT_FUNDS) {
                plugin.runSync(() -> {
                    Player online = Bukkit.getPlayer(buyer);
                    if (online != null) plugin.services().find(MailboxService.class)
                            .ifPresent(mailbox -> mailbox.deliver(online));
                });
            }
            return result;
        });
    }

    public CompletableFuture<Void> setProductPrice(UUID actor, long productId,
            BigDecimal rawPrice, boolean admin) {
        if (actor == null || productId <= 0 || rawPrice == null || rawPrice.signum() <= 0
                || rawPrice.compareTo(new BigDecimal("1000000000000")) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company product price."));
        }
        return plugin.database().transaction(connection -> {
            Product product = loadProduct(connection, productId);
            requireMember(connection, product.companyId(), actor, "PRODUCTS", admin);
            Company company = requireCompany(connection, product.companyId());
            BigDecimal price = normalize(company.currency(), rawPrice);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_company_products SET price=? WHERE id=? AND active=1")) {
                update.setString(1, price.toPlainString());
                update.setLong(2, productId);
                if (update.executeUpdate() != 1) throw new SQLException("Company product price was not updated.");
            }
            return null;
        });
    }

    public CompletableFuture<Void> removeProduct(UUID actor, long productId, boolean admin) {
        if (actor == null || productId <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid company product."));
        }
        return plugin.database().transaction(connection -> {
            Product product = loadProduct(connection, productId);
            requireMember(connection, product.companyId(), actor, "PRODUCTS", admin);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_company_products SET active=0 WHERE id=? AND active=1")) {
                update.setLong(1, productId);
                if (update.executeUpdate() != 1) throw new IllegalArgumentException("Company product is already inactive.");
            }
            return null;
        });
    }

    private static Product loadProduct(Connection connection, long id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id,company,kind,name,item_data,material,price,stock,description,command,"
                + "produce_amount,produce_interval_min,produce_cap,last_produce,active "
                + "FROM sourcecore_economy_company_products WHERE id=?")) {
            query.setLong(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new IllegalArgumentException("Company product does not exist.");
                return mapProduct(row);
            }
        }
    }

    private static Product mapProduct(ResultSet row) throws SQLException {
        return new Product(row.getLong("id"), row.getString("company"), row.getString("kind"),
                row.getString("name"), row.getString("item_data"), row.getString("material"),
                decimalOr(row.getString("price"), BigDecimal.ZERO), row.getInt("stock"),
                row.getString("description"), row.getString("command"), row.getInt("produce_amount"),
                row.getInt("produce_interval_min"), row.getInt("produce_cap"), row.getLong("last_produce"),
                row.getInt("active") == 1);
    }

    /** Periodically advances configured company production without loading chunks or touching Bukkit state. */
    public CompletableFuture<Integer> produce() {
        return plugin.database().transaction(connection -> {
            long now = System.currentTimeMillis();
            int changed = 0;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,stock,produce_amount,produce_interval_min,produce_cap,last_produce "
                            + "FROM " + "sourcecore_economy_company_products"
                            + " WHERE active=1 AND produce_interval_min>0 AND produce_amount>0");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    long interval = Math.multiplyExact(rows.getLong(4), 60_000L);
                    long last = rows.getLong(6);
                    long cycles = (now - last) / interval;
                    if (cycles <= 0) continue;
                    long produced;
                    try { produced = Math.multiplyExact(cycles, rows.getLong(3)); }
                    catch (ArithmeticException overflow) { produced = Long.MAX_VALUE; }
                    long stock = rows.getLong(2);
                    long next;
                    try { next = Math.addExact(stock, produced); }
                    catch (ArithmeticException overflow) { next = Integer.MAX_VALUE; }
                    next = Math.min(Integer.MAX_VALUE, next);
                    long cap = rows.getLong(5);
                    if (cap > 0) next = Math.min(next, Math.max(cap, stock));
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_economy_company_products SET stock=?,last_produce=last_produce+? WHERE id=?")) {
                        update.setInt(1, (int) next);
                        update.setLong(2, Math.multiplyExact(cycles, interval));
                        update.setLong(3, rows.getLong(1));
                        changed += update.executeUpdate();
                    }
                }
            }
            return changed;
        });
    }

    /** Pays all due salaries atomically per server payroll cycle; underfunded salaries remain unpaid. */
    public CompletableFuture<Integer> payroll() {
        return plugin.database().transaction(connection -> {
            int paid = 0;
            long now = System.currentTimeMillis();
            try (PreparedStatement companies = connection.prepareStatement(
                    "SELECT id,name,currency,ceo FROM " + COMPANIES + " WHERE active=1");
                 ResultSet rows = companies.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString(1);
                    String name = rows.getString(2);
                    String currency = rows.getString(3);
                    String ceo = rows.getString(4);
                    BigDecimal totalPaid = BigDecimal.ZERO;
                    BigDecimal totalUnpaid = BigDecimal.ZERO;
                    int employees = 0;
                    try (PreparedStatement members = connection.prepareStatement(
                            "SELECT uuid,name,salary FROM " + MEMBERS
                                    + " WHERE company=? AND CAST(salary AS REAL)>0 ORDER BY uuid")) {
                        members.setString(1, id);
                        try (ResultSet staff = members.executeQuery()) {
                            while (staff.next()) {
                                employees++;
                                UUID employee = UUID.fromString(staff.getString(1));
                                BigDecimal salary = normalize(currency, new BigDecimal(staff.getString(3)));
                                BigDecimal available = balance(connection, EconomyAccounts.company(id), currency);
                                if (available.compareTo(salary) < 0) {
                                    totalUnpaid = totalUnpaid.add(salary);
                                    continue;
                                }
                                String operation = "company-payroll:" + id + ":" + employee + ":" + now;
                                EconomyOperationResult result = ledger.transferInTransaction(connection,
                                        EconomyAccounts.company(id), EconomyAccounts.player(employee), currency,
                                        salary, operation, "company salary: " + name);
                                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                                    totalUnpaid = totalUnpaid.add(salary);
                                    continue;
                                }
                                book(connection, id, "SALARY", salary.negate(), staff.getString(2));
                                totalPaid = totalPaid.add(salary);
                                paid++;
                            }
                        }
                    }
                    try (PreparedStatement log = connection.prepareStatement(
                            "INSERT INTO sourcecore_economy_payroll_log(company,ts,paid,unpaid,employees) VALUES(?,?,?,?,?)")) {
                        log.setString(1, id); log.setLong(2, now);
                        log.setString(3, totalPaid.toPlainString()); log.setString(4, totalUnpaid.toPlainString());
                        log.setInt(5, employees); log.executeUpdate();
                    }
                    if (totalUnpaid.signum() > 0 && ceo != null && !ceo.isBlank()) {
                        plugin.getLogger().warning("Company " + id + " could not fund all scheduled salaries.");
                    }
                }
            }
            return paid;
        });
    }

    public CompletableFuture<BigDecimal> dividend(UUID actor, String id, BigDecimal perShare, boolean admin) {
        String key = companyId(id);
        if (actor == null || perShare == null || perShare.signum() <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("A positive dividend and actor are required."));
        }
        return plugin.database().transaction(connection -> {
            Company company = requireCompany(connection, key);
            requireMember(connection, key, actor, "DIVIDENDS", admin);
            return dividendInTransaction(connection, company, perShare);
        });
    }

    public CompletableFuture<Void> setAutoDividendPercent(UUID actor, String id, BigDecimal percent, boolean admin) {
        String key = companyId(id);
        if (actor == null || percent == null || percent.signum() < 0
                || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Dividend percentage must be between 0 and 100."));
        }
        return plugin.database().transaction(connection -> {
            requireCompany(connection, key);
            requireMember(connection, key, actor, "DIVIDENDS", admin);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE " + COMPANIES + " SET auto_div_pct=? WHERE id=?")) {
                update.setString(1, percent.stripTrailingZeros().toPlainString());
                update.setString(2, key);
                if (update.executeUpdate() != 1) throw new SQLException("Company dividend policy was not updated.");
            }
            return null;
        });
    }

    /** Processes configured automatic dividends as all-or-nothing company transactions. */
    public CompletableFuture<Integer> autoDividends() {
        return plugin.database().transaction(connection -> {
            int processed = 0;
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT * FROM " + COMPANIES + " WHERE active=1 AND CAST(auto_div_pct AS REAL)>0");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    Company company = mapCompany(rows);
                    long shares = 0;
                    try (PreparedStatement total = connection.prepareStatement(
                            "SELECT COALESCE(SUM(shares),0) FROM " + HOLDINGS + " WHERE company=? AND shares>0")) {
                        total.setString(1, company.id());
                        try (ResultSet result = total.executeQuery()) { if (result.next()) shares = result.getLong(1); }
                    }
                    if (shares <= 0) continue;
                    BigDecimal available = balance(connection, EconomyAccounts.company(company.id()), company.currency());
                    BigDecimal pool = available.multiply(company.autoDividendPercent())
                            .divide(BigDecimal.valueOf(100), 8, RoundingMode.DOWN);
                    BigDecimal perShare = pool.divide(BigDecimal.valueOf(shares), 8, RoundingMode.DOWN);
                    if (perShare.signum() <= 0) continue;
                    dividendInTransaction(connection, company, perShare);
                    processed++;
                }
            }
            return processed;
        });
    }

    private BigDecimal dividendInTransaction(Connection connection, Company company,
            BigDecimal rawPerShare) throws SQLException {
        BigDecimal perShare = rawPerShare.setScale(8, RoundingMode.DOWN);
        List<String[]> holders = new ArrayList<>();
        long totalShares = 0;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT owner,shares FROM " + HOLDINGS + " WHERE company=? AND shares>0 ORDER BY owner")) {
            query.setString(1, company.id());
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    holders.add(new String[]{rows.getString(1), Long.toString(rows.getLong(2))});
                    totalShares = Math.addExact(totalShares, rows.getLong(2));
                }
            }
        }
        if (totalShares <= 0) throw new IllegalArgumentException("Company has no shareholders.");
        BigDecimal total = BigDecimal.ZERO;
        List<BigDecimal> payouts = new ArrayList<>(holders.size());
        for (String[] holder : holders) {
            BigDecimal amount = scaleDown(company.currency(), perShare.multiply(new BigDecimal(holder[1])));
            payouts.add(amount);
            total = total.add(amount);
        }
        if (total.signum() <= 0) throw new IllegalArgumentException("Dividend amount is below the currency precision.");
        if (balance(connection, EconomyAccounts.company(company.id()), company.currency()).compareTo(total) < 0)
            throw new IllegalArgumentException("Company has insufficient funds for this dividend.");
        int recipients = 0;
        for (int i = 0; i < holders.size(); i++) {
            String[] holder = holders.get(i);
            BigDecimal amount = payouts.get(i);
            if (amount.signum() <= 0) continue;
            UUID owner = UUID.fromString(holder[0]);
            String operation = "company-dividend:" + company.id() + ":" + owner + ":" + UUID.randomUUID();
            EconomyOperationResult result = ledger.transferInTransaction(connection,
                    EconomyAccounts.company(company.id()), EconomyAccounts.player(owner),
                    company.currency(), amount, operation, "company dividend: " + company.ticker());
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS)
                throw new SQLException("Company dividend became underfunded during settlement.");
            recipients++;
        }
        book(connection, company.id(), "DIVIDEND", total.negate(),
                "dividend per share " + perShare.stripTrailingZeros().toPlainString());
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_dividends(company,ts,per_share,total,holders) VALUES(?,?,?,?,?)")) {
            insert.setString(1, company.id()); insert.setLong(2, System.currentTimeMillis());
            insert.setString(3, perShare.toPlainString()); insert.setString(4, total.toPlainString());
            insert.setInt(5, recipients); insert.executeUpdate();
        }
        return total;
    }

    private static Company requireCompany(Connection connection, String id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT * FROM " + COMPANIES + " WHERE id=? AND active=1")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new IllegalArgumentException("Company does not exist or is inactive.");
                return mapCompany(row);
            }
        }
    }

    private static Member requireMember(Connection connection, String company, UUID actor,
            String flag, boolean admin) throws SQLException {
        Member member = member(connection, company, actor);
        if (member == null) {
            if (admin) return new Member(company, actor, "SourceCore admin", "CEO", BigDecimal.ZERO, "", 0L);
            throw new IllegalArgumentException("You are not a member of this company.");
        }
        if (flag != null && !member.has(flag) && !admin)
            throw new IllegalArgumentException("You do not have the required company permission: " + flag);
        return member;
    }

    private static Member member(Connection connection, String company, UUID uuid) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT company,uuid,name,role,salary,flags,hired FROM " + MEMBERS + " WHERE company=? AND uuid=?")) {
            query.setString(1, company); query.setString(2, uuid.toString());
            try (ResultSet row = query.executeQuery()) { return row.next() ? mapMember(row) : null; }
        }
    }

    private static Company mapCompany(ResultSet row) throws SQLException {
        BigDecimal price = decimalOr(row.getString("price"), BigDecimal.ONE);
        return new Company(row.getString("id"), row.getString("name"), row.getString("ticker"),
                row.getString("industry"), row.getString("description"), row.getString("kind"),
                row.getString("ceo") == null ? "" : row.getString("ceo"), row.getString("currency"),
                row.getInt("total_shares"), price, decimalOr(row.getString("prev_price"), price),
                row.getInt("listed") != 0, row.getInt("ipo_remaining"),
                decimalOr(row.getString("ipo_price"), price),
                decimalOr(row.getString("auto_div_pct"), BigDecimal.ZERO),
                row.getLong("created"), row.getString("icon"), row.getInt("active") != 0);
    }

    private static Member mapMember(ResultSet row) throws SQLException {
        return new Member(row.getString(1), UUID.fromString(row.getString(2)), row.getString(3),
                row.getString(4), decimalOr(row.getString(5), BigDecimal.ZERO),
                row.getString(6) == null ? "" : row.getString(6), row.getLong(7));
    }

    private static BigDecimal decimalOr(String raw, BigDecimal fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return new BigDecimal(raw); }
        catch (NumberFormatException invalid) { return fallback; }
    }

    private static long count(Connection connection, String sql, String... values) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) query.setString(i + 1, values[i]);
            try (ResultSet row = query.executeQuery()) { return row.next() ? row.getLong(1) : 0L; }
        }
    }

    private static BigDecimal balance(Connection connection, String account, String currency) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT balance FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
            query.setString(1, account); query.setString(2, currency);
            try (ResultSet row = query.executeQuery()) { return row.next() ? new BigDecimal(row.getString(1)) : BigDecimal.ZERO; }
        }
    }

    private static void book(Connection connection, String company, String kind,
            BigDecimal amount, String note) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + LEDGER + "(company,ts,kind,amount,note) VALUES(?,?,?,?,?)")) {
            insert.setString(1, company); insert.setLong(2, System.currentTimeMillis());
            insert.setString(3, kind); insert.setString(4, amount.toPlainString());
            insert.setString(5, safeText(note, 200)); insert.executeUpdate();
        }
    }

    private BigDecimal scaleDown(String currencyId, BigDecimal amount) {
        var currency = plugin.api().economy().currency(currencyId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown currency."));
        return amount.setScale(currency.decimals(), RoundingMode.DOWN);
    }

    private BigDecimal normalize(String currencyId, BigDecimal amount) {
        var currency = plugin.api().economy().currency(currencyId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown currency."));
        if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("Invalid amount.");
        try { return amount.setScale(currency.decimals(), RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException("Amount exceeds currency precision.", ex); }
    }

    private static String defaultFlags(String role) {
        return switch (role) {
            case "CEO" -> "HIRE,FIRE,SALARY,PRODUCTS,FINANCE,DIVIDENDS,ACCOUNTING,SELL";
            case "DIRECTOR" -> "HIRE,FIRE,SALARY,PRODUCTS,ACCOUNTING,SELL";
            default -> "SELL";
        };
    }

    private static String companyId(String raw) {
        if (raw == null || !raw.trim().toLowerCase(Locale.ROOT).matches("[a-z0-9][a-z0-9_-]{1,23}"))
            throw new IllegalArgumentException("Invalid company identifier.");
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String safeText(String raw, int max) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.length() > max || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Text exceeds the allowed length.");
        return value;
    }

    private static BigDecimal decimal(String raw, String fallback) {
        try {
            BigDecimal value = new BigDecimal(raw == null ? fallback : raw);
            if (value.signum() < 0) return new BigDecimal(fallback);
            return value;
        } catch (NumberFormatException ex) {
            return new BigDecimal(fallback);
        }
    }

    private static final class InsufficientFundsException extends IllegalArgumentException {
        private InsufficientFundsException() { super("Insufficient funds to create the company."); }
    }
}
