package dev.sourcecore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Un jugador deja de estar AFK. */
public final class AfkExitEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final long afkMillis;

    public AfkExitEvent(Player player, long afkMillis) {
        this.player = player;
        this.afkMillis = afkMillis;
    }

    public Player getPlayer() {
        return player;
    }

    /** Milisegundos que estuvo en estado AFK. */
    public long getAfkMillis() {
        return afkMillis;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
