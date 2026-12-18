package dev.sourcecore.core;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.ModuleStateChangedEvent;
import dev.sourcecore.warp.WarpPaymentCoordinator;
import org.bukkit.Bukkit;

import java.io.IOException;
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
 * Registra módulos y gestiona su ciclo de vida. Resuelve dependencias antes
 * del arranque y libera dependientes antes de detener un módulo requerido.
 */
public final class ModuleManager {

    private final SourceCorePlugin plugin;
    private final Map<String, Module> modules = new LinkedHashMap<>();
    private final Set<String> active = new LinkedHashSet<>();
    private final Map<String, String> blocked = new LinkedHashMap<>();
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

    public Map<String, String> blockedReasons() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(blocked));
    }

    public Optional<String> blockedReason(String id) {
        return Optional.ofNullable(blocked.get(id));
    }

    /** Orden de arranque calculado a partir de las dependencias declaradas. */
    public List<String> dependencyOrder() {
        return dependencyPlan().order().stream().map(Module::id).toList();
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

    /** Alinea el estado real con modules.yml sin arrancar módulos con dependencias inválidas. */
    public void reconcile() {
        DependencyPlan plan = dependencyPlan();
        blocked.clear();
        blocked.putAll(plan.problems());

        for (Module module : reverseShutdownOrder(plan)) {
            if (plan.problems().containsKey(module.id()) && isActive(module.id())) {
                disableOne(module);
            }
        }

        for (Module module : plan.order()) {
            String id = module.id();
            if (!isConfiguredEnabled(id)) {
                if (isActive(id)) {
                    disable(id);
                }
                continue;
            }
            String dependencyIssue = unavailableDependency(module);
            if (dependencyIssue != null) {
                blocked.put(id, dependencyIssue);
                if (isActive(id)) {
                    disable(id);
                }
                plugin.getLogger().warning("El módulo " + id + " queda bloqueado: " + dependencyIssue);
                continue;
            }
            if (!isActive(id) && !startModule(module)) {
                persistDisabledState(id, "falló al iniciar");
            }
        }
        plugin.commands().syncPlayers();
        recoverWarpPaymentsIfAvailable();
    }

    /** Notifica a los módulos activos que la configuración cambió, en orden de dependencias. */
    public void reloadActive() {
        DependencyPlan plan = dependencyPlan();
        blocked.clear();
        blocked.putAll(plan.problems());
        boolean commandsChanged = false;

        for (Module module : reverseShutdownOrder(plan)) {
            if (plan.problems().containsKey(module.id()) && isActive(module.id())) {
                disableOne(module);
                commandsChanged = true;
            }
        }

        for (Module module : plan.order()) {
            String id = module.id();
            if (!isActive(id)) {
                continue;
            }
            String dependencyIssue = unavailableDependency(module);
            if (dependencyIssue != null) {
                blocked.put(id, dependencyIssue);
                disable(id);
                commandsChanged = true;
                continue;
            }
            try {
                module.reload();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.SEVERE, "Error recargando el módulo " + id
                        + "; se desactivará para evitar dejarlo parcialmente configurado.", ex);
                // Fail-closed: un módulo que no pudo aplicar su nueva configuración no debe seguir activo.
                commandsChanged = true;
                disable(id);
                persistDisabledState(id, "falló al recargar");
            }
        }
        if (commandsChanged) {
            plugin.commands().syncPlayers();
        }
        recoverWarpPaymentsIfAvailable();
    }

    private void recoverWarpPaymentsIfAvailable() {
        if (!isActive("economy")) return;
        plugin.services().find(WarpPaymentCoordinator.class).ifPresent(coordinator ->
                coordinator.recover().whenComplete((count, failure) -> {
                    if (failure != null) plugin.getLogger().log(Level.SEVERE,
                            "Paid warp payment recovery failed.", failure);
                    else if (count != null && count > 0) plugin.getLogger().info(
                            "Paid warp operations recovered: " + count);
                }));
    }

    private void persistDisabledState(String id, String reason) {
        plugin.configs().get("modules.yml").set("modules." + id, false);
        try {
            plugin.configs().save("modules.yml");
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "El módulo " + id + " " + reason
                    + " y no se pudo persistir su desactivación; revisa modules.yml.", ex);
        }
    }

    public boolean enable(String id) {
        Module module = modules.get(id);
        if (module == null || isActive(id)) {
            return false;
        }
        DependencyPlan plan = dependencyPlan();
        String graphProblem = plan.problems().get(id);
        if (graphProblem != null) {
            blocked.put(id, graphProblem);
            plugin.getLogger().warning("No se puede activar " + id + ": " + graphProblem);
            return false;
        }
        String dependencyIssue = unavailableDependency(module);
        if (dependencyIssue != null) {
            blocked.put(id, dependencyIssue);
            plugin.getLogger().warning("No se puede activar " + id + ": " + dependencyIssue);
            return false;
        }
        boolean started = startModule(module);
        if (started && "economy".equals(id)) recoverWarpPaymentsIfAvailable();
        return started;
    }

    public boolean disable(String id) {
        Module module = modules.get(id);
        if (module == null) {
            return false;
        }
        DependencyPlan plan = dependencyPlan();
        boolean changed = false;
        for (Module candidate : reverseShutdownOrder(plan)) {
            if (!candidate.id().equals(id) && isActive(candidate.id())
                    && dependsTransitivelyOn(candidate.id(), id, new LinkedHashSet<>())) {
                disableOne(candidate);
                changed = true;
            }
        }
        if (isActive(id)) {
            changed = disableOne(module) || changed;
        }
        return changed;
    }

    public void disableAll() {
        shuttingDown = true;
        DependencyPlan plan = dependencyPlan();
        for (Module module : reverseShutdownOrder(plan)) {
            if (isActive(module.id())) {
                disableOne(module);
            }
        }
    }

    private boolean startModule(Module module) {
        String id = module.id();
        try {
            module.enable();
            active.add(id);
            blocked.remove(id);
            fire(id, true);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudo activar el módulo " + id, ex);
            active.remove(id);
            safeDisable(module);
            plugin.commands().unregisterAll(id);
            if (plugin.services() != null) {
                plugin.services().unregisterOwner(id);
            }
            return false;
        }
    }

    private boolean disableOne(Module module) {
        String id = module.id();
        if (!active.contains(id)) {
            return false;
        }
        safeDisable(module);
        plugin.commands().unregisterAll(id);
        if (plugin.services() != null) {
            plugin.services().unregisterOwner(id);
        }
        active.remove(id);
        blocked.remove(id);
        fire(id, false);
        return true;
    }

    private String unavailableDependency(Module module) {
        for (String dependency : dependenciesOf(module)) {
            if (!modules.containsKey(dependency)) {
                return "falta el módulo requerido " + dependency;
            }
            if (!isConfiguredEnabled(dependency)) {
                return "la dependencia " + dependency + " está desactivada en modules.yml";
            }
            if (!isActive(dependency)) {
                return "la dependencia " + dependency + " no está activa";
            }
        }
        return null;
    }

    private boolean dependsTransitivelyOn(String candidateId, String targetId, Set<String> visited) {
        if (!visited.add(candidateId)) {
            return false;
        }
        Module candidate = modules.get(candidateId);
        if (candidate == null) {
            return false;
        }
        for (String dependency : dependenciesOf(candidate)) {
            if (targetId.equals(dependency)
                    || dependsTransitivelyOn(dependency, targetId, visited)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> dependenciesOf(Module module) {
        try {
            Set<String> declared = module.dependencies();
            return declared == null ? Set.of() : new LinkedHashSet<>(declared);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "No se pudieron leer las dependencias del módulo "
                    + module.id(), ex);
            return Set.of();
        }
    }

    private DependencyPlan dependencyPlan() {
        List<Module> order = new ArrayList<>();
        Map<String, String> problems = new LinkedHashMap<>();
        Set<String> visiting = new LinkedHashSet<>();
        Set<String> visited = new LinkedHashSet<>();
        for (Module module : modules.values()) {
            visit(module, visiting, visited, order, problems);
        }
        return new DependencyPlan(List.copyOf(order), Map.copyOf(problems));
    }

    private boolean visit(Module module, Set<String> visiting, Set<String> visited,
                          List<Module> order, Map<String, String> problems) {
        String id = module.id();
        if (visited.contains(id)) {
            return !problems.containsKey(id);
        }
        if (visiting.contains(id)) {
            problems.putIfAbsent(id, "dependencia circular detectada");
            return false;
        }
        visiting.add(id);
        boolean valid = true;
        Set<String> dependencies;
        try {
            dependencies = module.dependencies();
        } catch (RuntimeException ex) {
            dependencies = null;
            problems.putIfAbsent(id, "no se pudieron leer las dependencias");
            valid = false;
        }
        if (dependencies == null) {
            problems.putIfAbsent(id, "la declaración de dependencias es nula");
            valid = false;
        } else {
            for (String dependency : dependencies) {
                if (dependency == null || !dependency.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
                    problems.putIfAbsent(id, "identificador de dependencia no válido");
                    valid = false;
                    continue;
                }
                if (dependency.equals(id)) {
                    problems.putIfAbsent(id, "dependencia circular detectada");
                    valid = false;
                    continue;
                }
                Module required = modules.get(dependency);
                if (required == null) {
                    problems.putIfAbsent(id, "falta el módulo requerido " + dependency);
                    valid = false;
                    continue;
                }
                if (!visit(required, visiting, visited, order, problems)) {
                    problems.putIfAbsent(id, "la dependencia " + dependency + " no está disponible");
                    valid = false;
                }
            }
        }
        visiting.remove(id);
        visited.add(id);
        if (valid) {
            order.add(module);
        } else {
            problems.putIfAbsent(id, "grafo de dependencias inválido");
        }
        return valid;
    }

    private List<Module> reverseShutdownOrder(DependencyPlan plan) {
        List<Module> ordered = new ArrayList<>(plan.order());
        Set<String> included = new LinkedHashSet<>();
        for (Module module : ordered) {
            included.add(module.id());
        }
        for (Module module : modules.values()) {
            if (included.add(module.id())) {
                ordered.add(module);
            }
        }
        Collections.reverse(ordered);
        return ordered;
    }

    private record DependencyPlan(List<Module> order, Map<String, String> problems) {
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
