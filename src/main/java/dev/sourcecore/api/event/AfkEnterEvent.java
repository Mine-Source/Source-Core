package dev.sourcecore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Un jugador pasa a estado AFK. Se puede cancelar. */
public final class AfkEnterEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final boolean automatic;
    private boolean cancelled;

    public AfkEnterEvent(Player player, boolean automatic) {
        this.player = player;
        this.automatic = automatic;
    }

    public Player getPlayer() {
        return player;
    }

    /** true si se detectó por inactividad; false si el jugador usó /afk o la API. */
    public boolean isAutomatic() {
        return automatic;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
