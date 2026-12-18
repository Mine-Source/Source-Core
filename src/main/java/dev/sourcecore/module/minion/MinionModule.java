package dev.sourcecore.module.minion;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.minion.MinionService;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** Database-backed virtual minions with offline production and durable mailbox output. */
public final class MinionModule extends AbstractModule {
    private MinionService service;

    public MinionModule(SourceCorePlugin plugin) {
        super(plugin, "minions");
    }

    @Override
    protected void start() {
        service = new MinionService(plugin);
        service.start();
        commands(new MinionCommand());
        repeat(() -> service.tick().exceptionally(failure -> {
            plugin.getLogger().warning("Minion production cycle failed: " + failure.getMessage());
            return 0;
        }), 20L, 20L);
    }

    @Override
    protected void stop() {
        if (service != null) service.stop();
        service = null;
    }

    @Override
    public java.util.Set<String> dependencies() {
        return java.util.Set.of("economy");
    }

    private final class MinionCommand extends SimpleCommand {
        MinionCommand() {
            super(plugin, "minion", "sourcecore.minions.use", "minions");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
                sender.sendMessage("§e/minion place <miner|farmer> §7- colocar un minion virtual");
                sender.sendMessage("§e/minion list §7- ver tus minions");
                sender.sendMessage("§e/minion pause <id> §7- pausar producción");
                sender.sendMessage("§e/minion resume <id> §7- reanudar producción");
                sender.sendMessage("§e/minion remove <id> §7- retirar un minion");
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "place" -> {
                    if (args.length != 2) { usage(sender); return; }
                    MinionService.Type type = MinionService.Type.parse(args[1]);
                    if (type == null) {
                        sender.sendMessage("§cTipo inválido. Usa miner o farmer.");
                        return;
                    }
                    service.create(player, type).whenComplete((minion, failure) -> plugin.runSync(() -> {
                        if (failure != null) sender.sendMessage("§cNo se pudo crear: " + message(failure));
                        else sender.sendMessage("§aMinion " + minion.type().name().toLowerCase(Locale.ROOT)
                                + " creado. ID: §f" + minion.id());
                    }));
                }
                case "list" -> {
                    if (args.length != 1) { usage(sender); return; }
                    service.list(player.getUniqueId()).whenComplete((minions, failure) -> plugin.runSync(() -> {
                        if (failure != null) {
                            sender.sendMessage("§cNo se pudo consultar: " + message(failure));
                            return;
                        }
                        sender.sendMessage("§6Tus minions: §f" + minions.size());
                        for (MinionService.Minion minion : minions) {
                            sender.sendMessage("§e" + minion.id() + " §7" + minion.type()
                                    + " §f" + (minion.enabled() ? "Activo" : "Pausado")
                                    + " §7(" + minion.world() + " " + minion.x() + " " + minion.y() + " " + minion.z() + ")");
                        }
                    }));
                }
                case "pause", "resume" -> {
                    if (args.length != 2) { usage(sender); return; }
                    boolean enabled = args[0].equalsIgnoreCase("resume");
                    service.setEnabled(player.getUniqueId(), args[1], enabled)
                            .whenComplete((changed, failure) -> plugin.runSync(() -> {
                                if (failure != null) sender.sendMessage("§cNo se pudo cambiar el estado: " + message(failure));
                                else sender.sendMessage(Boolean.TRUE.equals(changed)
                                        ? (enabled ? "§aMinion reanudado." : "§eMinion pausado.")
                                        : "§cNo se encontró ese minion.");
                            }));
                }
                case "remove" -> {
                    if (args.length != 2) { usage(sender); return; }
                    service.remove(player.getUniqueId(), args[1])
                            .whenComplete((removed, failure) -> plugin.runSync(() -> {
                                if (failure != null) sender.sendMessage("§cNo se pudo retirar: " + message(failure));
                                else sender.sendMessage(Boolean.TRUE.equals(removed)
                                        ? "§aMinion retirado." : "§cNo se encontró ese minion.");
                            }));
                }
                default -> usage(sender);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("place", "list", "pause", "resume", "remove", "help"));
            if (args.length == 2 && args[0].equalsIgnoreCase("place")) {
                return filter(args[1], List.of("miner", "farmer"));
            }
            return List.of();
        }

        private String message(Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        }
    }
}
