package dev.sourcecore.admin;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Optional command adapter for established punishment providers.
 * Routing is disabled by default. Only validated punishment verbs, player names and durations
 * are forwarded, and the target provider is always namespaced to avoid command collisions.
 */
public final class ExternalPunishmentCommandRouter implements Listener {
    private static final Set<String> VERBS = Set.of(
            "ban", "tempban", "mute", "tempmute", "unban", "unmute", "kick", "warn");
    private static final String PLAYER = "[A-Za-z0-9_]{1,16}";
    private static final String DURATION = "[0-9]{1,6}[smhdwMy]?";
    private final SourceCorePlugin plugin;

    public ExternalPunishmentCommandRouter(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (!event.getPlayer().hasPermission("sourcecore.admin.punishments")
                && !event.getPlayer().hasPermission("sourcecore.admin")) return;
        String original = event.getMessage();
        String command = route(original);
        if (command == null) return;
        event.setCancelled(true);
        Bukkit.dispatchCommand(event.getPlayer(), command);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        String command = route(event.getCommand());
        if (command == null) return;
        event.setCommand(command);
    }

    private String route(String raw) {
        if (plugin.modules() == null || !plugin.modules().isActive("punishments")) return null;
        if (raw == null || raw.isBlank() || raw.length() > 512
                || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0
                || raw.indexOf(';') >= 0 || raw.chars().anyMatch(Character::isISOControl)) return null;
        String value = raw.trim();
        if (value.startsWith("/")) value = value.substring(1);
        String[] parts = value.split("\\s+", 4);
        if (parts.length < 2) return null;
        String verb = parts[0].toLowerCase(Locale.ROOT);
        if (!VERBS.contains(verb)) return null;
        if (!parts[1].matches(PLAYER)) return null;
        if (verb.equals("tempban") || verb.equals("tempmute")) {
            if (parts.length < 3 || !parts[2].matches(DURATION)) return null;
        }
        String provider = selectedProvider();
        if (provider == null) return null;
        Plugin installed = Bukkit.getPluginManager().getPlugin(provider.pluginName());
        if (installed == null || !installed.isEnabled()) return null;
        return provider.command(verb, value.substring(value.indexOf(" ") + 1));
    }

    public boolean externalModeConfigured() {
        String mode = plugin.configs().get("config.yml")
                .getString("admin.punishments.provider", "SOURCECORE")
                .trim();
        return !mode.isBlank() && !"SOURCECORE".equalsIgnoreCase(mode);
    }

    public String providerLabel() {
        Provider provider = selectedProvider();
        return provider == null ? "unavailable" : provider.pluginName();
    }

    /** Builds a provider-namespaced action for SourceCore's own moderation command. */
    public String routeAction(String verb, String target, String duration, String reason) {
        if (verb == null || target == null) return null;
        StringBuilder raw = new StringBuilder(verb.trim()).append(' ').append(target.trim());
        if (duration != null && !duration.isBlank()) raw.append(' ').append(duration.trim());
        if (reason != null && !reason.isBlank()) raw.append(' ').append(reason.trim());
        return route(raw.toString());
    }

    private Provider selectedProvider() {
        String mode = plugin.configs().get("config.yml")
                .getString("admin.punishments.provider", "SOURCECORE")
                .trim().toUpperCase(Locale.ROOT);
        if (mode.equals("SOURCECORE") || mode.isBlank()) return null;
        List<Provider> order = switch (mode) {
            case "LITEBANS" -> List.of(new Provider("LiteBans", "litebans", false));
            case "ADVANCEDBAN", "ADVANCEDBANS" -> List.of(new Provider("AdvancedBan", "advancedban", false));
            case "LIBERTYBANS" -> List.of(new Provider("LibertyBans", "libertybans", true));
            case "AUTO" -> List.of(
                    new Provider("LiteBans", "litebans", false),
                    new Provider("AdvancedBan", "advancedban", false),
                    new Provider("LibertyBans", "libertybans", true));
            default -> List.of();
        };
        for (Provider provider : order) {
            Plugin installed = Bukkit.getPluginManager().getPlugin(provider.pluginName());
            if (installed != null && installed.isEnabled() && supportsApi(installed, provider.pluginName())
                    && acceptedVersion(installed, provider.pluginName())) return provider;
        }
        return null;
    }

    /**
     * API shape checks are not a compatibility certification. Require the operator to accept
     * the exact installed provider version, and fail closed after every provider update.
     */
    private boolean acceptedVersion(Plugin provider, String name) {
        String key = switch (name.toLowerCase(Locale.ROOT)) {
            case "litebans" -> "litebans-version";
            case "advancedban" -> "advancedban-version";
            case "libertybans" -> "libertybans-version";
            default -> "";
        };
        if (key.isEmpty()) return false;
        String accepted = plugin.configs().get("config.yml")
                .getString("admin.punishments.provider-acceptance." + key, "").trim();
        return !accepted.isBlank() && accepted.equals(provider.getDescription().getVersion());
    }

    /** An enabled plugin name alone is not proof that its supported public API is present. */
    private static boolean supportsApi(Plugin provider, String name) {
        ClassLoader loader = provider.getClass().getClassLoader();
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "litebans" -> hasClass("litebans.api.Database", loader)
                    && hasClass("litebans.api.Entry", loader);
            case "advancedban" -> hasClass("me.leoko.advancedban.manager.PunishmentManager", loader)
                    && hasClass("me.leoko.advancedban.manager.CommandManager", loader)
                    && hasClass("me.leoko.advancedban.utils.Punishment", loader)
                    && hasClass("me.leoko.advancedban.utils.PunishmentType", loader);
            case "libertybans" -> hasClass("space.arim.libertybans.api.LibertyBans", loader)
                    && hasClass("space.arim.omnibus.OmnibusProvider", loader);
            default -> false;
        };
    }

    private static boolean hasClass(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private record Provider(String pluginName, String commandNamespace, boolean nestedLibertyCommand) {
        private String command(String verb, String arguments) {
            return nestedLibertyCommand
                    ? commandNamespace + ":libertybans " + verb + " " + arguments
                    : commandNamespace + ":" + verb + " " + arguments;
        }
    }
}
