package dev.sourcecore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/** Fired after a player's equipped join-title metadata has been refreshed. */
public final class CosmeticJoinTitleEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String title;
    private final String subtitle;
    private final String audience;

    public CosmeticJoinTitleEvent(Player player, String title, String subtitle, String audience) {
        this.player = Objects.requireNonNull(player, "player");
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        this.audience = "all".equalsIgnoreCase(audience) ? "all" : "self";
    }

    public Player player() { return player; }
    public String title() { return title; }
    public String subtitle() { return subtitle; }
    public String audience() { return audience; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
