package dev.sourcecore.module.preferences;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.LanguageChangedEvent;
import dev.sourcecore.api.event.PreferenceChangedEvent;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.gui.SelectorMenu;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.storage.PlayerData;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.WeatherType;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Preferencias personales persistentes: hora, clima, visibilidad, sonidos, notificaciones e idioma. */
public final class PreferencesModule extends AbstractModule implements Listener {

    /** Valores nombrados para /ptime (ticks del día). */
    public static final Map<String, Long> TIMES = Map.of(
            "sunrise", 23000L, "day", 1000L, "noon", 6000L, "sunset", 12000L, "night", 13000L, "midnight", 18000L);

    public PreferencesModule(SourceCorePlugin plugin) {
        super(plugin, "preferences");
    }

    @Override
    protected void start() {
        listen(this);
        commands(new PtimeCommand(), new PweatherCommand(), new PreferencesCommand(), new LanguageCommand());
        applyAll();
    }

    @Override
    protected void stop() {
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        for (Player player : online) {
            player.resetPlayerTime();
            player.resetPlayerWeather();
        }
        for (int i = 0; i < online.size(); i++) {
            Player first = online.get(i);
            for (int j = i + 1; j < online.size(); j++) {
                Player second = online.get(j);
                first.showPlayer(plugin, second);
                second.showPlayer(plugin, first);
            }
        }
    }

    /** Interruptores del servidor (config.yml: preferences.allow-time, -weather, -hide-players, -language). */
    public boolean allows(String feature) {
        return plugin.configs().get("config.yml").getBoolean("preferences.allow-" + feature, true);
    }

    private boolean denied(CommandSender sender, String feature) {
        if (allows(feature)) {
            return false;
        }
        plugin.messenger().error(sender, "player.preferences.disabled");
        return true;
    }

    // ---- Aplicación ----

    public void apply(Player player) {
        PlayerData data = plugin.players().ensure(player);
        applyPersonal(player, data);
        boolean hideEnabled = allows("hide-players");
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(player)) {
                continue;
            }
            PlayerData otherData = plugin.players().get(other.getUniqueId());
            setVisibility(player, other, hideEnabled && data != null && data.hidePlayers());
            setVisibility(other, player, hideEnabled && otherData != null && otherData.hidePlayers());
        }
    }

    private void applyPersonal(Player player, PlayerData data) {
        if (data != null && (data.ptime() < -1L || data.ptime() >= 24_000L)) {
            data.ptime(data.ptime() < 0L ? -1L : data.ptime() % 24_000L);
            changed(player, data, "ptime", String.valueOf(data.ptime()));
        }
        if (data != null && allows("time") && data.ptime() >= 0) {
            player.setPlayerTime(data.ptime(), data.ptimeRelative());
        } else {
            player.resetPlayerTime();
        }

        WeatherType personalWeather = null;
        if (data != null && data.pweather() != null) {
            try {
                personalWeather = WeatherType.valueOf(data.pweather());
            } catch (IllegalArgumentException ignored) {
                data.pweather(null);
                changed(player, data, "pweather", "null");
            }
        }
        if (data != null && allows("weather") && personalWeather != null) {
            player.setPlayerWeather(personalWeather);
        } else {
            player.resetPlayerWeather();
        }
    }

    private void setVisibility(Player viewer, Player target, boolean hide) {
        if (hide) {
            viewer.hidePlayer(plugin, target);
        } else {
            viewer.showPlayer(plugin, target);
        }
    }

    /** Aplica los ajustes personales una vez y procesa cada pareja de visibilidad una sola vez. */
    private void applyAll() {
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        Map<UUID, PlayerData> dataByPlayer = new HashMap<>();
        for (Player player : online) {
            PlayerData data = plugin.players().ensure(player);
            if (data != null) {
                dataByPlayer.put(player.getUniqueId(), data);
            }
            applyPersonal(player, data);
        }
        boolean hideEnabled = allows("hide-players");
        for (int i = 0; i < online.size(); i++) {
            Player first = online.get(i);
            PlayerData firstData = dataByPlayer.get(first.getUniqueId());
            for (int j = i + 1; j < online.size(); j++) {
                Player second = online.get(j);
                PlayerData secondData = dataByPlayer.get(second.getUniqueId());
                setVisibility(first, second, hideEnabled && firstData != null && firstData.hidePlayers());
                setVisibility(second, first, hideEnabled && secondData != null && secondData.hidePlayers());
            }
        }
    }

    @Override
    public void reload() {
        // Los interruptores globales también afectan a las preferencias ya aplicadas a jugadores conectados.
        applyAll();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        apply(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        later(() -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                apply(player);
            }
        }, 1L);
    }

    // ---- Cambios de preferencias ----

    private PlayerData data(Player player) {
        return plugin.players().ensure(player);
    }

    private void changed(Player player, PlayerData data, String preference, String value) {
        plugin.players().changed(data);
        Bukkit.getPluginManager().callEvent(new PreferenceChangedEvent(player, preference, value));
    }

    public void setSounds(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.sounds(value);
        changed(player, data, "sounds", String.valueOf(value));
    }

    public void setChatEnabled(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.chatEnabled(value);
        changed(player, data, "chat", String.valueOf(value));
    }

    public void setPrivateMessages(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.privateMessages(value);
        changed(player, data, "private-messages", String.valueOf(value));
    }

    public void setMentions(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.mentions(value);
        changed(player, data, "mentions", String.valueOf(value));
    }

    public void setNotifications(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.notifications(value);
        changed(player, data, "notifications", String.valueOf(value));
    }

    public void setActionBar(Player player, boolean value) {
        PlayerData data = data(player);
        if (data == null) return;
        data.actionbar(value);
        changed(player, data, "actionbar", String.valueOf(value));
    }

    public void setHidePlayers(Player player, boolean value) {
        if (!allows("hide-players")) {
            return;
        }
        PlayerData data = data(player);
        if (data == null) return;
        data.hidePlayers(value);
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(player)) {
                continue;
            }
            if (value) {
                player.hidePlayer(plugin, other);
            } else {
                player.showPlayer(plugin, other);
            }
        }
        changed(player, data, "hide-players", String.valueOf(value));
    }

    /** ticks &lt; 0 restablece la hora real. */
    public void setTime(Player player, long ticks) {
        if (!allows("time")) {
            return;
        }
        PlayerData data = data(player);
        if (data == null) return;
        if (ticks < 0) {
            data.ptime(-1L);
            player.resetPlayerTime();
        } else {
            data.ptime(ticks % 24000L);
            data.ptimeRelative(false);
            player.setPlayerTime(data.ptime(), false);
        }
        changed(player, data, "ptime", String.valueOf(data.ptime()));
    }

    /** null restablece el clima real. */
    public void setWeather(Player player, WeatherType weather) {
        if (!allows("weather")) {
            return;
        }
        PlayerData data = data(player);
        if (data == null) return;
        if (weather == null) {
            data.pweather(null);
            player.resetPlayerWeather();
        } else {
            data.pweather(weather.name());
            player.setPlayerWeather(weather);
        }
        changed(player, data, "pweather", String.valueOf(data.pweather()));
    }

    /** Cambia el idioma individual; false si no existe o no está habilitado. */
    public boolean setLanguage(Player player, String code) {
        String normalized = dev.sourcecore.lang.Localization.normalize(code);
        if (!allows("language") || normalized == null || !plugin.localization().exists(normalized)
                || !plugin.enabledLanguages().contains(normalized)) {
            return false;
        }
        PlayerData data = data(player);
        if (data == null) return false;
        String old = plugin.messenger().language(player);
        data.language(normalized);
        plugin.players().changed(data);
        Bukkit.getPluginManager().callEvent(new LanguageChangedEvent(player, old, normalized));
        return true;
    }

    public void resetLanguage(Player player) {
        if (!allows("language")) return;
        PlayerData data = data(player);
        if (data == null) return;
        String old = plugin.messenger().language(player);
        data.language(null);
        plugin.players().changed(data);
        Bukkit.getPluginManager().callEvent(new LanguageChangedEvent(player, old, plugin.messenger().language(player)));
    }

    // ---- Comandos ----

    private final class PtimeCommand extends SimpleCommand {
        PtimeCommand() {
            super(PreferencesModule.this.plugin, "ptime", "sourcecore.ptime");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (denied(sender, "time")) {
                return;
            }
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            if (args.length == 0) {
                usage(sender);
                return;
            }
            String arg = args[0].toLowerCase(Locale.ROOT);
            if (arg.equals("reset")) {
                setTime(player, -1L);
                plugin.messenger().ok(player, "player.ptime.reset");
                return;
            }
            Long ticks = TIMES.get(arg);
            if (ticks == null) {
                int parsed = parseInt(arg);
                if (parsed < 0 || parsed > 24000) {
                    usage(sender);
                    return;
                }
                ticks = (long) parsed;
            }
            setTime(player, ticks);
            plugin.messenger().ok(player, "player.ptime.set", Messenger.p("time", ticks));
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) {
                return List.of();
            }
            List<String> options = new ArrayList<>(TIMES.keySet());
            options.add("reset");
            return filter(args[0], options);
        }
    }

    private final class PweatherCommand extends SimpleCommand {
        PweatherCommand() {
            super(PreferencesModule.this.plugin, "pweather", "sourcecore.pweather");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (denied(sender, "weather")) {
                return;
            }
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            if (args.length == 0) {
                usage(sender);
                return;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "clear", "sun" -> {
                    setWeather(player, WeatherType.CLEAR);
                    plugin.messenger().ok(player, "player.pweather.clear");
                }
                case "rain", "downfall", "storm" -> {
                    setWeather(player, WeatherType.DOWNFALL);
                    plugin.messenger().ok(player, "player.pweather.rain");
                }
                case "reset" -> {
                    setWeather(player, null);
                    plugin.messenger().ok(player, "player.pweather.reset");
                }
                default -> usage(sender);
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            return args.length == 1 ? filter(args[0], List.of("clear", "rain", "reset")) : List.of();
        }
    }

    private final class PreferencesCommand extends SimpleCommand {
        PreferencesCommand() {
            super(PreferencesModule.this.plugin, "preferences", "sourcecore.preferences", "prefs");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            Player player = requirePlayer(sender);
            if (player != null) {
                new PreferencesMenu(plugin, player, PreferencesModule.this).open();
            }
        }
    }

    private final class LanguageCommand extends SimpleCommand {
        LanguageCommand() {
            super(PreferencesModule.this.plugin, "language", "sourcecore.preferences.language", "idioma", "lang");
        }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (denied(sender, "language")) {
                return;
            }
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            if (args.length == 0) {
                openSelector(player, null);
                return;
            }
            if (args[0].equalsIgnoreCase("reset")) {
                resetLanguage(player);
                plugin.messenger().ok(player, "player.language.reset");
                return;
            }
            if (setLanguage(player, args[0])) {
                plugin.messenger().ok(player, "player.language.changed", Messenger.p("language", args[0]));
            } else {
                plugin.messenger().error(player, "player.language.unknown", Messenger.p("language", args[0]));
            }
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length != 1) {
                return List.of();
            }
            List<String> options = new ArrayList<>(plugin.enabledLanguages());
            options.add("reset");
            return filter(args[0], options);
        }
    }

    /** Abre el selector de idioma individual. */
    public void openSelector(Player player, java.util.function.Supplier<dev.sourcecore.gui.Menu> parent) {
        SelectorMenu.strings(plugin, player, "gui.language.player-title", new ArrayList<>(plugin.enabledLanguages()),
                Material.WRITABLE_BOOK, parent, code -> {
                    if (setLanguage(player, code)) {
                        plugin.messenger().ok(player, "player.language.changed", Messenger.p("language", code));
                    }
                    if (parent != null) {
                        dev.sourcecore.gui.Menu menu = parent.get();
                        if (menu != null) {
                            menu.open();
                            return;
                        }
                    }
                    player.closeInventory();
                }).open();
    }
}
