package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** Bounded chat/title/actionbar/bossbar announcements; configured console commands are never executed. */
public final class AnnouncementsModule extends AbstractModule {
    private static final int MAX_GROUPS = 16;
    private static final int MAX_MESSAGES_PER_GROUP = 200;
    private static final long MAX_FILE_BYTES = 1_048_576L;

    private record Announcement(String id, boolean enabled, List<String> chat, String title,
                                String subtitle, String actionbar, String bossbar, String bossColor,
                                String bossOverlay, int bossSeconds, String sound, float soundVolume,
                                float soundPitch, String permission, List<String> worlds, Set<String> exclude,
                                int minPlayers, int maxPlayers, int priority, int fadeIn, int stay, int fadeOut) { }

    private static final class Group {
        private String id;
        private boolean enabled;
        private int interval;
        private int startDelay;
        private boolean random;
        private int minPlayers;
        private String permission;
        private List<String> worlds;
        private List<Announcement> messages;
        private int index;
        private String category;
    }

    private final List<BukkitTask> groupTasks = new ArrayList<>();
    private final Set<BossBar> activeBars = new HashSet<>();
    private final File directory;

    public AnnouncementsModule(SourceCorePlugin plugin) {
        super(plugin, "announcements");
        directory = new File(plugin.getDataFolder(), "announcements");
    }

    @Override
    protected void start() {
        commands(new AnnouncementsCommand());
        reloadGroups();
    }

    @Override
    public void reload() {
        reloadGroups();
    }

    @Override
    protected void stop() {
        for (BukkitTask task : groupTasks) cancelTask(task);
        groupTasks.clear();
        for (BossBar bar : activeBars) bar.removeAll();
        activeBars.clear();
    }

    private void reloadGroups() {
        for (BukkitTask task : groupTasks) cancelTask(task);
        groupTasks.clear();
        for (BossBar bar : activeBars) bar.removeAll();
        activeBars.clear();
        if (!directory.exists() && !directory.mkdirs()) {
            plugin.getLogger().warning("No se pudo crear la carpeta announcements/.");
            return;
        }
        if (Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory()) {
            plugin.getLogger().warning("La carpeta announcements/ no es segura; el módulo no cargará archivos.");
            return;
        }
        importLegacyGroups();
        File defaultFile = new File(directory, "server.yml");
        if (!defaultFile.exists()) {
            try { plugin.saveResource("announcements/server.yml", false); }
            catch (IllegalArgumentException missingResource) {
                plugin.getLogger().warning("No existe el recurso announcements/server.yml.");
            }
        }
        File[] files = directory.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null) return;
        java.util.Arrays.sort(files, Comparator.comparing(File::getName));
        int groups = 0;
        for (File file : files) {
            if (groups >= MAX_GROUPS) {
                plugin.getLogger().warning("Se alcanzó el límite de " + MAX_GROUPS + " grupos de anuncios.");
                break;
            }
            Group group = readGroup(file);
            if (group == null) continue;
            groups++;
            if (!group.enabled || group.messages.isEmpty()) continue;
            long delay = group.startDelay * 20L;
            long interval = group.interval * 20L;
            groupTasks.add(repeat(() -> deliverNext(group), delay, interval));
        }
    }


    private void importLegacyGroups() {
        java.nio.file.Path marker = directory.toPath().resolve("legacy-import-v1.done");
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) return;
        java.nio.file.Path legacy = plugin.getDataFolder().toPath().getParent()
                .resolve("SourceChat").resolve("announcements");
        if (Files.isSymbolicLink(legacy) || !Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.writeString(marker, "no legacy announcement directory found"); }
            catch (IOException failure) { plugin.getLogger().warning("No se pudo guardar el marcador de migración de anuncios."); }
            return;
        }
        File[] legacyFiles = legacy.toFile().listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (legacyFiles == null) return;
        java.util.Arrays.sort(legacyFiles, Comparator.comparing(File::getName));
        int copied = 0;
        boolean importFailed = false;
        for (File source : legacyFiles) {
            if (copied >= MAX_GROUPS || Files.isSymbolicLink(source.toPath())
                    || !source.isFile() || source.length() <= 0 || source.length() > MAX_FILE_BYTES
                    || !source.getName().matches("[A-Za-z0-9_-]{1,32}\\.yml")) continue;
            java.nio.file.Path target = directory.toPath().resolve(source.getName()).normalize();
            if (!target.getParent().equals(directory.toPath().normalize()) || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue;
            try {
                Files.copy(source.toPath(), target);
                copied++;
            } catch (IOException failure) {
                importFailed = true;
                plugin.getLogger().warning("No se pudo importar el anuncio legado " + source.getName() + ": " + failure.getMessage());
            }
        }
        if (importFailed) return;
        try {
            Files.writeString(marker, "copied=" + copied);
            if (copied > 0) plugin.getLogger().info("Se importaron " + copied
                    + " grupos de anuncios de SourceChat sin modificar los archivos originales.");
        } catch (IOException failure) {
            plugin.getLogger().warning("No se pudo guardar el marcador de migración de anuncios; los archivos existentes no se sobrescribirán.");
        }
    }

    private Group readGroup(File file) {
        String name = file.getName().substring(0, file.getName().length() - 4).toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]{1,32}") || Files.isSymbolicLink(file.toPath())
                || !file.isFile() || file.length() <= 0 || file.length() > MAX_FILE_BYTES) {
            plugin.getLogger().warning("Grupo de anuncios rechazado por nombre, tipo o tamaño: " + file.getName());
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
            plugin.getLogger().warning("No se pudo cargar " + file.getName() + ": " + failure.getMessage());
            return null;
        }
        ConfigurationSection config = yaml.getConfigurationSection("group");
        Group group = new Group();
        group.id = name;
        group.enabled = config == null || config.getBoolean("enabled", true);
        group.interval = bounded(config == null ? 120 : config.getInt("interval", 120), 10, 86_400);
        group.startDelay = bounded(config == null ? 30 : config.getInt("start-delay", 30), 1, 86_400);
        group.random = config != null && config.getBoolean("random", false);
        group.minPlayers = bounded(config == null ? 1 : config.getInt("min-players", 1), 0, 1_000);
        group.permission = safePermission(config == null ? "" : config.getString("permission", ""));
        if (group.permission == null) {
            group.enabled = false;
            plugin.getLogger().warning("Grupo de anuncios desactivado por permiso inválido: " + file.getName());
            return group;
        }
        group.category = bounded(config == null ? "general" : config.getString("category", "general"), 32);
        group.worlds = boundedList(config == null ? List.of() : config.getStringList("worlds"), 32, 64);
        group.messages = new ArrayList<>();
        ConfigurationSection messages = yaml.getConfigurationSection("messages");
        if (messages != null) {
            for (String id : messages.getKeys(false)) {
                if (group.messages.size() >= MAX_MESSAGES_PER_GROUP) break;
                ConfigurationSection row = messages.getConfigurationSection(id);
                if (row == null || !id.matches("[a-zA-Z0-9_-]{1,32}")) continue;
                Announcement parsed = readAnnouncement(id.toLowerCase(Locale.ROOT), row);
                if (parsed != null) group.messages.add(parsed);
            }
        }
        group.messages.sort(Comparator.comparingInt(Announcement::priority).reversed());
        boolean hasCommands = false;
        if (messages != null) {
            for (String id : messages.getKeys(false)) {
                ConfigurationSection row = messages.getConfigurationSection(id);
                if (row != null && !row.getStringList("commands").isEmpty()) { hasCommands = true; break; }
            }
        }
        if (hasCommands) plugin.getLogger().warning("Los comandos configurados en " + file.getName()
                + " se conservan pero no se ejecutan en SourceCore.");

        return group;
    }

    private Announcement readAnnouncement(String id, ConfigurationSection row) {
        List<String> chat = boundedList(row.getStringList("chat"), 8, 512);
        String title = bounded(row.getString("title.title", ""), 256);
        String subtitle = bounded(row.getString("title.subtitle", ""), 256);
        String actionbar = bounded(row.getString("actionbar", ""), 512);
        String bossbar = bounded(row.getString("bossbar.text", ""), 256);
        if (chat.isEmpty() && title.isBlank() && subtitle.isBlank() && actionbar.isBlank() && bossbar.isBlank()) return null;
        String sound = bounded(row.getString("sound", ""), 64);
        if (!sound.isBlank()) {
            try { Sound.valueOf(sound.toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException invalid) {
                plugin.getLogger().warning("Sonido de anuncio desconocido en " + id + ": " + sound);
                sound = "";
            }
        }
        String permission = safePermission(row.getString("permission", ""));
        if (permission == null) {
            plugin.getLogger().warning("Anuncio desactivado por permiso inválido: " + id);
            return null;
        }
        float volume = boundedFloat(row.getDouble("sound-volume", 1.0), 0f, 2f, 1f);
        float pitch = boundedFloat(row.getDouble("sound-pitch", 1.0), 0.5f, 2f, 1f);
        return new Announcement(id, row.getBoolean("enabled", true), chat, title, subtitle, actionbar,
                bossbar, bounded(row.getString("bossbar.color", "PURPLE"), 16),
                bounded(row.getString("bossbar.overlay", "PROGRESS"), 16),
                bounded(row.getInt("bossbar.seconds", 8), 1, 120), sound, volume, pitch,
                permission,
                boundedList(row.getStringList("worlds"), 32, 64),
                Set.copyOf(boundedList(row.getStringList("exclude"), 100, 16).stream()
                        .map(value -> value.toLowerCase(Locale.ROOT)).toList()),
                bounded(row.getInt("condition.min-players", 0), 0, 1_000),
                bounded(row.getInt("condition.max-players", 0), 0, 1_000),
                bounded(row.getInt("priority", 0), 0, 10),
                bounded(row.getInt("title.fade-in", 10), 0, 100),
                bounded(row.getInt("title.stay", 60), 0, 600),
                bounded(row.getInt("title.fade-out", 20), 0, 100));
    }

    private void deliverNext(Group group) {
        if (!isActive()) return;
        int online = Bukkit.getOnlinePlayers().size();
        if (online < group.minPlayers) return;
        List<Announcement> eligible = group.messages.stream().filter(Announcement::enabled)
                .filter(message -> online >= message.minPlayers()
                        && (message.maxPlayers() <= 0 || online <= message.maxPlayers()))
                .toList();
        if (eligible.isEmpty()) return;
        Announcement selected = group.random ? weighted(eligible) : eligible.get(
                Math.floorMod(group.index++, eligible.size()));
        List<Player> recipients = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (plugin.api().players().notifications(player)
                    && allowed(player, group.permission, group.worlds)
                    && allowed(player, selected.permission(), selected.worlds())
                    && !selected.exclude().contains(player.getName().toLowerCase(Locale.ROOT))) {
                recipients.add(player);
                send(player, selected);
            }
        }
        if (!selected.bossbar().isBlank() && !recipients.isEmpty()) showBossBar(selected, recipients);
    }

    private static Announcement weighted(List<Announcement> messages) {
        int total = messages.stream().mapToInt(message -> Math.max(1, message.priority() + 1)).sum();
        int roll = ThreadLocalRandom.current().nextInt(total);
        for (Announcement message : messages) {
            roll -= Math.max(1, message.priority() + 1);
            if (roll < 0) return message;
        }
        return messages.get(0);
    }

    private boolean allowed(Player player, String permission, List<String> worlds) {
        if (!permission.isBlank()) {
            boolean negative = permission.startsWith("!");
            String node = negative ? permission.substring(1) : permission;
            boolean has = player.hasPermission(node);
            if (negative == has) return false;
        }
        return worlds.isEmpty() || worlds.stream().anyMatch(world -> world.equalsIgnoreCase(player.getWorld().getName()));
    }

    private void send(Player player, Announcement message) {
        var placeholders = new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{
                Placeholder.unparsed("player", player.getName()),
                Placeholder.unparsed("online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                Placeholder.unparsed("world", player.getWorld().getName()),
                Placeholder.unparsed("max", String.valueOf(Bukkit.getMaxPlayers()))
        };
        for (String line : message.chat()) player.sendMessage(plugin.localization().parse(line, placeholders));
        if (!message.title().isBlank() || !message.subtitle().isBlank()) {
            Component title = plugin.localization().parse(message.title(), placeholders);
            Component subtitle = plugin.localization().parse(message.subtitle(), placeholders);
            player.sendTitle(Platform.legacy(title), Platform.legacy(subtitle),
                    message.fadeIn(), message.stay(), message.fadeOut());
        }
        if (!message.actionbar().isBlank()) player.sendActionBar(plugin.localization().parse(message.actionbar(), placeholders));
        if (!message.sound().isBlank()) {
            try {
                Sound sound = Sound.valueOf(message.sound().toUpperCase(Locale.ROOT));
                player.playSound(player.getLocation(), sound, message.soundVolume(), message.soundPitch());
            } catch (IllegalArgumentException invalid) {
                plugin.getLogger().warning("Sonido de anuncio desconocido: " + message.sound());
            }
        }
    }

    private void showBossBar(Announcement message, List<Player> recipients) {
        BarColor color;
        BarStyle style;
        try { color = BarColor.valueOf(message.bossColor().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { color = BarColor.PURPLE; }
        try { style = BarStyle.valueOf(message.bossOverlay().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { style = BarStyle.PROGRESS; }
        Component title = plugin.localization().parse(message.bossbar(),
                Placeholder.unparsed("online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                Placeholder.unparsed("max", String.valueOf(Bukkit.getMaxPlayers())));
        BossBar bar = Bukkit.createBossBar(Platform.legacy(title), color, style);
        bar.setProgress(1.0);
        for (Player player : recipients) bar.addPlayer(player);
        activeBars.add(bar);
        later(() -> {
            bar.removeAll();
            activeBars.remove(bar);
        }, message.bossSeconds() * 20L);
    }

    private static String safePermission(String raw) {
        String value = raw == null ? "" : raw.trim();
        boolean negative = value.startsWith("!");
        if (negative) value = value.substring(1);
        if (negative && value.isEmpty()) return null;
        if (!value.isEmpty() && !value.matches("[A-Za-z0-9._:-]{1,128}")) return null;
        return raw != null && raw.trim().startsWith("!") ? "!" + value : value;
    }

    private static List<String> boundedList(List<String> values, int maxItems, int maxLength) {
        if (values == null || values.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (out.size() >= maxItems) break;
            if (value == null || value.isBlank() || value.length() > maxLength) continue;
            out.add(value);
        }
        return List.copyOf(out);
    }

    private static String bounded(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int bounded(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float boundedFloat(double value, float min, float max, float fallback) {
        return Double.isFinite(value) ? Math.max(min, Math.min(max, (float) value)) : fallback;
    }

    private final class AnnouncementsCommand extends SimpleCommand {
        private AnnouncementsCommand() {
            super(plugin, "announcements", "sourcecore.chat.announcements.manage");
        }

        @Override
        protected void run(org.bukkit.command.CommandSender sender, String label, String[] args) {
            if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
                sender.sendMessage("Uso: /announcements reload");
                return;
            }
            reloadGroups();
            sender.sendMessage("Configuración de anuncios recargada.");
        }
    }
}
