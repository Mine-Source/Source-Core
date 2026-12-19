package dev.sourcecore.chat;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Outbound Discord webhook bridge with strict official-endpoint validation and bounded send pressure. */
public final class DiscordWebhookBridge implements Listener {
    private static final int MAX_PENDING = 24;
    private static final int MAX_CONTENT = 1900;

    private final SourceCorePlugin plugin;
    private final HttpClient client;
    private final URI endpoint;
    private final String username;
    private final AtomicInteger pending = new AtomicInteger();
    private final Map<UUID, Long> lastSent = new ConcurrentHashMap<>();

    public DiscordWebhookBridge(SourceCorePlugin plugin) {
        this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
        String raw = plugin.configs().get("chat.yml").getString("discord.webhook-url", "").trim();
        endpoint = validate(raw);
        if (endpoint == null) {
            plugin.getLogger().warning("Discord webhook is enabled but its URL is invalid; outbound mirroring is disabled.");
        }
        username = safeUsername(plugin.configs().get("chat.yml").getString("discord.username", "Minecraft"));
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static URI validate(String raw) {
        try {
            URI uri = URI.create(raw);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"discord.com".equalsIgnoreCase(uri.getHost())
                    || uri.getPort() != -1 || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null
                    || uri.getPath() == null
                    || !uri.getPath().matches("/api/webhooks/[0-9]{5,24}/[A-Za-z0-9._-]{20,128}")) {
                return null;
            }
            return uri;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        if (endpoint == null) return;
        UUID playerId = event.getPlayer().getUniqueId();
        String playerName = event.getPlayer().getName();
        String rawMessage = event.getMessage();
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet();
            return;
        }
        plugin.runSync(() -> {
            Player online = Bukkit.getPlayer(playerId);
            if (online == null || !online.isOnline() || online.hasMetadata("sourceadmin:vanished")) {
                pending.decrementAndGet();
                return;
            }
            long now = System.currentTimeMillis();
            Long previous = lastSent.put(playerId, now);
            if (previous != null && now - previous < 750L) {
                pending.decrementAndGet();
                return;
            }
            send(playerName, rawMessage);
        });
    }

    private void send(String playerName, String rawMessage) {
        String message = rawMessage.replace("@everyone", "@\u200Beveryone")
                .replace("@here", "@\u200Bhere")
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        if (message.isEmpty()) {
            pending.decrementAndGet();
            return;
        }
        if (message.length() > MAX_CONTENT) message = message.substring(0, MAX_CONTENT);
        String body = "{\\\"username\\\":\\\"" + json(username) + "\\",\\\"content\\\":\\\"**"
                + json(playerName) + "**: " + json(message)
                + "\\",\\\"allowed_mentions\\\":{\\\"parse\\\":[]}}";
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .whenComplete((response, failure) -> {
                    pending.decrementAndGet();
                    if (failure != null) {
                        plugin.getLogger().warning("Discord webhook delivery failed: "
                                + failure.getClass().getSimpleName());
                    } else if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        plugin.getLogger().warning("Discord webhook returned HTTP " + response.statusCode() + ".");
                    }
                });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastSent.remove(event.getPlayer().getUniqueId());
    }

    private static String safeUsername(String raw) {
        if (raw == null) return "Minecraft";
        String value = raw.replaceAll("[\\p{Cntrl}]", "").trim();
        if (value.isEmpty()) return "Minecraft";
        return value.substring(0, Math.min(80, value.length()));
    }

    private static String json(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(' ');
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }
}
