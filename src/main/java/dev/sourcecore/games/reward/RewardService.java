package dev.sourcecore.games.reward;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.CompletableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Recompensas configuradas en games/<juego>.yml -> rewards.
 * Dinero (Vault, opcional), puntos, objetos y comandos. Si el jugador está desconectado,
 * sus objetos pasan por el buzón durable de SourceCore y los comandos se registran en SQLite; el YAML queda como recuperación de recompensas antiguas o si el buzón se desactiva.
 */
public final class RewardService {

    private static final long MAX_PENDING_REWARDS_BYTES = 32L * 1024L * 1024L;

    public record Reward(double money, int points, CompletableFuture<Boolean> moneyPayment) {}

    private final SourceGamesRuntime plugin;
    private final File pendingFile;
    private final YamlConfiguration pending;
    private volatile boolean pendingHealthy = true;
    private volatile CompletableFuture<Void> legacyMigration = CompletableFuture.completedFuture(null);
    private boolean economyWarningLogged;

    public RewardService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.pendingFile = new File(plugin.getDataFolder(), "data/pending-rewards.yml");
        this.pending = new YamlConfiguration();
        Path source = pendingFile.toPath();
        if (Files.exists(source, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(source)) {
            try {
                if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(source) <= 0 || Files.size(source) > MAX_PENDING_REWARDS_BYTES) {
                    throw new IOException("pending-rewards.yml no es un archivo regular o supera 32 MiB");
                }
                pending.load(pendingFile);
                legacyMigration = migrateLegacyPending();
            } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
                pendingHealthy = false;
                legacyMigration = CompletableFuture.failedFuture(failure);
                plugin.blockRecovery("data/pending-rewards.yml no se pudo migrar; el archivo se conserva: "
                        + failure.getMessage());
            }
        }
    }

    public boolean isHealthy() {
        return pendingHealthy && legacyMigration.isDone() && !legacyMigration.isCompletedExceptionally();
    }

    public CompletableFuture<Void> migrationReady() {
        return legacyMigration;
    }

    /**
     * One-time, idempotent import of legacy YAML item/command rewards into the shared mailbox and SQLite journal.
     * The original YAML is archived only after every durable enqueue succeeds.
     */
    private CompletableFuture<Void> migrateLegacyPending() {
        Set<String> owners = pending.getKeys(false);
        if (owners.size() > 10_000) {
            IllegalStateException oversized = new IllegalStateException("too many legacy pending reward owners");
            pendingHealthy = false;
            plugin.blockRecovery(oversized.getMessage() + "; original YAML preserved");
            return CompletableFuture.failedFuture(oversized);
        }
        if (owners.isEmpty()) return archiveLegacyPending();
        var delivery = plugin.core().api().itemDelivery();
        if (delivery == null || !delivery.isAvailable()) {
            IllegalStateException unavailable = new IllegalStateException("SourceCore mailbox service is unavailable");
            pendingHealthy = false;
            plugin.blockRecovery("pending game rewards cannot be migrated because the durable mailbox is unavailable");
            return CompletableFuture.failedFuture(unavailable);
        }

        List<CompletableFuture<Void>> operations = new ArrayList<>();
        for (String ownerKey : owners) {
            UUID owner;
            try {
                owner = UUID.fromString(ownerKey);
            } catch (IllegalArgumentException invalidOwner) {
                pendingHealthy = false;
                plugin.blockRecovery("pending-rewards.yml contains an invalid player UUID: " + ownerKey);
                return CompletableFuture.failedFuture(invalidOwner);
            }

            List<Map<?, ?>> items = pending.getMapList(ownerKey + ".items");
            if (items.size() > 1000) {
                IllegalStateException oversized = new IllegalStateException(
                        "too many pending items for legacy player " + owner);
                pendingHealthy = false;
                plugin.blockRecovery(oversized.getMessage() + "; original YAML preserved");
                return CompletableFuture.failedFuture(oversized);
            }
            for (int index = 0; index < items.size(); index++) {
                ItemStack stack = toStack(items.get(index));
                if (stack == null) {
                    IllegalStateException invalidItem = new IllegalStateException(
                            "Invalid legacy pending item for " + owner + " at index " + index);
                    pendingHealthy = false;
                    plugin.blockRecovery(invalidItem.getMessage() + "; original YAML preserved");
                    return CompletableFuture.failedFuture(invalidItem);
                }
                int amount = stack.getAmount();
                ItemStack template = stack.clone();
                template.setAmount(1);
                String operationId = "games:legacy-pending:" + owner + ":item:" + index;
                operations.add(delivery.enqueue(owner, template, amount,
                        "SourceGames:legacy-recovery", operationId));
            }

            List<Map<?, ?>> commands = pending.getMapList(ownerKey + ".commands");
            if (!commands.isEmpty()) {
                String playerName = Bukkit.getOfflinePlayer(owner).getName();
                if (playerName == null || playerName.isBlank()) playerName = owner.toString();
                operations.add(queueCommands("legacy-pending:" + owner, "legacy-recovery",
                        owner, playerName, commands, true));
            }
        }

        CompletableFuture<Void> imported = CompletableFuture.allOf(operations.toArray(CompletableFuture[]::new));
        CompletableFuture<Void> result = new CompletableFuture<>();
        imported.whenComplete((ignored, failure) -> plugin.core().runSync(() -> {
            if (failure != null) {
                Throwable cause = unwrap(failure);
                pendingHealthy = false;
                plugin.blockRecovery("legacy game rewards could not be fully journaled; original YAML preserved: "
                        + cause.getMessage());
                result.completeExceptionally(cause);
                return;
            }
            try {
                for (String ownerKey : new ArrayList<>(pending.getKeys(false))) pending.set(ownerKey, null);
                archiveLegacyPendingFile();
                result.complete(null);
                plugin.getLogger().info("Imported legacy SourceGames pending rewards into the shared mailbox/SQLite journal.");
            } catch (IOException | RuntimeException archiveFailure) {
                pendingHealthy = false;
                plugin.blockRecovery("legacy game rewards were enqueued but the source YAML could not be archived; "
                        + "idempotent recovery will retry: " + archiveFailure.getMessage());
                result.completeExceptionally(archiveFailure);
            }
        }));
        return result;
    }

    private CompletableFuture<Void> archiveLegacyPending() {
        CompletableFuture<Void> result = new CompletableFuture<>();
        plugin.core().runSync(() -> {
            try {
                archiveLegacyPendingFile();
                result.complete(null);
            } catch (IOException failure) {
                pendingHealthy = false;
                plugin.blockRecovery("empty legacy reward file could not be archived: " + failure.getMessage());
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private void archiveLegacyPendingFile() throws IOException {
        Path source = pendingFile.toPath();
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(source) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("legacy pending reward path is not a regular file");
        }
        Path archive = source.resolveSibling(source.getFileName() + ".migrated");
        if (Files.exists(archive, LinkOption.NOFOLLOW_LINKS)) {
            archive = source.resolveSibling(source.getFileName() + ".migrated-" + System.currentTimeMillis());
        }
        try {
            Files.move(source, archive, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, archive);
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current;
    }

    /**
     * Entrega la recompensa de un juego. position: 1-3 para puesto, 0 para participación.
     * Un puesto sin configurar usa la participación.
     */
    public Reward grant(String matchId, String gameId, UUID id, String name, int position) {
        YamlConfiguration game = plugin.games().config(gameId);
        ConfigurationSection rewards = game == null ? null : game.getConfigurationSection("rewards");
        if (rewards == null) return new Reward(0, 0, CompletableFuture.completedFuture(false));

        double mult = plugin.getConfig().getDouble("rewards.multiplier", 1.0);
        ConfigurationSection block = position > 0 ? rewards.getConfigurationSection("positions." + position) : null;
        if (block == null) block = rewards.getConfigurationSection("participation");
        if (block == null) return new Reward(0, 0, CompletableFuture.completedFuture(false));

        double configuredMoney = block.getDouble("money", 0);
        double money = Double.isFinite(mult) && mult >= 0 && Double.isFinite(configuredMoney)
                && configuredMoney >= 0 ? configuredMoney * mult : 0;
        if (!Double.isFinite(money)) money = 0;
        long scaledPoints = Math.round(block.getInt("points", 0)
                * (Double.isFinite(mult) && mult >= 0 ? mult : 0));
        int points = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, scaledPoints));
        CompletableFuture<Boolean> payment = money > 0 ? pay(matchId, gameId, id, money) : CompletableFuture.completedFuture(false);
        deliver(matchId, gameId, id, name, block.getMapList("items"), block.getMapList("commands"));

        ConfigurationSection bonus = rewards.getConfigurationSection("random-bonus");
        if (bonus != null && bonus.getBoolean("enabled", false)) {
            double chance = bonus.getDouble("chance", 0.1);
            if (Double.isFinite(chance) && chance > 0 && chance <= 1 && Math.random() < chance) {
                deliver(matchId + ":bonus", gameId, id, name, List.of(), bonus.getMapList("commands"));
            }
        }
        return new Reward(money, points, payment);
    }


    /**
     * Item rewards go through SourceCore's durable shared mailbox with one idempotency key
     * per match/player/item. Legacy pending YAML remains only for command actions and as a
     * fallback while the independent Mailbox module is disabled.
     */
    private void deliver(String matchId, String gameId, UUID id, String name,
                         List<Map<?, ?>> items, List<Map<?, ?>> commands) {
        Player player = Bukkit.getPlayer(id);
        var delivery = plugin.core().api().itemDelivery();
        boolean queuedItems = false;
        if (delivery != null && delivery.isAvailable() && !items.isEmpty()) {
            queuedItems = true;
            for (int index = 0; index < items.size(); index++) {
                ItemStack stack = toStack(items.get(index));
                if (stack == null) continue;
                int amount = stack.getAmount();
                ItemStack template = stack.clone();
                template.setAmount(1);
                String operationId = "games:" + matchId + ":" + id + ":item:" + index;
                delivery.enqueue(id, template, amount, "SourceGames:" + gameId, operationId)
                        .whenComplete((ignored, failure) -> {
                            if (failure != null) plugin.getLogger().log(Level.SEVERE,
                                    "SourceGames item reward remains in the shared mailbox for " + id
                                            + " (operation " + operationId + ").", failure);
                        });
            }
        }
        if (!items.isEmpty() && !queuedItems) {
            if (player == null) storePending(id, items, List.of());
            else giveItems(player, items);
        }
        queueCommands(matchId, gameId, id, name, commands);
    }

    private CompletableFuture<Void> queueCommands(String matchId, String gameId, UUID owner, String playerName,
                               List<Map<?, ?>> commands) {
        return queueCommands(matchId, gameId, owner, playerName, commands, false);
    }

    private CompletableFuture<Void> queueCommands(String matchId, String gameId, UUID owner, String playerName,
                               List<Map<?, ?>> commands, boolean strict) {
        if (commands == null || commands.isEmpty()) return CompletableFuture.completedFuture(null);
        if (strict && commands.size() > 100) return CompletableFuture.failedFuture(
                new IllegalArgumentException("Too many legacy SourceGames reward commands for " + owner));
        long now = System.currentTimeMillis();
        List<PendingCommand> accepted = new ArrayList<>();
        for (int index = 0; index < commands.size() && index < 100; index++) {
            Map<?, ?> entry = commands.get(index);
            if (entry == null) {
                if (strict) return CompletableFuture.failedFuture(new IllegalArgumentException(
                        "Null legacy SourceGames reward command for " + owner));
                continue;
            }
            Object raw = entry.get("run");
            if (raw == null) {
                if (strict) return CompletableFuture.failedFuture(new IllegalArgumentException(
                        "Missing legacy SourceGames reward command text for " + owner));
                continue;
            }
            String command = String.valueOf(raw).trim();
            if (command.startsWith("/")) command = command.substring(1);
            if (command.isBlank() || command.length() > 256
                    || command.chars().anyMatch(Character::isISOControl)
                    || command.indexOf(';') >= 0) {
                String reason = "Invalid SourceGames reward command for " + owner + ".";
                if (strict) return CompletableFuture.failedFuture(new IllegalArgumentException(reason));
                plugin.getLogger().warning("Skipped " + reason);
                continue;
            }
            String mode = entry.get("as") == null ? "player"
                    : String.valueOf(entry.get("as")).toLowerCase(Locale.ROOT);
            if (!"player".equals(mode) && !"console".equals(mode)) {
                String reason = "Unsupported SourceGames reward execution mode: " + mode;
                if (strict) return CompletableFuture.failedFuture(new IllegalArgumentException(reason));
                plugin.getLogger().warning("Skipped " + reason);
                continue;
            }
            String operationId = "games:" + matchId + ":" + owner + ":command:" + index;
            accepted.add(new PendingCommand(operationId, owner, playerName, gameId, command, mode, now));
        }
        if (accepted.isEmpty()) return CompletableFuture.completedFuture(null);
        return plugin.core().database().transaction(connection -> {
            for (PendingCommand command : accepted) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_games_pending_commands"
                                + "(operation_id,owner_uuid,player_name,game_id,command,execution_mode,state,created_at,updated_at) "
                                + "VALUES(?,?,?,?,?,?,'PENDING',?,?)")) {
                    insert.setString(1, command.operationId());
                    insert.setString(2, command.owner().toString());
                    insert.setString(3, command.playerName());
                    insert.setString(4, command.gameId());
                    insert.setString(5, command.command());
                    insert.setString(6, command.executionMode());
                    insert.setLong(7, command.createdAt());
                    insert.setLong(8, command.createdAt());
                    insert.executeUpdate();
                }
                try (PreparedStatement prior = connection.prepareStatement(
                        "SELECT owner_uuid,player_name,game_id,command,execution_mode "
                                + "FROM sourcecore_games_pending_commands WHERE operation_id=?")) {
                    prior.setString(1, command.operationId());
                    try (ResultSet row = prior.executeQuery()) {
                        if (!row.next()
                                || !command.owner().toString().equals(row.getString(1))
                                || !command.playerName().equals(row.getString(2))
                                || !command.gameId().equals(row.getString(3))
                                || !command.command().equals(row.getString(4))
                                || !command.executionMode().equals(row.getString(5))) {
                            throw new SQLException("SourceGames reward command ID was reused with different content.");
                        }
                    }
                }
            }
            return null;
        }).whenComplete((ignored, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "SourceGames reward commands could not be journaled for " + owner + ".", failure);
                return;
            }
            plugin.core().runSync(() -> {
                Player online = Bukkit.getPlayer(owner);
                if (online != null) deliverPendingCommands(online);
            });
        });
    }

    private record PendingCommand(String operationId, UUID owner, String playerName,
                                  String gameId, String command, String executionMode, long createdAt) { }

    /** Claims each command before dispatch. A crash after CLAIMED is never replayed automatically. */
    private void deliverPendingCommands(Player player) {
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()) return;
        UUID owner = player.getUniqueId();
        plugin.core().database().supply(connection -> {
            List<PendingCommand> rows = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT operation_id,owner_uuid,player_name,game_id,command,execution_mode,created_at "
                            + "FROM sourcecore_games_pending_commands WHERE owner_uuid=? AND state='PENDING' "
                            + "ORDER BY created_at,operation_id LIMIT 100")) {
                query.setString(1, owner.toString());
                try (ResultSet result = query.executeQuery()) {
                    while (result.next()) rows.add(new PendingCommand(
                            result.getString(1), UUID.fromString(result.getString(2)), result.getString(3),
                            result.getString(4), result.getString(5), result.getString(6), result.getLong(7)));
                }
            }
            return rows;
        }).whenComplete((rows, failure) -> plugin.core().runSync(() -> {
            if (failure != null || rows == null || !player.isOnline()) {
                if (failure != null) plugin.getLogger().log(Level.SEVERE,
                        "Could not read pending SourceGames reward commands for " + owner + ".", failure);
                return;
            }
            executePendingCommands(player, rows, 0);
        }));
    }

    private void executePendingCommands(Player player, List<PendingCommand> rows, int index) {
        if (!player.isOnline() || index >= rows.size()) return;
        PendingCommand command = rows.get(index);
        if (!"console".equals(command.executionMode()) && !"player".equals(command.executionMode())) {
            updatePendingCommand(command.operationId(), "FAILED", "unsupported execution mode")
                    .whenComplete((ignored, failure) -> plugin.core().runSync(
                            () -> executePendingCommands(player, rows, index + 1)));
            return;
        }
        plugin.core().database().transaction(connection -> {
            try (PreparedStatement claim = connection.prepareStatement(
                    "UPDATE sourcecore_games_pending_commands SET state='CLAIMED',updated_at=? "
                            + "WHERE operation_id=? AND state='PENDING'")) {
                claim.setLong(1, System.currentTimeMillis());
                claim.setString(2, command.operationId());
                return claim.executeUpdate() == 1;
            }
        }).whenComplete((claimed, failure) -> plugin.core().runSync(() -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not claim SourceGames reward command "
                        + command.operationId() + ".", failure);
                return;
            }
            if (!Boolean.TRUE.equals(claimed)) {
                executePendingCommands(player, rows, index + 1);
                return;
            }
            String expanded = command.command().replace("{player}", command.playerName())
                    .replace("{game}", command.gameId());
            boolean success = false;
            try {
                if ("console".equals(command.executionMode())) {
                    success = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), expanded);
                } else if (player.isOnline()) {
                    success = player.performCommand(expanded);
                }
            } catch (RuntimeException commandFailure) {
                plugin.getLogger().log(Level.WARNING,
                        "SourceGames reward command failed after it was claimed: " + command.operationId(),
                        commandFailure);
            }
            updatePendingCommand(command.operationId(), success ? "COMPLETED" : "FAILED",
                    success ? null : "command dispatch did not complete")
                    .whenComplete((ignored, updateFailure) -> plugin.core().runSync(() -> {
                        if (updateFailure != null) plugin.getLogger().log(Level.SEVERE,
                                "SourceGames command outcome remains CLAIMED for manual review: "
                                        + command.operationId(), updateFailure);
                        executePendingCommands(player, rows, index + 1);
                    }));
        }));
    }

    private CompletableFuture<Void> updatePendingCommand(String operationId, String state, String error) {
        return plugin.core().database().transaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sourcecore_games_pending_commands SET state=?,updated_at=?,last_error=? "
                            + "WHERE operation_id=? AND state='CLAIMED'")) {
                update.setString(1, state);
                update.setLong(2, System.currentTimeMillis());
                update.setString(3, error);
                update.setString(4, operationId);
                update.executeUpdate();
            }
            return null;
        });
    }

    private void giveItems(Player p, List<Map<?, ?>> items) {
        for (Map<?, ?> entry : items) {
            ItemStack stack = toStack(entry);
            if (stack == null) continue;
            int remaining = stack.getAmount();
            while (remaining > 0) {
                int partAmount = Math.min(stack.getType().getMaxStackSize(), remaining);
                ItemStack part = stack.clone();
                part.setAmount(partAmount);
                p.getInventory().addItem(part).values()
                        .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
                remaining -= partAmount;
            }
        }
    }

    /** Ejecuta comandos: as: console (como operador) o player (con los permisos del jugador). */
    private void runCommands(Player p, String name, List<Map<?, ?>> commands) {
        for (Map<?, ?> c : commands) {
            String run = command(c, name);
            if (run.isEmpty()) continue;
            String executionMode = mode(c);
            if (!"player".equals(executionMode) && !"console".equals(executionMode)) {
                plugin.getLogger().warning("Modo de ejecución inválido en una recompensa para " + name
                        + "; comando omitido por seguridad: " + executionMode);
                continue;
            }
            try {
                if ("player".equals(executionMode)) {
                    p.performCommand(run);
                } else {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), run);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Falló un comando de recompensa para " + name + ": " + ex.getMessage());
            }
        }
    }

    private static String command(Map<?, ?> c, String name) {
        Object run = c.get("run");
        if (run == null) return "";
        String text = String.valueOf(run).replace("{player}", name).trim();
        return text.startsWith("/") ? text.substring(1) : text;
    }

    private static String mode(Map<?, ?> c) {
        Object as = c.get("as");
        return as == null ? "player" : String.valueOf(as).toLowerCase(Locale.ROOT);
    }

    private ItemStack toStack(Map<?, ?> entry) {
        if (entry == null) return null;
        Material material = Material.matchMaterial(String.valueOf(entry.get("material")));
        if (material == null || material.isAir() || !material.isItem()) return null;
        Object rawAmount = entry.get("amount");
        long amount = 1;
        if (rawAmount instanceof Number number) {
            double numeric = number.doubleValue();
            if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) return null;
            amount = number.longValue();
        } else if (rawAmount instanceof String text && !text.isBlank()) {
            try { amount = Long.parseLong(text.trim()); }
            catch (NumberFormatException invalid) { return null; }
        } else if (rawAmount != null) {
            return null;
        }
        if (amount < 1 || amount > 1_000_000) return null;
        ItemStack stack = new ItemStack(material, 1);
        stack.setAmount((int) amount);
        return stack;
    }

    /** Deposits game rewards through SourceCore's canonical economy ledger. */
    private CompletableFuture<Boolean> pay(String matchId, String gameId, UUID id, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) return CompletableFuture.completedFuture(false);
        if (!plugin.core().api().modules().isActive("economy")) {
            if (!economyWarningLogged) {
                plugin.getLogger().warning("SourceGames has monetary rewards configured, but SourceCore Economy is disabled. "
                        + "Monetary rewards are skipped; item, points and command rewards remain available.");
                economyWarningLogged = true;
            }
            return CompletableFuture.completedFuture(false);
        }

        var economy = plugin.core().api().economy();
        String currencyId = economy.defaultCurrency();
        CurrencyInfo currency = economy.currency(currencyId).orElse(null);
        if (currency == null) {
            plugin.getLogger().warning("No default SourceCore currency is available for a SourceGames reward.");
            return CompletableFuture.completedFuture(false);
        }
        BigDecimal value;
        try {
            value = BigDecimal.valueOf(amount).setScale(currency.decimals(), RoundingMode.DOWN);
        } catch (ArithmeticException invalid) {
            plugin.getLogger().warning("A SourceGames reward could not be normalized to the default currency precision.");
            return CompletableFuture.completedFuture(false);
        }
        if (value.signum() <= 0) return CompletableFuture.completedFuture(false);

        String operationId = "games:" + matchId + ":" + id + ":money";
        return economy.deposit(EconomyAccounts.player(id), currency.id(), value, operationId,
                        "SourceGames match reward: " + gameId)
                .handle((result, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(java.util.logging.Level.WARNING,
                                "SourceCore could not deposit the SourceGames match reward for " + id + ".", failure);
                        return false;
                    }
                    boolean accepted = result == EconomyOperationResult.APPLIED
                            || result == EconomyOperationResult.ALREADY_APPLIED;
                    if (!accepted) {
                        plugin.getLogger().warning("SourceCore did not apply the SourceGames reward for " + id
                                + " (result=" + result + ").");
                    }
                    return accepted;
                });
    }

    private synchronized void storePending(UUID id, List<Map<?, ?>> items, List<Map<?, ?>> commands) {
        if (!pendingHealthy) return;
        String base = id + ".";
        List<Map<?, ?>> savedItems = new ArrayList<>(pending.getMapList(base + "items"));
        savedItems.addAll(items);
        List<Map<?, ?>> savedCommands = new ArrayList<>(pending.getMapList(base + "commands"));
        savedCommands.addAll(commands);
        pending.set(base + "items", savedItems);
        pending.set(base + "commands", savedCommands);
        savePending();
    }

    /** Entrega lo que quedó pendiente mientras el jugador estaba desconectado. */
    public synchronized void deliverPending(Player p) {
        if (!isHealthy()) return;
        String base = p.getUniqueId() + ".";
        List<Map<?, ?>> items = pending.getMapList(base + "items");
        List<Map<?, ?>> commands = pending.getMapList(base + "commands");
        if (items.isEmpty() && commands.isEmpty()) return;
        giveItems(p, items);
        runCommands(p, p.getName(), commands);
        pending.set(p.getUniqueId().toString(), null);
        savePending();
        plugin.messages().send(p, "rewards.delivered");
    }

    private boolean savePending() {
        if (!pendingHealthy) return false;
        try {
            if (pending.getKeys(false).isEmpty()) {
                if (!pendingFile.exists() || pendingFile.delete()) return true;
                throw new IOException("no se pudo borrar el archivo de recompensas vacío");
            }
            pendingFile.getParentFile().mkdirs();
            File tmp = new File(pendingFile.getParentFile(), pendingFile.getName() + ".tmp");
            pending.save(tmp);
            if (tmp.length() <= 0 || tmp.length() > MAX_PENDING_REWARDS_BYTES) {
                tmp.delete();
                throw new IOException("pending-rewards.yml supera el límite de 32 MiB");
            }
            try {
                Files.move(tmp.toPath(), pendingFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), pendingFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            pendingHealthy = false;
            plugin.blockRecovery("no se pudieron guardar recompensas pendientes: " + ex.getMessage());
            return false;
        }
    }
}
