package dev.sourcecore.api.event;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Se dispara antes de fusionar dos entidades vivas en un stack lógico.
 * Otros plugins pueden cancelar la fusión para conservar el comportamiento individual.
 */
public final class EntityStackMergeEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final LivingEntity source;
    private final LivingEntity target;
    private final int requestedAmount;
    private boolean cancelled;

    public EntityStackMergeEvent(LivingEntity source, LivingEntity target, int requestedAmount) {
        this.source = source;
        this.target = target;
        this.requestedAmount = Math.max(1, requestedAmount);
    }

    public LivingEntity getSource() {
        return source;
    }

    public LivingEntity getTarget() {
        return target;
    }

    /** Número de miembros que la operación pretende transferir. */
    public int getRequestedAmount() {
        return requestedAmount;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
