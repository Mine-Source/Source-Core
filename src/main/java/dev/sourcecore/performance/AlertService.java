package dev.sourcecore.performance;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.PerformanceAlertEvent;
import dev.sourcecore.storage.AlertRecord;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Emite alertas con enfriamiento, las muestra al staff con acciones clicables, las persiste en SQLite
 * y las publica como evento. Debe invocarse desde el hilo principal.
 */
public final class AlertService {

    public enum Severity { INFO, WARNING, CRITICAL }

    public static final String PERMISSION = "sourcecore.alerts";

    private final SourceCorePlugin plugin;
    private static final int MAX_COOLDOWN_ENTRIES = 4096;
    private final Map<String, Long> lastSent = new LinkedHashMap<>(64, 0.75f, true);

    public AlertService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * @param id        identificador estable (también clave de enfriamiento)
     * @param category  performance, entities, redstone, blocks o protection
     * @param command   comando que se ejecuta al hacer clic en la alerta
     * @param key       clave de localización del mensaje
     */
    public boolean raise(String id, String category, Severity severity, String command, String key, TagResolver... resolvers) {
        var perf = plugin.configs().get("performance.yml");
        if (!perf.getBoolean("alerts.enabled", true)) {
            return false;
        }
        long nowNanos = System.nanoTime();
        long nowMillis = System.currentTimeMillis();
        long cooldownNanos = java.util.concurrent.TimeUnit.SECONDS.toNanos(
                Math.max(1, perf.getInt("alerts.cooldown-seconds", 300)));
        Long last = lastSent.get(id);
        if (last != null && nowNanos - last < cooldownNanos) {
            return false;
        }
        lastSent.put(id, nowNanos);
        // Los IDs pueden incluir mundos/chunks. El LRU impide crecimiento ilimitado durante uptime largo.
        while (lastSent.size() > MAX_COOLDOWN_ENTRIES) {
            var iterator = lastSent.entrySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }

        Component defaultText = plugin.localization().component(plugin.localization().defaultLanguage(), key, resolvers);
        String plain = PlainTextComponentSerializer.plainText().serialize(defaultText);

        if (perf.getBoolean("alerts.log-to-database", true) && !plugin.database().isClosed()) {
            plugin.alertRepository().insert(nowMillis, category, severity.name(), plain)
                    .exceptionally(ex -> null);
        }
        Bukkit.getPluginManager().callEvent(new PerformanceAlertEvent(id, category, severity.name(), plain));

        if (perf.getBoolean("alerts.notify-staff", true)) {
            plugin.messenger().notifyStaffComponent(PERMISSION, viewer -> {
                Component severityTag = plugin.messenger().component(viewer, "alerts.severity." + severity.name().toLowerCase());
                Component body = plugin.messenger().component(viewer, key, resolvers);
                return plugin.messenger().component(viewer, "general.prefix")
                        .append(severityTag)
                        .append(body)
                        .clickEvent(ClickEvent.runCommand(command))
                        .hoverEvent(HoverEvent.showText(plugin.messenger().component(viewer, "alerts.hover")));
            });
        }
        return true;
    }

    public CompletableFuture<List<AlertRecord>> recent(int limit) {
        return plugin.alertRepository().recent(limit);
    }

    public CompletableFuture<Void> clearHistory() {
        lastSent.clear();
        return plugin.alertRepository().clear();
    }
}
