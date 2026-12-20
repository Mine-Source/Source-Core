package dev.sourcecore.storage;

import java.util.UUID;

/** Datos persistentes de un jugador: preferencias, idioma y estadísticas básicas. */
public final class PlayerData {

    private final UUID uuid;
    private volatile String name;
    private volatile String language;
    private volatile long ptime = -1L;
    private volatile boolean ptimeRelative;
    private volatile String pweather;
    private volatile boolean hidePlayers;
    private volatile boolean sounds = true;
    private volatile boolean notifications = true;
    private volatile boolean mentions = true;
    private volatile boolean chatEnabled = true;
    private volatile boolean privateMessages = true;
    private volatile boolean actionbar = true;
    private volatile long firstJoin;
    private volatile long lastSeen;
    private volatile long playtimeTicks;

    public PlayerData(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    public PlayerData copy() {
        PlayerData c = new PlayerData(uuid, name);
        c.language = language;
        c.ptime = ptime;
        c.ptimeRelative = ptimeRelative;
        c.pweather = pweather;
        c.hidePlayers = hidePlayers;
        c.sounds = sounds;
        c.notifications = notifications;
        c.mentions = mentions;
        c.chatEnabled = chatEnabled;
        c.privateMessages = privateMessages;
        c.actionbar = actionbar;
        c.firstJoin = firstJoin;
        c.lastSeen = lastSeen;
        c.playtimeTicks = playtimeTicks;
        return c;
    }

    public UUID uuid() { return uuid; }
    public String name() { return name; }
    public void name(String value) { this.name = value; }
    public String language() { return language; }
    public void language(String value) { this.language = value; }
    public long ptime() { return ptime; }
    public void ptime(long value) { this.ptime = value; }
    public boolean ptimeRelative() { return ptimeRelative; }
    public void ptimeRelative(boolean value) { this.ptimeRelative = value; }
    public String pweather() { return pweather; }
    public void pweather(String value) { this.pweather = value; }
    public boolean hidePlayers() { return hidePlayers; }
    public void hidePlayers(boolean value) { this.hidePlayers = value; }
    public boolean sounds() { return sounds; }
    public void sounds(boolean value) { this.sounds = value; }
    public boolean notifications() { return notifications; }
    public void notifications(boolean value) { this.notifications = value; }
    public boolean mentions() { return mentions; }
    public void mentions(boolean value) { this.mentions = value; }
    public boolean chatEnabled() { return chatEnabled; }
    public void chatEnabled(boolean value) { this.chatEnabled = value; }
    public boolean privateMessages() { return privateMessages; }
    public void privateMessages(boolean value) { this.privateMessages = value; }
    public boolean actionbar() { return actionbar; }
    public void actionbar(boolean value) { this.actionbar = value; }
    public long firstJoin() { return firstJoin; }
    public void firstJoin(long value) { this.firstJoin = value; }
    public long lastSeen() { return lastSeen; }
    public void lastSeen(long value) { this.lastSeen = value; }
    public long playtimeTicks() { return playtimeTicks; }
    public void playtimeTicks(long value) { this.playtimeTicks = value; }
}
