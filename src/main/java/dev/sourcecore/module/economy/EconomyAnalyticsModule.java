package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.economy.EconomyAnalyticsService;
import dev.sourcecore.economy.StockSurveillanceService;
import dev.sourcecore.api.SourceCoreApi.CurrencyInfo;
import org.bukkit.command.CommandSender;
import org.bukkit.scheduler.BukkitTask;

import java.util.Set;

/** Economy circulation snapshots, inflation indicators and concentration alerts. */
public final class EconomyAnalyticsModule extends AbstractModule {
    private EconomyAnalyticsService service;
    private StockSurveillanceService surveillance;
    private BukkitTask snapshotTask;
    private BukkitTask surveillanceTask;

    public EconomyAnalyticsModule(SourceCorePlugin plugin) {
        super(plugin, "economy-analytics");
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("economy");
    }

    @Override
    protected void start() {
        service = new EconomyAnalyticsService(plugin);
        surveillance = new StockSurveillanceService(plugin);
        scheduleSnapshots();
        scheduleSurveillance();
        commands(new StatsCommand());
    }

    @Override
    public void reload() {
        scheduleSnapshots();
        scheduleSurveillance();
    }

    @Override
    protected void stop() {
        service = null;
        surveillance = null;
        cancelTask(snapshotTask);
        cancelTask(surveillanceTask);
        snapshotTask = null;
        surveillanceTask = null;
    }

    private void scheduleSnapshots() {
        cancelTask(snapshotTask);
        long minutes = Math.max(1L, Math.min(1_440L,
                plugin.configs().get("economy.yml").getLong("analytics.snapshot-minutes", 10L)));
        long interval = minutes * 60L * 20L;
        snapshotTask = repeat(() -> {
            EconomyAnalyticsService current = service;
            if (current == null || !isActive()) return;
            current.snapshot().whenComplete((count, failure) -> {
                if (failure != null) {
                    plugin.getLogger().warning("No se pudo guardar la instantánea de economía: " + failure.getMessage());
                }
            });
        }, 20L * 60L, interval);
    }

    private void scheduleSurveillance() {
        cancelTask(surveillanceTask);
        long minutes = Math.max(1L, Math.min(1_440L,
                plugin.configs().get("economy.yml").getLong("analytics.manipulation.scan-minutes", 5L)));
        long interval = minutes * 60L * 20L;
        surveillanceTask = repeat(() -> {
            StockSurveillanceService current = surveillance;
            if (current == null || !isActive()) return;
            current.scan().whenComplete((alerts, failure) -> {
                if (failure != null) {
                    plugin.getLogger().warning("No se pudo ejecutar la vigilancia del mercado bursátil: "
                            + failure.getMessage());
                } else if (alerts != null && alerts > 0) {
                    plugin.getLogger().warning("La vigilancia bursátil generó " + alerts
                            + " alerta(s) de posible manipulación.");
                }
            });
        }, 20L * 60L, interval);
    }

    private final class StatsCommand extends SimpleCommand {
        private StatsCommand() {
            super(plugin, "ecostats", "sourcecore.economy.analytics");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length > 1) {
                sender.sendMessage("Uso: /ecostats [moneda]");
                return;
            }
            String currencyId = args.length == 0
                    ? plugin.api().economy().defaultCurrency()
                    : args[0].trim().toLowerCase(java.util.Locale.ROOT);
            CurrencyInfo currency = plugin.api().economy().currency(currencyId).orElse(null);
            if (currency == null) {
                sender.sendMessage("Moneda desconocida: " + currencyId);
                return;
            }
            EconomyAnalyticsService current = service;
            if (current == null) {
                sender.sendMessage("El módulo de analítica económica no está disponible.");
                return;
            }
            current.overview(currency.id()).whenComplete((overview, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    sender.sendMessage("No se pudieron consultar las estadísticas económicas.");
                    plugin.getLogger().warning("Economy analytics read failed: " + failure.getMessage());
                    return;
                }
                if (overview.timestamp() == 0L) {
                    sender.sendMessage("Todavía no hay instantáneas para " + currency.name()
                            + ". Se generará una automáticamente.");
                    current.snapshot();
                    return;
                }
                sender.sendMessage("§6Analítica económica — " + currency.name());
                sender.sendMessage("§7Oferta monetaria: §f" + plugin.api().economy().format(currency.id(), overview.supply()));
                sender.sendMessage("§7Jugadores: §f" + plugin.api().economy().format(currency.id(), overview.players())
                        + " §8| §7Bancos: §f" + plugin.api().economy().format(currency.id(), overview.banks()));
                sender.sendMessage("§7Empresas: §f" + plugin.api().economy().format(currency.id(), overview.companies())
                        + " §8| §7Tesorería: §f" + plugin.api().economy().format(currency.id(), overview.treasury()));
                sender.sendMessage("§7Escrow: §f" + plugin.api().economy().format(currency.id(), overview.escrow()));
                sender.sendMessage("§7Variación de oferta (24 h): §f" + overview.inflationPercent().toPlainString() + "%"
                        + " §8| §7Velocidad: §f" + overview.velocity().toPlainString());
                sender.sendMessage("§7Concentración del mayor saldo: §f" + overview.topSharePercent().toPlainString()
                        + "% §8| §7Transacciones: §f" + overview.transactionCount());
            }));
        }

    }
}
