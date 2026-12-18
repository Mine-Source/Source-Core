package dev.sourcecore.warp;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.lang.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/** Bounded, expiring player-to-player teleport requests. */
public final class TpaService {
    private record Request(UUID requester, String requesterName, UUID target, String targetName,
                           boolean teleportTargetHere, long expiresAt) { }

    private final SourceCorePlugin plugin;
    private final Map<UUID, Request> byTarget = new HashMap<>();
    private final Map<UUID, UUID> targetByRequester = new HashMap<>();
    private final Map<UUID, Long> lastRequestAt = new HashMap<>();
    private BukkitTask expiryTask;

    public TpaService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (expiryTask == null) {
            expiryTask = Bukkit.getScheduler().runTaskTimer(plugin, this::expire, 20L, 20L);
        }
    }

    public void stop() {
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
        byTarget.clear();
        targetByRequester.clear();
        lastRequestAt.clear();
    }

    public boolean request(Player requester, Player target, boolean teleportTargetHere) {
        if (requester == null || target == null || !requester.isOnline() || !target.isOnline()) return false;
        if (requester.getUniqueId().equals(target.getUniqueId())) {
            plugin.messenger().error(requester, "tpa.self");
            return false;
        }
        if (!requester.hasPermission("sourcecore.warp.tpa.use")) {
            plugin.messenger().error(requester, "errors.no-permission");
            return false;
        }
        if (target.hasPermission("sourcecore.warp.tpa.ignore")
                || !target.hasPermission("sourcecore.warp.tpa.accept")) {
            plugin.messenger().error(requester, "tpa.ignored");
            return false;
        }
        UUID requesterId = requester.getUniqueId();
        UUID targetId = target.getUniqueId();
        if (targetByRequester.containsKey(requesterId)) {
            plugin.messenger().error(requester, "tpa.already-sent");
            return false;
        }
        if (byTarget.containsKey(targetId)) {
            plugin.messenger().error(requester, "tpa.target-busy");
            return false;
        }
        int maxPending = Math.max(1, Math.min(2_000, plugin.configs().get("warps.yml").getInt("tpa.max-pending", 500)));
        if (byTarget.size() >= maxPending) {
            plugin.messenger().error(requester, "tpa.busy");
            return false;
        }
        long now = System.currentTimeMillis();
        long cooldownMillis = Math.max(0, Math.min(3_600,
                plugin.configs().get("warps.yml").getInt("tpa.cooldown-seconds", 30))) * 1_000L;
        long previous = lastRequestAt.getOrDefault(requesterId, 0L);
        if (now - previous < cooldownMillis) {
            long remaining = Math.max(1, (cooldownMillis - (now - previous) + 999L) / 1_000L);
            plugin.messenger().error(requester, "tpa.cooldown", Messenger.p("seconds", remaining));
            return false;
        }
        int expirySeconds = Math.max(10, Math.min(300,
                plugin.configs().get("warps.yml").getInt("tpa.expiry-seconds", 60)));
        Request request = new Request(requesterId, requester.getName(), targetId, target.getName(),
                teleportTargetHere, now + expirySeconds * 1_000L);
        byTarget.put(targetId, request);
        targetByRequester.put(requesterId, targetId);
        lastRequestAt.put(requesterId, now);

        plugin.messenger().ok(requester, "tpa.sent", Messenger.p("player", target.getName()));
        plugin.messenger().send(target, teleportTargetHere ? "tpa.received-here" : "tpa.received",
                Messenger.p("player", requester.getName()),
                Messenger.p("seconds", expirySeconds));
        return true;
    }

    public void accept(Player target) {
        if (target == null || !target.isOnline()) return;
        if (!target.hasPermission("sourcecore.warp.tpa.accept")) {
            plugin.messenger().error(target, "errors.no-permission");
            return;
        }
        Request request = byTarget.remove(target.getUniqueId());
        if (request == null) {
            plugin.messenger().error(target, "tpa.none");
            return;
        }
        targetByRequester.remove(request.requester(), target.getUniqueId());
        if (request.expiresAt() <= System.currentTimeMillis()) {
            plugin.messenger().error(target, "tpa.expired");
            notifyRequester(request, "tpa.expired-requester");
            return;
        }
        Player requester = Bukkit.getPlayer(request.requester());
        if (requester == null || !requester.isOnline()) {
            plugin.messenger().error(target, "tpa.requester-offline");
            return;
        }
        Player teleporter = request.teleportTargetHere() ? target : requester;
        Player destination = request.teleportTargetHere() ? requester : target;
        Location location = destination.getLocation().clone();
        HomeService homes = plugin.services().find(HomeService.class).orElse(null);
        if (homes == null) {
            plugin.messenger().error(target, "tpa.unavailable");
            return;
        }
        HomeService.Home destinationRecord = new HomeService.Home(
                request.teleportTargetHere() ? "tpa-here" : "tpa", teleporter.getUniqueId(),
                destination.getName(), location.getWorld().getUID().toString(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(),
                "", "ENDER_PEARL", false, System.currentTimeMillis());
        homes.teleport(teleporter, destinationRecord);
        plugin.messenger().ok(target, "tpa.accepted", Messenger.p("player", requester.getName()));
        plugin.messenger().ok(requester, "tpa.accepted-by", Messenger.p("player", target.getName()));
        if (plugin.audit() != null) plugin.audit().record(target.getUniqueId(), target.getName(),
                "tpa.accept", requester.getUniqueId().toString(), "SUCCESS",
                "mode=" + (request.teleportTargetHere() ? "HERE" : "TO_TARGET"));
    }

    public void deny(Player target) {
        if (target == null || !target.isOnline()) return;
        if (!target.hasPermission("sourcecore.warp.tpa.accept")) {
            plugin.messenger().error(target, "errors.no-permission");
            return;
        }
        Request request = byTarget.remove(target.getUniqueId());
        if (request == null) {
            plugin.messenger().error(target, "tpa.none");
            return;
        }
        targetByRequester.remove(request.requester(), target.getUniqueId());
        plugin.messenger().ok(target, "tpa.denied");
        notifyRequester(request, "tpa.denied-requester", Messenger.p("player", target.getName()));
    }

    public void cancel(Player requester) {
        if (requester == null || !requester.isOnline()) return;
        UUID requesterId = requester.getUniqueId();
        UUID targetId = targetByRequester.remove(requesterId);
        if (targetId == null) {
            plugin.messenger().error(requester, "tpa.no-outgoing");
            return;
        }
        Request request = byTarget.remove(targetId);
        if (request != null) {
            Player target = Bukkit.getPlayer(targetId);
            if (target != null) plugin.messenger().send(target, "tpa.cancelled-by", Messenger.p("player", requester.getName()));
        }
        plugin.messenger().ok(requester, "tpa.cancelled");
    }

    public void onQuit(Player player) {
        UUID id = player.getUniqueId();
        lastRequestAt.remove(id);
        UUID targetId = targetByRequester.remove(id);
        if (targetId != null) {
            Request outgoing = byTarget.remove(targetId);
            if (outgoing != null) {
                Player target = Bukkit.getPlayer(targetId);
                if (target != null) plugin.messenger().send(target, "tpa.requester-left",
                        Messenger.p("player", player.getName()));
            }
        }
        Request incoming = byTarget.remove(id);
        if (incoming != null) {
            targetByRequester.remove(incoming.requester(), id);
            notifyRequester(incoming, "tpa.target-left", Messenger.p("player", player.getName()));
        }
    }

    private void expire() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Request>> iterator = byTarget.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Request> entry = iterator.next();
            Request request = entry.getValue();
            if (request.expiresAt() > now) continue;
            iterator.remove();
            targetByRequester.remove(request.requester(), request.target());
            Player target = Bukkit.getPlayer(request.target());
            if (target != null) plugin.messenger().error(target, "tpa.expired");
            notifyRequester(request, "tpa.expired-requester");
        }
        lastRequestAt.entrySet().removeIf(entry -> now - entry.getValue() > 3_600_000L);
    }

    private void notifyRequester(Request request, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        Player requester = Bukkit.getPlayer(request.requester());
        if (requester != null) plugin.messenger().send(requester, key, resolvers);
    }
}
