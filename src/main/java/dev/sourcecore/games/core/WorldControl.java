package dev.sourcecore.games.core;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Fija la hora y el clima de los mundos de juego (config.yml -> world-control). */
public final class WorldControl {

    private final SourceGamesRuntime plugin;
    private BukkitTask task;
    private boolean invalidConfigWarned;

    public WorldControl(SourceGamesRuntime plugin) {
        this.plugin = plugin;
    }

    public void start() {
        stop();
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("world-control");
        if (c == null || !c.getBoolean("enabled", true)) return;
        task = Bukkit.getScheduler().runTaskTimer(plugin.core(), this::apply, 1L, 100L);
    }

    public void stop() {
        if (task != null) task.cancel();
        task = null;
    }

    private void apply() {
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("world-control");
        if (c == null) return;
        long time = c.getLong("time", 6000L);
        boolean lockTime = c.getBoolean("lock-time", true);
        boolean lockWeather = c.getBoolean("lock-weather", true);
        String configuredWeather = c.getString("weather", "clear");
        String weather = configuredWeather == null ? "" : configuredWeather.toLowerCase(Locale.ROOT);
        if (!SafetyRules.inRange(time, 0, 23999)
                || !List.of("clear", "rain", "thunder").contains(weather)) {
            if (!invalidConfigWarned) {
                plugin.getLogger().severe("world-control: hora o clima inválido; no se modificará ningún mundo.");
                invalidConfigWarned = true;
            }
            return;
        }
        invalidConfigWarned = false;

        for (World w : targets(c)) {
            if (lockTime) w.setTime(time);
            if (lockWeather) {
                switch (weather) {
                    case "rain" -> { w.setStorm(true); w.setThundering(false); }
                    case "thunder" -> { w.setStorm(true); w.setThundering(true); }
                    default -> { w.setStorm(false); w.setThundering(false); }
                }
            }
        }
    }

    /** Mundos configurados o, si la lista está vacía, los mundos donde hay arenas. */
    private List<World> targets(ConfigurationSection c) {
        Set<String> names = new LinkedHashSet<>(c.getStringList("worlds"));
        if (names.isEmpty()) {
            for (var a : plugin.arenas().all()) {
                if (a.world() != null) names.add(a.world());
            }
        }
        List<World> out = new ArrayList<>();
        for (String n : names) {
            World w = Bukkit.getWorld(n);
            if (w != null) out.add(w);
        }
        return out;
    }
}
