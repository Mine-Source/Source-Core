package dev.sourcecore.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Se dispara cuando un módulo de SourceCore se activa o desactiva. */
public final class ModuleStateChangedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String moduleId;
    private final boolean enabled;

    public ModuleStateChangedEvent(String moduleId, boolean enabled) {
        this.moduleId = moduleId;
        this.enabled = enabled;
    }

    public String getModuleId() {
        return moduleId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
