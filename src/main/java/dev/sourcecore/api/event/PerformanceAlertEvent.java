package dev.sourcecore.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Se dispara cuando SourceCore emite una alerta de rendimiento, límites o protección. */
public final class PerformanceAlertEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String id;
    private final String category;
    private final String severity;
    private final String message;

    public PerformanceAlertEvent(String id, String category, String severity, String message) {
        this.id = id;
        this.category = category;
        this.severity = severity;
        this.message = message;
    }

    /** Identificador estable de la alerta (por ejemplo, "tps-low"). */
    public String getId() {
        return id;
    }

    /** Categoría: performance, entities, redstone, blocks, protection. */
    public String getCategory() {
        return category;
    }

    /** INFO, WARNING o CRITICAL. */
    public String getSeverity() {
        return severity;
    }

    /** Texto plano en el idioma predeterminado del servidor. */
    public String getMessage() {
        return message;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
