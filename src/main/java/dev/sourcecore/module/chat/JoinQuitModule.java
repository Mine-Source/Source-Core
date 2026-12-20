package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Permission-prioritized, per-player join/first-join/quit announcements migrated from SourceChat. */
public final class JoinQuitModule implements Module, Listener {
    private record Profile(String id, int priority, String permission, List<String> join,
                           List<String> firstJoin, List<String> quit,
                           Map<String, String> playerJoin, Map<String, String> playerQuit) { }

    private final SourceCorePlugin plugin;
    private volatile List<Profile> profiles = List.of();

    public JoinQuitModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "join-quit"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("joinquit.yml");
        var root = config.getConfigurationSection("profiles");
        List<Profile> loaded = new ArrayList<>();
        if (root != null) {
            for (String id : root.getKeys(false)) {
                if (!id.matches("[A-Za-z0-9_-]{1,32}")) continue;
                var section = root.getConfigurationSection(id);
                if (section == null) continue;
                loaded.add(new Profile(id, Math.max(-10_000, Math.min(10_000, section.getInt("priority", 0))),
                        clean(section.getString("permission", ""), 128),
                        lines(section.getStringList("join.messages")),
                        lines(section.getStringList("join.first-messages")),
                        lines(section.getStringList("quit.messages")),
                        playerMessages(section.getConfigurationSection("join.players")),
                        playerMessages(section.getConfigurationSection("quit.players"))));
            }
        }
        loaded.sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        profiles = List.copyOf(loaded);
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Profile profile = select(player);
        if (profile == null) return;
        String raw = profile.playerJoin().get(player.getName().toLowerCase(Locale.ROOT));
        if (raw == null) raw = !player.hasPlayedBefore() && !profile.firstJoin().isEmpty()
                ? random(profile.firstJoin()) : random(profile.join());
        if (raw != null) event.setJoinMessage(render(raw, player));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        Profile profile = select(player);
        if (profile == null) return;
        String raw = profile.playerQuit().getOrDefault(player.getName().toLowerCase(Locale.ROOT), random(profile.quit()));
        if (raw != null) event.setQuitMessage(render(raw, player));
    }

    private Profile select(Player player) {
        for (Profile profile : profiles) {
            if (profile.permission().isBlank() || player.hasPermission(profile.permission())) return profile;
            if (profile.permission().equalsIgnoreCase("sourcechat.joinquit.vip")
                    && (player.hasPermission("sourcechat.motd.vip") || player.hasPermission("sourcechat.welcome.vip"))) return profile;
            if (profile.permission().equalsIgnoreCase("sourcechat.joinquit.staff")
                    && (player.hasPermission("sourcechat.motd.staff") || player.hasPermission("sourcechat.welcome.staff"))) return profile;
        }
        return null;
    }

    private static String render(String raw, Player player) {
        String value = raw.replace("%player%", player.getName())
                .replace("%displayname%", ChatColor.stripColor(player.getDisplayName()))
                .replace("%online%", Integer.toString(Bukkit.getOnlinePlayers().size()));
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    private static List<String> lines(List<String> input) {
        return input == null ? List.of() : input.stream().filter(value -> value != null && !value.isBlank())
                .limit(100).map(value -> clean(value, 512)).toList();
    }

    private static Map<String, String> playerMessages(org.bukkit.configuration.ConfigurationSection section) {
        if (section == null) return Map.of();
        Map<String, String> result = new HashMap<>();
        for (String name : section.getKeys(false)) {
            String value = section.getString(name);
            if (name.length() <= 32 && value != null && !value.isBlank())
                result.put(name.toLowerCase(Locale.ROOT), clean(value, 512));
        }
        return Map.copyOf(result);
    }

    private static String random(List<String> values) {
        return values.isEmpty() ? null : values.get(ThreadLocalRandom.current().nextInt(values.size()));
    }

    private static String clean(String value, int max) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return safe.length() > max ? safe.substring(0, max) : safe;
    }
}
