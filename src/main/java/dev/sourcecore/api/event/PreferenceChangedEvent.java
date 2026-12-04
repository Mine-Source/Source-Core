package dev.sourcecore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Una preferencia individual del jugador cambió (sounds, notifications, hide-players, actionbar, ptime, pweather). */
public final class PreferenceChangedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String preference;
    private final String newValue;

    public PreferenceChangedEvent(Player player, String preference, String newValue) {
        this.player = player;
        this.preference = preference;
        this.newValue = newValue;
    }

    public Player getPlayer() {
        return player;
    }

    public String getPreference() {
        return preference;
    }

    public String getNewValue() {
        return newValue;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
