package dev.sourcecore.core;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Base de los módulos: registra listeners, tareas y comandos y los libera de forma
 * garantizada al desactivar, incluso si {@link #start()} falló a medias.
 */
public abstract class AbstractModule implements Module {

    protected final SourceCorePlugin plugin;
    private final String id;
    private final List<Listener> listeners = new ArrayList<>();
    private final List<BukkitTask> tasks = new ArrayList<>();
    /** Tareas únicas pendientes ({@link #later}, {@link #onMainThread}); se cancelan al desactivar el módulo. */
    private final Set<BukkitTask> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean active;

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
        active = true;
        start();
    }

    @Override
    public final void disable() {
        // Primero se marca como inactivo: ninguna tarea o devolución de llamada pendiente ejecutará ya nada del módulo.
        active = false;
        try {
            stop();
        } finally {
            for (BukkitTask task : tasks) {
                task.cancel();
            }
            tasks.clear();
            for (BukkitTask task : pending) {
                task.cancel();
            }
            pending.clear();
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

    /** Cancela y desregistra una tarea periódica reemplazada, evitando acumular referencias en recargas repetidas. */
    protected final void cancelTask(BukkitTask task) {
        if (task == null) {
            return;
        }
        task.cancel();
        tasks.remove(task);
        pending.remove(task);
    }

    /** ¿Sigue el módulo activo? Las tareas y devoluciones de llamada lo comprueban antes de actuar. */
    protected final boolean isActive() {
        return active;
    }

    /**
     * Ejecuta una tarea única en el hilo principal. Se registra para cancelarla al desactivar el módulo y,
     * aunque ya estuviera en cola, no ejecuta nada si el módulo dejó de estar activo. Puede llamarse desde cualquier hilo.
     * No captures entidades ni jugadores: guarda su UUID y vuelve a buscarlos dentro de la tarea.
     */
    protected final void later(Runnable runnable, long delayTicks) {
        if (!active || !plugin.isEnabled()) {
            return;
        }
        AtomicBoolean ran = new AtomicBoolean();
        AtomicReference<BukkitTask> self = new AtomicReference<>();
        try {
            BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                ran.set(true);
                BukkitTask me = self.get();
                if (me != null) {
                    pending.remove(me);
                }
                if (active) {
                    runnable.run();
                }
            }, Math.max(0L, delayTicks));
            self.set(task);
            pending.add(task);
            if (ran.get() || !active) {
                // Ya se ejecutó, o el módulo se desactivó mientras se programaba: no debe quedar registrada.
                pending.remove(task);
                if (!active) {
                    task.cancel();
                }
            }
        } catch (IllegalPluginAccessException ignored) {
            // El plugin se está desactivando: no hay nada que ejecutar.
        }
    }

    /** Pasa al hilo principal (siguiente tick) desde un hilo asíncrono, solo si el módulo sigue activo. */
    protected final void onMainThread(Runnable runnable) {
        later(runnable, 0L);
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
