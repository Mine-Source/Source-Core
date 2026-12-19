package dev.sourcecore.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** Fires synchronously after a SourceCore mail message or its attachment is durably committed. */
public final class ChatMailReceivedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID senderId;
    private final String senderName;
    private final UUID recipientId;
    private final String recipientName;
    private final String subject;
    private final boolean hasAttachment;

    public ChatMailReceivedEvent(UUID senderId, String senderName, UUID recipientId,
                                 String recipientName, String subject, boolean hasAttachment) {
        this.senderId = senderId;
        this.senderName = senderName;
        this.recipientId = recipientId;
        this.recipientName = recipientName;
        this.subject = subject;
        this.hasAttachment = hasAttachment;
    }

    public UUID senderId() { return senderId; }
    public String senderName() { return senderName; }
    public UUID recipientId() { return recipientId; }
    public String recipientName() { return recipientName; }
    public String subject() { return subject; }
    public boolean hasAttachment() { return hasAttachment; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
