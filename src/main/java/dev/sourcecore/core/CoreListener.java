package dev.sourcecore.core;

import dev.sourcecore.SourceCorePlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Carga y descarga los datos de jugador y avisa del primer inicio a los administradores. */
public final class CoreListener implements Listener {

    private final SourceCorePlugin plugin;

    public CoreListener(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        boolean loaded = plugin.players().loadBlocking(event.getUniqueId(), event.getName());
        plugin.getLogger().info("[CI-DIAG] Pre-login " + event.getName() + " (" + event.getUniqueId()
                + "): loaded=" + loaded + ", result=" + event.getLoginResult());
        if (!loaded) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Component.text("SourceCore no pudo cargar tus datos. Inténtalo de nuevo en unos minutos."));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (plugin.players().ensure(player) == null) {
            plugin.getLogger().severe("[CI-DIAG] No hay una carga de datos válida para " + player.getName()
                    + " (" + player.getUniqueId() + "); cache=" + (plugin.players().get(player.getUniqueId()) != null)
                    + "; se rechaza la sesión para evitar sobrescribir preferencias persistentes.");
            player.kick(Component.text("SourceCore no pudo validar tus datos. Vuelve a conectarte."));
            return;
        }
        if (player.hasPermission("sourcecore.setup")
                && !plugin.configs().get("config.yml").getBoolean("setup-complete", false)) {
            Component message = plugin.messenger().component(player, "general.prefix")
                    .append(plugin.messenger().component(player, "system.first-start"))
                    .clickEvent(ClickEvent.runCommand("/sourcecore setup"))
                    .hoverEvent(HoverEvent.showText(plugin.messenger().component(player, "system.first-start-hover")));
            player.sendMessage(message);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        plugin.players().handleQuit(event.getPlayer());
        plugin.menus().forget(event.getPlayer().getUniqueId());
    }
}
