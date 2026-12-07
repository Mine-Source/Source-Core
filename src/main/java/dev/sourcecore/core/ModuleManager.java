package dev.sourcecore.core;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.ModuleStateChangedEvent;
import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;

/**
 * Registra módulos y gestiona su ciclo de vida. Un fallo en un módulo
 * nunca impide que los demás arranquen o se detengan.
 */
public final class ModuleManager {

    private final SourceCorePlugin plugin;
    private final Map<String, Module> modules = new LinkedHashMap<>();
    private final Set<String> active = new LinkedHashSet<>();
    private boolean shuttingDown;

    public ModuleManager(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void register(Module module) {
        java.util.Objects.requireNonNull(module, "module");
        String id = module.id();
        if (id == null || !id.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Identificador de módulo no válido: " + id);
        }
        if (modules.putIfAbsent(id, module) != null) {
            throw new IllegalArgumentException("Ya existe un módulo registrado con el identificador: " + id);
        }
    }

    public boolean isActive(String id) {
        return active.contains(id);
    }

    public Collection<Module> all() {
        return Collections.unmodifiableCollection(modules.values());
    }

    public List<String> ids() {
        return new ArrayList<>(modules.keySet());
    }

    public Optional<Module> get(String id) {
        return Optional.ofNullable(modules.get(id));
    }

    /** Instancia del módulo de ese tipo si está activo; null en caso contrario. */
    public <T extends Module> T active(Class<T> type) {
        for (Module module : modules.values()) {
            if (type.isInstance(module) && isActive(module.id())) {
                return type.cast(module);
            }
        }
        return null;
    }

    public boolean isConfiguredEnabled(String id) {
        return plugin.configs().get("modules.yml").getBoolean("modules." + id, true);
    }

    /** Alinea el estado real de los módulos con modules.yml. */
    public void reconcile() {
        for (Module module : modules.values()) {
            boolean wanted = isConfiguredEnabled(module.id());
            if (wanted && !isActive(module.id())) {
                if (!enable(module.id())) {
                    persistDisabledState(module.id(), "falló al iniciar");
                }
            } else if (!wanted && isActive(module.id())) {
                disable(module.id());
            }
        }
        plugin.commands().syncPlayers();
    }

    /** Notifica a los módulos activos que la configuración cambió. */
    public void reloadActive() {
        boolean commandsChanged = false;
        for (Module module : new ArrayList<>(modules.values())) {
            if (isActive(module.id())) {
                try {
                    module.reload();
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(Level.SEVERE, "Error recargando el módulo " + module.id()
                            + "; se desactivará para evitar dejarlo parcialmente configurado.", ex);
                    // Fail-closed: un módulo que no pudo aplicar su nueva configuración no debe seguir activo.
                    commandsChanged = true;
                    disable(module.id());
                    persistDisabledState(module.id(), "falló al recargar");
                }
            }
        }
        if (commandsChanged) {
            plugin.commands().syncPlayers();
        }
    }

    private void persistDisabledState(String id, String reason) {
        plugin.configs().get("modules.yml").set("modules." + id, false);
        try {
            plugin.configs().save("modules.yml");
        } catch (java.io.IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "El módulo " + id + " " + reason
                    + " y no se pudo persistir su desactivación; revisa modules.yml.", ex);
        }
    }

    public boolean enable(String id) {
        Module module = modules.get(id);
        if (module == null || isActive(id)) {
            return false;
        }
        try {
            module.enable();
            active.add(id);
            fire(id, true);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudo activar el módulo " + id, ex);
            active.remove(id);
            safeDisable(module);
            plugin.commands().unregisterAll(id);
            return false;
        }
    }

    public boolean disable(String id) {
        Module module = modules.get(id);
        if (module == null || !isActive(id)) {
            return false;
        }
        safeDisable(module);
        plugin.commands().unregisterAll(id);
        active.remove(id);
        fire(id, false);
        return true;
    }

    public void disableAll() {
        shuttingDown = true;
        List<Module> reversed = new ArrayList<>(modules.values());
        Collections.reverse(reversed);
        for (Module module : reversed) {
            if (isActive(module.id())) {
                safeDisable(module);
                plugin.commands().unregisterAll(module.id());
                active.remove(module.id());
            }
        }
    }

    private void fire(String id, boolean enabled) {
        if (!shuttingDown) {
            Bukkit.getPluginManager().callEvent(new ModuleStateChangedEvent(id, enabled));
        }
    }

    private void safeDisable(Module module) {
        try {
            module.disable();
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "Error al desactivar el módulo " + module.id(), ex);
        }
    }
}
