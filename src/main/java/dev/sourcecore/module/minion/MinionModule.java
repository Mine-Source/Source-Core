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
        plugin.services().register(MinionService.class, service, id());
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

        private void audit(Player actor, String action, String target, String outcome, String details) {
            if (plugin.audit() != null) plugin.audit().record(actor.getUniqueId(), actor.getName(),
                    "minion." + action, target, outcome, details);
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null) return;
            if (args.length == 0) { openMenu(player); return; }
            if (args[0].equalsIgnoreCase("help")) {
                sender.sendMessage("§e/minion place <miner|farmer|lumberjack|fisher> §7- colocar un minion virtual");
                sender.sendMessage("§e/minion list §7- ver tus minions");
                sender.sendMessage("§e/minion pause <id> §7- pausar producción");
                sender.sendMessage("§e/minion resume <id> §7- reanudar producción");
                sender.sendMessage("§e/minion remove <id> §7- retirar un minion");
                sender.sendMessage("§e/minion upgrade <id> §7- mejorar un minion");
                sender.sendMessage("§e/minion collect <id> §7- recoger el almacenamiento");
                sender.sendMessage("§e/minion refuel <id> <hours> §7- comprar combustible virtual");
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "place" -> {
                    if (args.length != 2) { usage(sender); return; }
                    MinionService.Type type = MinionService.Type.parse(args[1]);
                    if (type == null) {
                        plugin.messenger().sendRaw(sender, "minions.invalid-type");
                        return;
                    }
                    service.create(player, type).whenComplete((minion, failure) -> plugin.runSync(() -> {
                        audit(player, "create", type.name(), failure == null ? "SUCCESS" : "FAILURE",
                                failure == null ? "minion=" + minion.id() : "creation failed: " + failure.getClass().getSimpleName());
                        if (failure != null) plugin.messenger().sendRaw(sender, "minions.create-failed", dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                        else plugin.messenger().sendRaw(sender,
                                plugin.configs().get("minions.yml").getBoolean("fuel.enabled", false)
                                        ? "minions.created-needs-fuel" : "minions.created",
                                dev.sourcecore.lang.Messenger.p("type", minion.type().name().toLowerCase(Locale.ROOT)),
                                dev.sourcecore.lang.Messenger.p("id", minion.id()));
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
                                audit(player, enabled ? "resume" : "pause", args[1],
                                        failure != null ? "FAILURE" : Boolean.TRUE.equals(changed) ? "SUCCESS" : "INFO",
                                        failure == null ? "changed=" + Boolean.TRUE.equals(changed) : "failureType=" + failure.getClass().getSimpleName());
                                if (failure != null) plugin.messenger().sendRaw(sender, "minions.status-failed", dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                                else if (Boolean.TRUE.equals(changed)) plugin.messenger().sendRaw(sender, enabled ? "minions.resumed" : "minions.paused");
                                else plugin.messenger().sendRaw(sender, "minions.not-found");
                            }));
                }
                case "collect" -> {
                    if (args.length != 2) { usage(sender); return; }
                    service.collect(player.getUniqueId(), args[1]).whenComplete((collected, failure) -> plugin.runSync(() -> {
                        audit(player, "collect", args[1], failure != null ? "FAILURE"
                                        : collected != null && collected > 0 ? "SUCCESS" : "INFO",
                                failure == null ? "amount=" + (collected == null ? 0 : collected) :
                                        "failureType=" + failure.getClass().getSimpleName());
                        if (failure != null) plugin.messenger().sendRaw(sender, "minions.collect-failed",
                                dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                        else if (collected != null && collected > 0) plugin.messenger().sendRaw(sender, "minions.collected",
                                dev.sourcecore.lang.Messenger.p("amount", collected));
                        else plugin.messenger().sendRaw(sender, collected != null && collected < 0
                                ? "minions.not-found" : "minions.empty-storage");
                    }));
                }
                case "refuel" -> {
                    if (args.length != 3) { usage(sender); return; }
                    int hours;
                    try { hours = Integer.parseInt(args[2]); }
                    catch (NumberFormatException invalid) { plugin.messenger().sendRaw(sender, "minions.refuel-failed",
                            dev.sourcecore.lang.Messenger.p("detail", "hours must be a whole number")); return; }
                    service.refuel(player.getUniqueId(), args[1], hours).whenComplete((until, failure) -> plugin.runSync(() -> {
                        audit(player, "refuel", args[1], failure != null ? "FAILURE" : "SUCCESS",
                                failure == null ? "hours=" + hours + ", until=" + until :
                                        "failureType=" + failure.getClass().getSimpleName());
                        if (failure != null) plugin.messenger().sendRaw(sender, "minions.refuel-failed",
                                dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                        else plugin.messenger().sendRaw(sender, "minions.refueled",
                                dev.sourcecore.lang.Messenger.p("hours", hours));
                    }));
                }
                case "upgrade" -> {
                    if (args.length != 2) { usage(sender); return; }
                    service.upgrade(player.getUniqueId(), args[1]).whenComplete((level, failure) -> plugin.runSync(() -> {
                        audit(player, "upgrade", args[1], failure != null ? "FAILURE" : "SUCCESS",
                                failure == null ? "level=" + level : "failureType=" + failure.getClass().getSimpleName());
                        if (failure != null) plugin.messenger().sendRaw(sender, "minions.upgrade-failed", dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                        else plugin.messenger().sendRaw(sender, "minions.upgraded", dev.sourcecore.lang.Messenger.p("level", level));
                    }));
                }
                case "remove" -> {
                    if (args.length != 2) { usage(sender); return; }
                    service.remove(player.getUniqueId(), args[1])
                            .whenComplete((removed, failure) -> plugin.runSync(() -> {
                                audit(player, "remove", args[1], failure != null ? "FAILURE"
                                                : Boolean.TRUE.equals(removed) ? "SUCCESS" : "INFO",
                                        failure == null ? "removed=" + Boolean.TRUE.equals(removed)
                                                : "failureType=" + failure.getClass().getSimpleName());
                                if (failure != null) plugin.messenger().sendRaw(sender, "minions.remove-failed", dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                                else plugin.messenger().sendRaw(sender, Boolean.TRUE.equals(removed) ? "minions.removed" : "minions.not-found");
                            }));
                }
                default -> usage(sender);
            }
        }

        private void openMenu(Player player) {
            openMenu(player, 0);
        }

        private void openMenu(Player player, int page) {
            service.list(player.getUniqueId()).whenComplete((minions, failure) -> plugin.runSync(() -> {
                if (failure != null) {
                    plugin.messenger().sendRaw(player, "minions.query-failed", dev.sourcecore.lang.Messenger.p("detail", message(failure)));
                    return;
                }
                int pages = Math.max(1, (minions.size() + 20) / 21);
                new MinionMenu(player, minions, Math.max(0, Math.min(page, pages - 1))).open();
            }));
        }

        private final class MinionMenu extends Menu {
            private final List<MinionService.Minion> minions;
            private final int page;

            MinionMenu(Player viewer, List<MinionService.Minion> minions, int page) {
                super(plugin, viewer, 6);
                this.minions = minions;
                this.page = page;
            }

            @Override
            protected Component title() {
                return Component.text(plugin.messenger().plain(viewer, "minions.gui.title"));
            }

            @Override
            protected void build() {
                set(4, ItemBuilder.of(Material.BEACON)
                        .name(plugin.messenger().item(viewer, "minions.gui.count", dev.sourcecore.lang.Messenger.p("count", minions.size())))
                        .lore(List.of(plugin.messenger().item(viewer, "minions.gui.description"))).build(), null);
                int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
                int start = page * slots.length;
                int end = Math.min(minions.size(), start + slots.length);
                for (int index = start; index < end; index++) {
                    int i = index - start;
                    MinionService.Minion minion = minions.get(index);
                    Material material = minion.type() == MinionService.Type.MINER ? Material.IRON_PICKAXE : Material.WHEAT;
                    set(slots[i], ItemBuilder.of(material)
                            .name(plugin.messenger().item(viewer, "minions.gui.minion-name",
                                    dev.sourcecore.lang.Messenger.p("type", minion.type().name()),
                                    dev.sourcecore.lang.Messenger.p("id", minion.id().substring(0, 8))))
                            .lore(List.of(
                                    plugin.messenger().item(viewer, minion.enabled() ? "minions.gui.active" : "minions.gui.paused"),
                                    plugin.messenger().item(viewer, "minions.gui.production",
                                            dev.sourcecore.lang.Messenger.p("amount", minion.amountPerCycle()),
                                            dev.sourcecore.lang.Messenger.p("material", minion.type().output().name())),
                                    plugin.messenger().item(viewer, "minions.gui.location",
                                            dev.sourcecore.lang.Messenger.p("world", minion.world()),
                                            dev.sourcecore.lang.Messenger.p("x", minion.x()),
                                            dev.sourcecore.lang.Messenger.p("y", minion.y()),
                                            dev.sourcecore.lang.Messenger.p("z", minion.z())),
                                    plugin.messenger().item(viewer, "minions.gui.interval",
                                            dev.sourcecore.lang.Messenger.p("seconds", minion.intervalSeconds())),
                                    fuelLore(viewer, minion),
                                    plugin.messenger().item(viewer, "minions.storage",
                                            dev.sourcecore.lang.Messenger.p("stored", minion.storedAmount()),
                                            dev.sourcecore.lang.Messenger.p("capacity", minion.storageCapacity())),
                                    plugin.messenger().item(viewer, "minions.gui.toggle"),
                                    plugin.messenger().item(viewer, "minions.gui.upgrade"),
                                    plugin.messenger().item(viewer, "minions.gui.remove"))).build(), click -> {
                        if (service == null) return;
                        if (click.isMiddle()) {
                            service.upgrade(viewer.getUniqueId(), minion.id())
                                    .whenComplete((level, error) -> plugin.runSync(() -> {
                                        audit(viewer, "upgrade", minion.id(), error != null ? "FAILURE" : "SUCCESS",
                                                error == null ? "level=" + level + ", source=gui" : "failureType=" + error.getClass().getSimpleName());
                                        if (error != null) plugin.messenger().sendRaw(viewer, "minions.upgrade-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                        else plugin.messenger().sendRaw(viewer, "minions.upgraded", dev.sourcecore.lang.Messenger.p("level", level));
                                        refreshMenu(viewer, page);
                                    }));
                        } else if (click.isRight()) {
                            service.remove(viewer.getUniqueId(), minion.id())
                                    .whenComplete((removed, error) -> plugin.runSync(() -> {
                                        audit(viewer, "remove", minion.id(), error != null ? "FAILURE"
                                                        : Boolean.TRUE.equals(removed) ? "SUCCESS" : "INFO",
                                                error == null ? "removed=" + Boolean.TRUE.equals(removed) + ", source=gui"
                                                        : "failureType=" + error.getClass().getSimpleName());
                                        if (error != null) plugin.messenger().sendRaw(viewer, "minions.remove-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                        refreshMenu(viewer, page);
                                    }));
                        } else {
                            service.setEnabled(viewer.getUniqueId(), minion.id(), !minion.enabled())
                                    .whenComplete((changed, error) -> plugin.runSync(() -> {
                                        audit(viewer, minion.enabled() ? "pause" : "resume", minion.id(),
                                                error != null ? "FAILURE" : Boolean.TRUE.equals(changed) ? "SUCCESS" : "INFO",
                                                error == null ? "changed=" + Boolean.TRUE.equals(changed) + ", source=gui"
                                                        : "failureType=" + error.getClass().getSimpleName());
                                        if (error != null) plugin.messenger().sendRaw(viewer, "minions.status-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                        refreshMenu(viewer, page);
                                    }));
                        }
                    });
                }
                set(47, ItemBuilder.of(Material.IRON_PICKAXE)
                        .name(plugin.messenger().item(viewer, "minions.gui.create-miner"))
                        .lore(List.of(plugin.messenger().item(viewer, "minions.gui.miner-description"))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.MINER)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    audit(viewer, "create", "MINER", error != null ? "FAILURE" : "SUCCESS",
                                            error == null ? "minion=" + created.id() + ", source=gui" : "failureType=" + error.getClass().getSimpleName());
                                    if (error != null) plugin.messenger().sendRaw(viewer, "minions.purchase-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                    else plugin.messenger().sendRaw(viewer, "minions.miner-created", dev.sourcecore.lang.Messenger.p("id", created.id()));
                                    refreshMenu(viewer, page);
                                })); });
                set(51, ItemBuilder.of(Material.WHEAT)
                        .name(plugin.messenger().item(viewer, "minions.gui.create-farmer"))
                        .lore(List.of(plugin.messenger().item(viewer, "minions.gui.farmer-description"))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.FARMER)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    audit(viewer, "create", "FARMER", error != null ? "FAILURE" : "SUCCESS",
                                            error == null ? "minion=" + created.id() + ", source=gui" : "failureType=" + error.getClass().getSimpleName());
                                    if (error != null) plugin.messenger().sendRaw(viewer, "minions.purchase-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                    else plugin.messenger().sendRaw(viewer, "minions.farmer-created", dev.sourcecore.lang.Messenger.p("id", created.id()));
                                    refreshMenu(viewer, page);
                                })); });
                set(46, ItemBuilder.of(Material.OAK_LOG)
                        .name(plugin.messenger().item(viewer, "minions.gui.create-lumberjack"))
                        .lore(List.of(plugin.messenger().item(viewer, "minions.gui.lumberjack-description"))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.LUMBERJACK)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    audit(viewer, "create", "LUMBERJACK", error != null ? "FAILURE" : "SUCCESS",
                                            error == null ? "minion=" + created.id() + ", source=gui" : "failureType=" + error.getClass().getSimpleName());
                                    if (error != null) plugin.messenger().sendRaw(viewer, "minions.purchase-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                    else plugin.messenger().sendRaw(viewer, "minions.created", dev.sourcecore.lang.Messenger.p("type", "lumberjack"),
                                            dev.sourcecore.lang.Messenger.p("id", created.id()));
                                    refreshMenu(viewer, page);
                                })); });
                set(50, ItemBuilder.of(Material.FISHING_ROD)
                        .name(plugin.messenger().item(viewer, "minions.gui.create-fisher"))
                        .lore(List.of(plugin.messenger().item(viewer, "minions.gui.fisher-description"))).build(),
                        click -> { if (service == null) return; service.create(viewer, MinionService.Type.FISHER)
                                .whenComplete((created, error) -> plugin.runSync(() -> {
                                    audit(viewer, "create", "FISHER", error != null ? "FAILURE" : "SUCCESS",
                                            error == null ? "minion=" + created.id() + ", source=gui" : "failureType=" + error.getClass().getSimpleName());
                                    if (error != null) plugin.messenger().sendRaw(viewer, "minions.purchase-failed", dev.sourcecore.lang.Messenger.p("detail", message(error)));
                                    else plugin.messenger().sendRaw(viewer, "minions.created", dev.sourcecore.lang.Messenger.p("type", "fisher"),
                                            dev.sourcecore.lang.Messenger.p("id", created.id()));
                                    refreshMenu(viewer, page);
                                })); });
                int pages = Math.max(1, (minions.size() + slots.length - 1) / slots.length);
                if (page > 0) {
                    set(45, ItemBuilder.of(Material.ARROW).name(plugin.messenger().item(viewer, "minions.gui.previous-page")).build(),
                            click -> openMenu(viewer, page - 1));
                }
                set(49, ItemBuilder.of(Material.PAPER)
                        .name(plugin.messenger().item(viewer, "minions.gui.page",
                                dev.sourcecore.lang.Messenger.p("page", page + 1),
                                dev.sourcecore.lang.Messenger.p("pages", pages))).build(), null);
                if (page + 1 < pages) {
                    set(52, ItemBuilder.of(Material.ARROW).name(plugin.messenger().item(viewer, "minions.gui.next-page")).build(),
                            click -> openMenu(viewer, page + 1));
                }
                closeButton(53);
                fillEmpty();
            }
        }

        private net.kyori.adventure.text.Component fuelLore(Player viewer, MinionService.Minion minion) {
            if (!plugin.configs().get("minions.yml").getBoolean("fuel.enabled", false)) {
                return plugin.messenger().item(viewer, "minions.gui.fuel-unlimited");
            }
            long remainingMillis = Math.max(0L, minion.fuelUntil() - System.currentTimeMillis());
            if (remainingMillis <= 0L) return plugin.messenger().item(viewer, "minions.gui.fuel-empty");
            long hours = Math.max(1L, (remainingMillis + 3_599_999L) / 3_600_000L);
            return plugin.messenger().item(viewer, "minions.gui.fuel-hours",
                    dev.sourcecore.lang.Messenger.p("hours", hours));
        }

        private void refreshMenu(Player player, int page) {
            if (service != null && player.isOnline()) openMenu(player, page);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("place", "list", "pause", "resume", "collect", "refuel", "upgrade", "remove", "help"));
            if (args.length == 2 && args[0].equalsIgnoreCase("place")) {
                return filter(args[1], List.of("miner", "farmer", "lumberjack", "fisher"));
            }
            return List.of();
        }

        private String message(Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        }
    }
}
