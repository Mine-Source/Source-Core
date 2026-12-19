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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.CompletableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Recompensas configuradas en games/<juego>.yml -> rewards.
 * Dinero (Vault, opcional), puntos, objetos y comandos. Si el jugador está desconectado,
 * sus objetos y comandos se guardan en data/pending-rewards.yml y se entregan al volver.
 */
public final class RewardService {

    private static final long MAX_PENDING_REWARDS_BYTES = 32L * 1024L * 1024L;

    public record Reward(double money, int points, CompletableFuture<Boolean> moneyPayment) {}

    private final SourceGamesRuntime plugin;
    private final File pendingFile;
    private final YamlConfiguration pending;
    private boolean pendingHealthy = true;
    private boolean economyWarningLogged;

    public RewardService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
        this.pendingFile = new File(plugin.getDataFolder(), "data/pending-rewards.yml");
        this.pending = new YamlConfiguration();
        if (pendingFile.exists()) {
            if (!pendingFile.isFile() || pendingFile.length() <= 0 || pendingFile.length() > MAX_PENDING_REWARDS_BYTES) {
                pendingHealthy = false;
                plugin.blockRecovery("data/pending-rewards.yml está vacío, no es un archivo o supera 32 MiB; se conserva sin modificar");
            } else {
                try {
                    pending.load(pendingFile);
                } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
                    pendingHealthy = false;
                    plugin.blockRecovery("data/pending-rewards.yml está corrupto; se conserva para recuperación manual: " + ex.getMessage());
                }
            }
        }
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

    public boolean isHealthy() { return pendingHealthy; }

    /**
     * Item rewards go through SourceCore's durable shared mailbox with one idempotency key
     * per match/player/item. Legacy pending YAML remains only for command actions and as a
     * fallback while the Economy mailbox module is disabled.
     */
    private void deliver(String matchId, String gameId, UUID id, String name,
                         List<Map<?, ?>> items, List<Map<?, ?>> commands) {
        Player player = Bukkit.getPlayer(id);
        boolean sharedMailbox = false;
        var delivery = plugin.core().api().itemDelivery();
        if (delivery != null && delivery.isAvailable() && !items.isEmpty()) {
            sharedMailbox = true;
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
                                    "SourceGames item reward remains pending in the shared mailbox for " + id
                                            + " (operation " + operationId + ").", failure);
                        });
            }
        }
        if (!commands.isEmpty()) {
            if (player == null) storePending(id, List.of(), commands);
            else runCommands(player, name, commands);
        }
        if (!sharedMailbox && !items.isEmpty()) {
            if (player == null) storePending(id, items, List.of());
            else giveItems(player, items);
        }
    }

    private void giveItems(Player p, List<Map<?, ?>> items) {
        for (Map<?, ?> entry : items) {
            ItemStack stack = toStack(entry);
            if (stack == null) continue;
            p.getInventory().addItem(stack).values()
                    .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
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
        Material material = Material.matchMaterial(String.valueOf(entry.get("material")));
        if (material == null) return null;
        int amount = entry.get("amount") instanceof Number n ? n.intValue() : 1;
        amount = Math.max(1, Math.min(material.getMaxStackSize(), amount));
        return new ItemStack(material, amount);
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
        if (!pendingHealthy) return;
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
