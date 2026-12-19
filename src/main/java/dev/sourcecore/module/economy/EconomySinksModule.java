package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.economy.EconomySinksService;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.scheduler.BukkitTask;

import java.util.Set;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Optional, disabled-by-default economic sinks with idempotent ledger operations. */
public final class EconomySinksModule extends AbstractModule {
    private final AtomicBoolean cycleInFlight = new AtomicBoolean();
    private EconomySinksService service;
    private BukkitTask cycleTask;

    public EconomySinksModule(SourceCorePlugin plugin) {
        super(plugin, "economy-sinks");
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("economy");
    }

    @Override
    protected void start() {
        service = new EconomySinksService(plugin);
        commands(new SinksCommand());
        schedule();
    }

    @Override
    public void reload() {
        schedule();
    }

    @Override
    protected void stop() {
        service = null;
        cancelTask(cycleTask);
        cycleTask = null;
    }

    private void schedule() {
        cancelTask(cycleTask);
        cycleTask = null;
        if (!plugin.configs().get("economy.yml").getBoolean("sinks.enabled", false)) return;
        long minutes = Math.max(5L, Math.min(1_440L,
                plugin.configs().get("economy.yml").getLong("sinks.interval-minutes", 60L)));
        long ticks = minutes * 60L * 20L;
        cycleTask = repeat(this::runCycle, ticks, ticks);
    }

    private void runCycle() {
        EconomySinksService current = service;
        if (current == null || !isActive() || !cycleInFlight.compareAndSet(false, true)) return;
        Set<UUID> online = Bukkit.getOnlinePlayers().stream()
                .map(player -> player.getUniqueId()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        current.runCycle(online).whenComplete((result, failure) -> {
            cycleInFlight.set(false);
            if (failure != null) {
                plugin.getLogger().warning("Falló el ciclo de sumideros económicos: " + failure.getMessage());
                return;
            }
            if (result != null && (result.shopCharges() + result.companyCharges()
                    + result.inactivityCharges() + result.shopsClosed()) > 0) {
                plugin.getLogger().info("Sumideros económicos: tiendas=" + result.shopCharges()
                        + ", empresas=" + result.companyCharges() + ", inactividad=" + result.inactivityCharges()
                        + ", tiendas cerradas=" + result.shopsClosed() + ", errores=" + result.failures());
            }
        });
    }

    private final class SinksCommand extends SimpleCommand {
        private SinksCommand() {
            super(plugin, "sinks", "sourcecore.economy.sinks.admin");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
                sender.sendMessage("Uso: /sinks reload");
                return;
            }
            List<String> errors = plugin.configs().reloadFiles(List.of("economy.yml"));
            if (!errors.isEmpty()) {
                sender.sendMessage("No se pudo recargar economy.yml: " + String.join(", ", errors));
                return;
            }
            schedule();
            sender.sendMessage("Configuración de sumideros recargada. Estado: "
                    + (plugin.configs().get("economy.yml").getBoolean("sinks.enabled", false) ? "activados" : "desactivados")
                    + ". No se ejecutó ningún cobro manual.");
        }
    }
}
