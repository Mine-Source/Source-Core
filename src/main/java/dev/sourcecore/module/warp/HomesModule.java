package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.gui.ConfirmMenu;
import dev.sourcecore.gui.admin.HomesMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.warp.HomeService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletionException;

/** Personal homes migrated into the shared SourceCore runtime and namespaced database. */
public final class HomesModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private HomeService service;
    private ServiceRegistry.RegistrationHandle registration;

    public HomesModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "homes";
    }

    @Override
    public Set<String> dependencies() {
        return Set.of();
    }

    @Override
    public void enable() {
        service = new HomeService(plugin);
        registration = plugin.services().register(HomeService.class, service, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new HomeCommand(), new SetHomeCommand(),
                new DeleteHomeCommand(), new RenameHomeCommand(), new BackCommand(),
                new SpawnCommand(), new SetSpawnCommand());
    }

    @Override
    public void reload() {
        // Home behavior reads the validated warps.yml values at request time.
    }

    @Override
    public void disable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof HomesMenu) {
                player.closeInventory();
            }
        }
        HandlerList.unregisterAll(this);
        plugin.commands().unregisterAll(id());
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        HomeService current = service;
        if (current != null) current.clearTransient(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        HomeService current = service;
        if (current == null || !plugin.modules().isActive("homes")) return;
        current.recordBack(event.getEntity().getUniqueId(), event.getEntity().getLocation(), "DEATH");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        HomeService current = service;
        if (current == null) return;
        Player player = event.getPlayer();
        if (!current.isTeleportPending(player.getUniqueId()) || current.isInternalTeleport(player.getUniqueId())
                || !plugin.modules().isActive("homes")) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null || from.getWorld() == null || to.getWorld() == null) return;
        if (!from.getWorld().equals(to.getWorld()) || from.distanceSquared(to) > 0.01) {
            current.cancelPendingTeleport(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        HomeService current = service;
        if (current == null || !plugin.modules().isActive("homes")) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || from.getWorld() == null || to.getWorld() == null) return;
        if (from.getWorld().equals(to.getWorld()) && from.distanceSquared(to) < 0.01) return;
        if (!current.isInternalTeleport(event.getPlayer().getUniqueId())) {
            current.cancelPendingTeleport(event.getPlayer().getUniqueId());
        }
        current.recordBack(event.getPlayer().getUniqueId(), from, event.getCause().name());
    }

    private final class HomeCommand extends SimpleCommand {
        private HomeCommand() {
            super(plugin, "home", "sourcecore.warp.home.use", "homes");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length == 0) {
                service.list(player.getUniqueId()).whenComplete((homes, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline() || service == null) return;
                    if (failure != null) plugin.messenger().error(player, "homes.operation-failed");
                    else {
                        HomeService.Home home = service.defaultHome(homes);
                        if (home == null) HomesMenu.openFor(plugin, player, service);
                        else service.teleport(player, home);
                    }
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("list")) {
                HomesMenu.openFor(plugin, player, service);
                return;
            }
            if (args[0].equalsIgnoreCase("favorite")) {
                if (args.length != 2) {
                    usage(sender);
                    return;
                }
                service.toggleFavorite(player.getUniqueId(), args[1]).whenComplete((changed, failure) ->
                        plugin.runSync(() -> {
                            if (failure != null) plugin.messenger().error(player, "homes.operation-failed");
                            else if (Boolean.TRUE.equals(changed)) {
                                if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                        "home.favorite", args[1], "SUCCESS", "Favorite state toggled.");
                                plugin.messenger().ok(player, "homes.favorite-toggled", Messenger.p("name", args[1]));
                            }
                            else plugin.messenger().error(player, "homes.not-found", Messenger.p("name", args[1]));
                        }));
                return;
            }
            service.find(player.getUniqueId(), args[0]).whenComplete((home, failure) -> plugin.runSync(() -> {
                if (!player.isOnline() || service == null) return;
                if (failure != null) plugin.messenger().error(player, "homes.operation-failed");
                else if (home == null) plugin.messenger().error(player, "homes.not-found", Messenger.p("name", args[0]));
                else service.teleport(player, home);
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player) || service == null) return List.of();
            if (args.length == 1) {
                List<String> options = new ArrayList<>(List.of("list", "favorite"));
                options.addAll(service.cachedNames(player.getUniqueId()));
                return filter(args[0], options);
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("favorite")) {
                return filter(args[1], service.cachedNames(player.getUniqueId()));
            }
            return List.of();
        }
    }

    private final class SpawnCommand extends SimpleCommand {
        private SpawnCommand() {
            super(plugin, "spawn", "sourcecore.warp.spawn.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 0) {
                usage(sender);
                return;
            }
            service.spawn(player);
        }
    }

    private final class SetSpawnCommand extends SimpleCommand {
        private SetSpawnCommand() {
            super(plugin, "setspawn", "sourcecore.warp.spawn.set");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length > 1) {
                usage(sender);
                return;
            }
            String key = args.length == 0 ? null : args[0];
            service.setSpawn(player, key).whenComplete((saved, failure) -> plugin.runSync(() -> {
                if (!player.isOnline()) return;
                if (failure != null) {
                    String detail = message(failure).toLowerCase(Locale.ROOT);
                    plugin.messenger().error(player, detail.contains("invalid") || detail.contains("current world")
                            ? "homes.spawn-invalid-key" : "homes.operation-failed");
                } else {
                    String target = key == null ? "world:" + player.getWorld().getUID() : key;
                    if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                            "spawn.set", target, "SUCCESS", "Spawn point updated.");
                    plugin.messenger().ok(player, "homes.spawn-set", Messenger.p("key", target));
                }
            }));
        }
    }

    private final class BackCommand extends SimpleCommand {
        private BackCommand() {
            super(plugin, "back", "sourcecore.warp.back.use", "return");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length > 1) {
                usage(sender);
                return;
            }
            int historyIndex = 1;
            if (args.length == 1) {
                try { historyIndex = Integer.parseInt(args[0]); }
                catch (NumberFormatException invalid) {
                    plugin.messenger().error(player, "homes.back-invalid-index");
                    return;
                }
            }
            service.back(player, historyIndex);
        }
    }

    private final class SetHomeCommand extends SimpleCommand {
        private SetHomeCommand() {
            super(plugin, "sethome", "sourcecore.warp.home.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length > 1) {
                usage(sender);
                return;
            }
            String name = args.length == 0 ? "home" : args[0];
            try {
                service.create(player, name).whenComplete((home, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline()) return;
                    if (failure != null) {
                        String detail = message(failure).toLowerCase(Locale.ROOT);
                        if (detail.contains("unique")) {
                            plugin.messenger().error(player, "homes.exists");
                        } else if (detail.contains("limit")) {
                            plugin.messenger().error(player, "homes.limit-reached");
                        } else if (detail.contains("world")) {
                            plugin.messenger().error(player, "homes.world-denied");
                        } else {
                            plugin.messenger().error(player, "homes.operation-failed");
                        }
                    } else {
                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                "home.create", home.id(), "SUCCESS", "name=" + home.name());
                        plugin.messenger().ok(player, "homes.created", Messenger.p("name", home.name()));
                    }
                }));
            } catch (IllegalArgumentException invalid) {
                plugin.messenger().error(player, "homes.invalid-name");
            }
        }
    }

    private final class DeleteHomeCommand extends SimpleCommand {
        private DeleteHomeCommand() {
            super(plugin, "delhome", "sourcecore.warp.home.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 1) {
                usage(sender);
                return;
            }
            service.find(player.getUniqueId(), args[0]).whenComplete((home, failure) -> plugin.runSync(() -> {
                if (!player.isOnline() || service == null) return;
                if (failure != null) {
                    plugin.messenger().error(player, "homes.operation-failed");
                    return;
                }
                if (home == null) {
                    plugin.messenger().error(player, "homes.not-found", Messenger.p("name", args[0]));
                    return;
                }
                new ConfirmMenu(plugin, player, "gui.homes.confirm-delete", () -> {
                    if (service == null) return;
                    service.delete(player.getUniqueId(), home.name()).whenComplete((deleted, deleteFailure) ->
                                plugin.runSync(() -> {
                                    if (!player.isOnline()) return;
                                    if (deleteFailure != null) plugin.messenger().error(player, "homes.operation-failed");
                                    else if (Boolean.TRUE.equals(deleted)) {
                                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                                "home.delete", home.id(), "SUCCESS", "name=" + home.name());
                                        plugin.messenger().ok(player, "homes.deleted", Messenger.p("name", home.name()));
                                    } else plugin.messenger().error(player, "homes.not-found", Messenger.p("name", home.name()));
                                }));
                }, () -> {
                    if (service != null) HomesMenu.openFor(plugin, player, service);
                }, Messenger.p("name", home.name())).open();
            }));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player) || service == null || args.length != 1) return List.of();
            return filter(args[0], service.cachedNames(player.getUniqueId()));
        }
    }

    private final class RenameHomeCommand extends SimpleCommand {
        private RenameHomeCommand() {
            super(plugin, "renamehome", "sourcecore.warp.home.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 2) {
                usage(sender);
                return;
            }
            try {
                service.rename(player.getUniqueId(), args[0], args[1]).whenComplete((renamed, failure) -> plugin.runSync(() -> {
                    if (!player.isOnline()) return;
                    if (failure != null) {
                        if (message(failure).toLowerCase(Locale.ROOT).contains("unique")) {
                            plugin.messenger().error(player, "homes.exists");
                        } else {
                            plugin.messenger().error(player, "homes.operation-failed");
                        }
                    } else if (Boolean.TRUE.equals(renamed)) {
                        if (plugin.audit() != null) plugin.audit().record(player.getUniqueId(), player.getName(),
                                "home.rename", args[0], "SUCCESS", "newName=" + args[1]);
                        plugin.messenger().ok(player, "homes.renamed", Messenger.p("name", args[1]));
                    } else plugin.messenger().error(player, "homes.not-found", Messenger.p("name", args[0]));
                }));
            } catch (IllegalArgumentException invalid) {
                plugin.messenger().error(player, "homes.invalid-name");
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player) || service == null || args.length != 1) return List.of();
            return filter(args[0], service.cachedNames(player.getUniqueId()));
        }
    }

    private static String message(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? "" : current.getMessage();
    }
}
