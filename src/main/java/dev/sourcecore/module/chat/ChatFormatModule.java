package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import org.bukkit.Bukkit;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Permission/world-prioritized chat formatting migrated from SourceChat. */
@SuppressWarnings("deprecation")
public final class ChatFormatModule implements Module, Listener {
    private record Format(String permission, Set<String> worlds, int priority, String pattern) { }

    private final SourceCorePlugin plugin;
    private volatile boolean enabled;
    private volatile String fallback = "&7{player} &8» &f{message}";
    private volatile List<Format> formats = List.of();

    public ChatFormatModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "chat-format"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("chat.yml");
        enabled = config.getBoolean("format.enabled", true);
        fallback = bounded(config.getString("format.default", "&7{player} &8» &f{message}"), 256);
        ConfigurationSection section = config.getConfigurationSection("format.profiles");
        List<Format> loaded = new ArrayList<>();
        if (section != null) {
            for (String key : section.getKeys(false).stream().limit(100).toList()) {
                ConfigurationSection profile = section.getConfigurationSection(key);
                if (profile == null) continue;
                String permission = bounded(profile.getString("permission", ""), 128);
                String pattern = bounded(profile.getString("format", fallback), 2048);
                if (!(pattern.contains("{player}") || pattern.contains("<player>"))\n                        || !(pattern.contains("{message}") || pattern.contains("<message>"))) continue;
                loaded.add(new Format(permission, Set.copyOf(profile.getStringList("worlds")),
                        Math.max(-10_000, Math.min(10_000, profile.getInt("priority", 0))), pattern));
            }
        }
        loaded.sort(Comparator.comparingInt(Format::priority).reversed());
        formats = List.copyOf(loaded);
    }

    @Override
    public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!enabled) return;
        Player player = event.getPlayer();
        String world = player.getWorld().getName();
        String pattern = fallback;
        for (Format format : formats) {
            if (!format.worlds().isEmpty() && !format.worlds().contains(world)) continue;
            if (!format.permission().isBlank() && !player.hasPermission(format.permission())) continue;
            pattern = format.pattern();
            break;
        }
        // Escape literal percent signs before inserting Bukkit's two format placeholders.
        String escaped = pattern.replace("%", "%%");
        if (escaped.indexOf('<') >= 0) {
            var component = MiniMessage.miniMessage().deserialize(escaped,
                    Placeholder.unparsed("channel", ""),
                    Placeholder.unparsed("prefix", ""),
                    Placeholder.unparsed("tag", ""),
                    Placeholder.unparsed("player", "%1$s"),
                    Placeholder.unparsed("displayname", "%1$s"),
                    Placeholder.unparsed("message", "%2$s"));
            event.setFormat(LegacyComponentSerializer.legacySection().serialize(component));
        } else {
            String safe = escaped.replace("{player}", "%1$s")
                    .replace("{message}", "%2$s");
            event.setFormat(ChatColor.translateAlternateColorCodes('&', safe));
        }
    }

    private static String bounded(String value, int maximum) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return clean.length() > maximum ? clean.substring(0, maximum) : clean;
    }
}
