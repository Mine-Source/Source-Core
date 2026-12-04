package dev.sourcecore.core;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;

/**
 * Base de los módulos: registra listeners, tareas y comandos y los libera de forma
 * garantizada al desactivar, incluso si {@link #start()} falló a medias.
 */
public abstract class AbstractModule implements Module {

    protected final SourceCorePlugin plugin;
    private final String id;
    private final List<Listener> listeners = new ArrayList<>();
    private final List<BukkitTask> tasks = new ArrayList<>();

    protected AbstractModule(SourceCorePlugin plugin, String id) {
        this.plugin = plugin;
        this.id = id;
    }

    @Override
    public final String id() {
        return id;
    }

    @Override
    public final void enable() {
        start();
    }

    @Override
    public final void disable() {
        try {
            stop();
        } finally {
            for (BukkitTask task : tasks) {
                task.cancel();
            }
            tasks.clear();
            for (Listener listener : listeners) {
                HandlerList.unregisterAll(listener);
            }
            listeners.clear();
        }
    }

    /** Registra listeners, tareas y comandos del módulo. */
    protected abstract void start();

    /** Libera recursos propios (mapas, estados visuales). Listeners y tareas se liberan solos. */
    protected void stop() {
    }

    protected final void listen(Listener listener) {
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        listeners.add(listener);
    }

    protected final BukkitTask repeat(Runnable runnable, long delayTicks, long periodTicks) {
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin, runnable, delayTicks, periodTicks);
        tasks.add(task);
        return task;
    }

    protected final void commands(SimpleCommand... commands) {
        plugin.commands().register(id, commands);
    }

    protected final boolean cfgBool(String path, boolean def) {
        return plugin.configs().get("config.yml").getBoolean(path, def);
    }

    protected final int cfgInt(String path, int def) {
        return plugin.configs().get("config.yml").getInt(path, def);
    }

    protected final double cfgDouble(String path, double def) {
        return plugin.configs().get("config.yml").getDouble(path, def);
    }
}
