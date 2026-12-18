package dev.sourcecore.module.cosmetics;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.cosmetics.CosmeticService;
import dev.sourcecore.cosmetics.CosmeticsMenu;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Unified cosmetics module; purchases use the shared economy and all ownership lives in SourceCore SQLite. */
public final class CosmeticsModule implements Module {
    private final SourceCorePlugin plugin;
    private CosmeticService service;

    public CosmeticsModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "cosmetics"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        service = new CosmeticService(plugin);
        service.start();
        plugin.services().register(CosmeticService.class, service, id());
        plugin.commands().register(id(), new CosmeticsCommand());
    }

    @Override
    public void reload() {
        if (service != null) service.reload();
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        plugin.services().unregisterOwner(id());
        if (service != null) service.stop();
        service = null;
    }

    private final class CosmeticsCommand extends SimpleCommand {
        private CosmeticsCommand() {
            super(plugin, "cosmetics", "sourcecore.cosmetics.use");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
                if (!sender.hasPermission("sourcecore.cosmetics.admin")) {
                    plugin.messenger().error(sender, "errors.no-permission");
                    return;
                }
                service.reload();
                plugin.messenger().ok(sender, "cosmetics.reloaded");
                return;
            }
            if (!(sender instanceof Player player)) {
                plugin.messenger().error(sender, "errors.player-only");
                return;
            }
            if (args.length > 0) {
                plugin.messenger().send(player, "cosmetics.usage");
                return;
            }
            new CosmeticsMenu(plugin, service, player).open();
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1 && sender.hasPermission("sourcecore.cosmetics.admin")) {
                return filter(args[0], List.of("reload"));
            }
            return List.of();
        }
    }
}
