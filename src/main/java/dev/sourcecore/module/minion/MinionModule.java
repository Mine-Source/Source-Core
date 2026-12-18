package dev.sourcecore.module.minion;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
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
            if (args.length == 0) { openMenu(player); return; }
            if (args[0].equalsIgnoreCase("help")) {
                sender.sendMessage("§e/minion place <miner|farmer> §7- colocar un minion virtual");
                sender.sendMessage("§e/minion list §7- ver tus minions");
                sender.sendMessage("§e/minion pause <id> §7- pausar producción");
                sender.sendMessage("§e/minion resume <id> §7- reanudar producción");
                sender.sendMessage("§e/minion remove <id> §7- retirar un minion");
                sender.sendMessage("§e/minion upgrade <id> §7- mejorar un minion");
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
                    openMenu(player);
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
                case "upgrade" -> {
                    if (args.length != 2) { usage(sender); return; }
                    service.upgrade(player.getUniqueId(), args[1]).whenComplete((level, failure) -> plugin.runSync(() -> {
                        if (failure != null) sender.sendMessage("§cNo se pudo mejorar: " + message(failure));
                        else sender.sendMessage("§aMinion mejorado al nivel §f" + level + "§a.");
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

        private void openMenu(Player player) {
            service.list(player.getUniqueId()).whenComplete((minions, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    player.sendMessage("§cNo se pudo consultar: " + message(failure));
                    return;
                }
                new MinionMenu(player, minions).open();
            }));
        }

        private final class MinionMenu extends Menu {
            private final List<MinionService.Minion> minions;

            MinionMenu(Player viewer, List<MinionService.Minion> minions) {
                super(plugin, viewer, 6);
                this.minions = minions;
            }

            @Override
            protected Component title() {
                return Component.text("SourceCore - Minions");
            }

            @Override
            protected void build() {
                set(4, ItemBuilder.of(Material.BEACON).name(Component.text("§6Tus minions: §f" + minions.size()))
                        .lore(List.of(Component.text("§7Producción virtual sin entidades ni chunks cargados."))).build(), null);
                int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
                for (int i = 0; i < Math.min(slots.length, minions.size()); i++) {
                    MinionService.Minion minion = minions.get(i);
                    Material material = minion.type() == MinionService.Type.MINER ? Material.IRON_PICKAXE : Material.WHEAT;
                    set(slots[i], ItemBuilder.of(material)
                            .name(Component.text((minion.enabled() ? "§a" : "§c") + minion.type().name()
                                    + " §7#" + minion.id().substring(0, 8)))
                            .lore(List.of(
                                    Component.text("§7Estado: " + (minion.enabled() ? "§aActivo" : "§cPausado")),
                                    Component.text("§7Producción: §f" + minion.amountPerCycle() + " "
                                            + minion.type().output().name()),
                                    Component.text("§7Cada: §f" + minion.intervalSeconds() + "s"),
                                    Component.text("§eClic izquierdo: pausar/reanudar"),
                                    Component.text("§bClic central: mejorar"),
                                    Component.text("§cClic derecho: retirar"))).build(), click -> {
                        if (service == null) return;
                        if (service == null) return;
                        if (click.isMiddle()) {
                            service.upgrade(viewer.getUniqueId(), minion.id())
                                    .whenComplete((level, error) -> plugin.runSync(() -> {
                                        if (error != null) viewer.sendMessage("§cMejora fallida: " + message(error));
                                        else viewer.sendMessage("§aMinion mejorado al nivel " + level + ".");
                                        refreshMenu(viewer);
                                    }));
                        } else if (click.isRight()) {
                            service.remove(viewer.getUniqueId(), minion.id())
                                    .whenComplete((removed, error) -> plugin.runSync(() -> {
                                        if (error != null) viewer.sendMessage("§cNo se pudo retirar: " + message(error));
                                        refreshMenu(viewer);
                                    }));
                        } else {
                            service.setEnabled(viewer.getUniqueId(), minion.id(), !minion.enabled())
                                    .whenComplete((changed, error) -> plugin.runSync(() -> {
                                        if (error != null) viewer.sendMessage("§cNo se pudo cambiar el estado: " + message(error));
                                        refreshMenu(viewer);
                                    }));
                        }
                    });
                }
                set(47, ItemBuilder.of(Material.IRON_PICKAXE).name(Component.text("§aCrear minero"))
                        .lore(List.of(Component.text("§7Produce adoquín automáticamente."))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.MINER)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    if (error != null) viewer.sendMessage("§cCompra fallida: " + message(error));
                                    else viewer.sendMessage("§aMinero creado: " + created.id());
                                    refreshMenu(viewer);
                                })); });
                set(51, ItemBuilder.of(Material.WHEAT).name(Component.text("§aCrear granjero"))
                        .lore(List.of(Component.text("§7Produce trigo automáticamente."))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.FARMER)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    if (error != null) viewer.sendMessage("§cCompra fallida: " + message(error));
                                    else viewer.sendMessage("§aGranjero creado: " + created.id());
                                    refreshMenu(viewer);
                                })); });
                closeButton(53);
                fillEmpty();
            }
        }

        private void refreshMenu(Player player) {
            if (service != null && player.isOnline()) openMenu(player);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("place", "list", "pause", "resume", "upgrade", "remove", "help"));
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
