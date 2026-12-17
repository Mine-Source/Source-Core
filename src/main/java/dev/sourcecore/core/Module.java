package dev.sourcecore.core;

import java.util.Set;

/**
 * Unidad funcional independiente de SourceCore. Cada módulo debe liberar
 * todos sus recursos (listeners, tareas, comandos) en {@link #disable()}.
 */
public interface Module {

    /** Identificador estable usado en modules.yml. */
    String id();

    /** Activa el módulo: registra listeners, tareas, comandos y servicios. */
    void enable();

    /** Desactiva el módulo liberando todo lo que registró. */
    void disable();

    /**
     * IDs de módulos que deben estar activos antes de habilitar este módulo.
     * El gestor valida dependencias, ordena el arranque y desactiva dependientes
     * antes de detener una dependencia requerida.
     */
    default Set<String> dependencies() {
        return Set.of();
    }

    /** Se invoca tras recargar la configuración mientras el módulo está activo. */
    default void reload() {
    }
}
