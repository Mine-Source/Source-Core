package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.Module;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Private player welcome messages migrated from SourceChat MOTD profiles. */
public final class MotdModule implements Module, Listener {
    private record Profile(String id, int priority, String permission, List<String> messages,
                           String title, String subtitle, int fadeIn, int stay, int fadeOut,
                           String actionbar, String bossText, String bossColor, String bossOverlay,
                           int bossSeconds, String sound, String toastIcon, String toastFrame, String toastTitle, String toastDescription, List<String> commands) { }

    private final SourceCorePlugin plugin;
    private final MotdToastService toastService;
    private volatile boolean toastsEnabled = true;
    private volatile List<Profile> profiles = List.of();
    private volatile boolean commandsEnabled;
    private volatile int animationSeconds = 5;
    private final Map<UUID, BossBar> activeBars = new ConcurrentHashMap<>();
    private final Map<UUID, Set<BukkitTask>> animationTasks = new ConcurrentHashMap<>();

    public MotdModule(SourceCorePlugin plugin) { this.plugin = plugin; this.toastService = new MotdToastService(plugin); }

    @Override public String id() { return "motd"; }
    @Override public Set<String> dependencies() { return Set.of("chat"); }

    @Override
    public void enable() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void reload() {
        var config = plugin.configs().get("motd.yml");
        commandsEnabled = config.getBoolean("commands.enabled", false);
        toastsEnabled = config.getBoolean("toasts.enabled", true);
        animationSeconds = clamp(config.getInt("animation-seconds", 5), 1, 30);
        ConfigurationSection root = config.getConfigurationSection("profiles");
        List<Profile> loaded = new ArrayList<>();
        if (root != null) {
            for (String id : root.getKeys(false).stream().limit(100).toList()) {
                if (!id.matches("[A-Za-z0-9_-]{1,32}")) continue;
                ConfigurationSection section = root.getConfigurationSection(id);
                if (section == null) continue;
                ConfigurationSection title = section.getConfigurationSection("title");
                ConfigurationSection boss = section.getConfigurationSection("bossbar");
                List<String> messages = section.getStringList("messages").stream()
                        .filter(value -> value != null && !value.isBlank()).limit(100)
                        .map(value -> bounded(value, 2048)).toList();
                loaded.add(new Profile(id, clamp(section.getInt("priority", 0), -10_000, 10_000),
                        bounded(section.getString("permission", ""), 128), messages,
                        bounded(title == null ? "" : title.getString("title", ""), 2048),
                        bounded(title == null ? "" : title.getString("subtitle", ""), 2048),
                        clamp(title == null ? 10 : title.getInt("fade-in", 10), 0, 1200),
                        clamp(title == null ? 50 : title.getInt("stay", 50), 0, 1200),
                        clamp(title == null ? 20 : title.getInt("fade-out", 20), 0, 1200),
                        bounded(section.getString("actionbar", ""), 2048),
                        bounded(boss == null ? "" : boss.getString("text", ""), 2048),
                        bounded(boss == null ? "PURPLE" : boss.getString("color", "PURPLE"), 32),
                        bounded(boss == null ? "PROGRESS" : boss.getString("overlay", "PROGRESS"), 32),
                        clamp(boss == null ? 6 : boss.getInt("seconds", 6), 1, 120),
                        bounded(section.getString("sound", ""), 128),
                        bounded(section.getString("toast.icon", "PLAYER_HEAD"), 64),
                        bounded(section.getString("toast.frame", "goal"), 32),
                        bounded(section.getString("toast.title", ""), 512),
                        bounded(section.getString("toast.description", ""), 512),
                        section.getStringList("commands").stream().filter(value -> value != null && !value.isBlank())
                                .limit(20).map(value -> bounded(value, 128)).toList()));
            }
        }
        loaded.sort(Comparator.comparingInt(Profile::priority).reversed());
        profiles = List.copyOf(loaded);
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
        animationTasks.values().forEach(tasks -> tasks.forEach(BukkitTask::cancel));
        animationTasks.clear();
        toastService.shutdown();
        for (BossBar bar : activeBars.values()) bar.removeAll();
        activeBars.clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Profile profile = select(player);
        if (profile == null) return;
        for (String message : profile.messages()) player.sendMessage(render(player, message));
        if (!profile.title().isBlank() || !profile.subtitle().isBlank()) sendTitle(player, profile);
        if (!profile.actionbar().isBlank()) sendActionbar(player, profile.actionbar());
        if (!profile.bossText().isBlank()) showBossBar(player, profile);
        if (!profile.sound().isBlank()) playSound(player, profile.sound());
        if (!profile.toastTitle().isBlank()) {
            toastService.send(player, profile.toastIcon(), profile.toastFrame(), render(player, profile.toastTitle()),
                    render(player, profile.toastDescription()), toastsEnabled);
        }
        if (commandsEnabled && !profile.commands().isEmpty()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!player.isOnline()) return;
                for (String raw : profile.commands()) {
                    String command = raw.trim().replace("%player%", player.getName())
                            .replace("%world%", player.getWorld().getName());
                    if (!safePlayerCommand(command)) continue;
                    player.performCommand(command);
                }
            }, 1L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        cancelAnimations(id);
        BossBar bar = activeBars.remove(id);
        if (bar != null) bar.removePlayer(event.getPlayer());
    }

    private Profile select(Player player) {
        for (Profile profile : profiles) {
            if (profile.permission().isBlank() || player.hasPermission(profile.permission())) return profile;
        }
        return null;
    }

    private Component render(Player player, String raw) {
        return render(player, raw, "0.00");
    }

    private Component render(Player player, String raw, String phase) {
        if (raw == null || raw.isBlank()) return Component.empty();
        String prepared = raw.replace("{phase}", phase);
        if (!prepared.contains("<")) return LegacyComponentSerializer.legacyAmpersand().deserialize(prepared);
        return MiniMessage.miniMessage().deserialize(prepared,
                Placeholder.unparsed("player", player.getName()),
                Placeholder.unparsed("displayname", player.getDisplayName()),
                Placeholder.unparsed("online", Integer.toString(Bukkit.getOnlinePlayers().size())),
                Placeholder.unparsed("world", player.getWorld().getName()),
                Placeholder.unparsed("phase", phase));
    }

    private String legacy(Player player, String raw) {
        return legacy(player, raw, "0.00");
    }

    private String legacy(Player player, String raw, String phase) {
        return LegacyComponentSerializer.legacySection().serialize(render(player, raw, phase));
    }

    private void sendTitle(Player player, Profile profile) {
        boolean animated = profile.title().contains("{phase}") || profile.subtitle().contains("{phase}");
        if (!animated) {
            player.sendTitle(legacy(player, profile.title()), legacy(player, profile.subtitle()),
                    profile.fadeIn(), profile.stay(), profile.fadeOut());
            return;
        }
        int frames = Math.max(1, (profile.fadeIn() + profile.stay()) / 4);
        int[] frame = {0};
        BukkitTask[] reference = new BukkitTask[1];
        reference[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!player.isOnline()) {
                untrack(player.getUniqueId(), reference[0]);
                reference[0].cancel();
                return;
            }
            int current = frame[0];
            String phase = phase(current * 2);
            boolean last = current >= frames;
            player.sendTitle(legacy(player, profile.title(), phase), legacy(player, profile.subtitle(), phase),
                    current == 0 ? Math.min(profile.fadeIn(), 6) : 0, 8, last ? profile.fadeOut() : 0);
            if (last) {
                untrack(player.getUniqueId(), reference[0]);
                reference[0].cancel();
            } else frame[0]++;
        }, 0L, 4L);
        track(player.getUniqueId(), reference[0]);
    }

    private void sendActionbar(Player player, String raw) {
        if (!raw.contains("{phase}")) {
            player.sendActionBar(render(player, raw));
            return;
        }
        int frames = animationSeconds * 10;
        int[] frame = {0};
        BukkitTask[] reference = new BukkitTask[1];
        reference[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!player.isOnline() || frame[0] >= frames) {
                untrack(player.getUniqueId(), reference[0]);
                reference[0].cancel();
                return;
            }
            player.sendActionBar(render(player, raw, phase(frame[0]++)));
        }, 0L, 2L);
        track(player.getUniqueId(), reference[0]);
    }

    private void track(UUID player, BukkitTask task) {
        animationTasks.computeIfAbsent(player, ignored -> ConcurrentHashMap.newKeySet()).add(task);
    }

    private void untrack(UUID player, BukkitTask task) {
        if (task == null) return;
        Set<BukkitTask> tasks = animationTasks.get(player);
        if (tasks == null) return;
        tasks.remove(task);
        if (tasks.isEmpty()) animationTasks.remove(player, tasks);
    }

    private void cancelAnimations(UUID player) {
        Set<BukkitTask> tasks = animationTasks.remove(player);
        if (tasks != null) tasks.forEach(BukkitTask::cancel);
    }

    private static String phase(int frame) {
        double value = ((frame * 0.08) % 2.0) - 1.0;
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private void showBossBar(Player player, Profile profile) {
        BarColor color;
        BarStyle style;
        try { color = BarColor.valueOf(profile.bossColor().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { color = BarColor.PURPLE; }
        style = switch (profile.bossOverlay().toUpperCase(Locale.ROOT)) {
            case "NOTCHED_6", "SEGMENTED_6" -> BarStyle.SEGMENTED_6;
            case "NOTCHED_10", "SEGMENTED_10" -> BarStyle.SEGMENTED_10;
            case "NOTCHED_12", "SEGMENTED_12" -> BarStyle.SEGMENTED_12;
            case "NOTCHED_20", "SEGMENTED_20" -> BarStyle.SEGMENTED_20;
            case "PROGRESS", "SOLID" -> BarStyle.SOLID;
            default -> BarStyle.SOLID;
        };
        BossBar bar = Bukkit.createBossBar(legacy(player, profile.bossText()), color, style);
        bar.setProgress(1.0);
        bar.addPlayer(player);
        activeBars.put(player.getUniqueId(), bar);
        int total = profile.bossSeconds() * 20;
        int[] remaining = {total};
        int[] frame = {0};
        BukkitTask[] reference = new BukkitTask[1];
        reference[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            remaining[0] -= 5;
            if (!player.isOnline() || remaining[0] <= 0) {
                bar.removePlayer(player);
                activeBars.remove(player.getUniqueId(), bar);
                untrack(player.getUniqueId(), reference[0]);
                reference[0].cancel();
                return;
            }
            bar.setProgress(Math.max(0.0, Math.min(1.0, remaining[0] / (double) total)));
            if (profile.bossText().contains("{phase}")) {
                bar.setTitle(legacy(player, profile.bossText(), phase(frame[0]++)));
            }
        }, 5L, 5L);
        track(player.getUniqueId(), reference[0]);
    }

    private static void playSound(Player player, String raw) {
        String name = raw.trim().toUpperCase(Locale.ROOT).replace(':', '_').replace('.', '_');
        if (name.startsWith("MINECRAFT_")) name = name.substring("MINECRAFT_".length());
        try { player.playSound(player.getLocation(), Sound.valueOf(name), 1.0f, 1.0f); }
        catch (IllegalArgumentException ignored) { }
    }

    private static boolean safePlayerCommand(String command) {
        if (command.isBlank() || command.length() > 128 || command.startsWith("/")
                || command.contains(";") || command.indexOf('\n') >= 0
                || command.indexOf('\r') >= 0 || command.indexOf('\t') >= 0) return false;
        return command.matches("[A-Za-z0-9_:-]+(?: +[A-Za-z0-9_./:-]+)*");
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String bounded(String value, int maximum) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        return clean.length() > maximum ? clean.substring(0, maximum) : clean;
    }
}
