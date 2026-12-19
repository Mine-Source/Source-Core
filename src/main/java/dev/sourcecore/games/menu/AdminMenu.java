package dev.sourcecore.games.menu;

import dev.sourcecore.games.SourceGamesRuntime;
import dev.sourcecore.games.core.MapService;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.core.EventManager;
import dev.sourcecore.games.games.GameRegistry;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Panel de administración: todo se configura con clics. Textos en lang/*.yml. */
public final class AdminMenu {

    private static final Map<String, Material> ICONS = Map.of(
            "sumo", Material.SLIME_BLOCK,
            "knockback", Material.BLAZE_ROD,
            "boxing", Material.LEATHER_CHESTPLATE,
            "parkour", Material.FEATHER,
            "dropper", Material.ANVIL,
            "tntrun", Material.TNT,
            "spleef", Material.DIAMOND_SHOVEL,
            "blockparty", Material.WHITE_WOOL);

    private final SourceGamesRuntime plugin;
    private final MenuService menus;
    private RulesMenu rules;

    private RulesMenu rules() {
        if (rules == null) rules = new RulesMenu(plugin, menus, this::openHome);
        return rules;
    }
    private final Map<UUID, String> pendingDelete = new HashMap<>();
    private final Map<UUID, Location> pendingWarp = new HashMap<>();
    private final java.util.Set<UUID> pendingMigrate = new java.util.HashSet<>();

    AdminMenu(SourceGamesRuntime plugin, MenuService menus) {
        this.plugin = plugin;
        this.menus = menus;
    }

    private String raw(String key) {
        return plugin.messages().raw(key);
    }

    private String plainRaw(String key) {
        return menus.plainRaw(key);
    }

    private void say(Player p, String key, Object... kv) {
        plugin.messages().send(p, key, kv);
    }

    private List<String> lines(String... keys) {
        List<String> out = new ArrayList<>();
        for (String k : keys) out.add(raw(k));
        return out;
    }

    private Material iconOf(String gameId) {
        return ICONS.getOrDefault(gameId, Material.PAPER);
    }

    /** Escapa etiquetas MiniMessage de textos que vienen de la configuración o del usuario. */
    private static String safe(String text) {
        return MiniMessage.miniMessage().escapeTags(text);
    }

    // ================= Inicio =================

    public void openHome(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("gui.admin.title"), 3);
        menus.button(h, 10, menus.keyed(Material.NETHER_STAR, "gui.admin.events"), this::openEvents);
        menus.button(h, 12, menus.keyed(Material.MAP, "gui.admin.arenas"), this::openArenas);
        menus.button(h, 13, menus.keyed(Material.REPEATER, "gui.rules.open"), pl -> rules().openMain(pl));
        menus.button(h, 14, menus.keyed(Material.COMMAND_BLOCK, "gui.admin.games"), this::openGames);
        menus.button(h, 16, menus.keyed(Material.WRITABLE_BOOK, "gui.admin.reload"), pl -> {
            plugin.reloadAll(); plugin.audit().admin(pl.getName(), "reload", "configuración");
            say(pl, "admin.reloaded");
            openHome(pl);
        });

        boolean hasLobby = plugin.globalLobby() != null;
        menus.button(h, 20, menus.keyed(Material.ENDER_PEARL, "gui.admin.lobby",
                        "status", plainRaw(hasLobby ? "state.set" : "state.unset")),
                pl -> {
                    plugin.setGlobalLobby(pl.getLocation()); plugin.audit().admin(pl.getName(), "lobby.set", "general");
                    say(pl, "admin.lobby.set");
                    openHome(pl);
                },
                pl -> {
                    plugin.clearGlobalLobby(); plugin.audit().admin(pl.getName(), "lobby.clear", "general");
                    say(pl, "admin.lobby.cleared");
                    openHome(pl);
                });

        menus.button(h, 22, menus.keyed(Material.BOOK, "gui.admin.language",
                        "lang", plugin.messages().languageName()),
                pl -> {
                    String next = "es".equals(plugin.messages().languageCode()) ? "en" : "es";
                    plugin.messages().setLanguage(next); plugin.audit().admin(pl.getName(), "language", next);
                    say(pl, "admin.lang-changed", "lang", plugin.messages().languageName());
                    openHome(pl);
                });

        menus.button(h, 18, menus.keyed(Material.REDSTONE_TORCH, "gui.admin.migrate"), pl -> {
            if (!pendingMigrate.remove(pl.getUniqueId())) {
                List<String> preview = plugin.migrator().migrateAll(false);
                if (preview.isEmpty()) {
                    say(pl, "admin.migrate-none");
                } else {
                    for (String c : preview.subList(0, Math.min(10, preview.size()))) {
                        say(pl, "admin.migrate-line", "change", c);
                    }
                    say(pl, "admin.migrate-preview", "count", preview.size());
                    say(pl, "admin.migrate-confirm");
                    pendingMigrate.add(pl.getUniqueId());
                }
            } else {
                List<String> changes = plugin.migrator().migrateAll(true);
                plugin.audit().admin(pl.getName(), "config.migrate", changes.size() + " cambios");
                plugin.reloadAll();
                say(pl, changes.isEmpty() ? "admin.migrate-none" : "admin.migrate-done", "count", changes.size());
            }
            openHome(pl);
        });
        menus.button(h, 24, menus.keyed(Material.BARRIER, "gui.admin.close"), Player::closeInventory);
        menus.show(p, h);
    }

    // ================= Eventos =================

    public void openEvents(Player p) {
        EventManager ev = plugin.events();
        boolean auto = plugin.getConfig().getBoolean("events.enabled", false);
        MenuHolder h = menus.newAdminMenu(raw("gui.events.title"), 3);

        menus.button(h, 4, menus.keyed(Material.BOOK, "gui.events.status",
                "phase", plainRaw("phase." + ev.phase().name().toLowerCase()),
                "game", ev.plainGameName(),
                "count", ev.participantCount(),
                "max", ev.maxPlayers(),
                "seconds", ev.secondsLeft()), this::openEvents);

        menus.button(h, 11, menus.keyed(Material.LIME_DYE, "gui.events.start"), pl -> {
            boolean ok = ev.adminStart(null); plugin.audit().admin(pl.getName(), "event.start", String.valueOf(ok));
            say(pl, ok ? "admin.event.started" : "admin.event.start-failed");
            openEvents(pl);
        });

        menus.button(h, 13, menus.keyed(Material.BARRIER, "gui.events.cancel"), pl -> {
            plugin.audit().admin(pl.getName(), "event.cancel", "-"); say(pl, ev.adminCancel() ? "admin.event.cancelled" : "admin.event.none");
            openEvents(pl);
        });

        menus.button(h, 15, menus.dynamic(Material.COMPARATOR, "gui.events.auto",
                        lines(auto ? "state.active" : "state.inactive", "gui.common.switch")), pl -> {
            boolean now = !plugin.getConfig().getBoolean("events.enabled", true);
            plugin.getConfig().set("events.enabled", now); plugin.audit().admin(pl.getName(), "events.auto", String.valueOf(now));
            plugin.persistConfig();
            say(pl, now ? "admin.event.auto-on" : "admin.event.auto-off");
            openEvents(pl);
        });

        menus.button(h, 21, menus.keyed(Material.CLOCK, "gui.events.timing"), this::openTiming);
        String mode = plugin.getConfig().getString("match.return-to", "original").toLowerCase(java.util.Locale.ROOT);
        menus.button(h, 16, menus.keyed(Material.ENDER_PEARL, "gui.events.return", "value", plainRaw("return." + mode)),
                pl -> cycleReturn(pl, 1), pl -> cycleReturn(pl, -1));
        String fb = plugin.getConfig().getString("match.fallback", "lobby").toLowerCase(java.util.Locale.ROOT);
        menus.button(h, 17, menus.keyed(Material.LEVER, "gui.events.fallback", "value", plainRaw("fallback." + fb)),
                pl -> cycleFallback(pl), pl -> cycleFallback(pl));
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), this::openHome);
        menus.show(p, h);
    }

    /** Alterna el respaldo de 'original': lobby general o ejecutar match.command. */
    private void cycleFallback(Player p) {
        String current = plugin.getConfig().getString("match.fallback", "lobby").toLowerCase(java.util.Locale.ROOT);
        String next = "command".equals(current) ? "lobby" : "command";
        plugin.getConfig().set("match.fallback", next);
        plugin.persistConfig();
        plugin.audit().admin(p.getName(), "match.fallback", next);
        say(p, "admin.return-changed", "value", plainRaw("fallback." + next));
        openEvents(p);
    }

    /** Cambia el destino al terminar: original -> lobby -> spawn (clic derecho, al revés). */
    private void cycleReturn(Player p, int delta) {
        List<String> modes = List.of("original", "lobby", "spawn");
        String current = plugin.getConfig().getString("match.return-to", "original").toLowerCase(java.util.Locale.ROOT);
        int index = Math.max(0, modes.indexOf(current));
        String next = modes.get(Math.floorMod(index + delta, modes.size()));
        plugin.getConfig().set("match.return-to", next);
        plugin.persistConfig();
        plugin.audit().admin(p.getName(), "match.return-to", next);
        say(p, "admin.return-changed", "value", plainRaw("return." + next));
        openEvents(p);
    }

    // ================= Tiempos globales =================

    /** Ajustes de tiempo del servidor: inscripciones, cuenta regresiva e intervalo entre eventos. */
    public void openTiming(Player p) {
        var c = plugin.getConfig();
        MenuHolder h = menus.newAdminMenu(raw("gui.timing.title"), 3);
        menus.button(h, 10, menus.keyed(Material.CLOCK, "gui.timing.signup",
                        "value", c.getInt("events.signup-seconds", 45) + " s"),
                pl -> adjust(pl, "events.signup-seconds", 5, 10, 600),
                pl -> adjust(pl, "events.signup-seconds", -5, 10, 600));
        menus.button(h, 12, menus.keyed(Material.REPEATER, "gui.timing.countdown",
                        "value", c.getInt("events.countdown-seconds", 5) + " s"),
                pl -> adjust(pl, "events.countdown-seconds", 1, 3, 30),
                pl -> adjust(pl, "events.countdown-seconds", -1, 3, 30));
        int min = c.getInt("events.interval-min-minutes", 15);
        int max = c.getInt("events.interval-max-minutes", 30);
        menus.button(h, 14, menus.keyed(Material.CLOCK, "gui.timing.interval-min",
                        "value", min + " min"),
                pl -> adjust(pl, "events.interval-min-minutes", 1, 1, Math.max(1, c.getInt("events.interval-max-minutes", 30))),
                pl -> adjust(pl, "events.interval-min-minutes", -1, 1, Math.max(1, c.getInt("events.interval-max-minutes", 30))));
        menus.button(h, 16, menus.keyed(Material.CLOCK, "gui.timing.interval-max",
                        "value", max + " min"),
                pl -> adjust(pl, "events.interval-max-minutes", 1, Math.max(1, c.getInt("events.interval-min-minutes", 15)), 720),
                pl -> adjust(pl, "events.interval-max-minutes", -1, Math.max(1, c.getInt("events.interval-min-minutes", 15)), 720));
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), this::openEvents);
        menus.show(p, h);
    }

    /** Suma delta al ajuste, lo limita a [min, max], lo guarda y reabre la pantalla. */
    private void adjust(Player p, String path, int delta, int min, int max) {
        int current = plugin.getConfig().getInt(path);
        int value = current + delta;
        if (value < min || value > max) {
            say(p, "admin.arena.timing-limit", "value", current);
            openTiming(p);
            return;
        }
        plugin.getConfig().set(path, value); plugin.audit().admin(p.getName(), "timing", path + "=" + value);
        plugin.persistConfig();
        say(p, "admin.arena.timing-changed", "value", value);
        openTiming(p);
    }

    // ================= Minijuegos =================

    public void openGames(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("gui.games.title"), 3);
        int slot = 10;
        for (String id : GameRegistry.IDS) {
            boolean on = plugin.games().isEnabled(id);
            String name = plugin.games().config(id).getString("name", id);
            List<String> lore = List.of(
                    raw("gui.line.desc"),
                    "",
                    raw(on ? "gui.line.state-on" : "gui.line.state-off"),
                    raw(on ? "gui.line.action-off" : "gui.line.action-on"));
            menus.button(h, slot++, menus.customItem(iconOf(id), "gui.games." + id, name, lore,
                            "desc", plainRaw("game." + id + ".desc")),
                    pl -> {
                        plugin.games().setEnabled(id, !on); plugin.audit().admin(pl.getName(), "game.toggle", id + "=" + !on);
                        say(pl, on ? "admin.game.deactivated" : "admin.game.activated", "game", plugin.games().plainName(id));
                        openGames(pl);
                    });
        }
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), this::openHome);
        menus.show(p, h);
    }

    // ================= Lista de arenas =================

    public void openArenas(Player p) {
        MenuHolder h = menus.newAdminMenu(raw("gui.arenas.title"), 6);
        int slot = 0;
        for (Arena a : plugin.arenas().all()) {
            if (slot >= 45) break;
            List<String> problems = plugin.arenas().problems(a);
            List<String> lore = lines(
                    "gui.line.game",
                    problems.isEmpty() ? "gui.line.ready" : "gui.line.missing",
                    a.enabled() ? "gui.line.enabled" : "gui.line.disabled",
                    a.busy() ? "gui.line.busy" : "gui.line.free",
                    "gui.line.open");
            menus.button(h, slot++, menus.item(iconOf(a.gameId()), raw("gui.arenas.item.name"), lore,
                            "arena", a.name(),
                            "game", plugin.games().plainName(a.gameId()),
                            "missing", joinMissing(problems)),
                    pl -> openArenaDetail(pl, a.name()));
        }
        if (plugin.arenas().all().isEmpty()) {
            menus.button(h, 22, menus.keyed(Material.PAPER, "gui.arenas.empty"), pl -> { });
        }
        menus.button(h, 48, menus.keyed(Material.EMERALD_BLOCK, "gui.arenas.new"), pl -> openPicker(pl,
                id -> createArena(pl, id),
                () -> openArenas(pl)));
        menus.button(h, 49, menus.keyed(Material.ARROW, "gui.common.back"), this::openHome);
        menus.show(p, h);
    }

    private void createArena(Player p, String gameId) {
        String name = nextName(gameId);
        plugin.arenas().create(name, gameId); plugin.audit().admin(p.getName(), "arena.create", name + " (" + gameId + ")");
        say(p, "admin.arena.created", "arena", name);
        openArenaDetail(p, name);
    }

    private String nextName(String gameId) {
        int i = 1;
        while (plugin.arenas().get(gameId + "-" + i) != null) i++;
        return gameId + "-" + i;
    }

    /** Selector de minijuego. onPick recibe el id elegido; back vuelve a la pantalla anterior. */
    private void openPicker(Player p, Consumer<String> onPick, Runnable back) {
        MenuHolder h = menus.newAdminMenu(raw("gui.picker.title"), 3);
        int slot = 10;
        for (String id : GameRegistry.IDS) {
            String game = id;
            String name = plugin.games().config(id).getString("name", id);
            List<String> lore = List.of("<gray><desc>", "", raw("gui.picker.pick"));
            menus.button(h, slot++, menus.customItem(iconOf(id), "gui.picker." + id, name, lore,
                    "desc", plainRaw("game." + id + ".desc")), pl -> onPick.accept(game));
        }
        menus.button(h, 22, menus.keyed(Material.ARROW, "gui.common.back"), pl -> back.run());
        menus.show(p, h);
    }

    // ================= Detalle de arena =================

    public void openArenaDetail(Player p, String name) {
        Arena a = plugin.arenas().get(name);
        if (a == null) {
            say(p, "admin.arena.gone");
            openArenas(p);
            return;
        }
        MenuHolder h = menus.newAdminMenu(raw("gui.arena.title"), 5, "arena", name);
        List<String> problems = plugin.arenas().problems(a);
        String game = plugin.games().plainName(a.gameId());
        boolean p1 = plugin.arenas().pos1(p.getUniqueId()) != null;
        boolean p2 = plugin.arenas().pos2(p.getUniqueId()) != null;
        boolean needsExit = Arena.needsExit(a.gameId());

        menus.button(h, 4, menus.item(Material.BOOK, raw("gui.arena.info.name"), lines(
                        "gui.line.game",
                        problems.isEmpty() ? "gui.line.ready" : "gui.line.missing",
                        a.enabled() ? "gui.line.enabled" : "gui.line.disabled",
                        a.busy() ? "gui.line.busy" : "gui.line.free"),
                "arena", name, "game", game, "missing", joinMissing(problems)), pl -> openArenaDetail(pl, name));


        menus.button(h, 11, menus.keyed(Material.ARMOR_STAND, "gui.arena.spawns",
                        "count", a.spawns().size()),
                pl -> placeIn(pl, name, pl.getLocation(), x -> x.addSpawn(pl.getLocation()), "admin.arena.spawn-added"),
                pl -> edit(pl, name, Arena::clearSpawns, "admin.arena.spawns-cleared"));

        menus.button(h, 12, menus.keyed(Material.TARGET, "gui.arena.exit",
                        "status", plainRaw(a.exit() != null ? "state.set" : (needsExit ? "gui.arena.line.exit-required" : "state.unset"))),
                pl -> placeIn(pl, name, pl.getLocation(), x -> x.setExit(pl.getLocation()), "admin.arena.exit-set"));

        menus.button(h, 13, menus.keyed(Material.IRON_BARS, "gui.arena.checkpoints",
                        "count", a.checkpoints().size()),
                pl -> placeIn(pl, name, pl.getLocation(), x -> x.addCheckpoint(pl.getLocation()), "admin.arena.checkpoint-added"),
                pl -> edit(pl, name, Arena::clearCheckpoints, "admin.arena.checkpoints-cleared"));

        menus.button(h, 19, menus.keyed(Material.LIGHT_BLUE_WOOL, "gui.arena.pos1",
                        "status", plainRaw(p1 ? "gui.arena.line.pos-saved" : "gui.arena.line.pos-missing")), pl -> {
            plugin.arenas().setPos1(pl.getUniqueId(), pl.getLocation());
            say(pl, "admin.arena.pos1-saved");
            openArenaDetail(pl, name);
        });

        menus.button(h, 20, menus.keyed(Material.BLUE_WOOL, "gui.arena.pos2",
                        "status", plainRaw(p2 ? "gui.arena.line.pos-saved" : "gui.arena.line.pos-missing")), pl -> {
            plugin.arenas().setPos2(pl.getUniqueId(), pl.getLocation());
            say(pl, "admin.arena.pos2-saved");
            openArenaDetail(pl, name);
        });

        menus.button(h, 21, menus.keyed(Material.MAP, "gui.arena.apply"), pl -> {
            Location c1 = plugin.arenas().pos1(pl.getUniqueId());
            Location c2 = plugin.arenas().pos2(pl.getUniqueId());
            if (c1 == null || c2 == null) {
                say(pl, "admin.arena.need-pos");
                openArenaDetail(pl, name);
            } else if (c1.getWorld() == null || !c1.getWorld().equals(c2.getWorld())) {
                say(pl, "admin.arena.pos-world");
                openArenaDetail(pl, name);
            } else {
                edit(pl, name, x -> x.setBounds(c1, c2), "admin.arena.bounds-ok");
            }
        });

        int base = a.durationSeconds() > 0 ? a.durationSeconds()
                : plugin.games().config(a.gameId()).getInt("max-duration-seconds", 240);
        String shown = a.durationSeconds() > 0 ? a.durationSeconds() + " s" : base + " s (juego)";
        menus.button(h, 22, menus.keyed(Material.CLOCK, "gui.arena.duration", "value", shown),
                pl -> setDuration(pl, name, base + 30),
                pl -> setDuration(pl, name, base - 30));
        menus.button(h, 23, menus.item(a.enabled() ? Material.LIME_DYE : Material.GRAY_DYE,
                        raw(a.enabled() ? "state.enabled" : "state.disabled"),
                        lines("gui.common.switch")), pl -> {
            Arena fresh = plugin.arenas().get(name);
            if (fresh != null) {
                fresh.setEnabled(!fresh.enabled());
                plugin.arenas().save();
                say(pl, fresh.enabled() ? "admin.arena.toggled-on" : "admin.arena.toggled-off");
            }
            openArenaDetail(pl, name);
        });

        menus.button(h, 24, menus.keyed(Material.COMPASS, "gui.arena.game", "game", game), pl -> openPicker(pl,
                id -> edit(pl, name, x -> x.setGameId(id), "admin.arena.game-set"),
                () -> openArenaDetail(pl, name)));

        menus.button(h, 25, menus.keyed(Material.FIREWORK_ROCKET, "gui.arena.start"), pl -> {
            Arena fresh = plugin.arenas().get(name);
            boolean ok = fresh != null && plugin.events().adminStart(fresh);
            say(pl, ok ? "admin.arena.start-ok" : "admin.arena.start-fail", "arena", name);
            openArenaDetail(pl, name);
        });

        boolean confirming = name.equals(pendingDelete.get(p.getUniqueId()));
        menus.button(h, 31, menus.keyed(Material.LAVA_BUCKET, confirming ? "gui.arena.delete-confirm" : "gui.arena.delete"),
                pl -> {
                    if (name.equals(pendingDelete.get(pl.getUniqueId()))) {
                        pendingDelete.remove(pl.getUniqueId());
                        Arena fresh = plugin.arenas().get(name);
                        if (fresh != null && fresh.busy()) {
                            say(pl, "admin.arena.delete-busy");
                            openArenaDetail(pl, name);
                        } else {
                            plugin.arenas().delete(name); plugin.audit().admin(pl.getName(), "arena.delete", name);
                            say(pl, "admin.arena.deleted", "arena", name);
                            openArenas(pl);
                        }
                    } else {
                        pendingDelete.put(pl.getUniqueId(), name);
                        openArenaDetail(pl, name);
                    }
                });

        Location origin = pendingWarp.get(p.getUniqueId());
        menus.button(h, 28, menus.keyed(Material.ENDER_EYE, "gui.arena.warp-from",
                        "status", plainRaw(origin != null ? "state.set" : "state.unset")),
                pl -> {
                    pendingWarp.put(pl.getUniqueId(), pl.getLocation());
                    say(pl, "admin.arena.warp-origin-set");
                    openArenaDetail(pl, name);
                },
                pl -> {
                    pendingWarp.remove(pl.getUniqueId());
                    say(pl, "admin.arena.warp-origin-cleared");
                    openArenaDetail(pl, name);
                });

        menus.button(h, 29, menus.keyed(Material.ENDER_PEARL, "gui.arena.warp-to", "count", a.warps().size()),
                pl -> {
                    Location from = pendingWarp.remove(pl.getUniqueId());
                    if (from == null) {
                        say(pl, "admin.arena.warp-need-origin");
                        openArenaDetail(pl, name);
                    } else {
                        edit(pl, name, x -> x.addWarp(from, pl.getLocation()), "admin.arena.warp-added");
                    }
                },
                pl -> edit(pl, name, Arena::clearWarps, "admin.arena.warps-cleared"));

        // Bloques peligrosos: punto bajo los pies o material bajo los pies (para todo el material)
        menus.button(h, 30, menus.keyed(Material.TNT, "gui.arena.hazard-point", "count", a.hazardPoints().size()),
                pl -> placeIn(pl, name, pl.getLocation().clone().subtract(0, 1, 0), x -> x.addHazardPoint(pl.getLocation().clone().subtract(0, 1, 0)),
                        "admin.arena.hazard-point-added"),
                pl -> edit(pl, name, Arena::clearHazardPoints, "admin.arena.hazard-point-cleared"));
        menus.button(h, 32, menus.keyed(Material.MAGMA_BLOCK, "gui.arena.hazard-hand",
                        "count", a.hazardMaterials().size()),
                pl -> {
                    Material hand = pl.getInventory().getItemInMainHand().getType();
                    if (hand.isAir() || !hand.isBlock()) {
                        say(pl, "admin.arena.hazard-invalid");
                        openArenaDetail(pl, name);
                    } else {
                        edit(pl, name, x -> x.addHazardMaterial(hand), "admin.arena.hazard-material-added");
                    }
                },
                pl -> edit(pl, name, Arena::clearHazardMaterials, "admin.arena.hazard-material-cleared"));
        menus.button(h, 33, menus.keyed(Material.CHEST, "gui.arena.hazard-inventory",
                        "count", a.hazardMaterials().size()),
                pl -> {
                    List<Material> found = new ArrayList<>();
                    for (ItemStack it : pl.getInventory().getStorageContents()) {
                        if (it != null && !it.getType().isAir() && it.getType().isBlock()) found.add(it.getType());
                    }
                    if (found.isEmpty()) {
                        say(pl, "admin.arena.hazard-invalid");
                        openArenaDetail(pl, name);
                    } else {
                        edit(pl, name, x -> { for (Material m : found) x.addHazardMaterial(m); },
                                "admin.arena.hazard-material-added");
                    }
                },
                pl -> edit(pl, name, Arena::clearHazardMaterials, "admin.arena.hazard-material-cleared"));

        // Herramientas: verificar y copiar (se activan en config.yml -> extras)
        menus.button(h, 10, menus.keyed(Material.FILLED_MAP, "gui.arena.save-map",
                        "state", plainRaw(plugin.maps().valid(a) ? "map.state.ok" : "map.state.none")),
                pl -> saveMap(pl, name));
        if (plugin.getConfig().getBoolean("extras.verify", true)) {
            menus.button(h, 14, menus.keyed(Material.BOOK, "gui.arena.verify"), pl -> verify(pl, name));
        }

        menus.button(h, 40, menus.keyed(Material.ARROW, "gui.common.back"), this::openArenas);
        menus.show(p, h);
    }

    /** Aplica un cambio (bloqueado si la arena está en uso) y reabre el detalle. */
    private void edit(Player p, String name, Consumer<Arena> change, String okKey) {
        Arena a = plugin.arenas().get(name);
        if (a == null) {
            say(p, "admin.arena.gone");
            openArenas(p);
            return;
        }
        if (a.busy()) {
            say(p, "admin.arena.busy");
        } else {
            change.accept(a);
            plugin.arenas().save();
            plugin.audit().admin(p.getName(), okKey, name);
            say(p, okKey, "count", a.spawns().size(), "game", plugin.games().plainName(a.gameId()),
                    "arena", name, "value", a.durationSeconds() + " s");
        }
        openArenaDetail(p, name);
    }

    /** Revisa la arena y escribe en el chat qué puede fallar antes de abrir inscripciones. */
    private void verify(Player p, String name) {
        Arena a = plugin.arenas().get(name);
        if (a == null) {
            say(p, "admin.arena.gone");
            return;
        }
        say(p, "verify.title", "arena", name);
        int problems = 0;
        for (String missing : plugin.arenas().problems(a)) {
            say(p, "verify.missing", "missing", missingName(missing));
            problems++;
        }
        if (a.world() != null && org.bukkit.Bukkit.getWorld(a.world()) == null) {
            say(p, "verify.world-missing", "world", a.world());
            problems++;
        }
        for (int i = 0; i < a.spawns().size(); i++) {
            if (!a.contains(a.spawns().get(i))) { say(p, "verify.spawn-outside", "index", i + 1); problems++; }
        }
        if (a.exit() != null && !a.contains(a.exit())) { say(p, "verify.exit-outside"); problems++; }
        for (Location c : a.checkpoints()) {
            if (!a.contains(c)) { say(p, "verify.checkpoint-outside"); problems++; break; }
        }
        for (Location h : a.hazardPoints()) {
            if (!a.contains(h)) { say(p, "verify.hazard-outside"); problems++; break; }
        }
        for (Arena.Warp w : a.warps()) {
            if (!a.contains(w.from())) { say(p, "verify.warp-outside"); problems++; break; }
        }
        for (Arena.Warp w : a.warps()) {
            if (w.to().getWorld() == null) { say(p, "verify.warp-world-missing"); problems++; break; }
        }
        if (plugin.globalLobby() == null) say(p, "verify.no-global-lobby");
        for (String error : plugin.games().validate(a.gameId())) say(p, "verify.config-error", "error", error);
        org.bukkit.configuration.file.YamlConfiguration game = plugin.games().config(a.gameId());
        if (game != null) {
            if (!game.getBoolean("enabled", true)) { say(p, "verify.game-disabled"); problems++; }
            if (game.getInt("min-players", 2) > a.maxPlayers()) { say(p, "verify.bad-players"); problems++; }
        }
        if (a.busy()) { say(p, "verify.busy"); problems++; }
        if (problems == 0) say(p, "verify.ok");
    }

    private String missingName(String key) {
        return raw("verify.item." + key);
    }

    /** Lista de lo que falta, traducida al idioma del servidor (texto plano). */
    private String joinMissing(List<String> keys) {
        List<String> names = new ArrayList<>();
        for (String k : keys) names.add(plainRaw("verify.item." + k));
        return String.join(", ", names);
    }

    /** Duración de la arena: rechaza valores fuera de 30 s - 2 h en vez de cambiarlos en silencio. */
    private void setDuration(Player p, String name, int seconds) {
        if (seconds < 30 || seconds > 7200) {
            say(p, "admin.arena.duration-limit");
            openArenaDetail(p, name);
            return;
        }
        edit(p, name, x -> x.setDurationSeconds(seconds), "admin.arena.duration-changed");
    }

    /** Coloca un punto solo si está dentro de los límites de la arena (si ya están definidos). */
    private void placeIn(Player p, String name, Location loc, java.util.function.Consumer<Arena> change, String okKey) {
        Arena a = plugin.arenas().get(name);
        if (a != null && !a.canPlace(loc)) {
            say(p, "admin.arena.outside-bounds");
            openArenaDetail(p, name);
            return;
        }
        edit(p, name, change, okKey);
    }

    /** Guarda el mapa actual de la arena para poder regenerarlo después de cada partida. */
    private void saveMap(Player p, String name) {
        Arena a = plugin.arenas().get(name);
        if (a == null) return;
        if (a.busy()) {
            say(p, "admin.arena.map-busy");
        } else {
            MapService.SaveResult r = plugin.maps().save(a);
            if (r.ok()) {
                plugin.audit().admin(p.getName(), "map.save", name + " (" + r.blocks() + " bloques)");
                say(p, "admin.arena.map-saved", "blocks", r.blocks());
            } else {
                say(p, r.error(), "max", r.max());
            }
        }
        openArenaDetail(p, name);
    }
}
