package dev.sourcecore.games.reward;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.lang.reflect.Method;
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

    public record Reward(double money, int points) {}

    private final SourceGamesRuntime plugin;
    private final File pendingFile;
    private final YamlConfiguration pending;
    private boolean pendingHealthy = true;
    private Object economy;
    private Method depositMethod;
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
        hookVault();
    }

    private void hookVault() {
        if (!Bukkit.getPluginManager().isPluginEnabled("Vault")) return;
        try {
            Class<?> type = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(type);
            if (rsp == null) return;
            economy = rsp.getProvider();
            depositMethod = type.getMethod("depositPlayer", OfflinePlayer.class, double.class);
        } catch (ReflectiveOperationException ex) {
            plugin.getLogger().warning("Vault detectado, pero no se pudo usar la economía: " + ex.getMessage());
        }
    }

    /**
     * Entrega la recompensa de un juego. position: 1-3 para puesto, 0 para participación.
     * Un puesto sin configurar usa la participación.
     */
    public Reward grant(String gameId, UUID id, String name, int position) {
        YamlConfiguration game = plugin.games().config(gameId);
        ConfigurationSection rewards = game == null ? null : game.getConfigurationSection("rewards");
        if (rewards == null) return new Reward(0, 0);

        double mult = plugin.getConfig().getDouble("rewards.multiplier", 1.0);
        ConfigurationSection block = position > 0 ? rewards.getConfigurationSection("positions." + position) : null;
        if (block == null) block = rewards.getConfigurationSection("participation");
        if (block == null) return new Reward(0, 0);

        double configuredMoney = block.getDouble("money", 0);
        double money = Double.isFinite(mult) && mult >= 0 && Double.isFinite(configuredMoney)
                && configuredMoney >= 0 ? configuredMoney * mult : 0;
        if (!Double.isFinite(money)) money = 0;
        long scaledPoints = Math.round(block.getInt("points", 0)
                * (Double.isFinite(mult) && mult >= 0 ? mult : 0));
        int points = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, scaledPoints));
        if (money > 0 && !pay(id, money)) money = 0;
        deliver(id, name, block.getMapList("items"), block.getMapList("commands"));

        ConfigurationSection bonus = rewards.getConfigurationSection("random-bonus");
        if (bonus != null && bonus.getBoolean("enabled", false)) {
            double chance = bonus.getDouble("chance", 0.1);
            if (Double.isFinite(chance) && chance > 0 && chance <= 1 && Math.random() < chance) {
                deliver(id, name, List.of(), bonus.getMapList("commands"));
            }
        }
        return new Reward(money, points);
    }

    public boolean isHealthy() { return pendingHealthy; }

    /** Objetos y comandos: al jugador si está conectado, si no se guardan para después. */
    private void deliver(UUID id, String name, List<Map<?, ?>> items, List<Map<?, ?>> commands) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) {
            if (!items.isEmpty() || !commands.isEmpty()) storePending(id, items, commands);
            return;
        }
        giveItems(p, items);
        runCommands(p, name, commands);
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

    private boolean pay(UUID id, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) return false;
        if (economy == null || depositMethod == null) {
            if (!economyWarningLogged) {
                plugin.getLogger().warning("Hay recompensas de dinero configuradas, pero Vault/Economy no está disponible. "
                        + "El dinero no se contabilizará; usa comandos de recompensa si no quieres Vault.");
                economyWarningLogged = true;
            }
            return false;
        }
        try {
            Object response = depositMethod.invoke(economy, Bukkit.getOfflinePlayer(id), amount);
            if (response == null) return false;
            Method success = response.getClass().getMethod("transactionSuccess");
            boolean ok = Boolean.TRUE.equals(success.invoke(response));
            if (!ok) plugin.getLogger().warning("Vault rechazó un depósito de recompensa para " + id + ".");
            return ok;
        } catch (ReflectiveOperationException ex) {
            plugin.getLogger().warning("No se pudo depositar dinero: " + ex.getMessage());
            return false;
        }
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
