package dev.sourcecore.gui.admin;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.util.Durations;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.lang.management.ManagementFactory;

/** Información general del servidor. */
public final class ServerInfoMenu extends Menu {

    public ServerInfoMenu(SourceCorePlugin plugin, Player viewer) {
        super(plugin, viewer, 4);
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.server.title");
    }

    @Override
    protected void build() {
        fillEmpty();
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        set(10, icon(Material.GRASS_BLOCK, "gui.server.software", Messenger.p("name", Bukkit.getName()),
                Messenger.p("version", Bukkit.getVersion()), Messenger.p("minecraft", Bukkit.getMinecraftVersion())));
        set(11, icon(Material.COAL, "gui.server.java", Messenger.p("version", System.getProperty("java.version")),
                Messenger.p("vendor", String.valueOf(System.getProperty("java.vendor")))));
        set(12, icon(Material.CLOCK, "gui.server.uptime", Messenger.p("uptime", Durations.format(uptime / 1000L))));
        set(13, icon(Material.PLAYER_HEAD, "gui.server.players", Messenger.p("online", Bukkit.getOnlinePlayers().size()),
                Messenger.p("max", Bukkit.getMaxPlayers())));
        set(14, icon(Material.FILLED_MAP, "gui.server.worlds", Messenger.p("count", Bukkit.getWorlds().size())));
        set(15, icon(Material.BOOKSHELF, "gui.server.plugins", Messenger.p("count", Bukkit.getPluginManager().getPlugins().length)));
        set(16, icon(Material.REDSTONE_TORCH, "gui.server.sourcecore", Messenger.p("version", plugin.getPluginMeta().getVersion()),
                Messenger.p("language", plugin.localization().defaultLanguage())));
        backButton(27, () -> new DashboardMenu(plugin, viewer));
        closeButton(31);
    }
}
