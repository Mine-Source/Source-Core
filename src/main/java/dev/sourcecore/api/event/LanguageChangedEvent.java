package dev.sourcecore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** El idioma individual de un jugador cambió. */
public final class LanguageChangedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String oldLanguage;
    private final String newLanguage;

    public LanguageChangedEvent(Player player, String oldLanguage, String newLanguage) {
        this.player = player;
        this.oldLanguage = oldLanguage;
        this.newLanguage = newLanguage;
    }

    public Player getPlayer() {
        return player;
    }

    public String getOldLanguage() {
        return oldLanguage;
    }

    public String getNewLanguage() {
        return newLanguage;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
