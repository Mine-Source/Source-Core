package dev.sourcecore.module.guide;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.storage.PlayerData;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.UUID;

/** Guía interactiva para nuevos jugadores (/guide). El contenido se personaliza en menus.yml y en los idiomas. */
public final class GuideModule extends AbstractModule implements Listener {

    public GuideModule(SourceCorePlugin plugin) {
        super(plugin, "guide");
    }

    @Override
    protected void start() {
        listen(this);
        commands(new SimpleCommand(plugin, "guide", "sourcecore.guide", "guia") {
            @Override
            protected void run(CommandSender sender, String label, String[] args) {
                Player player = requirePlayer(sender);
                if (player != null) {
                    new GuideMenu(plugin, player).open();
                }
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!plugin.configs().get("menus.yml").getBoolean("guide.show-on-first-join", true)
                || !player.hasPermission("sourcecore.guide")) {
            return;
        }
        PlayerData data = plugin.players().get(player.getUniqueId());
        if (data == null || System.currentTimeMillis() - data.firstJoin() > 10_000L) {
            return;
        }
        UUID id = player.getUniqueId();
        later(() -> {
            Player online = Bukkit.getPlayer(id);
            if (online != null && online.isOnline()) {
                new GuideMenu(plugin, online).open();
            }
        }, 60L);
    }
}
