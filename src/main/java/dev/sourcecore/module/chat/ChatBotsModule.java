package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;

/** Literal FAQ responders. No regex, command execution, public bot speech or external AI calls. */
@SuppressWarnings("deprecation")
public final class ChatBotsModule extends AbstractModule implements Listener {
    private static final int MAX_TRIGGERS = 200;
    private static final int MAX_FILE_BYTES = 1_048_576;
    private enum Mode { EXACT, STARTS_WITH, CONTAINS }
    private record Bot(String id, Mode mode, List<String> matches, List<String> responses,
                       String permission, long cooldownMillis) { }

    private final File file;
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private volatile List<Bot> bots = List.of();
    private volatile boolean enabled;

    public ChatBotsModule(SourceCorePlugin plugin) {
        super(plugin, "chatbots");
        file = new File(plugin.getDataFolder(), "chat-bots.yml");
    }

    @Override
    public java.util.Set<String> dependencies() {
        return java.util.Set.of("chat-filters");
    }

    @Override
    protected void start() {
        load();
        listen(this);
        commands(new ChatBotsCommand());
    }

    @Override
    public void reload() {
        load();
    }

    @Override
    protected void stop() {
        enabled = false;
        bots = List.of();
        cooldowns.clear();
    }

    private void load() {
        importLegacyConfig();
        if (!file.exists()) {
            try { plugin.saveResource("chat-bots.yml", false); }
            catch (IllegalArgumentException missing) {
                plugin.getLogger().warning("No existe el recurso chat-bots.yml; los chatbots quedan desactivados.");
                enabled = false;
                bots = List.of();
                return;
            }
        }
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile() || file.length() <= 0
                || file.length() > MAX_FILE_BYTES) {
            plugin.getLogger().warning("chat-bots.yml rechazado por tipo o tamaño; los chatbots quedan desactivados.");
            enabled = false;
            bots = List.of();
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
            plugin.getLogger().warning("No se pudo cargar chat-bots.yml: " + failure.getMessage());
            enabled = false;
            bots = List.of();
            return;
        }
        List<Bot> parsed = new ArrayList<>();
        ConfigurationSection triggers = yaml.getConfigurationSection("triggers");
        if (triggers != null) {
            List<String> ids = new ArrayList<>(triggers.getKeys(false));
            ids.sort(Comparator.naturalOrder());
            for (String id : ids) {
                if (parsed.size() >= MAX_TRIGGERS) break;
                ConfigurationSection row = triggers.getConfigurationSection(id);
                if (row == null || !id.matches("[A-Za-z0-9_-]{1,32}") || !row.getBoolean("enabled", true)) continue;
                Mode mode;
                try { mode = Mode.valueOf(row.getString("mode", "contains").toUpperCase(Locale.ROOT).replace('-', '_')); }
                catch (IllegalArgumentException invalid) {
                    plugin.getLogger().warning("chat-bots.yml: modo inválido para " + id + "; se ignora.");
                    continue;
                }
                List<String> matches = boundedList(row.getStringList("match"), 20, 96);
                List<String> responses = boundedList(row.getStringList("response"), 10, 1_000);
                if (matches.isEmpty() || responses.isEmpty()) continue;
                String permission = safePermission(row.getString("permission", ""));
                if (permission == null) {
                    plugin.getLogger().warning("chat-bots.yml: permiso inválido para " + id + "; se ignora.");
                    continue;
                }
                long cooldown = Math.max(0L, Math.min(3_600L, row.getLong("cooldown-seconds", 5L))) * 1_000L;
                parsed.add(new Bot(id.toLowerCase(Locale.ROOT), mode,
                        matches.stream().map(value -> value.strip().toLowerCase(Locale.ROOT)).filter(value -> !value.isEmpty()).toList(),
                        responses, permission, cooldown));
            }
        }
        enabled = yaml.getBoolean("enabled", false);
        bots = List.copyOf(parsed);
        cooldowns.clear();
    }

    private void importLegacyConfig() {
        java.nio.file.Path marker = plugin.getDataFolder().toPath().resolve("chat-bots-legacy-import-v1.done");
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) return;
        java.nio.file.Path legacy = plugin.getDataFolder().toPath().getParent().resolve("SourceChat").resolve("chat-bots.yml");
        if (Files.isSymbolicLink(legacy.getParent()) || Files.isSymbolicLink(legacy)
                || !Files.isRegularFile(legacy, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.writeString(marker, "no legacy chat-bots.yml found"); }
            catch (IOException failure) { plugin.getLogger().warning("No se pudo guardar el marcador de migración de chatbots."); }
            return;
        }
        if (legacy.toFile().length() <= 0 || legacy.toFile().length() > MAX_FILE_BYTES) return;
        if (file.exists()) {
            try { Files.writeString(marker, "SourceCore configuration already exists; not overwritten"); }
            catch (IOException failure) { plugin.getLogger().warning("No se pudo guardar el marcador de migración de chatbots."); }
            return;
        }
        try {
            Files.copy(legacy, file.toPath());
            Files.writeString(marker, "legacy chat-bots.yml copied");
            plugin.getLogger().info("Se importó chat-bots.yml de SourceChat sin modificar el archivo original.");
        } catch (IOException failure) {
            plugin.getLogger().warning("No se pudo importar chat-bots.yml; se reintentará en el siguiente inicio: " + failure.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (!enabled) return;
        Player player = event.getPlayer();
        String input = event.getMessage() == null ? "" : event.getMessage().strip().toLowerCase(Locale.ROOT);
        if (input.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Bot bot : bots) {
            if (!bot.permission().isBlank() && !player.hasPermission(bot.permission())) continue;
            boolean matched = false;
            for (String candidate : bot.matches()) {
                if ((bot.mode() == Mode.EXACT && input.equals(candidate))
                        || (bot.mode() == Mode.STARTS_WITH && input.startsWith(candidate))
                        || (bot.mode() == Mode.CONTAINS && input.contains(candidate))) {
                    matched = true;
                    break;
                }
            }
            if (!matched) continue;
            event.setCancelled(true);
            String key = player.getUniqueId() + ":" + bot.id();
            AtomicBoolean cooling = new AtomicBoolean();
            if (bot.cooldownMillis() > 0) {
                cooldowns.compute(key, (ignored, previous) -> {
                    if (previous != null && now - previous < bot.cooldownMillis()) {
                        cooling.set(true);
                        return previous;
                    }
                    return now;
                });
                if (cooldowns.size() > 16_384) {
                    cooldowns.entrySet().removeIf(entry -> now - entry.getValue() > 3_600_000L);
                    int excess = cooldowns.size() - 16_384;
                    if (excess > 0) cooldowns.entrySet().stream()
                            .sorted(Map.Entry.comparingByValue()).limit(excess)
                            .forEach(entry -> cooldowns.remove(entry.getKey(), entry.getValue()));
                }
            }
            if (!cooling.get()) {
                UUID playerId = player.getUniqueId();
                String playerName = player.getName();
                List<String> responses = bot.responses();
                plugin.runSync(() -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online == null || !online.isOnline()) return;
                    for (String line : responses) {
                        try {
                            online.sendMessage(plugin.localization().parse(line,
                                    Placeholder.unparsed("player", playerName)));
                        } catch (RuntimeException invalidFormat) {
                            online.sendMessage(net.kyori.adventure.text.Component.text(line));
                            plugin.getLogger().warning("chat-bots.yml: formato de respuesta inválido para un bot.");
                        }
                    }
                });
            }
            return;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        String prefix = event.getPlayer().getUniqueId() + ":";
        cooldowns.keySet().removeIf(key -> key.startsWith(prefix));
    }

    private static List<String> boundedList(List<String> values, int maxItems, int maxLength) {
        if (values == null || values.isEmpty()) return List.of();
        List<String> result = new ArrayList<>();
        for (String value : values) {
            if (result.size() >= maxItems) break;
            if (value != null && !value.isBlank() && value.length() <= maxLength) result.add(value);
        }
        return List.copyOf(result);
    }

    private static String safePermission(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!value.isEmpty() && !value.matches("[A-Za-z0-9._:-]{1,128}")) return null;
        return value;
    }

    private final class ChatBotsCommand extends SimpleCommand {
        private ChatBotsCommand() {
            super(plugin, "chatbots", "sourcecore.chatbots.manage");
        }

        @Override
        protected void run(org.bukkit.command.CommandSender sender, String label, String[] args) {
            if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
                sender.sendMessage("Uso: /chatbots reload");
                return;
            }
            load();
            sender.sendMessage("Chatbots recargados: " + (enabled ? bots.size() + " respuestas activas." : "desactivados."));
        }
    }
}
