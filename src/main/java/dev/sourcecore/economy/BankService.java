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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Transaction-safe personal/shared bank accounts backed by the common SourceCore ledger. */
public final class BankService {
    private final SourceCorePlugin plugin;
    private final EconomyCurrencyRegistry currencies;
    private final EconomyLedger ledger;

    public BankService(SourceCorePlugin plugin, EconomyCurrencyRegistry currencies, EconomyLedger ledger) {
        this.plugin = plugin;
        this.currencies = currencies;
        this.ledger = ledger;
    }

    public record Account(String id, String name, String type, String owner, String currency,
                          long createdAt, boolean interestEnabled, BigDecimal balance, String role) {
        public boolean canWithdraw() {
            return "OWNER".equals(role) || "ADMIN".equals(role);
        }
    }

    public record Member(String uuid, String name, String role) {
    }

    public record StatementLine(long id, long timestamp, String type, boolean incoming,
                                BigDecimal amount, BigDecimal fee, BigDecimal tax, String note) {
    }

    public static final class BankException extends RuntimeException {
        private final String key;

        public BankException(String key) {
            super(key);
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    public CompletableFuture<List<Account>> mine(UUID playerId) {
        return plugin.database().supply(connection -> {
            List<Account> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.id,a.name,a.type,a.owner,a.currency,a.created,a.interest_enabled,m.role "
                            + "FROM sourcecore_economy_bank_accounts a "
                            + "JOIN sourcecore_economy_bank_members m ON m.account=a.id "
                            + "WHERE m.uuid=? ORDER BY a.created")) {
                statement.setString(1, playerId.toString());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(map(rows));
                }
            }
            // The bank balance join is keyed by each account ID; resolve it without materializing balances on the main thread.
            for (int i = 0; i < result.size(); i++) {
                Account account = result.get(i);
                result.set(i, withBalance(connection, account));
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<List<Account>> all() {
        return plugin.database().supply(connection -> {
            List<Account> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id,name,type,owner,currency,created,interest_enabled,'ADMIN' AS role "
                            + "FROM sourcecore_economy_bank_accounts ORDER BY created")) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(withBalance(connection, map(rows)));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Account> get(String id, UUID viewer, boolean admin) {
        return plugin.database().supply(connection -> load(connection, id, viewer, admin));
    }

    private Account load(Connection connection, String id, UUID viewer, boolean admin) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT a.id,a.name,a.type,a.owner,a.currency,a.created,a.interest_enabled,"
                        + "COALESCE(m.role,'') AS role "
                        + "FROM sourcecore_economy_bank_accounts a "
                        + "LEFT JOIN sourcecore_economy_bank_members m ON m.account=a.id AND m.uuid=? "
                        + "WHERE a.id=?")) {
            statement.setString(1, viewer.toString());
            statement.setString(2, id.toUpperCase(Locale.ROOT));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new BankException("bank.not-found");
                Account account = map(rows);
                if (account.role().isEmpty() && !admin) throw new BankException("errors.no-permission");
                if (account.role().isEmpty()) account = new Account(account.id(), account.name(), account.type(),
                        account.owner(), account.currency(), account.createdAt(), account.interestEnabled(),
                        account.balance(), "ADMIN");
                return withBalance(connection, account);
            }
        }
    }

    private Account withBalance(Connection connection, Account account) throws SQLException {
        BigDecimal balance = readBalance(connection, EconomyAccounts.bank(account.id()), account.currency());
        return new Account(account.id(), account.name(), account.type(), account.owner(), account.currency(),
                account.createdAt(), account.interestEnabled(), balance, account.role());
    }

    private static Account map(ResultSet rows) throws SQLException {
        return new Account(rows.getString("id"), rows.getString("name"), rows.getString("type"),
                rows.getString("owner"), rows.getString("currency"), rows.getLong("created"),
                rows.getInt("interest_enabled") == 1, BigDecimal.ZERO, rows.getString("role"));
    }

    public CompletableFuture<String> create(UUID owner, String ownerName, String name, String type, String currencyId) {
        if (owner == null || ownerName == null || name == null || name.isBlank() || name.length() > 32
                || (!"PERSONAL".equals(type) && !"SHARED".equals(type))) {
            return CompletableFuture.failedFuture(new BankException("bank.invalid"));
        }
        String currency = currencies.require(currencyId).id();
        int maxAccounts = Math.max(0, Math.min(1000, plugin.configs().get("economy.yml").getInt("bank.max-accounts", 5)));
        BigDecimal fee = configDecimal("bank.creation-fee", BigDecimal.ZERO).max(BigDecimal.ZERO);
        if (maxAccounts == 0) return CompletableFuture.failedFuture(new BankException("bank.limit"));
        return plugin.database().transaction(connection -> {
            if (count(connection, "SELECT COUNT(*) FROM sourcecore_economy_bank_accounts WHERE owner=?", owner.toString()) >= maxAccounts) {
                throw new BankException("bank.limit");
            }
            if (fee.signum() > 0) {
                EconomyOperationResult result = ledger.transferWithin(connection, EconomyAccounts.player(owner),
                        EconomyAccounts.treasury(), currency, fee, operation("bank-create"), "bank-creation-fee", "BANK_FEE");
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new BankException("errors.insufficient-funds");
            }
            long maximum;
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT MAX(CAST(SUBSTR(id,2) AS INTEGER)) FROM sourcecore_economy_bank_accounts")) {
                maximum = rows.next() ? rows.getLong(1) : 1000;
            }
            String id = "B" + (Math.max(1000, maximum) + 1);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_bank_accounts(id,name,type,owner,currency,created) VALUES(?,?,?,?,?,?)")) {
                insert.setString(1, id);
                insert.setString(2, name.trim());
                insert.setString(3, type);
                insert.setString(4, owner.toString());
                insert.setString(5, currency);
                insert.setLong(6, System.currentTimeMillis());
                insert.executeUpdate();
            }
            try (PreparedStatement member = connection.prepareStatement(
                    "INSERT INTO sourcecore_economy_bank_members(account,uuid,name,role) VALUES(?,?,?,'OWNER')")) {
                member.setString(1, id);
                member.setString(2, owner.toString());
                member.setString(3, ownerName);
                member.executeUpdate();
            }
            audit(connection, ownerName, "bank.create", id, "type=" + type + ";currency=" + currency);
            return id;
        });
    }

    public CompletableFuture<Void> deposit(UUID actor, String id, BigDecimal amount) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, false);
            EconomyOperationResult result = ledger.transferWithin(connection, EconomyAccounts.player(actor),
                    EconomyAccounts.bank(account.id()), account.currency(), amount, operation("bank-deposit"),
                    "bank-deposit:" + account.id(), "BANK_DEPOSIT");
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new BankException("errors.insufficient-funds");
            audit(connection, actor.toString(), "bank.deposit", account.id(), amount.toPlainString());
            return null;
        });
    }

    public CompletableFuture<Void> withdraw(UUID actor, String id, BigDecimal amount) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, false);
            if (!account.canWithdraw()) throw new BankException("bank.no-withdraw");
            EconomyOperationResult result = ledger.transferWithin(connection, EconomyAccounts.bank(account.id()),
                    EconomyAccounts.player(actor), account.currency(), amount, operation("bank-withdraw"),
                    "bank-withdraw:" + account.id(), "BANK_WITHDRAW");
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new BankException("errors.insufficient-funds");
            audit(connection, actor.toString(), "bank.withdraw", account.id(), amount.toPlainString());
            return null;
        });
    }

    /** Target can be another bank ID (B1234) or a known player name, including offline players. */
    public CompletableFuture<String> transfer(UUID actor, String id, String target, BigDecimal amount) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, false);
            if (!account.canWithdraw()) throw new BankException("bank.no-withdraw");
            String targetAccount;
            String targetName;
            if (target != null && target.matches("(?i)B\\d+")) {
                Account other = loadBankWithoutMember(connection, target.toUpperCase(Locale.ROOT));
                if (!other.currency().equals(account.currency())) throw new BankException("bank.currency-mismatch");
                if (other.id().equals(account.id())) throw new BankException("economy.pay-self");
                targetAccount = EconomyAccounts.bank(other.id());
                targetName = other.name();
            } else {
                PlayerRef player = resolvePlayer(connection, target);
                targetAccount = EconomyAccounts.player(player.uuid());
                targetName = player.name();
            }
            EconomyOperationResult result = ledger.transferWithin(connection, EconomyAccounts.bank(account.id()),
                    targetAccount, account.currency(), amount, operation("bank-transfer"),
                    "bank-transfer:" + account.id() + "->" + targetName, "BANK_TRANSFER");
            if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new BankException("errors.insufficient-funds");
            audit(connection, actor.toString(), "bank.transfer", account.id(), targetName + ":" + amount.toPlainString());
            return targetName;
        });
    }

    public CompletableFuture<List<Member>> members(String id, UUID viewer, boolean admin) {
        return plugin.database().supply(connection -> {
            load(connection, id, viewer, admin);
            List<Member> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT uuid,name,role FROM sourcecore_economy_bank_members WHERE account=? ORDER BY role,name")) {
                statement.setString(1, id.toUpperCase(Locale.ROOT));
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(new Member(rows.getString(1), rows.getString(2), rows.getString(3)));
                }
            }
            return List.copyOf(result);
        });
    }

    public CompletableFuture<Void> addMember(UUID actor, String id, String name) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, false);
            if (!"OWNER".equals(account.role())) throw new BankException("errors.no-permission");
            if (!"SHARED".equals(account.type())) throw new BankException("bank.not-shared");
            int maxMembers = Math.max(1, Math.min(100, plugin.configs().get("economy.yml").getInt("bank.max-members", 20)));
            PlayerRef player = resolvePlayer(connection, name);
            long count = count(connection, "SELECT COUNT(*) FROM sourcecore_economy_bank_members WHERE account=?", account.id());
            long exists = count(connection, "SELECT COUNT(*) FROM sourcecore_economy_bank_members WHERE account=? AND uuid=?",
                    account.id(), player.uuid().toString());
            if (count >= maxMembers && exists == 0) throw new BankException("bank.limit");
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_economy_bank_members(account,uuid,name,role) VALUES(?,?,?,'MEMBER')")) {
                insert.setString(1, account.id());
                insert.setString(2, player.uuid().toString());
                insert.setString(3, player.name());
                insert.executeUpdate();
            }
            audit(connection, actor.toString(), "bank.member.add", account.id(), player.uuid().toString());
            return null;
        });
    }

    public CompletableFuture<Void> setRole(UUID actor, String id, UUID memberId, String role) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, false);
            if (!"OWNER".equals(account.role())) throw new BankException("errors.no-permission");
            if (account.owner().equals(memberId.toString())) throw new BankException("bank.owner-fixed");
            if (role == null) {
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM sourcecore_economy_bank_members WHERE account=? AND uuid=?")) {
                    delete.setString(1, account.id());
                    delete.setString(2, memberId.toString());
                    delete.executeUpdate();
                }
            } else {
                if (!"ADMIN".equals(role) && !"MEMBER".equals(role)) throw new BankException("bank.invalid");
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sourcecore_economy_bank_members SET role=? WHERE account=? AND uuid=?")) {
                    update.setString(1, role);
                    update.setString(2, account.id());
                    update.setString(3, memberId.toString());
                    if (update.executeUpdate() == 0) throw new BankException("errors.player-not-found");
                }
            }
            audit(connection, actor.toString(), "bank.member.role", account.id(), memberId + ":" + role);
            return null;
        });
    }

    public CompletableFuture<Void> close(UUID actor, String id, boolean admin) {
        return plugin.database().transaction(connection -> {
            Account account = load(connection, id, actor, admin);
            if (!"OWNER".equals(account.role()) && !admin) throw new BankException("errors.no-permission");
            if (account.balance().signum() > 0) {
                EconomyOperationResult result = ledger.transferWithin(connection, EconomyAccounts.bank(account.id()),
                        EconomyAccounts.player(UUID.fromString(account.owner())), account.currency(), account.balance(),
                        operation("bank-close"), "bank-close:" + account.id(), "BANK_CLOSE");
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) throw new BankException("errors.internal");
            }
            try (PreparedStatement members = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_bank_members WHERE account=?");
                 PreparedStatement balance = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?");
                 PreparedStatement bank = connection.prepareStatement(
                    "DELETE FROM sourcecore_economy_bank_accounts WHERE id=?")) {
                members.setString(1, account.id());
                members.executeUpdate();
                balance.setString(1, EconomyAccounts.bank(account.id()));
                balance.setString(2, account.currency());
                balance.executeUpdate();
                bank.setString(1, account.id());
                bank.executeUpdate();
            }
            audit(connection, actor.toString(), "bank.close", account.id(), account.name());
            return null;
        });
    }

    public CompletableFuture<Void> toggleInterest(String actor, String id) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_economy_bank_accounts SET interest_enabled=1-interest_enabled WHERE id=?")) {
                update.setString(1, id.toUpperCase(Locale.ROOT));
                if (update.executeUpdate() == 0) throw new BankException("bank.not-found");
            }
            audit(connection, actor, "bank.interest.toggle", id, "");
            return null;
        });
    }

    public CompletableFuture<List<StatementLine>> statement(String id, UUID viewer, boolean admin) {
        return plugin.database().supply(connection -> {
            Account account = load(connection, id, viewer, admin);
            List<StatementLine> result = new ArrayList<>();
            String bankAccount = EconomyAccounts.bank(account.id());
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id,created_at,operation_type,from_account,to_account,amount,fee,tax,reason "
                            + "FROM sourcecore_economy_transactions "
                            + "WHERE from_account=? OR to_account=? ORDER BY id DESC LIMIT 200")) {
                statement.setString(1, bankAccount);
                statement.setString(2, bankAccount);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new StatementLine(rows.getLong(1), rows.getLong(2), rows.getString(3),
                                bankAccount.equals(rows.getString(5)), new BigDecimal(rows.getString(6)),
                                new BigDecimal(rows.getString(7)), new BigDecimal(rows.getString(8)), rows.getString(9)));
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    /** Idempotent interest payment; retries within the same interval cannot double-credit an account. */
    public CompletableFuture<Integer> payInterest() {
        int interval = Math.max(1, plugin.configs().get("economy.yml").getInt("bank.interest.interval-minutes", 60));
        long period = System.currentTimeMillis() / (interval * 60_000L);
        BigDecimal personalRate = boundedRate("bank.interest.personal-percent", "0.5");
        BigDecimal sharedRate = boundedRate("bank.interest.shared-percent", "0.25");
        BigDecimal maxBalance = configDecimal("bank.interest.max-balance", new BigDecimal("1000000"));
        boolean treasurySource = "TREASURY".equalsIgnoreCase(
                plugin.configs().get("economy.yml").getString("bank.interest.source", "SYSTEM"));
        return plugin.database().transaction(connection -> {
            List<BankInterestTarget> targets = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT id,name,type,currency FROM sourcecore_economy_bank_accounts WHERE interest_enabled=1");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    targets.add(new BankInterestTarget(rows.getString(1), rows.getString(2),
                            rows.getString(3), rows.getString(4)));
                }
            }
            int paid = 0;
            for (BankInterestTarget target : targets) {
                BigDecimal balance = readBalance(connection, EconomyAccounts.bank(target.id()), target.currency());
                if (balance.signum() <= 0) continue;
                BigDecimal base = maxBalance == null ? balance : balance.min(maxBalance);
                BigDecimal rate = "SHARED".equals(target.type()) ? sharedRate : personalRate;
                BigDecimal interest = base.multiply(rate).divide(BigDecimal.valueOf(100),
                        currencies.require(target.currency()).decimals(), RoundingMode.HALF_UP);
                if (interest.signum() <= 0) continue;
                String source = treasurySource ? EconomyAccounts.treasury() : "system:mint-burn";
                String operationId = "bank-interest:" + target.id() + ":" + period;
                EconomyOperationResult result = ledger.transferWithin(connection, source,
                        EconomyAccounts.bank(target.id()), target.currency(), interest, operationId,
                        "scheduled-bank-interest:" + target.name(), "BANK_INTEREST");
                if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) continue;
                paid++;
            }
            return paid;
        });
    }

    private Account loadBankWithoutMember(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id,name,type,owner,currency,created,interest_enabled,'ADMIN' AS role "
                        + "FROM sourcecore_economy_bank_accounts WHERE id=?")) {
            statement.setString(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new BankException("bank.not-found");
                return withBalance(connection, map(rows));
            }
        }
    }

    private static BigDecimal readBalance(Connection connection, String account, String currency) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT balance FROM sourcecore_economy_accounts WHERE account_id=? AND currency_id=?")) {
            statement.setString(1, account);
            statement.setString(2, currency);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new BigDecimal(result.getString(1)) : BigDecimal.ZERO;
            }
        }
    }

    private static long count(Connection connection, String sql, String... args) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) statement.setString(i + 1, args[i]);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getLong(1) : 0;
            }
        }
    }

    private static PlayerRef resolvePlayer(Connection connection, String rawName) throws SQLException {
        if (rawName == null || rawName.isBlank() || rawName.length() > 16) throw new BankException("errors.player-not-found");
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT uuid,name FROM player_data WHERE name_lower=? OR name=? COLLATE NOCASE ORDER BY last_seen DESC LIMIT 1")) {
            String name = rawName.trim();
            statement.setString(1, name.toLowerCase(Locale.ROOT));
            statement.setString(2, name);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new BankException("errors.player-not-found");
                return new PlayerRef(UUID.fromString(rows.getString(1)), rows.getString(2));
            }
        }
    }

    private static void audit(Connection connection, String actor, String action, String target, String detail)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sourcecore_economy_audit(created_at,actor,action,target,detail) VALUES(?,?,?,?,?)")) {
            statement.setLong(1, System.currentTimeMillis());
            statement.setString(2, actor == null ? "system" : actor);
            statement.setString(3, action);
            statement.setString(4, target);
            statement.setString(5, detail == null ? "" : detail);
            statement.executeUpdate();
        }
    }

    private BigDecimal configDecimal(String path, BigDecimal fallback) {
        String raw = plugin.configs().get("economy.yml").getString(path);
        if (raw == null) return fallback;
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private BigDecimal boundedRate(String path, String fallback) {
        BigDecimal value = configDecimal(path, new BigDecimal(fallback));
        return value.max(BigDecimal.ZERO).min(BigDecimal.valueOf(100));
    }

    private static String operation(String prefix) {
        return prefix + ":" + UUID.randomUUID();
    }

    private record BankInterestTarget(String id, String name, String type, String currency) {
    }

    private record PlayerRef(UUID uuid, String name) {
    }
}
