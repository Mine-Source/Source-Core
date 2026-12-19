package dev.sourcecore.games.menu;

import dev.sourcecore.games.SourceGamesRuntime;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Reglas y horarios desde el panel: comandos en partida, hologramas, horarios fijos y sonidos.
 * Todo se valida antes de guardar y cada cambio queda en logs/admin.log.
 */
public final class RulesMenu {

    static final List<String> ALLOW_PRESETS = List.of("games", "sg", "sourcegames", "msg", "tell", "r", "list", "help");
    static final List<String> BLOCK_PRESETS = List.of("fly", "tp", "tpa", "tphere", "home", "back", "spawn", "msg",
            "tell", "kill", "gamemode", "give", "heal", "feed", "speed", "god", "enderchest", "ec", "workbench", "wb");
    static final List<String> SOUND_KEYS = List.of("announce", "signup", "countdown", "start", "eliminated",
            "victory", "defeat", "reward", "notify", "checkpoint", "hazard");
    private static final int[] SOUND_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};
    static final int MAX_ALLOWED = 20;
    static final int MAX_BLOCKED = 40;
    static final int MAX_TIMES = 12;
    private static final String CORE = "games";
    private static final Pattern COMMAND = Pattern.compile("[a-z0-9_]{1,32}");
    private static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

    private final SourceGamesRuntime plugin;
    private final MenuService menus;
    private final Consumer<Player> home;

    public RulesMenu(SourceGamesRuntime plugin, MenuService menus, Consumer<Player> home) {
        this.plugin = plugin;
        this.menus = menus;
        this.home = home;
    }

    // ---------- Principal ----------

    public void openMain(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("rules.title"), 3);
        menus.button(h, 10, menus.keyed(Material.ENCHANTED_BOOK, "gui.rules.commands"), this::openCommands);
        menus.button(h, 12, menus.keyed(Material.GLOW_ITEM_FRAME, "gui.rules.holograms"), this::openHolograms);
        menus.button(h, 14, menus.keyed(Material.CLOCK, "gui.rules.schedule"), this::openSchedule);
        menus.button(h, 16, menus.keyed(Material.NOTE_BLOCK, "gui.rules.sounds"), this::openSounds);
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), home);
        menus.show(p, h);
    }

    // ---------- Comandos en partida ----------

    public void openCommands(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("rules.commands.title"), 3);
        menus.button(h, 11, menus.keyed(Material.COMPARATOR, "gui.rules.mode", "value", plain("rules.mode." + mode())),
                this::toggleMode, this::toggleMode);
        menus.button(h, 13, menus.keyed(Material.PAPER, "gui.rules.allowed",
                "count", list("match-commands.allowed").size()), this::openAllowed);
        menus.button(h, 15, menus.keyed(Material.BARRIER, "gui.rules.blocked",
                "count", list("match-commands.blocked").size()), this::openBlocked);
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), this::openMain);
        menus.show(p, h);
    }

    private void openAllowed(Player p) { openList(p, true); }
    private void openBlocked(Player p) { openList(p, false); }

    private void openList(Player p, boolean allowed) {
        String path = allowed ? "match-commands.allowed" : "match-commands.blocked";
        List<String> current = list(path);
        List<String> presets = allowed ? ALLOW_PRESETS : BLOCK_PRESETS;
        MenuHolder h = menus.newAdminMenu(raw(allowed ? "rules.lists.allowed-title" : "rules.lists.blocked-title"), 6);

        int slot = 0;
        for (String cmd : presets) {
            boolean on = current.contains(cmd);
            menus.button(h, slot++, menus.keyed(on ? Material.LIME_DYE : Material.GRAY_DYE, "gui.rules.entry",
                    "name", "/" + cmd, "state", state(on)), pl -> toggle(pl, allowed, cmd));
        }
        int customSlot = presets.size();
        for (String cmd : current) {
            if (presets.contains(cmd) || customSlot >= 45) continue;
            menus.button(h, customSlot++, menus.keyed(Material.PAPER, "gui.rules.custom", "name", "/" + cmd),
                    pl -> toggle(pl, allowed, cmd));
        }
        menus.button(h, 49, menus.keyed(Material.NAME_TAG, "gui.rules.add"), pl -> askCommand(pl, allowed));
        menus.button(h, 53, menus.keyed(Material.ARROW, "gui.common.back"), this::openCommands);
        menus.show(p, h);
    }

    private void toggle(Player p, boolean allowed, String cmd) {
        String path = allowed ? "match-commands.allowed" : "match-commands.blocked";
        List<String> values = new ArrayList<>(list(path));
        if (values.contains(cmd)) {
            if (allowed && CORE.equals(cmd)) {
                say(p, "rules.error.core", "name", "/" + cmd);
            } else {
                values.remove(cmd);
                setValue(p, path, values, path + " -" + cmd);
            }
        } else {
            String error = addError(allowed, cmd, values.size());
            if (error != null) {
                say(p, error, "max", allowed ? MAX_ALLOWED : MAX_BLOCKED);
            } else {
                values.add(cmd);
                setValue(p, path, values, path + " +" + cmd);
            }
        }
        openList(p, allowed);
    }

    private void askCommand(Player p, boolean allowed) {
        String path = allowed ? "match-commands.allowed" : "match-commands.blocked";
        plugin.chat().ask(p, "input.prompt-command", text -> {
            String cmd = normalizeCommand(text);
            if (cmd == null) {
                say(p, "input.invalid-command");
                return false;
            }
            List<String> values = new ArrayList<>(list(path));
            if (values.contains(cmd)) {
                say(p, "input.duplicate", "name", "/" + cmd);
                return true;
            }
            String error = addError(allowed, cmd, values.size());
            if (error != null) {
                say(p, error, "max", allowed ? MAX_ALLOWED : MAX_BLOCKED);
                return true;
            }
            values.add(cmd);
            setValue(p, path, values, path + " +" + cmd);
            say(p, "rules.saved", "what", "/" + cmd);
            return true;
        }, () -> openList(p, allowed));
    }

    private void toggleMode(Player p) {
        String next = "listed".equals(mode()) ? "all" : "listed";
        if ("all".equals(next) && !list("match-commands.allowed").contains(CORE)) {
            say(p, "rules.error.core-missing");
            openCommands(p);
            return;
        }
        setValue(p, "match-commands.mode", next, "match-commands.mode " + next);
        say(p, "rules.saved", "what", plain("rules.mode." + next));
        openCommands(p);
    }

    /** Motivo por el que no se puede añadir el comando, o null si se puede. */
    private String addError(boolean allowed, String cmd, int size) {
        if (!allowed && CORE.equals(cmd)) return "rules.error.core-blocked";
        if (size >= (allowed ? MAX_ALLOWED : MAX_BLOCKED)) return "rules.error.full";
        return null;
    }

    static String normalizeCommand(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.startsWith("/")) t = t.substring(1).trim();
        return COMMAND.matcher(t).matches() ? t : null;
    }

    // ---------- Hologramas ----------

    public void openHolograms(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("rules.holograms.title"), 3);
        menus.button(h, 13, menus.keyed(Material.GLOW_ITEM_FRAME, "gui.rules.hologram-mode",
                        "value", plain("rules.holo." + holoMode())),
                this::toggleHolograms, this::toggleHolograms);
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), this::openMain);
        menus.show(p, h);
    }

    private void toggleHolograms(Player p) {
        String next = "always".equals(holoMode()) ? "event" : "always";
        setValue(p, "holograms.mode", next, "holograms.mode " + next);
        openHolograms(p);
    }

    private String holoMode() {
        return "always".equalsIgnoreCase(plugin.getConfig().getString("holograms.mode", "event")) ? "always" : "event";
    }

    // ---------- Horarios fijos ----------

    public void openSchedule(Player p) {
        boolean enabled = plugin.getConfig().getBoolean("schedule.enabled", false);
        List<String> times = list("schedule.times");
        MenuHolder h = menus.newAdminMenu(raw("rules.schedule.title"), 6);
        menus.button(h, 4, menus.keyed(enabled ? Material.LIME_DYE : Material.GRAY_DYE, "gui.rules.schedule-enabled",
                "value", state(enabled)), this::toggleSchedule);

        int slot = 9;
        for (int hour = 12; hour <= 23; hour++) {
            String t = String.format("%02d:00", hour);
            boolean on = times.contains(t);
            menus.button(h, slot++, menus.keyed(on ? Material.LIME_DYE : Material.GRAY_DYE, "gui.rules.time",
                    "name", t, "state", state(on)), pl -> toggleTime(pl, t));
        }
        int customSlot = 27;
        for (String t : times) {
            if (isPresetHour(t) || customSlot > 38) continue;
            menus.button(h, customSlot++, menus.keyed(Material.CLOCK, "gui.rules.custom-time", "name", t),
                    pl -> toggleTime(pl, t));
        }
        menus.button(h, 49, menus.keyed(Material.NAME_TAG, "gui.rules.add-time"), this::askTime);
        menus.button(h, 53, menus.keyed(Material.ARROW, "gui.common.back"), this::openMain);
        menus.show(p, h);
    }

    private static boolean isPresetHour(String t) {
        return t.matches("(1[2-9]|2[0-3]):00");
    }

    private void toggleSchedule(Player p) {
        boolean next = !plugin.getConfig().getBoolean("schedule.enabled", false);
        if (next && list("schedule.times").isEmpty()) {
            say(p, "rules.error.no-times");
        } else {
            setValue(p, "schedule.enabled", next, "schedule.enabled " + next);
        }
        openSchedule(p);
    }

    private void toggleTime(Player p, String t) {
        List<String> times = new ArrayList<>(list("schedule.times"));
        if (times.contains(t)) {
            times.remove(t);
            if (times.isEmpty() && plugin.getConfig().getBoolean("schedule.enabled", false)) {
                say(p, "rules.error.no-times");
                openSchedule(p);
                return;
            }
        } else if (times.size() >= MAX_TIMES) {
            say(p, "rules.error.full", "max", MAX_TIMES);
            openSchedule(p);
            return;
        } else {
            times.add(t);
        }
        Collections.sort(times);
        setValue(p, "schedule.times", times, "schedule.times " + String.join(",", times));
        openSchedule(p);
    }

    private void askTime(Player p) {
        plugin.chat().ask(p, "input.prompt-time", text -> {
            String t = normalizeTime(text);
            if (t == null) {
                say(p, "input.invalid-time");
                return false;
            }
            List<String> times = new ArrayList<>(list("schedule.times"));
            if (times.contains(t)) {
                say(p, "input.duplicate", "name", t);
                return true;
            }
            if (times.size() >= MAX_TIMES) {
                say(p, "rules.error.full", "max", MAX_TIMES);
                return true;
            }
            times.add(t);
            Collections.sort(times);
            setValue(p, "schedule.times", times, "schedule.times +" + t);
            say(p, "rules.saved", "what", t);
            return true;
        }, () -> openSchedule(p));
    }

    static String normalizeTime(String text) {
        String t = text.trim();
        if (t.matches("\\d:\\d{2}")) t = "0" + t;
        return TIME.matcher(t).matches() ? t : null;
    }

    // ---------- Sonidos ----------

    public void openSounds(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("rules.sounds.title"), 4);
        for (int i = 0; i < SOUND_KEYS.size(); i++) {
            String key = SOUND_KEYS.get(i);
            boolean on = plugin.getConfig().getBoolean("sounds." + key + ".enabled", true);
            menus.button(h, SOUND_SLOTS[i], menus.keyed(on ? Material.NOTE_BLOCK : Material.GRAY_DYE, "gui.rules.sound",
                            "name", plain("rules.sound." + key), "state", state(on)),
                    pl -> toggleSound(pl, key), pl -> testSound(pl, key));
        }
        menus.button(h, 31, menus.keyed(Material.ARROW, "gui.common.back"), this::openMain);
        menus.show(p, h);
    }

    private void toggleSound(Player p, String key) {
        String path = "sounds." + key + ".enabled";
        boolean next = !plugin.getConfig().getBoolean(path, true);
        setValue(p, path, next, path + " " + next);
        openSounds(p);
    }

    /** Prueba el sonido solo para quien lo pide. */
    private void testSound(Player p, String key) {
        if (!plugin.getConfig().getBoolean("sounds." + key + ".enabled", true)) {
            say(p, "rules.error.sound-disabled");
            return;
        }
        plugin.sounds().play(p, key);
    }

    // ---------- Utilidades ----------

    private void setValue(Player p, String path, Object value, String action) {
        plugin.getConfig().set(path, value);
        plugin.persistConfig();
        plugin.audit().admin(p.getName(), action, String.valueOf(value));
    }

    private String mode() {
        return "listed".equalsIgnoreCase(plugin.getConfig().getString("match-commands.mode", "all")) ? "listed" : "all";
    }

    private List<String> list(String path) {
        List<String> out = new ArrayList<>();
        for (String s : plugin.getConfig().getStringList(path)) {
            out.add(s.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private String state(boolean on) {
        return plain(on ? "rules.state.active" : "rules.state.inactive");
    }

    private void say(Player p, String key, Object... kv) {
        plugin.messages().send(p, key, kv);
    }

    private String raw(String key) {
        return plugin.messages().raw(key);
    }

    private String plain(String key) {
        return plugin.messages().plain(plugin.messages().raw(key));
    }
}
