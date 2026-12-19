package dev.sourcecore.module.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.admin.CoreProtectService;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.gui.admin.CoreProtectHistoryMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Set;

/** Optional, read-only CoreProtect history integration through its public API. */
public final class CoreProtectModule implements Module {
    private final SourceCorePlugin plugin;
    private CoreProtectService service;
    private ServiceRegistry.RegistrationHandle registration;

    public CoreProtectModule(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String id() { return "coreprotect"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        detectProvider();
        plugin.commands().register(id(), new CoreHistoryCommand());
    }

    @Override
    public void reload() {
        detectProvider();
    }

    @Override
    public void disable() {
        plugin.commands().unregisterAll(id());
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
    }

    private void detectProvider() {
        if (registration != null) {
            registration.close();
            registration = null;
        }
        service = null;
        Plugin provider = Bukkit.getPluginManager().getPlugin("CoreProtect");
        if (provider == null || !provider.isEnabled()) {
            plugin.getLogger().info("CoreProtect history is disabled: optional CoreProtect plugin not found.");
            return;
        }
        try {
            ClassLoader loader = provider.getClass().getClassLoader();
            Class<?> apiType = Class.forName("net.coreprotect.CoreProtectAPI", true, loader);
            Object api = provider.getClass().getMethod("getAPI").invoke(provider);
            boolean enabled = (boolean) apiType.getMethod("isEnabled").invoke(api);
            int version = (int) apiType.getMethod("APIVersion").invoke(api);
            if (!enabled || version < 13) {
                throw new IllegalStateException("CoreProtect public API v13 or newer is required.");
            }
            service = new CoreProtectService(plugin, api, apiType, loader);
            registration = plugin.services().register(CoreProtectService.class, service, id());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            plugin.getLogger().warning("CoreProtect history is unavailable: " + failure.getMessage());
            service = null;
        }
    }

    private final class CoreHistoryCommand extends SimpleCommand {
        private CoreHistoryCommand() {
            super(plugin, "corehistory", "sourcecore.admin.coreprotect");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (!(sender instanceof Player viewer)) {
                sender.sendMessage(Component.text("Este comando solo puede usarse dentro del juego.", NamedTextColor.RED));
                return;
            }
            if (args.length != 1) {
                viewer.sendMessage(Component.text("Uso: /corehistory <jugador>", NamedTextColor.YELLOW));
                return;
            }
            CoreProtectService current = service;
            if (current == null) {
                viewer.sendMessage(Component.text("CoreProtect no está instalado, activo o no ofrece la API v13.", NamedTextColor.RED));
                return;
            }
            plugin.api().economy().player(args[0]).whenComplete((target, lookupFailure) -> plugin.runSync(() -> {
                if (!viewer.isOnline()) return;
                if (lookupFailure != null || target == null || target.isEmpty()) {
                    viewer.sendMessage(Component.text("No se encontró ese jugador en el historial de SourceCore.", NamedTextColor.RED));
                    return;
                }
                var player = target.get();
                current.playerHistory(player.uuid(), player.name()).whenComplete((rows, failure) -> plugin.runSync(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) {
                        viewer.sendMessage(Component.text("No se pudo consultar el historial de CoreProtect.", NamedTextColor.RED));
                        plugin.getLogger().warning("CoreProtect lookup failed for " + player.uuid() + ": " + failure.getMessage());
                        return;
                    }
                    new CoreProtectHistoryMenu(plugin, viewer, player.name(), rows).open();
                }));
            }));
        }
    }
}
