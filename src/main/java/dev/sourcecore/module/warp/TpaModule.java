package dev.sourcecore.module.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.warp.TpaService;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Request/accept/deny layer for player-to-player teleports. */
public final class TpaModule implements Module, Listener {
    private final SourceCorePlugin plugin;
    private TpaService service;
    private ServiceRegistry.RegistrationHandle registration;

    public TpaModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "tpa";
    }

    @Override
    public Set<String> dependencies() {
        return Set.of("homes");
    }

    @Override
    public void enable() {
        service = new TpaService(plugin);
        service.start();
        registration = plugin.services().register(TpaService.class, service, id());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.commands().register(id(), new TpaCommand(), new TpaHereCommand(),
                new TpaAcceptCommand(), new TpaDenyCommand(), new TpaCancelCommand());
    }

    @Override
    public void reload() {
        // Expiry and cooldown settings are read when each request is created.
    }

    @Override
    public void disable() {
        org.bukkit.event.HandlerList.unregisterAll(this);
        plugin.commands().unregisterAll(id());
        if (service != null) service.stop();
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (service != null) service.onQuit(event.getPlayer());
    }

    private final class TpaCommand extends SimpleCommand {
        private TpaCommand() {
            super(plugin, "tpa", "sourcecore.warp.tpa.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player requester = requirePlayer(sender);
            if (requester == null || service == null) return;
            if (args.length != 1) {
                usage(sender);
                return;
            }
            Player target = findOnline(sender, args[0]);
            if (target != null) service.request(requester, target, false);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player) || args.length != 1) return List.of();
            return filter(args[0], Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player) && player.canSee(target))
                    .map(Player::getName).collect(Collectors.toList()));
        }
    }

    private final class TpaHereCommand extends SimpleCommand {
        private TpaHereCommand() {
            super(plugin, "tpahere", "sourcecore.warp.tpa.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player requester = requirePlayer(sender);
            if (requester == null || service == null) return;
            if (args.length != 1) {
                usage(sender);
                return;
            }
            Player target = findOnline(sender, args[0]);
            if (target != null) service.request(requester, target, true);
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player) || args.length != 1) return List.of();
            return filter(args[0], Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player) && player.canSee(target))
                    .map(Player::getName).collect(Collectors.toList()));
        }
    }

    private final class TpaAcceptCommand extends SimpleCommand {
        private TpaAcceptCommand() {
            super(plugin, "tpaccept", "sourcecore.warp.tpa.accept");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 0) {
                usage(sender);
                return;
            }
            service.accept(player);
        }
    }

    private final class TpaDenyCommand extends SimpleCommand {
        private TpaDenyCommand() {
            super(plugin, "tpdeny", "sourcecore.warp.tpa.accept");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 0) {
                usage(sender);
                return;
            }
            service.deny(player);
        }
    }

    private final class TpaCancelCommand extends SimpleCommand {
        private TpaCancelCommand() {
            super(plugin, "tpcancel", "sourcecore.warp.tpa.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player == null || service == null) return;
            if (args.length != 0) {
                usage(sender);
                return;
            }
            service.cancel(player);
        }
    }
}
