package dev.sourcecore.command;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.core.Module;
import dev.sourcecore.gui.admin.AlertsMenu;
import dev.sourcecore.gui.admin.ChunksMenu;
import dev.sourcecore.gui.admin.DashboardMenu;
import dev.sourcecore.gui.admin.DiagnoseMenu;
import dev.sourcecore.gui.admin.EntitiesMenu;
import dev.sourcecore.gui.admin.ModulesMenu;
import dev.sourcecore.gui.admin.OptimizeMenu;
import dev.sourcecore.gui.admin.PerformanceMenu;
import dev.sourcecore.gui.admin.SettingsCategoryMenu;
import dev.sourcecore.gui.lang.LanguageManagerMenu;
import dev.sourcecore.gui.wizard.SetupWizard;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.performance.Diagnostics;
import dev.sourcecore.performance.OptimizationAdvisor;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.performance.limits.MobStackingModule;
import dev.sourcecore.performance.cleanup.CleanupMenu;
import dev.sourcecore.performance.cleanup.CleanupModule;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.EntityCategory;
import dev.sourcecore.util.Platform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Comando raíz /sourcecore con todos sus subcomandos. */
public final class SourceCoreCommand extends SimpleCommand {

    private static final List<String> SUBCOMMANDS = List.of("help", "setup", "reload", "modules", "performance", "optimize",
            "diagnose", "entities", "chunks", "cleanup", "alerts", "stacker", "language", "settings", "audit", "info");

    private record PendingOptimization(List<OptimizationAdvisor.Recommendation> items, long expiresAtNanos) {
    }

    private static final int MAX_PENDING_OPTIMIZATIONS = 128;
    private final Map<String, PendingOptimization> pendingOptimizations = new LinkedHashMap<>();

    public SourceCoreCommand(SourceCorePlugin plugin) {
        super(plugin, "sourcecore", "sourcecore.use", "sc", "score");
    }

    private Messenger msg() {
        return plugin.messenger();
    }

    private void recordAudit(CommandSender sender, String action, String target, String outcome, String details) {
        if (plugin.audit() == null) return;
        java.util.UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
        String actorName = sender.getName();
        plugin.audit().record(actor, actorName, action, target, outcome, details);
    }

    private static String permissionOf(String sub) {
        return switch (sub) {
            case "help", "info" -> "sourcecore.use";
            case "settings" -> "sourcecore.admin";
            case "entities", "chunks" -> "sourcecore.performance";
            case "stacker" -> "sourcecore.stacker";
            default -> "sourcecore." + sub;
        };
    }

    private boolean allowed(CommandSender sender, String sub) {
        return sender.hasPermission(permissionOf(sub));
    }

    private static String senderKey(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId().toString() : "console";
    }

    @Override
    protected void run(CommandSender sender, String label, String[] args) throws Exception {
        if (args.length == 0) {
            if (sender instanceof Player player && player.hasPermission("sourcecore.admin")) {
                new DashboardMenu(plugin, player).open();
            } else {
                help(sender);
            }
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!SUBCOMMANDS.contains(sub)) {
            msg().error(sender, "commands.sourcecore.unknown", Messenger.p("sub", args[0]));
            return;
        }
        if (!allowed(sender, sub)) {
            msg().error(sender, "errors.no-permission");
            return;
        }
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        switch (sub) {
            case "help" -> help(sender);
            case "setup" -> setup(sender);
            case "reload" -> reload(sender);
            case "modules" -> modules(sender, rest);
            case "performance" -> performance(sender, rest);
            case "optimize" -> optimize(sender, rest);
            case "diagnose" -> diagnose(sender, rest);
            case "entities" -> entities(sender, rest);
            case "chunks" -> chunks(sender, rest);
            case "cleanup" -> cleanup(sender, rest);
            case "alerts" -> alerts(sender, rest);
            case "stacker" -> stacker(sender, rest);
            case "language" -> language(sender, rest);
            case "settings" -> {
                Player player = requirePlayer(sender);
                if (player != null) {
                    new SettingsCategoryMenu(plugin, player).open();
                }
            }
            case "audit" -> audit(sender, rest);
            default -> info(sender);
        }
    }

    // ---- help / info ----

    private void help(CommandSender sender) {
        msg().sendRaw(sender, "commands.sourcecore.help-header");
        for (String sub : SUBCOMMANDS) {
            if (allowed(sender, sub)) {
                msg().sendRaw(sender, "commands.sourcecore.help-line", Messenger.p("sub", sub),
                        Messenger.c("description", msg().component(sender, "commands.sourcecore.sub." + sub)));
            }
        }
    }

    private void info(CommandSender sender) {
        int active = 0;
        for (Module module : plugin.modules().all()) {
            if (plugin.modules().isActive(module.id())) {
                active++;
            }
        }
        msg().sendRaw(sender, "commands.sourcecore.info", Messenger.p("version", plugin.getDescription().getVersion()),
                Messenger.p("modules", active + "/" + plugin.modules().all().size()),
                Messenger.p("language", plugin.localization().defaultLanguage()),
                Messenger.p("server", Bukkit.getName() + " " + Bukkit.getBukkitVersion()),
                Messenger.p("spark", msg().plain(sender, Diagnostics.sparkAvailable() ? "gui.common.yes" : "gui.common.no")),
                Messenger.p("papi", msg().plain(sender, plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")
                        ? "gui.common.yes" : "gui.common.no")));
    }

    // ---- setup / reload ----

    private void setup(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player != null) {
            new SetupWizard(plugin, player).open();
        }
    }

    private void reload(CommandSender sender) {
        List<String> errors = plugin.reloadAll();
        recordAudit(sender, "config.reload", "all", errors.isEmpty() ? "SUCCESS" : "FAILURE",
                errors.isEmpty() ? "Configuration reloaded." : String.join("; ", errors));
        if (errors.isEmpty()) {
            msg().ok(sender, "system.reloaded");
            if (plugin.storageRestartPending()) {
                msg().sendRaw(sender, "system.storage-restart-required");
            }
        } else {
            msg().error(sender, "system.reload-failed", Messenger.p("errors", String.join("; ", errors)));
            if (plugin.storageRestartPending()) {
                msg().sendRaw(sender, "system.storage-restart-required");
            }
        }
    }

    // ---- modules ----

    private void modules(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                new ModulesMenu(plugin, player).open();
                return;
            }
            args = new String[]{"list"};
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "list" -> {
                msg().sendRaw(sender, "commands.sourcecore.modules-header");
                for (Module module : plugin.modules().all()) {
                    boolean on = plugin.modules().isActive(module.id());
                    msg().sendRaw(sender, "commands.sourcecore.modules-line", Messenger.p("id", module.id()),
                            Messenger.c("state", msg().component(sender, on ? "gui.common.on" : "gui.common.off")));
                }
            }
            case "enable", "disable" -> {
                if (args.length < 2 || plugin.modules().get(args[1]).isEmpty()) {
                    msg().error(sender, "commands.sourcecore.module-unknown", Messenger.p("module", args.length < 2 ? "?" : args[1]));
                    return;
                }
                boolean enable = action.equals("enable");
                plugin.configs().get("modules.yml").set("modules." + args[1], enable);
                try {
                    plugin.configs().save("modules.yml");
                } catch (IOException ex) {
                    if (!plugin.configs().reloadFiles(List.of("modules.yml")).isEmpty()) {
                        plugin.getLogger().severe("No se pudo restaurar modules.yml en memoria después de un guardado fallido.");
                    }
                    msg().error(sender, "errors.save-failed", Messenger.p("file", "modules.yml"));
                    return;
                }
                plugin.modules().reconcile();
                boolean now = plugin.modules().isActive(args[1]);
                recordAudit(sender, "module." + action, args[1], now == enable ? "SUCCESS" : "FAILURE",
                        "requested=" + enable + ", active=" + now);
                msg().ok(sender, now ? "commands.sourcecore.module-enabled" : "commands.sourcecore.module-disabled",
                        Messenger.p("module", args[1]));
            }
            default -> msg().error(sender, "commands.sourcecore.modules-usage");
        }
    }

    private void audit(CommandSender sender, String[] args) {
        if (plugin.audit() == null) {
            msg().error(sender, "errors.database");
            return;
        }
        int limit = 20;
        if (args.length == 0) {
            showAudit(sender, null, limit);
            return;
        }
        if (args[0].equalsIgnoreCase("recent")) {
            if (args.length > 1) {
                try { limit = Integer.parseInt(args[1]); }
                catch (NumberFormatException invalid) { msg().send(sender, "commands.sourcecore.audit-usage"); return; }
            }
            showAudit(sender, null, limit);
            return;
        }
        if (!args[0].equalsIgnoreCase("player") || args.length < 2 || args.length > 3) {
            msg().send(sender, "commands.sourcecore.audit-usage");
            return;
        }
        if (args.length > 2) {
            try { limit = Integer.parseInt(args[2]); }
            catch (NumberFormatException invalid) { msg().send(sender, "commands.sourcecore.audit-usage"); return; }
        }
        final int requested = Math.max(1, Math.min(100, limit));
        String playerName = args[1];
        Player online = Bukkit.getPlayerExact(playerName);
        if (online != null) {
            showAudit(sender, online.getUniqueId(), requested);
            return;
        }
        java.util.UUID parsed;
        try {
            parsed = java.util.UUID.fromString(playerName);
            showAudit(sender, parsed, requested);
            return;
        } catch (IllegalArgumentException ignored) {
            // Fall through to the persistent player directory for offline names.
        }
        plugin.players().repository().findByName(playerName).whenComplete((found, failure) ->
                plugin.runSync(() -> {
                    if (failure != null) {
                        msg().error(sender, "errors.database");
                    } else if (found == null || found.isEmpty()) {
                        msg().error(sender, "commands.sourcecore.audit-player-not-found", Messenger.p("player", playerName));
                    } else {
                        showAudit(sender, found.get().uuid(), requested);
                    }
                }));
    }

    private void showAudit(CommandSender sender, java.util.UUID actor, int requestedLimit) {
        int limit = Math.max(1, Math.min(100, requestedLimit));
        var query = actor == null ? plugin.audit().recent(limit) : plugin.audit().byActor(actor, limit);
        query.whenComplete((entries, failure) -> plugin.runSync(() -> {
            if (sender instanceof Player player && !player.isOnline()) return;
            if (failure != null || entries == null) { msg().error(sender, "errors.database"); return; }
            msg().send(sender, "commands.sourcecore.audit-header", Messenger.p("count", entries.size()));
            if (entries.isEmpty()) { msg().send(sender, "commands.sourcecore.audit-empty"); return; }
            java.time.format.DateTimeFormatter format = java.time.format.DateTimeFormatter
                    .ofPattern("yyyy-MM-dd HH:mm:ss").withZone(java.time.ZoneId.systemDefault());
            for (var entry : entries) {
                String time = format.format(java.time.Instant.ofEpochMilli(entry.createdAt()));
                sender.sendMessage(Component.text("[" + time + "] " + entry.outcome() + " "
                        + entry.actorName() + " -> " + entry.action() + " (" + entry.target() + "): " + entry.details()));
            }
        }));
    }

    // ---- performance ----

    private void performance(CommandSender sender, String[] args) {
        PerformanceModule perf = plugin.modules().active(PerformanceModule.class);
        if (perf == null) {
            msg().error(sender, "errors.module-disabled", Messenger.p("module", "performance"));
            return;
        }
        if (sender instanceof Player player && args.length == 0) {
            new PerformanceMenu(plugin, player).open();
            return;
        }
        PerformanceSnapshot snap = perf.latest().orElse(null);
        if (snap == null) {
            msg().error(sender, "commands.sourcecore.no-samples");
            return;
        }
        msg().sendRaw(sender, "commands.sourcecore.performance-body", Messenger.p("tps", fmt(snap.tps())),
                Messenger.p("mspt", fmt(snap.mspt())), Messenger.p("used", snap.heapUsedBytes() / 1048576L),
                Messenger.p("max", snap.heapMaxBytes() / 1048576L), Messenger.p("percent", fmt(snap.heapUsedPercent())),
                Messenger.p("gc", fmt(snap.gcTimePercent())),
                Messenger.p("cpu", snap.cpuLoad() < 0 ? "-" : fmt(snap.cpuLoad() * 100.0)),
                Messenger.p("chunks", snap.loadedChunks()), Messenger.p("entities", snap.entities()),
                Messenger.p("players", snap.onlinePlayers()));
        for (PerformanceModule.WorldStats ws : perf.worldStats()) {
            msg().sendRaw(sender, "commands.sourcecore.performance-world", Messenger.p("world", ws.name()),
                    Messenger.p("players", ws.players()), Messenger.p("chunks", ws.chunks()),
                    Messenger.p("entities", ws.entities()), Messenger.p("tiles", ws.tileEntities()));
        }
        if (Diagnostics.sparkAvailable()) {
            msg().sendRaw(sender, "commands.sourcecore.spark-hint");
        }
    }

    private static String fmt(double value) {
        return value < 0 ? "-" : PerformanceModule.fmt(value);
    }

    // ---- optimize ----

    private void optimize(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                new OptimizeMenu(plugin, player).open();
                return;
            }
            listRecommendations(sender);
            return;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "list" -> listRecommendations(sender);
            case "apply" -> {
                // Una solicitud nueva invalida cualquier confirmación anterior, incluso si el ID es inválido.
                pendingOptimizations.remove(senderKey(sender));
                if (args.length != 2 || args[1].equalsIgnoreCase("all")) {
                    msg().error(sender, "commands.sourcecore.optimize-usage");
                    return;
                }
                String target = args[1];
                List<OptimizationAdvisor.Recommendation> chosen = OptimizationAdvisor.analyze(plugin).stream()
                        .filter(rec -> rec.id().equalsIgnoreCase(target)).toList();
                if (chosen.isEmpty()) {
                    msg().error(sender, "gui.optimize.nothing");
                    return;
                }
                long now = System.nanoTime();
                pendingOptimizations.entrySet().removeIf(entry -> entry.getValue().expiresAtNanos() - now <= 0L);
                pendingOptimizations.put(senderKey(sender), new PendingOptimization(chosen, now + 60_000_000_000L));
                while (pendingOptimizations.size() > MAX_PENDING_OPTIMIZATIONS) {
                    var iterator = pendingOptimizations.entrySet().iterator();
                    if (!iterator.hasNext()) {
                        break;
                    }
                    iterator.next();
                    iterator.remove();
                }
                OptimizationAdvisor.Recommendation recommendation = chosen.get(0);
                msg().sendRaw(sender, "commands.sourcecore.optimize-pending",
                        Messenger.p("rule", recommendation.id()),
                        Messenger.p("backup", OptimizationAdvisor.backupDir(plugin).toString()),
                        Messenger.c("impact", msg().component(sender, recommendation.textKey("impact"))),
                        Messenger.c("gameplay", msg().component(sender, recommendation.textKey("gameplay"))));
            }
            case "confirm" -> {
                PendingOptimization pending = pendingOptimizations.remove(senderKey(sender));
                if (pending == null || pending.expiresAtNanos() - System.nanoTime() <= 0L) {
                    msg().error(sender, "commands.sourcecore.optimize-none");
                    return;
                }
                int applied = 0;
                for (OptimizationAdvisor.Recommendation rec : pending.items()) {
                    try {
                        OptimizationAdvisor.apply(plugin, rec);
                        applied++;
                    } catch (IOException ex) {
                        msg().error(sender, "gui.optimize.failed", Messenger.p("rule", rec.id()),
                                Messenger.p("error", String.valueOf(ex.getMessage())));
                    }
                }
                recordAudit(sender, "optimization.apply", "configuration",
                        applied == pending.items().size() ? "SUCCESS" : applied > 0 ? "FAILURE" : "FAILURE",
                        "applied=" + applied + "/" + pending.items().size() + ", rules="
                                + pending.items().stream().map(OptimizationAdvisor.Recommendation::id).toList());
                if (applied > 0) {
                    msg().ok(sender, "gui.optimize.applied", Messenger.p("count", applied),
                            Messenger.p("backup", OptimizationAdvisor.backupDir(plugin).toString()));
                    msg().send(sender, "gui.optimize.restart-needed");
                }
            }
            default -> msg().error(sender, "commands.sourcecore.optimize-usage");
        }
    }

    private void listRecommendations(CommandSender sender) {
        List<OptimizationAdvisor.Recommendation> list = OptimizationAdvisor.analyze(plugin);
        if (list.isEmpty()) {
            msg().send(sender, "commands.sourcecore.optimize-clean");
            return;
        }
        msg().sendRaw(sender, "commands.sourcecore.optimize-header", Messenger.p("count", list.size()),
                Messenger.p("rules", OptimizationAdvisor.ruleCount()));
        for (OptimizationAdvisor.Recommendation rec : list) {
            msg().sendRaw(sender, "commands.sourcecore.optimize-line", Messenger.p("rule", rec.id()),
                    Messenger.p("file", rec.rule().file()), Messenger.p("path", rec.rule().path()),
                    Messenger.p("current", String.valueOf(rec.current())), Messenger.p("recommended", String.valueOf(rec.recommended())),
                    Messenger.c("reason", msg().component(sender, rec.textKey("reason"))),
                    Messenger.c("impact", msg().component(sender, rec.textKey("impact"))),
                    Messenger.c("gameplay", msg().component(sender, rec.textKey("gameplay"))));
        }
        msg().sendRaw(sender, "commands.sourcecore.optimize-footer");
    }

    // ---- diagnose ----

    private void diagnose(CommandSender sender, String[] args) {
        if (sender instanceof Player player && args.length == 0) {
            new DiagnoseMenu(plugin, player).open();
            return;
        }
        msg().sendRaw(sender, "commands.sourcecore.diagnose-header");
        for (Diagnostics.Finding finding : Diagnostics.run(plugin)) {
            Component line = msg().component(sender, "diag.level." + finding.level().name().toLowerCase(Locale.ROOT))
                    .append(Component.space())
                    .append(msg().component(sender, finding.key(), finding.resolvers()));
            if (finding.command() != null) {
                line = line.clickEvent(ClickEvent.suggestCommand(finding.command()));
            }
            dev.sourcecore.util.Platform.send(sender, line);
        }
    }

    // ---- virtual mob stacking ----

    private void stacker(CommandSender sender, String[] args) {
        MobStackingModule module = plugin.modules().active(MobStackingModule.class);
        if (module == null) {
            msg().error(sender, "errors.module-disabled", Messenger.p("module", "mob-stacking"));
            return;
        }
        String action = args.length == 0 ? "stats" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "stats" -> msg().sendRaw(sender, "commands.sourcecore.stacker-stats",
                    Messenger.p("merges", module.mergeOperations()),
                    Messenger.p("members", module.mergedMembers()),
                    Messenger.p("pending", module.pendingChecks()),
                    Messenger.p("scan", module.pendingScanChunks()),
                    Messenger.p("diagnostics", module.diagnostics()));
            case "scan" -> {
                int queued = module.scanLoadedChunks();
                recordAudit(sender, "mob-stacking.scan", "loaded-chunks", "INFO", "queued=" + queued);
                msg().sendRaw(sender, "commands.sourcecore.stacker-scan", Messenger.p("chunks", queued));
            }
            default -> msg().sendRaw(sender, "commands.sourcecore.stacker-usage");
        }
    }

    // ---- entities / chunks ----

    private boolean requirePerformance(CommandSender sender) {
        if (plugin.modules().isActive("performance")) {
            return true;
        }
        msg().error(sender, "errors.module-disabled", Messenger.p("module", "performance"));
        return false;
    }

    private void entities(CommandSender sender, String[] args) {
        if (!requirePerformance(sender)) {
            return;
        }
        if (sender instanceof Player player && args.length == 0) {
            new EntitiesMenu(plugin, player, null).open();
            return;
        }
        notifyInitializing(sender);
        List<World> worlds = new ArrayList<>();
        if (args.length > 0) {
            World world = Bukkit.getWorld(args[0]);
            if (world == null) {
                msg().error(sender, "commands.sourcecore.world-unknown", Messenger.p("world", args[0]));
                return;
            }
            worlds.add(world);
        } else {
            worlds.addAll(Bukkit.getWorlds());
        }
        for (World world : worlds) {
            msg().sendRaw(sender, "commands.sourcecore.entities-world", Messenger.p("world", world.getName()),
                    Messenger.p("total", plugin.tracker().worldTotal(world.getUID())));
            Map<EntityCategory, Integer> totals = new EnumMap<>(EntityCategory.class);
            totals.putAll(plugin.tracker().categoryTotals(world.getUID()));
            for (Map.Entry<EntityCategory, Integer> entry : totals.entrySet()) {
                if (entry.getValue() > 0) {
                    msg().sendRaw(sender, "commands.sourcecore.entities-line",
                            Messenger.p("category", entry.getKey().name().toLowerCase(Locale.ROOT)),
                            Messenger.p("count", entry.getValue()));
                }
            }
            List<Map.Entry<EntityType, Integer>> exactTypes = new ArrayList<>(plugin.tracker().typeTotals(world.getUID()).entrySet());
            exactTypes.sort(Map.Entry.<EntityType, Integer>comparingByValue().reversed());
            for (int i = 0; i < Math.min(10, exactTypes.size()); i++) {
                Map.Entry<EntityType, Integer> entry = exactTypes.get(i);
                msg().sendRaw(sender, "commands.sourcecore.entities-type-line",
                        Messenger.p("type", entry.getKey().name().toLowerCase(Locale.ROOT)),
                        Messenger.p("count", entry.getValue()));
            }
        }
    }

    /** Avisa si la población inicial del seguimiento aún no ha terminado (los recuentos pueden estar incompletos). */
    private void notifyInitializing(CommandSender sender) {
        if (plugin.tracker().isRunning() && !plugin.tracker().isPopulated()) {
            msg().send(sender, "commands.sourcecore.tracker-initializing",
                    Messenger.p("percent", plugin.tracker().populationPercent()));
        }
    }

    private void chunks(CommandSender sender, String[] args) {
        if (!requirePerformance(sender)) {
            return;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("info")) {
            chunkInfo(sender, args);
            return;
        }
        notifyInitializing(sender);
        if (sender instanceof Player player) {
            new ChunksMenu(plugin, player).open();
            return;
        }
        int min = Math.max(1, plugin.configs().get("performance.yml").getInt("analyzer.hotspot-min-entities", 100) / 4);
        List<dev.sourcecore.performance.EntityTracker.Hotspot> list = plugin.tracker().hotspots(min, 10);
        if (list.isEmpty()) {
            msg().send(sender, "commands.sourcecore.chunks-none");
            return;
        }
        for (dev.sourcecore.performance.EntityTracker.Hotspot h : list) {
            msg().sendRaw(sender, "commands.sourcecore.chunks-line", Messenger.p("world", h.worldName()),
                    Messenger.p("x", h.chunkX()), Messenger.p("z", h.chunkZ()), Messenger.p("total", h.total()),
                    Messenger.p("category", h.dominant().name().toLowerCase(Locale.ROOT)));
        }
    }

    /** /sourcecore chunks info &lt;mundo&gt; &lt;x&gt; &lt;z&gt; (coordenadas de chunk). Solo lee el tracker: no carga chunks. */
    private void chunkInfo(CommandSender sender, String[] args) {
        World world;
        int x;
        int z;
        if (args.length >= 4) {
            world = Bukkit.getWorld(args[1]);
            try {
                x = Integer.parseInt(args[2]);
                z = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                msg().error(sender, "errors.invalid-number", Messenger.p("value", args[2] + " " + args[3]));
                return;
            }
        } else if (sender instanceof Player player) {
            world = player.getWorld();
            x = player.getLocation().getBlockX() >> 4;
            z = player.getLocation().getBlockZ() >> 4;
        } else {
            msg().error(sender, "commands.sourcecore.chunks-usage");
            return;
        }
        if (world == null) {
            msg().error(sender, "commands.sourcecore.world-unknown", Messenger.p("world", args.length > 1 ? args[1] : "?"));
            return;
        }
        notifyInitializing(sender);
        UUID id = world.getUID();
        long key = Chunks.key(x, z);
        msg().sendRaw(sender, "commands.sourcecore.chunk-info", Messenger.p("world", world.getName()), Messenger.p("x", x),
                Messenger.p("z", z), Messenger.p("total", plugin.tracker().chunkTotal(id, key)));
        for (Map.Entry<EntityCategory, Integer> entry : plugin.tracker().chunkCategories(id, key).entrySet()) {
            msg().sendRaw(sender, "commands.sourcecore.entities-line",
                    Messenger.p("category", entry.getKey().name().toLowerCase(Locale.ROOT)), Messenger.p("count", entry.getValue()));
        }
        for (Map.Entry<EntityType, Integer> entry : plugin.tracker().chunkTypeTotals(id, key).entrySet()) {
            msg().sendRaw(sender, "commands.sourcecore.entities-type-line",
                    Messenger.p("type", entry.getKey().name().toLowerCase(Locale.ROOT)), Messenger.p("count", entry.getValue()));
        }
    }

    // ---- cleanup ----

    private void cleanup(CommandSender sender, String[] args) {
        CleanupModule module = plugin.modules().active(CleanupModule.class);
        if (module == null) {
            msg().error(sender, "errors.module-disabled", Messenger.p("module", "cleanup"));
            return;
        }
        if (args.length == 0) {
            if (sender instanceof Player player) {
                new CleanupMenu(plugin, player, module, module.defaultSelection(true, true)).open();
            } else {
                module.sendPreview(sender, module.defaultSelection(true, true));
            }
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "items" -> module.request(sender, module.defaultSelection(true, false));
            case "mobs" -> module.request(sender, module.defaultSelection(false, true));
            case "preview" -> module.sendPreview(sender, module.defaultSelection(true, true));
            case "confirm" -> {
                recordAudit(sender, "cleanup.confirm", "world-entities", "INFO",
                        "Manual cleanup confirmation requested.");
                module.confirm(sender);
            }
            default -> msg().error(sender, "commands.sourcecore.cleanup-usage");
        }
    }

    // ---- alerts / language ----

    private void alerts(CommandSender sender, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("clear")) {
            plugin.alerts().clearHistory().whenComplete((ignored, error) -> plugin.runSync(() -> {
                if (error == null) {
                    recordAudit(sender, "alerts.clear", "all", "SUCCESS", "Alert history cleared.");
                    msg().ok(sender, "gui.alerts.cleared");
                } else {
                    recordAudit(sender, "alerts.clear", "all", "FAILURE", "Database error while clearing alert history.");
                    msg().error(sender, "errors.database");
                }
            }));
            return;
        }
        if (sender instanceof Player player) {
            AlertsMenu.openFor(plugin, player);
            return;
        }
        plugin.alerts().recent(10).whenComplete((list, error) -> plugin.runSync(() -> {
            if (error != null || list == null) {
                msg().error(sender, "errors.database");
                return;
            }
            if (list.isEmpty()) {
                msg().send(sender, "commands.sourcecore.alerts-none");
            }
            for (var record : list) {
                msg().sendRaw(sender, "commands.sourcecore.alerts-line", Messenger.p("severity", record.severity()),
                        Messenger.p("category", record.category()), Messenger.p("message", record.message()));
            }
        }));
    }

    private void language(CommandSender sender, String[] args) {
        if (sender instanceof Player player && args.length == 0) {
            new LanguageManagerMenu(plugin, player).open();
            return;
        }
        for (String code : plugin.localization().available()) {
            msg().sendRaw(sender, "commands.sourcecore.language-line", Messenger.p("language", code),
                    Messenger.p("default", code.equals(plugin.localization().defaultLanguage()) ? "*" : ""),
                    Messenger.p("enabled", plugin.enabledLanguages().contains(code) ? "+" : "-"),
                    Messenger.p("missing", plugin.localization().missingKeys(code, "es_ES").size()));
        }
    }

    // ---- autocompletado ----

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> allowedSubs = new ArrayList<>();
            for (String sub : SUBCOMMANDS) {
                if (allowed(sender, sub)) {
                    allowedSubs.add(sub);
                }
            }
            return filter(args[0], allowedSubs);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!SUBCOMMANDS.contains(sub) || !allowed(sender, sub)) {
            return List.of();
        }
        if (args.length == 2) {
            switch (sub) {
                case "modules" -> {
                    return filter(args[1], List.of("list", "enable", "disable"));
                }
                case "optimize" -> {
                    return filter(args[1], List.of("list", "apply", "confirm"));
                }
                case "cleanup" -> {
                    return filter(args[1], List.of("items", "mobs", "preview", "confirm"));
                }
                case "chunks" -> {
                    return filter(args[1], List.of("info"));
                }
                case "alerts" -> {
                    return filter(args[1], List.of("clear"));
                }
                case "audit" -> {
                    return filter(args[1], List.of("recent", "player"));
                }
                case "stacker" -> {
                    return filter(args[1], List.of("stats", "scan"));
                }
                case "performance", "diagnose" -> {
                    return filter(args[1], List.of("text"));
                }
                case "entities" -> {
                    return filter(args[1], worldNames());
                }
                default -> {
                    return List.of();
                }
            }
        }
        if (args.length == 3 && sub.equals("modules") && (args[1].equalsIgnoreCase("enable") || args[1].equalsIgnoreCase("disable"))) {
            return filter(args[2], plugin.modules().ids());
        }
        if (args.length == 3 && sub.equals("optimize") && args[1].equalsIgnoreCase("apply")) {
            List<String> ids = new ArrayList<>(List.of("all"));
            for (OptimizationAdvisor.Recommendation rec : OptimizationAdvisor.analyze(plugin)) {
                ids.add(rec.id());
            }
            return filter(args[2], ids);
        }
        if (args.length == 3 && sub.equals("chunks") && args[1].equalsIgnoreCase("info")) {
            return filter(args[2], worldNames());
        }
        if (args.length == 3 && sub.equals("audit") && args[1].equalsIgnoreCase("player")) {
            return filter(args[2], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        return List.of();
    }

    private static List<String> worldNames() {
        List<String> names = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            names.add(world.getName());
        }
        return names;
    }
}
