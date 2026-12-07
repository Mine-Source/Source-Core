package dev.sourcecore.module.guide;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.storage.PlayerData;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.UUID;

/** Guía interactiva para nuevos jugadores (/guide). El contenido se personaliza en menus.yml y en los idiomas. */
public final class GuideModule extends AbstractModule implements Listener {

    private final NamespacedKey guideSeenKey;

    public GuideModule(SourceCorePlugin plugin) {
        super(plugin, "guide");
        this.guideSeenKey = new NamespacedKey(plugin, "guide_seen");
    }

    private void openGuide(Player player, boolean markSeen) {
        new GuideMenu(plugin, player).open();
        if (markSeen) {
            player.getPersistentDataContainer().set(guideSeenKey, PersistentDataType.BYTE, (byte) 1);
        }
    }

    @Override
    protected void start() {
        listen(this);
        commands(new SimpleCommand(plugin, "guide", "sourcecore.guide", "guia") {
            @Override
            protected void run(CommandSender sender, String label, String[] args) {
                Player player = requirePlayer(sender);
                if (player != null) {
                    openGuide(player, true);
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
        long now = System.currentTimeMillis();
        long firstJoin = data == null ? 0L : data.firstJoin();
        if (firstJoin <= 0L || now < firstJoin || now - firstJoin > 10_000L
                || player.getPersistentDataContainer().has(guideSeenKey, PersistentDataType.BYTE)) {
            return;
        }
        UUID id = player.getUniqueId();
        later(() -> {
            Player online = Bukkit.getPlayer(id);
            if (online != null && online.isOnline()
                    && !online.getPersistentDataContainer().has(guideSeenKey, PersistentDataType.BYTE)) {
                openGuide(online, true);
            }
        }, 60L);
    }
}
