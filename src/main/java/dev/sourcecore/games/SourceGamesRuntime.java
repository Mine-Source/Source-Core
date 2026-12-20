package dev.sourcecore.games;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.games.arena.Arena;
import dev.sourcecore.games.arena.ArenaManager;
import dev.sourcecore.games.core.Alerts;
import dev.sourcecore.games.core.AuditLog;
import dev.sourcecore.games.core.Backups;
import dev.sourcecore.games.core.BlockJournal;
import dev.sourcecore.games.core.ChatInput;
import dev.sourcecore.games.core.ConfigMigrator;
import dev.sourcecore.games.core.ConfigValidator;
import dev.sourcecore.games.core.EventManager;
import dev.sourcecore.games.core.HologramService;
import dev.sourcecore.games.core.MapService;
import dev.sourcecore.games.core.MessageService;
import dev.sourcecore.games.core.PendingStore;
import dev.sourcecore.games.core.SoundService;
import dev.sourcecore.games.core.WorldControl;
import dev.sourcecore.games.games.GameRegistry;
import dev.sourcecore.games.integration.GamesPapiExpansion;
import dev.sourcecore.games.menu.MenuService;
import dev.sourcecore.games.reward.RewardService;
import dev.sourcecore.games.stats.StatsDatabase;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runtime adapter for the former SourceGames plugin.
 *
 * It deliberately owns only its configuration and arena/map recovery files under
 * plugins/SourceCore/games-runtime. Persistent player statistics and economy are
 * provided by SourceCore's shared services/database.
 */
public final class SourceGamesRuntime {

    private final SourceCorePlugin core;
    private final File dataFolder;
    private final Logger logger;
    private volatile FileConfiguration config;
    private volatile boolean shuttingDown;
    private volatile boolean recoveryReady;

    private AuditLog audit;
    private MessageService messages;
    private SoundService sounds;
    private Alerts alerts;
    private ChatInput chat;
    private BlockJournal journal;
    private MapService maps;
    private PendingStore pending;
    private StatsDatabase stats;
    private RewardService rewards;
    private ArenaManager arenas;
    private GameRegistry games;
    private MenuService menus;
    private EventManager events;
    private WorldControl worldControl;
    private HologramService holograms;
    private GamesPapiExpansion papiExpansion;

    public SourceGamesRuntime(SourceCorePlugin core) {
        this.core = core;
        this.dataFolder = new File(core.getDataFolder(), "games-runtime");
        this.logger = Logger.getLogger("SourceCore/Games");
    }

    public void enable() {
        shuttingDown = false;
        recoveryReady = false;
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            throw new IllegalStateException("Could not create SourceCore/games-runtime data directory.");
        }
        saveDefaults();

        audit = new AuditLog(this);
        messages = new MessageService(this);
        sounds = new SoundService(this);
        alerts = new Alerts(this);
        chat = new ChatInput(this);
        journal = new BlockJournal(this);
        maps = new MapService(this);
        pending = new PendingStore(this);
        stats = new StatsDatabase(this);
        rewards = new RewardService(this);
        arenas = new ArenaManager(this);
        games = new GameRegistry(this);
        menus = new MenuService(this);
        events = new EventManager(this);
        worldControl = new WorldControl(this);
        holograms = new HologramService(this);

        for (Arena arena : arenas.all()) {
            List<String> missing = arenas.problems(arena);
            if (!missing.isEmpty()) {
                logger.warning("Arena '" + arena.name() + "' will not be used: " + String.join(", ", missing));
            }
        }
        for (String id : GameRegistry.IDS) {
            for (String error : games.validate(id)) {
                logger.warning("Game '" + id + "' has invalid configuration: " + error);
            }
        }
        for (String error : new ConfigValidator(this).validate()) {
            logger.warning("games-runtime/config.yml: " + error);
        }
        if (globalLobby() == null) {
            logger.warning("No global game lobby is configured. Set it from Games administration.");
        }

        // Block recovery must finish before a new match can alter arena blocks.
        journal.startRecovery(() -> rewards.migrationReady().whenComplete((ignored, failure) ->
                core.runSync(() -> {
                    if (failure != null) {
                        logger.log(Level.SEVERE,
                                "Legacy pending game rewards migration failed; game recovery remains blocked.", failure);
                    }
                    markRecoveryReady();
                    for (Arena arena : arenas.all()) {
                        var gameConfig = games.config(arena.gameId());
                        if (arena.dirty() && gameConfig != null && gameConfig.getBoolean("reset-map", false)) {
                            logger.warning("Regenerating map for '" + arena.name() + "' after an interrupted match.");
                            maps.restore(arena, false, null);
                        }
                    }
                })));
        events.start();
        worldControl.start();
        holograms.start();
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            papiExpansion = new GamesPapiExpansion(this);
            if (!papiExpansion.register()) {
                logger.warning("Could not register the legacy %sourcegames_*% PlaceholderAPI expansion.");
                papiExpansion = null;
            }
        }
        logger.info("Games domain enabled: " + games.enabledIds().size()
                + " minigames enabled, language " + messages.languageCode() + ".");
    }

    public void disable() {
        shuttingDown = true;
        if (papiExpansion != null) {
            papiExpansion.unregister();
            papiExpansion = null;
        }
        if (events != null) events.shutdown();
        if (holograms != null) holograms.stop();
        if (worldControl != null) worldControl.stop();
        if (stats != null) stats.close();
    }

    /**
     * One-time, no-overwrite import of the retired standalone plugin data directory.
     * Never copies from a running legacy plugin, follows symlinks, or touches files
     * outside its data directory. The original folder is never modified.
     */
    private void importLegacyPluginFolder() {
        if (Bukkit.getPluginManager().isPluginEnabled("SourceGames")) {
            logger.warning("Standalone SourceGames is still enabled; legacy data import is deferred to avoid copying live files.");
            return;
        }
        File plugins = core.getDataFolder().getAbsoluteFile().getParentFile();
        if (plugins == null) return;
        Set<String> allowedRootFiles = Set.of(
                "config.yml", "menus.yml", "arenas.yml", "stats.db", "pending.yml",
                "pending-rewards.yml", "messages.yml", "sounds.yml", "cosmetics.yml", "menu.yml", "rewards.yml");
        int copied = 0;
        long copiedBytes = 0L;
        for (String folderName : new String[]{"SourceGames", "Source-Games"}) {
            Path source = new File(plugins, folderName).toPath().toAbsolutePath().normalize();
            if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) continue;
            if (Files.isSymbolicLink(source) || !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                logger.warning("Ignoring unsafe legacy SourceGames data directory: " + source);
                continue;
            }
            try (var paths = Files.walk(source)) {
                for (Path from : paths.sorted(java.util.Comparator.comparingInt(Path::getNameCount)).toList()) {
                    if (from.equals(source) || Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (Files.isSymbolicLink(from) || !Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) continue;
                    Path relative = source.relativize(from).normalize();
                    if (relative.isAbsolute() || relative.startsWith("..") || relative.getNameCount() == 0) continue;
                    String first = relative.getName(0).toString();
                    boolean allowed = relative.getNameCount() == 1 && allowedRootFiles.contains(first)
                            || first.equals("data") || first.equals("games") || first.equals("lang");
                    if (!allowed) continue;
                    if (++copied > 4096) {
                        logger.warning("Legacy SourceGames import reached its 4096-file safety limit; remaining files stay in the original folder.");
                        return;
                    }
                    long size = Files.size(from);
                    if (size < 0 || size > 256L * 1024L * 1024L || copiedBytes + size > 512L * 1024L * 1024L) {
                        logger.warning("Skipped oversized legacy SourceGames file: " + relative);
                        continue;
                    }
                    Path target = dataFolder.toPath().toAbsolutePath().normalize().resolve(relative).normalize();
                    if (!target.startsWith(dataFolder.toPath().toAbsolutePath().normalize())
                            || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue;
                    Path parent = target.getParent();
                    if (parent == null) continue;
                    Files.createDirectories(parent);
                    boolean unsafeParent = false;
                    for (Path current = parent; current != null && current.startsWith(dataFolder.toPath().toAbsolutePath().normalize());
                         current = current.getParent()) {
                        if (Files.isSymbolicLink(current)) {
                            unsafeParent = true;
                            break;
                        }
                    }
                    if (unsafeParent || Files.isSymbolicLink(target)) {
                        logger.warning("Skipped legacy SourceGames file with a symbolic-link path: " + relative);
                        continue;
                    }
                    Files.copy(from, target);
                    copiedBytes += size;
                }
            } catch (IOException ex) {
                logger.log(Level.WARNING, "Legacy SourceGames data import was incomplete; originals remain untouched.", ex);
            }
        }
        if (copied > 0) {
            logger.info("Copied " + copied + " legacy SourceGames data files (" + copiedBytes + " bytes) into games-runtime without overwriting existing files.");
        }
    }

    private void saveDefaults() {
        importLegacyPluginFolder();
        saveDefaultConfig();
        migrateLegacyFiles();
        saveIfMissing("menus.yml");
        for (String language : new String[]{"es", "en"}) {
            saveIfMissing("lang/" + language + ".yml");
        }
        for (String gameId : GameRegistry.IDS) {
            saveIfMissing("games/" + gameId + ".yml");
        }
        for (String directory : new String[]{"data", "logs", "backups", "data/maps", "games", "lang"}) {
            File folder = new File(dataFolder, directory);
            if (!folder.exists() && !folder.mkdirs()) {
                throw new IllegalStateException("Could not create game data directory: " + directory);
            }
        }

        ConfigMigrator migrator = new ConfigMigrator(this);
        migrator.migrate("config.yml");
        reloadConfig();
        migrator.migrate("menus.yml");
        for (String language : new String[]{"es", "en"}) {
            migrator.migrate("lang/" + language + ".yml");
        }
        for (String gameId : GameRegistry.IDS) {
            migrator.migrate("games/" + gameId + ".yml");
        }
        reloadConfig();
    }

    private void saveDefaultConfig() {
        File file = new File(dataFolder, "config.yml");
        if (!file.exists()) {
            saveResource("config.yml", false);
        }
        reloadConfig();
    }

    private void saveIfMissing(String path) {
        if (!new File(dataFolder, path).exists()) {
            saveResource(path, false);
        }
    }

    private void migrateLegacyFiles() {
        moveIfExists(new File(dataFolder, "arenas.yml"), new File(dataFolder, "data/arenas.yml"));
        moveIfExists(new File(dataFolder, "stats.db"), new File(dataFolder, "data/stats.db"));
        moveIfExists(new File(dataFolder, "pending.yml"), new File(dataFolder, "data/pending.yml"));
        moveIfExists(new File(dataFolder, "pending-rewards.yml"), new File(dataFolder, "data/pending-rewards.yml"));
        for (String old : new String[]{"messages.yml", "sounds.yml", "cosmetics.yml", "menu.yml"}) {
            if (new File(dataFolder, old).exists()) {
                logger.warning(old + " is no longer read by the Games domain; its values now live in config.yml or menus.yml.");
            }
        }
        if (new File(dataFolder, "rewards.yml").exists()) {
            logger.warning("Legacy rewards.yml is retained; copy its values into each games/<game>.yml rewards section.");
        }
    }

    private void moveIfExists(File from, File to) {
        if (!from.exists() || to.exists()) return;
        try {
            File parent = to.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("Could not create destination directory.");
            }
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            logger.info("Moved legacy data file to " + to.getPath());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Could not migrate " + from.getName() + "; original file was retained.", ex);
        }
    }

    public void reloadAll() {
        reloadConfig();
        messages.reload();
        menus.reload();
        games.reload();
        if (events.phase() == EventManager.Phase.IDLE) arenas.load();
        events.reloadCosmetics();
        worldControl.start();
        holograms.start();
        for (String error : new ConfigValidator(this).validate()) {
            logger.warning("games-runtime/config.yml: " + error);
        }
    }

    public void persistConfig() {
        if (getConfig().getBoolean("backups.enabled", true)) {
            try {
                Backups.snapshot(new File(dataFolder, "config.yml"), new File(dataFolder, "backups"),
                        getConfig().getInt("backups.keep", 10));
            } catch (IOException ex) {
                logger.log(Level.WARNING, "Could not back up games-runtime/config.yml.", ex);
            }
        }
        saveConfig();
    }

    public void reloadConfig() {
        File file = new File(dataFolder, "config.yml");
        FileConfiguration loaded = new YamlConfiguration();
        try {
            if (file.isFile() && Files.size(file.toPath()) <= 4L * 1024L * 1024L) {
                loaded.load(file);
            } else if (file.exists()) {
                throw new IOException("Configuration file is not a regular file or exceeds 4 MiB.");
            }
            FileConfiguration defaults = new YamlConfiguration();
            try (InputStream input = getResource("config.yml")) {
                if (input != null) {
                    defaults.load(new InputStreamReader(input, StandardCharsets.UTF_8));
                    loaded.setDefaults(defaults);
                }
            }
            config = loaded;
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not safely reload games-runtime/config.yml; the last valid in-memory configuration is retained.", ex);
            if (config == null) config = loaded;
        }
    }

    public void saveConfig() {
        File file = new File(dataFolder, "config.yml");
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            logger.severe("Could not create the Games configuration directory.");
            return;
        }
        if (Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(parent.toPath())) {
            logger.severe("Refusing to write Games configuration through a symbolic link.");
            return;
        }
        File temporary = new File(dataFolder, "config.yml.tmp");
        try {
            getConfig().save(temporary);
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Could not save games-runtime/config.yml.", ex);
            try { Files.deleteIfExists(temporary.toPath()); } catch (IOException cleanup) { ex.addSuppressed(cleanup); }
        }
    }

    public File getDataFolder() {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        return dataFolder;
    }

    public FileConfiguration getConfig() {
        FileConfiguration current = config;
        if (current == null) {
            reloadConfig();
            current = config;
        }
        if (current == null) {
            config = new YamlConfiguration();
            current = config;
        }
        return current;
    }

    public InputStream getResource(String path) {
        String normalized = normalizeResourcePath(path);
        return normalized == null ? null : core.getResource("games-runtime/" + normalized);
    }

    public void saveResource(String path, boolean replace) {
        String normalized = normalizeResourcePath(path);
        if (normalized == null) throw new IllegalArgumentException("Unsafe Games resource path.");
        File target = new File(dataFolder, normalized);
        if (target.exists() && !replace) return;
        if (target.getParentFile() != null) target.getParentFile().mkdirs();
        if (Files.isSymbolicLink(target.toPath())
                || (target.getParentFile() != null && Files.isSymbolicLink(target.getParentFile().toPath()))) {
            throw new IllegalStateException("Refusing to write a Games resource through a symbolic link: " + normalized);
        }
        try (InputStream input = getResource(normalized)) {
            if (input == null) throw new IllegalArgumentException("Missing bundled Games resource: " + normalized);
            Files.copy(input, target.toPath(), replace ? new StandardCopyOption[]{StandardCopyOption.REPLACE_EXISTING} : new StandardCopyOption[]{});
        } catch (IOException ex) {
            throw new IllegalStateException("Could not copy bundled Games resource: " + normalized, ex);
        }
    }

    private static String normalizeResourcePath(String path) {
        if (path == null || path.isBlank() || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0) return null;
        Path normalized;
        try { normalized = Path.of(path).normalize(); }
        catch (RuntimeException ex) { return null; }
        if (normalized.isAbsolute() || normalized.startsWith("..") || normalized.toString().isBlank()) return null;
        return normalized.toString().replace(File.separatorChar, '/');
    }

    public SourceCorePlugin core() { return core; }
    public Logger getLogger() { return logger; }
    public AuditLog audit() { return audit; }
    public MessageService messages() { return messages; }
    public SoundService sounds() { return sounds; }
    public Alerts alerts() { return alerts; }
    public ChatInput chat() { return chat; }
    public BlockJournal journal() { return journal; }
    public MapService maps() { return maps; }
    public boolean isShuttingDown() { return shuttingDown; }
    public boolean isRecoveryReady() { return recoveryReady; }
    public void blockRecovery(String reason) {
        recoveryReady = false;
        logger.severe("Games recovery is blocked: " + reason);
    }
    public void markRecoveryReady() {
        recoveryReady = (pending == null || pending.isHealthy())
                && (rewards == null || rewards.isHealthy())
                && (arenas == null || arenas.isHealthy());
    }
    public PendingStore pending() { return pending; }
    public StatsDatabase stats() { return stats; }
    public RewardService rewards() { return rewards; }
    public ArenaManager arenas() { return arenas; }
    public GameRegistry games() { return games; }
    public MenuService menus() { return menus; }
    public EventManager events() { return events; }
    public HologramService holograms() { return holograms; }
    public ConfigMigrator migrator() { return new ConfigMigrator(this); }
    public Location globalLobby() {
        Object value = getConfig().get("global-lobby");
        return value instanceof Location location ? location : null;
    }
    public void setGlobalLobby(Location location) {
        getConfig().set("global-lobby", location.clone());
        persistConfig();
    }
    public void clearGlobalLobby() {
        getConfig().set("global-lobby", null);
        persistConfig();
    }
    public Location lobbyAt(Location location) {
        Location global = globalLobby();
        if (global == null || location == null || location.getWorld() == null
                || !location.getWorld().equals(global.getWorld())) return null;
        int radius = Math.max(1, getConfig().getInt("lobby.radius", 25));
        return global.distanceSquared(location) <= (double) radius * radius ? global : null;
    }
    public boolean inProtectedLobby(Location location) {
        return getConfig().getBoolean("lobby.protect", true) && lobbyAt(location) != null;
    }
    public Location lobbyFor(Arena arena) { return globalLobby(); }
    public boolean sendToGlobalLobby(Player player) {
        if (events != null && events.sessionOf(player) != null) return false;
        Location lobby = globalLobby();
        if (lobby == null) return false;
        player.teleport(lobby);
        return true;
    }
}
