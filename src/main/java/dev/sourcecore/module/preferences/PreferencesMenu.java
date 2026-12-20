package dev.sourcecore.module.preferences;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.gui.Menu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.storage.PlayerData;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.WeatherType;
import org.bukkit.entity.Player;

/** Panel de preferencias individuales del jugador. */
public final class PreferencesMenu extends Menu {

    private static final long[] TIME_CYCLE = {-1L, 23000L, 1000L, 6000L, 12000L, 13000L, 18000L};

    private final PreferencesModule module;

    public PreferencesMenu(SourceCorePlugin plugin, Player viewer, PreferencesModule module) {
        super(plugin, viewer, 3);
        this.module = module;
    }

    @Override
    protected Component title() {
        return msg().component(viewer, "gui.prefs.title");
    }

    private Component state(boolean on) {
        return msg().component(viewer, on ? "gui.common.on" : "gui.common.off");
    }

    @Override
    protected void build() {
        fillEmpty();
        PlayerData data = plugin.players().ensure(viewer);
        if (data == null) {
            plugin.messenger().error(viewer, "errors.database");
            closeButton(22);
            return;
        }

        set(10, iconGlow(Material.NOTE_BLOCK, data.sounds(), "gui.prefs.sounds", Messenger.c("state", state(data.sounds()))),
                click -> {
                    module.setSounds(viewer, !data.sounds());
                    refresh();
                });
        set(11, iconGlow(Material.BELL, data.notifications(), "gui.prefs.notifications",
                Messenger.c("state", state(data.notifications()))), click -> {
            module.setNotifications(viewer, !data.notifications());
            refresh();
        });
        set(12, iconGlow(Material.OAK_SIGN, data.actionbar(), "gui.prefs.actionbar", Messenger.c("state", state(data.actionbar()))),
                click -> {
                    module.setActionBar(viewer, !data.actionbar());
                    refresh();
                });
        set(18, iconGlow(Material.PAPER, data.chatEnabled(), "gui.prefs.chat", Messenger.c("state", state(data.chatEnabled()))),
                click -> {
                    module.setChatEnabled(viewer, !data.chatEnabled());
                    refresh();
                });
        set(19, iconGlow(Material.WRITABLE_BOOK, data.privateMessages(), "gui.prefs.private-messages",
                Messenger.c("state", state(data.privateMessages()))), click -> {
            module.setPrivateMessages(viewer, !data.privateMessages());
            refresh();
        });
        set(17, iconGlow(Material.NAME_TAG, data.mentions(), "gui.prefs.mentions",
                Messenger.c("state", state(data.mentions()))), click -> {
            module.setMentions(viewer, !data.mentions());
            refresh();
        });
        if (module.allows("hide-players")) {
            set(13, iconGlow(Material.ENDER_EYE, data.hidePlayers(), "gui.prefs.hide-players",
                    Messenger.c("state", state(data.hidePlayers()))), click -> {
                module.setHidePlayers(viewer, !data.hidePlayers());
                refresh();
            });
        }
        if (module.allows("language")) {
            set(14, icon(Material.WRITABLE_BOOK, "gui.prefs.language", Messenger.p("language", msg().language(viewer))),
                    click -> module.openSelector(viewer, () -> new PreferencesMenu(plugin, viewer, module)));
        }

        String timeText = data.ptime() < 0 ? plugin.messenger().plain(viewer, "gui.common.default") : String.valueOf(data.ptime());
        if (module.allows("time")) set(15, icon(Material.CLOCK, "gui.prefs.time", Messenger.p("value", timeText)), click -> {
            if (click.isRight()) {
                module.setTime(viewer, -1L);
            } else {
                int index = 0;
                for (int i = 0; i < TIME_CYCLE.length; i++) {
                    if (TIME_CYCLE[i] == data.ptime()) {
                        index = i;
                    }
                }
                module.setTime(viewer, TIME_CYCLE[(index + 1) % TIME_CYCLE.length]);
            }
            refresh();
        });

        String weatherText = data.pweather() == null ? plugin.messenger().plain(viewer, "gui.common.default") : data.pweather();
        if (module.allows("weather")) set(16, icon(Material.WATER_BUCKET, "gui.prefs.weather", Messenger.p("value", weatherText)), click -> {
            if (click.isRight() || "DOWNFALL".equals(data.pweather())) {
                module.setWeather(viewer, null);
            } else if (data.pweather() == null) {
                module.setWeather(viewer, WeatherType.CLEAR);
            } else {
                module.setWeather(viewer, WeatherType.DOWNFALL);
            }
            refresh();
        });
        closeButton(22);
    }
}
