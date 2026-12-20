package dev.sourcecore.module.chat;

import dev.sourcecore.SourceCorePlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Bounded temporary achievement toasts; safely falls back to actionbar when unsupported. */
final class MotdToastService {
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final int MAX_ACTIVE = 25;

    private final SourceCorePlugin plugin;
    private final Map<NamespacedKey, BukkitTask> cleanupTasks = new ConcurrentHashMap<>();
    private volatile boolean broken;

    MotdToastService(SourceCorePlugin plugin) { this.plugin = plugin; }

    void send(Player player, String icon, String frame, Component title, Component description, boolean enabled) {
        if (!player.isOnline()) return;
        if (!enabled) return;
        if (broken || ACTIVE.get() >= MAX_ACTIVE) {
            player.sendActionBar(title);
            return;
        }
        NamespacedKey key = new NamespacedKey(plugin, "motd_toast_" + SEQUENCE.incrementAndGet());
        try {
            Material material = Material.matchMaterial(icon == null || icon.isBlank() ? "PAPER" : icon);
            if (material == null || !material.isItem()) material = Material.PAPER;
            String normalizedFrame = frame == null ? "goal" : frame.toLowerCase(Locale.ROOT);
            if (!normalizedFrame.equals("task") && !normalizedFrame.equals("goal")
                    && !normalizedFrame.equals("challenge")) normalizedFrame = "goal";
            String json = "{\"display\":{\"icon\":{\"id\":\"" + material.getKey() + "\"},"
                    + "\"title\":" + GsonComponentSerializer.gson().serialize(title)
                    + ",\"description\":" + GsonComponentSerializer.gson().serialize(
                            description == null ? Component.empty() : description)
                    + ",\"frame\":\"" + normalizedFrame
                    + "\",\"show_toast\":true,\"announce_to_chat\":false,\"hidden\":true},"
                    + "\"criteria\":{\"t\":{\"trigger\":\"minecraft:impossible\"}}}";
            Advancement advancement = Bukkit.getUnsafe().loadAdvancement(key, json);
            if (advancement == null) throw new IllegalStateException("Temporary toast advancement was not created");
            AdvancementProgress progress = player.getAdvancementProgress(advancement);
            ACTIVE.incrementAndGet();
            progress.awardCriteria("t");
            BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> cleanup(player, key), 40L);
            cleanupTasks.put(key, task);
        } catch (Exception | LinkageError unsupported) {
            broken = true;
            plugin.getLogger().warning("MOTD toast notifications are unavailable on this server; actionbar fallback enabled ("
                    + unsupported.getClass().getSimpleName() + ").");
            cleanup(player, key);
            player.sendActionBar(title);
        }
    }

    void shutdown() {
        for (Map.Entry<NamespacedKey, BukkitTask> entry : cleanupTasks.entrySet()) {
            entry.getValue().cancel();
            removeAdvancement(entry.getKey());
        }
        cleanupTasks.clear();
        ACTIVE.set(0);
    }

    private void cleanup(Player player, NamespacedKey key) {
        BukkitTask task = cleanupTasks.remove(key);
        if (task != null) task.cancel();
        try {
            Advancement advancement = Bukkit.getAdvancement(key);
            if (advancement != null && player.isOnline()) {
                player.getAdvancementProgress(advancement).revokeCriteria("t");
            }
        } catch (RuntimeException | LinkageError ignored) {
            // best-effort player progress cleanup
        }
        removeAdvancement(key);
        ACTIVE.updateAndGet(value -> Math.max(0, value - 1));
    }

    private void removeAdvancement(NamespacedKey key) {
        try {
            Bukkit.getUnsafe().removeAdvancement(key);
        } catch (Throwable ignored) {
            // best-effort server registry cleanup
        }
    }
}
