package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.arena.Arena;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Hologramas de inicio y meta de cada arena lista (TextDisplay). Se actualizan solos. */
public final class HologramService {

    private static final String TAG = "sourcegames_holo";

    private final SourceGamesRuntime plugin;
    private final Map<String, UUID> spawned = new HashMap<>();
    private BukkitTask task;

    public HologramService(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    public void start() {
        stop();
        sweepOrphans();
        if (!plugin.getConfig().getBoolean("holograms.enabled", true)) return;
        task = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::refresh, 20L, 40L);
    }

    public void stop() {
        if (task != null) task.cancel();
        task = null;
        clearAll();
    }

    /** Quita hologramas de ejecuciones anteriores (por si el servidor se cerró sin limpiar). */
    private void sweepOrphans() {
        for (World w : Bukkit.getWorlds()) {
            for (TextDisplay td : w.getEntitiesByClass(TextDisplay.class)) {
                if (td.getScoreboardTags().contains(TAG)) td.remove();
            }
        }
    }

    public void clearAll() {
        for (UUID id : spawned.values()) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) e.remove();
        }
        spawned.clear();
    }

    private void refresh() {
        if (!plugin.getConfig().getBoolean("holograms.enabled", true)) {
            clearAll();
            return;
        }
        Set<String> wanted = new HashSet<>();
        boolean always = "always".equalsIgnoreCase(plugin.getConfig().getString("holograms.mode", "event"));
        for (Arena a : plugin.arenas().all()) {
            if (!a.enabled() || !a.isReady()) continue;
            if (!always && plugin.events().currentArena() != a) continue;
            render(a, "start", a.spawn(0), wanted);
            if (a.exit() != null) render(a, "exit", a.exit(), wanted);
            for (int i = 0; i < a.checkpoints().size(); i++) {
                render(a, "cp" + (i + 1), a.checkpoints().get(i), wanted);
            }
        }
        for (Iterator<Map.Entry<String, UUID>> it = spawned.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, UUID> entry = it.next();
            if (!wanted.contains(entry.getKey())) {
                Entity e = Bukkit.getEntity(entry.getValue());
                if (e != null) e.remove();
                it.remove();
            }
        }
    }

    private void render(Arena a, String kind, Location at, Set<String> wanted) {
        String key = a.name() + "|" + kind;
        wanted.add(key);
        World world = at.getWorld();
        if (world == null) return;

        at.getChunk(); // carga el chunk para que la búsqueda por UUID funcione
        Location pos = at.clone().add(0, plugin.getConfig().getDouble("holograms.height", 2.6), 0);
        TextDisplay td = null;
        UUID id = spawned.get(key);
        if (id != null && Bukkit.getEntity(id) instanceof TextDisplay existing && existing.isValid()) {
            td = existing;
        }
        if (td == null) {
            td = world.spawn(pos, TextDisplay.class, d -> {
                d.setBillboard(Display.Billboard.CENTER);
                d.setShadowed(true);
                d.setSeeThrough(false);
                d.setPersistent(false);
                d.setBackgroundColor(Color.fromARGB(150, 12, 12, 24));
                d.addScoreboardTag(TAG);
            });
            spawned.put(key, td.getUniqueId());
        }
        var text = text(a, kind);
        if (!text.equals(td.text())) td.text(text);
    }

    /** Texto según el estado de la arena, con tiempo en vivo y récord. */
    private net.kyori.adventure.text.Component text(Arena a, String kind) {
        if (kind.startsWith("cp")) {
            return plugin.messages().parse(plugin.messages().raw("hologram.checkpoint"), "index", kind.substring(2));
        }
        EventManager ev = plugin.events();
        boolean current = ev.currentArena() == a;
        String state = !current ? "idle" : switch (ev.phase()) {
            case RUNNING -> "running";
            case SIGNUP, COUNTDOWN -> "open";
            default -> "idle";
        };
        GameSession session = current ? ev.currentSession() : null;
        String raw = plugin.messages().raw("hologram." + kind + "." + state);
        return plugin.messages().parse(raw,
                "game", plugin.games().plainName(a.gameId()),
                "arena", a.name(),
                "count", current ? ev.participantCount() : 0,
                "max", a.maxPlayers(),
                "time", TimeFormat.formatMillis(session != null ? session.elapsedMillis() : 0),
                "best", a.bestMillis() > 0 ? TimeFormat.formatMillis(a.bestMillis()) : "—",
                "holder", a.bestPlayer().isEmpty() ? "—" : a.bestPlayer());
    }
}
