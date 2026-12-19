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
        return new Company(row.getString("id"), row.getString("name"), row.getString("ticker"),
                row.getString("industry"), row.getString("description"), row.getString("kind"),
                row.getString("ceo"), row.getString("currency"), row.getInt("total_shares"),
                new BigDecimal(row.getString("price")), new BigDecimal(row.getString("prev_price")),
                row.getInt("listed") != 0, row.getInt("ipo_remaining"),
                new BigDecimal(row.getString("ipo_price") == null ? "0" : row.getString("ipo_price")),
                new BigDecimal(row.getString("auto_div_pct") == null ? "0" : row.getString("auto_div_pct")),
                row.getLong("created"), row.getString("icon"), row.getInt("active") != 0);
    }

    private static Member mapMember(ResultSet row) throws SQLException {
        return new Member(row.getString(1), UUID.fromString(row.getString(2)), row.getString(3),
                row.getString(4), new BigDecimal(row.getString(5)), row.getString(6), row.getLong(7));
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
