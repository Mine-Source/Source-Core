package dev.sourcecore.module.community;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Durable maintenance mode with a cancellable countdown, boss bar and join enforcement. */
public final class MaintenanceModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private boolean enabled;
    private int countdownRemaining;
    private int countdownTotal;
    private BukkitTask countdownTask;
    private BossBar countdownBar;

    public MaintenanceModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "maintenance"; }
    @Override public Set<String> dependencies() { return Set.of(); }

    @Override
    public void enable() {
        enabled = plugin.configs().get("maintenance.yml").getBoolean("enabled", false);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new MaintenanceCommand());
        if (enabled) enforceOnlinePlayers();
    }

    @Override
    public void disable() {
        cancelCountdownInternal();
        HandlerList.unregisterAll(this);
        plugin.commands().unregisterAll(id());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (enabled && !event.getPlayer().hasPermission("sourcecore.maintenance.bypass")) {
            String message = plugin.configs().get("maintenance.yml").getString("kick-message",
                    "Servidor en mantenimiento. Inténtalo de nuevo más tarde.");
            event.getPlayer().kickPlayer(message.replaceAll("<[^>]+>", ""));
        }
        if (countdownTask != null && countdownBar != null) countdownBar.addPlayer(event.getPlayer());
    }

    private void enforceOnlinePlayers() {
        String message = plugin.configs().get("maintenance.yml").getString("kick-message",
                "Servidor en mantenimiento. Inténtalo de nuevo más tarde.").replaceAll("<[^>]+>", "");
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("sourcecore.maintenance.bypass")) player.kickPlayer(message);
        }
    }

    private void setEnabled(CommandSender actor, boolean next) {
        boolean previous = plugin.configs().get("maintenance.yml").getBoolean("enabled", false);
        plugin.configs().get("maintenance.yml").set("enabled", next);
        try {
            plugin.configs().save("maintenance.yml");
        } catch (IOException failure) {
            plugin.configs().get("maintenance.yml").set("enabled", previous);
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Maintenance state was not changed because the config could not be saved.", failure);
            actor.sendMessage(Component.text("No se pudo guardar el estado de mantenimiento; no se aplicaron cambios.", NamedTextColor.RED));
            return;
        }
        enabled = next;
        if (next) {
            broadcast(Component.text("El servidor entrará en mantenimiento ahora.", NamedTextColor.RED));
            enforceOnlinePlayers();
        } else {
            broadcast(Component.text("El servidor ya no está en mantenimiento.", NamedTextColor.GREEN));
        }
        actor.sendMessage(Component.text(next ? "Modo mantenimiento activado." : "Modo mantenimiento desactivado.",
                next ? NamedTextColor.RED : NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(actor instanceof Player player ? player.getUniqueId() : null,
                actor.getName(), "maintenance.toggle", "server", "SUCCESS", Boolean.toString(next));
    }

    private void startCountdown(CommandSender actor, int seconds) {
        if (enabled) {
            actor.sendMessage(Component.text("El mantenimiento ya está activado.", NamedTextColor.YELLOW));
            return;
        }
        if (countdownTask != null) {
            actor.sendMessage(Component.text("Ya existe una cuenta regresiva; usa /maintenance cancel.", NamedTextColor.YELLOW));
            return;
        }
        if (seconds < 0 || seconds > 3600) {
            actor.sendMessage(Component.text("El retraso debe estar entre 0 y 3600 segundos.", NamedTextColor.RED));
            return;
        }
        if (seconds == 0) {
            setEnabled(actor, true);
            return;
        }
        countdownRemaining = seconds;
        countdownTotal = seconds;
        countdownBar = Bukkit.createBossBar("Mantenimiento en " + seconds + " s", BarColor.YELLOW, BarStyle.SOLID);
        countdownBar.setProgress(1.0);
        for (Player player : Bukkit.getOnlinePlayers()) countdownBar.addPlayer(player);
        announceCountdown();
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (countdownRemaining > 0) countdownRemaining--;
            if (countdownBar != null) {
                countdownBar.setProgress(Math.max(0.0, Math.min(1.0,
                        (double) countdownRemaining / Math.max(1, countdownTotal))));
                countdownBar.setTitle("Mantenimiento en " + countdownRemaining + " s");
            }
            if (countdownRemaining == 0) {
                cancelCountdownInternal();
                setEnabled(actor, true);
            } else if (countdownRemaining <= 10 || countdownRemaining % 10 == 0) {
                announceCountdown();
            }
        }, 20L, 20L);
        actor.sendMessage(Component.text("Cuenta regresiva iniciada: " + seconds + " segundos.", NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(actor instanceof Player player ? player.getUniqueId() : null,
                actor.getName(), "maintenance.countdown.start", "server", "SUCCESS", seconds + "s");
    }

    private void announceCountdown() {
        String template = plugin.configs().get("maintenance.yml").getString("broadcast",
                "Mantenimiento en {seconds} segundos.");
        String message = template.replace("{seconds}", Integer.toString(countdownRemaining))
                .replaceAll("<[^>]+>", "");
        broadcast(Component.text(message, NamedTextColor.YELLOW));
        if (countdownRemaining <= 10) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f,
                        countdownRemaining <= 3 ? 1.8f : 1.2f);
            }
        }
    }

    private void broadcast(Component message) {
        for (Player player : Bukkit.getOnlinePlayers()) player.sendMessage(message);
        Bukkit.getConsoleSender().sendMessage(message);
    }

    private void cancelCountdown(CommandSender actor) {
        if (countdownTask == null) {
            actor.sendMessage(Component.text("No hay ninguna cuenta regresiva activa.", NamedTextColor.YELLOW));
            return;
        }
        cancelCountdownInternal();
        broadcast(Component.text("La cuenta regresiva de mantenimiento fue cancelada.", NamedTextColor.GREEN));
        actor.sendMessage(Component.text("Cuenta regresiva cancelada.", NamedTextColor.GREEN));
        if (plugin.audit() != null) plugin.audit().record(actor instanceof Player player ? player.getUniqueId() : null,
                actor.getName(), "maintenance.countdown.cancel", "server", "SUCCESS", "cancelled");
    }

    private void cancelCountdownInternal() {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        if (countdownBar != null) {
            countdownBar.removeAll();
            countdownBar.setVisible(false);
            countdownBar = null;
        }
        countdownRemaining = 0;
        countdownTotal = 0;
    }

    private final class MaintenanceCommand extends SimpleCommand {
        private MaintenanceCommand() { super(plugin, "maintenance", "sourcecore.maintenance"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
                sender.sendMessage(Component.text("Mantenimiento: " + (enabled ? "ACTIVADO" : "desactivado")
                        + (countdownTask == null ? "" : " | cuenta regresiva: " + countdownRemaining + "s"),
                        enabled ? NamedTextColor.RED : NamedTextColor.GREEN));
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "on" -> {
                    int delay = plugin.configs().get("maintenance.yml").getInt("countdown-seconds", 30);
                    if (args.length > 1) {
                        try { delay = Integer.parseInt(args[1]); }
                        catch (NumberFormatException invalid) {
                            sender.sendMessage(Component.text("Uso: /maintenance on [segundos]", NamedTextColor.YELLOW));
                            return;
                        }
                    }
                    startCountdown(sender, delay);
                }
                case "off" -> {
                    cancelCountdownInternal();
                    if (enabled) setEnabled(sender, false);
                    else sender.sendMessage(Component.text("El mantenimiento ya está desactivado.", NamedTextColor.YELLOW));
                }
                case "cancel" -> cancelCountdown(sender);
                default -> sender.sendMessage(Component.text("Uso: /maintenance <on [segundos]|off|cancel|status>", NamedTextColor.YELLOW));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return List.of("on", "off", "cancel", "status").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
    }
}
