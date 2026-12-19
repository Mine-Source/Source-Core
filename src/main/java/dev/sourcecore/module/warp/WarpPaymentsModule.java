package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.warp.WarpPaymentCoordinator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;

/** Staff-only controls for resolving interrupted paid-warp operations. */
public final class WarpPaymentsModule implements Module {
    private final SourceCorePlugin plugin;
    private BukkitTask recoveryTask;

    public WarpPaymentsModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "warp-payments"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        plugin.commands().register(id(), new WarpPaymentsCommand());
        recoveryTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::recover,
                20L * 60L, 20L * 60L);
    }

    private void recover() {
        plugin.services().find(WarpPaymentCoordinator.class).ifPresent(payments ->
                payments.recover().whenComplete((count, failure) -> {
                    if (failure != null) plugin.getLogger().log(java.util.logging.Level.SEVERE,
                            "Scheduled paid-warp recovery failed.", failure);
                    else if (count != null && count > 0) plugin.getLogger().info(
                            "Scheduled paid-warp operations recovered: " + count);
                }));
    }

    @Override
    public void disable() {
        if (recoveryTask != null) {
            recoveryTask.cancel();
            recoveryTask = null;
        }
        plugin.commands().unregisterAll(id());
    }

    private final class WarpPaymentsCommand extends SimpleCommand {
        private WarpPaymentsCommand() {
            super(plugin, "warppayments", "sourcecore.warp.payment.admin");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            WarpPaymentCoordinator payments = plugin.services().find(WarpPaymentCoordinator.class).orElse(null);
            if (payments == null) {
                sender.sendMessage(Component.text("El servicio de pagos de warps no está disponible.", NamedTextColor.RED));
                return;
            }
            if (args.length == 1 && args[0].equalsIgnoreCase("review")) {
                payments.manualReview(20).whenComplete((entries, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo consultar la revisión de pagos.", NamedTextColor.RED));
                        return;
                    }
                    if (entries.isEmpty()) {
                        sender.sendMessage(Component.text("No hay pagos de warps pendientes de revisión.", NamedTextColor.GREEN));
                        return;
                    }
                    sender.sendMessage(Component.text("Pagos de warps que requieren revisión:", NamedTextColor.GOLD));
                    for (var entry : entries) {
                        sender.sendMessage(Component.text(entry.operationId() + " | " + entry.targetType()
                                + " | " + entry.owner() + " | " + entry.warp() + " | "
                                + entry.amount() + " " + entry.currency() + " | " + entry.state()
                                + " | " + entry.lastError(), NamedTextColor.YELLOW));
                    }
                }));
                return;
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("settle") || args[0].equalsIgnoreCase("refund"))) {
                boolean arrived = args[0].equalsIgnoreCase("settle");
                payments.resolveManual(args[1], arrived).whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (failure != null) {
                        sender.sendMessage(Component.text("No se pudo resolver el pago: " + safeFailure(failure), NamedTextColor.RED));
                    } else {
                        sender.sendMessage(Component.text(arrived
                                ? "Pago liquidado. Se confirmó que el jugador llegó al destino."
                                : "Pago reembolsado. Se confirmó que el jugador no llegó al destino.", NamedTextColor.GREEN));
                        if (plugin.audit() != null) plugin.audit().record(sender instanceof Player player
                                        ? player.getUniqueId() : null, sender.getName(),
                                arrived ? "warp.payment.manual-settle" : "warp.payment.manual-refund",
                                args[1], "SUCCESS", "staff confirmed playerArrived=" + arrived);
                    }
                }));
                return;
            }
            sender.sendMessage(Component.text("Uso: /warppayments review | settle <operation-id> | refund <operation-id>",
                    NamedTextColor.YELLOW));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("review", "settle", "refund"));
            return List.of();
        }
    }

    private static String safeFailure(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
