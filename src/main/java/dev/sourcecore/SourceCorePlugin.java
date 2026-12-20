package dev.sourcecore;

import dev.sourcecore.api.SourceCoreApi;
import dev.sourcecore.api.SourceCoreApiImpl;
import dev.sourcecore.admin.AdminLegacyImporter;
import dev.sourcecore.admin.ExternalPunishmentCommandRouter;
import dev.sourcecore.audit.AuditService;
import dev.sourcecore.module.cosmetics.CosmeticsModule;
import dev.sourcecore.command.CommandRegistry;
import dev.sourcecore.command.SourceCoreCommand;
import dev.sourcecore.config.ConfigManager;
import dev.sourcecore.config.Settings;
import dev.sourcecore.core.CoreListener;
import dev.sourcecore.core.ModuleManager;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.EconomyLegacyImporter;
import dev.sourcecore.warp.WarpLegacyImporter;
import dev.sourcecore.warp.WarpPaymentCoordinator;
import dev.sourcecore.performance.PerformanceBudget;
import dev.sourcecore.gui.MenuManager;
import dev.sourcecore.integration.PapiHook;
import dev.sourcecore.lang.Localization;
import dev.sourcecore.lang.Messenger;
import dev.sourcecore.module.afk.AfkModule;
import dev.sourcecore.module.community.ReportModule;
import dev.sourcecore.module.community.HelpopModule;
import dev.sourcecore.module.community.SuggestionModule;
import dev.sourcecore.module.community.MaintenanceModule;
import dev.sourcecore.module.community.PlayerNotesModule;
import dev.sourcecore.module.community.PlayerSnapshotsModule;
import dev.sourcecore.module.community.StaffModeModule;
import dev.sourcecore.module.community.PlayerFreezeModule;
import dev.sourcecore.module.community.PunishmentModule;
import dev.sourcecore.module.admin.PermissionsModule;
import dev.sourcecore.module.admin.CoreProtectModule;
import dev.sourcecore.module.chat.SocialChatModule;
import dev.sourcecore.module.chat.AnnouncementsModule;
import dev.sourcecore.module.chat.ChatFilterModule;
import dev.sourcecore.module.chat.ChatBotsModule;
import dev.sourcecore.module.chat.DeathMessagesModule;
import dev.sourcecore.module.chat.JoinQuitModule;
import dev.sourcecore.module.chat.NicknameModule;
import dev.sourcecore.module.chat.ChatMentionsModule;
import dev.sourcecore.module.chat.ChatPreferencesModule;
import dev.sourcecore.module.chat.ChatFormatModule;
import dev.sourcecore.module.chat.MotdModule;
import dev.sourcecore.module.chat.ChatPartyGamesModule;
import dev.sourcecore.module.chat.CustomCommandsModule;
import dev.sourcecore.module.chat.ChatHistoryModule;
import dev.sourcecore.module.economy.EconomyModule;
import dev.sourcecore.module.economy.MailboxModule;
import dev.sourcecore.module.economy.CompanyModule;
import dev.sourcecore.module.economy.BankModule;
import dev.sourcecore.module.economy.AuctionModule;
import dev.sourcecore.module.economy.BazaarModule;
import dev.sourcecore.module.economy.TradeModule;
import dev.sourcecore.module.economy.ShowcaseModule;
import dev.sourcecore.module.economy.EconomyAnalyticsModule;
import dev.sourcecore.module.economy.EconomySinksModule;
import dev.sourcecore.module.economy.StocksModule;
import dev.sourcecore.module.economy.VaultModule;
import dev.sourcecore.module.economy.TreasuryModule;
import dev.sourcecore.module.economy.MarketModule;
import dev.sourcecore.module.economy.PShopModule;
import dev.sourcecore.module.economy.TraderModule;
import dev.sourcecore.module.guide.GuideModule;
import dev.sourcecore.module.interactions.InteractionsModule;
import dev.sourcecore.module.playerinfo.PlayerInfoModule;
import dev.sourcecore.module.playerutils.PlayerUtilitiesModule;
import dev.sourcecore.module.preferences.PreferencesModule;
import dev.sourcecore.module.minion.MinionModule;
import dev.sourcecore.module.warp.HomesModule;
import dev.sourcecore.module.warp.ServerWarpsModule;
import dev.sourcecore.module.warp.RtpModule;
import dev.sourcecore.module.warp.PlayerWarpsModule;
import dev.sourcecore.module.warp.WarpPaymentsModule;
import dev.sourcecore.module.warp.PortalsModule;
import dev.sourcecore.module.warp.TpaModule;
import dev.sourcecore.module.warp.SpawnBackModule;
import dev.sourcecore.module.serverutils.ServerUtilitiesModule;
import dev.sourcecore.performance.AlertService;
import dev.sourcecore.performance.EntityTracker;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.performance.limits.BlockLimiterModule;
import dev.sourcecore.performance.limits.EntityLimiterModule;
import dev.sourcecore.performance.limits.ItemStackingModule;
import dev.sourcecore.performance.limits.MobStackingModule;
import dev.sourcecore.performance.limits.MobStackingRecoveryListener;
import dev.sourcecore.performance.limits.RedstoneLimiterModule;
import dev.sourcecore.performance.cleanup.CleanupModule;
import dev.sourcecore.protection.ProtectionModule;
import dev.sourcecore.storage.AlertRepository;
import dev.sourcecore.storage.Database;
import dev.sourcecore.storage.PlayerRepository;
import dev.sourcecore.storage.PlayerService;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

public final class SourceCorePlugin extends JavaPlugin {

    private ConfigManager configs;
    private Database database;
    private AuditService audit;
    private WarpPaymentCoordinator warpPayments;
    private Localization localization;
    private Messenger messenger;
    private PlayerService players;
    private AlertRepository alertRepository;
    private AlertService alerts;
    private CommandRegistry commands;
    private MenuManager menus;
    private EntityTracker tracker;
    private ModuleManager modules;
    private ServiceRegistry services;
    private PerformanceBudget performanceBudget;
    private SourceCoreApiImpl api;
    private PapiHook papiHook;
    private StorageSettings activeStorageSettings;
    private volatile boolean storageRestartPending;
    private volatile BigDecimal economyMinTransfer = new BigDecimal("0.01");
    private volatile BigDecimal economyTransferFeePercent = BigDecimal.ZERO;

    @Override
    public void onEnable() {
        services = new ServiceRegistry();
        performanceBudget = new PerformanceBudget();
        configs = new ConfigManager(this);
        List<String> errors = configs.loadAll();
        validateSettings();

        YamlConfiguration storage = configs.get("storage.yml");
        Path dataDirectory = getDataFolder().toPath().toAbsolutePath().normalize();
        Path databaseFile;
        String configuredDatabaseFile = storage.getString("sqlite.file", "data.db");
        try {
            Path relativeFile = Path.of(configuredDatabaseFile == null ? "" : configuredDatabaseFile);
            databaseFile = dataDirectory.resolve(relativeFile).normalize();
            if (configuredDatabaseFile == null || configuredDatabaseFile.isBlank()
                    || relativeFile.isAbsolute() || !databaseFile.startsWith(dataDirectory)
                    || databaseFile.equals(dataDirectory) || configuredDatabaseFile.contains("?")
                    || configuredDatabaseFile.contains("#")) {
                throw new InvalidPathException(String.valueOf(configuredDatabaseFile), "La ruta debe ser relativa y permanecer dentro de la carpeta del plugin");
            }
        } catch (InvalidPathException ex) {
            getLogger().severe("Ruta SQLite inválida en storage.yml; se utilizará data.db dentro de SourceCore: " + ex.getMessage());
            databaseFile = dataDirectory.resolve("data.db");
        }
        try {
            Path parent = databaseFile.getParent();
            // Rechaza enlaces en directorios intermedios antes de crear carpetas.
            for (Path current = parent; current != null && current.startsWith(dataDirectory)
                    && !current.equals(dataDirectory); current = current.getParent()) {
                if (Files.isSymbolicLink(current)) {
                    throw new IOException("La ruta SQLite no puede atravesar directorios simbólicos.");
                }
            }
            Files.createDirectories(parent);
            Path realDataDirectory = dataDirectory.toRealPath();
            if (Files.isSymbolicLink(databaseFile)
                    || !parent.toRealPath().startsWith(realDataDirectory)
                    || (Files.exists(databaseFile) && !databaseFile.toRealPath().startsWith(realDataDirectory))) {
                throw new IOException("La ruta SQLite atraviesa un enlace simbólico o resuelve fuera de la carpeta del plugin");
            }
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "Ruta SQLite no segura en storage.yml. SourceCore se desactiva para evitar escribir fuera de su carpeta.", ex);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        database = new Database(
                databaseFile,
                storage.getBoolean("sqlite.wal", true),
                Math.max(100, Math.min(60_000, storage.getInt("sqlite.busy-timeout-ms", 5000))),
                getLogger());
        try {
            database.open();
            EconomyLegacyImporter.importIfPresent(this);
            WarpLegacyImporter.importIfPresent(this);
            try {
                AdminLegacyImporter.importIfPresent(this);
            } catch (Exception legacyAdminFailure) {
                getLogger().log(Level.SEVERE,
                        "SourceAdmin history import was skipped. Its original database remains untouched; "
                                + "SourceCore will continue and the import can be retried after manual review.",
                        legacyAdminFailure);
            }
            audit = new AuditService(this);
            audit.start();
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "No se pudo abrir SQLite o completar las importaciones heredadas de forma segura. SourceCore se desactiva para evitar iniciar con datos incompletos.", ex);
            database.close();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        activeStorageSettings = storageSettingsSnapshot();
        storageRestartPending = false;

        localization = new Localization(this);
        localization.load();
        localization.setDefaultLanguage(configs.get("config.yml").getString("language.default", Localization.SPANISH));
        messenger = new Messenger(this);

        players = new PlayerService(this, new PlayerRepository(database));
        alertRepository = new AlertRepository(database);
        alerts = new AlertService(this);
        commands = new CommandRegistry(this);
        menus = new MenuManager(this);
        menus.start();
        tracker = new EntityTracker(this);
        modules = new ModuleManager(this);

        Bukkit.getPluginManager().registerEvents(new CoreListener(this), this);
        Bukkit.getPluginManager().registerEvents(new ExternalPunishmentCommandRouter(this), this);
        // Reward recovery stays active even if the optional merge engine is disabled.
        Bukkit.getPluginManager().registerEvents(new MobStackingRecoveryListener(this), this);

        modules.register(new HomesModule(this));
        modules.register(new SpawnBackModule(this));
        modules.register(new ServerWarpsModule(this));
        modules.register(new RtpModule(this));
        modules.register(new PlayerWarpsModule(this));
        modules.register(new WarpPaymentsModule(this));
        modules.register(new PortalsModule(this));
        modules.register(new TpaModule(this));
        modules.register(new ReportModule(this));
        modules.register(new HelpopModule(this));
        modules.register(new SuggestionModule(this));
        modules.register(new MaintenanceModule(this));
        modules.register(new PlayerNotesModule(this));
        modules.register(new PlayerSnapshotsModule(this));
        modules.register(new StaffModeModule(this));
        modules.register(new PlayerFreezeModule(this));
        modules.register(new PunishmentModule(this));
        modules.register(new PermissionsModule(this));
        modules.register(new CosmeticsModule(this));
        modules.register(new AnnouncementsModule(this));
        modules.register(new SocialChatModule(this));
        modules.register(new ChatFilterModule(this));
        modules.register(new ChatBotsModule(this));
        modules.register(new DeathMessagesModule(this));
        modules.register(new JoinQuitModule(this));
        modules.register(new NicknameModule(this));
        modules.register(new ChatMentionsModule(this));
        modules.register(new ChatPreferencesModule(this));
        modules.register(new ChatFormatModule(this));
        modules.register(new MotdModule(this));
        modules.register(new ChatPartyGamesModule(this));
        modules.register(new CustomCommandsModule(this));
        modules.register(new ChatHistoryModule(this));
        modules.register(new MailboxModule(this));
        modules.register(new EconomyModule(this));
        modules.register(new CompanyModule(this));
        modules.register(new CoreProtectModule(this));
        modules.register(new MinionModule(this));
        modules.register(new BankModule(this));
        modules.register(new TreasuryModule(this));
        modules.register(new MarketModule(this));
        modules.register(new PShopModule(this));
        modules.register(new TraderModule(this));
        modules.register(new VaultModule(this));
        modules.register(new AuctionModule(this));
        modules.register(new BazaarModule(this));
        modules.register(new TradeModule(this));
        modules.register(new ShowcaseModule(this));
        modules.register(new EconomyAnalyticsModule(this));
        modules.register(new EconomySinksModule(this));
        modules.register(new StocksModule(this));
        modules.register(new GamesModule(this));
        modules.register(new PlayerUtilitiesModule(this));
        modules.register(new PlayerInfoModule(this));
        modules.register(new PreferencesModule(this));
        modules.register(new AfkModule(this));
        modules.register(new InteractionsModule(this));
        modules.register(new ServerUtilitiesModule(this));
        modules.register(new GuideModule(this));
        modules.register(new PerformanceModule(this));
        modules.register(new EntityLimiterModule(this));
        modules.register(new ItemStackingModule(this));
        modules.register(new MobStackingModule(this));
        modules.register(new RedstoneLimiterModule(this));
        modules.register(new BlockLimiterModule(this));
        modules.register(new CleanupModule(this));
        modules.register(new ProtectionModule(this));

        refreshEconomyPolicy();
        api = new SourceCoreApiImpl(this);
        warpPayments = new WarpPaymentCoordinator(this);
        registerCoreServices();
        commands.register("core", new SourceCoreCommand(this));
        modules.reconcile();

        getServer().getServicesManager().register(SourceCoreApi.class, api, this, ServicePriority.Normal);

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            papiHook = new PapiHook(this);
            if (papiHook.register()) {
                papiHook.startSnapshots();
            } else {
                papiHook = null;
            }
        }

        for (String error : errors) {
            getLogger().severe("Configuración inválida: " + error);
        }
        if (!configs.get("config.yml").getBoolean("setup-complete", false)) {
            getLogger().info("Primer inicio detectado. Ejecuta /sourcecore setup para configurar SourceCore.");
        }
    }

    @Override
    public void onDisable() {
        PapiHook hook = papiHook;
        papiHook = null;
        if (hook != null) {
            cleanupOnDisable("PlaceholderAPI", hook::shutdown);
        }
        cleanupOnDisable("servicios", () -> getServer().getServicesManager().unregisterAll(this));
        if (modules != null) {
            cleanupOnDisable("módulos", modules::disableAll);
        }
        if (audit != null) {
            cleanupOnDisable("auditoría", audit::stop);
        }
        if (services != null) {
            cleanupOnDisable("servicios internos", () -> services.unregisterOwner("core"));
        }
        if (commands != null) {
            cleanupOnDisable("comandos", () -> {
                commands.unregisterEverything();
                commands.syncPlayers();
            });
        }
        if (menus != null) {
            cleanupOnDisable("menús", menus::shutdown);
        }
        if (players != null) {
            cleanupOnDisable("persistencia de jugadores", players::flushAll);
        }
        if (database != null) {
            cleanupOnDisable("SQLite", database::close);
        }
    }

    /**
     * Un fallo aislado durante el apagado no debe impedir liberar los demás recursos,
     * especialmente persistencia y conexión SQLite.
     */
    private void cleanupOnDisable(String component, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException ex) {
            getLogger().log(Level.SEVERE, "Error durante el apagado de " + component
                    + "; se continuará liberando el resto de recursos.", ex);
        }
    }

    /**
     * Recarga segura de configuración e idiomas. Si algún archivo es inválido no se aplica nada
     * y se devuelven los errores.
     */
    /** Valida todos los ajustes y persiste las correcciones con backup antes de activar módulos. */
    private void validateSettings() {
        Set<String> correctedFiles = new LinkedHashSet<>();
        int corrected = Settings.validateAll(configs, getLogger(), correctedFiles);
        if (correctedFiles.isEmpty()) {
            return;
        }
        try {
            configs.saveAll(correctedFiles);
            getLogger().info("Se corrigieron y guardaron " + corrected + " valores de configuración en: "
                    + String.join(", ", correctedFiles));
        } catch (IOException ex) {
            // Mantiene en memoria los valores seguros; el siguiente arranque volverá a intentar persistirlos.
            getLogger().log(Level.SEVERE, "Se corrigieron valores en memoria, pero no se pudieron guardar los archivos: "
                    + String.join(", ", correctedFiles), ex);
        }
    }

    public List<String> reloadAll() {
        List<String> errors = configs.reload();
        if (!errors.isEmpty()) {
            if (errors.stream().anyMatch(error -> error.startsWith("storage.yml:"))) {
                storageRestartPending = true;
                getLogger().warning("storage.yml tuvo un error y fue restaurado; reinicia el servidor para aplicar de forma segura la configuración de almacenamiento.");
            }
            return errors;
        }
        validateSettings();
        refreshEconomyPolicy();
        storageRestartPending = activeStorageSettings != null
                && !activeStorageSettings.equals(storageSettingsSnapshot());
        if (storageRestartPending) {
            getLogger().warning("storage.yml cambió; la configuración SQLite nueva se aplicará al reiniciar el servidor.");
        }
        localization.load();
        localization.setDefaultLanguage(configs.get("config.yml").getString("language.default", Localization.SPANISH));
        modules.reconcile();
        modules.reloadActive();
        return errors;
    }

    public BigDecimal economyMinTransfer() {
        return economyMinTransfer;
    }

    public BigDecimal economyTransferFeePercent() {
        return economyTransferFeePercent;
    }

    private void refreshEconomyPolicy() {
        YamlConfiguration economy = configs.get("economy.yml");
        try {
            BigDecimal minimum = new BigDecimal(economy.getString("min-transfer", "0.01"));
            if (minimum.signum() < 0) throw new NumberFormatException("negative minimum");
            economyMinTransfer = minimum;
        } catch (RuntimeException invalid) {
            economyMinTransfer = new BigDecimal("0.01");
            getLogger().warning("economy.yml min-transfer is invalid; using 0.01.");
        }
        try {
            BigDecimal fee = new BigDecimal(economy.getString("transfer-fee-percent", "0"));
            if (fee.signum() < 0 || fee.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new NumberFormatException("fee outside 0..100");
            }
            economyTransferFeePercent = fee;
        } catch (RuntimeException invalid) {
            economyTransferFeePercent = BigDecimal.ZERO;
            getLogger().warning("economy.yml transfer-fee-percent is invalid; using 0.");
        }
    }

    /** Programa una devolución al hilo principal sin fallar si el plugin ya está apagándose. */
    public void runSync(Runnable action) {
        if (!isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(this, () -> {
                if (isEnabled()) {
                    action.run();
                }
            });
        } catch (IllegalPluginAccessException ignored) {
            // Una operación asíncrona puede terminar justo después de iniciar el apagado.
        }
    }

    public Set<String> enabledLanguages() {
        Set<String> set = new LinkedHashSet<>();
        for (String configured : configs.get("config.yml").getStringList("language.enabled")) {
            String code = Localization.normalize(configured);
            if (code != null && localization.exists(code)) {
                set.add(code);
            }
        }
        String defaultLanguage = localization.defaultLanguage();
        if (localization.exists(defaultLanguage)) {
            set.add(defaultLanguage);
        }
        return set;
    }

    private StorageSettings storageSettingsSnapshot() {
        YamlConfiguration storage = configs.get("storage.yml");
        String file = storage.getString("sqlite.file", "data.db");
        String normalizedFile;
        try {
            normalizedFile = Path.of(file == null ? "" : file).normalize().toString();
        } catch (InvalidPathException ex) {
            normalizedFile = String.valueOf(file);
        }
        return new StorageSettings(normalizedFile,
                storage.getBoolean("sqlite.wal", true),
                storage.getInt("sqlite.busy-timeout-ms", 5000));
    }

    private record StorageSettings(String file, boolean wal, int busyTimeoutMs) {}

    public boolean storageRestartPending() {
        return storageRestartPending;
    }

    public ConfigManager configs() { return configs; }
    public Database database() { return database; }
    public AuditService audit() { return audit; }
    public Localization localization() { return localization; }
    public Messenger messenger() { return messenger; }
    public PlayerService players() { return players; }
    public AlertRepository alertRepository() { return alertRepository; }
    public AlertService alerts() { return alerts; }
    public CommandRegistry commands() { return commands; }
    public MenuManager menus() { return menus; }
    public EntityTracker tracker() { return tracker; }
    public ModuleManager modules() { return modules; }
    public ServiceRegistry services() { return services; }
    public PerformanceBudget performanceBudget() { return performanceBudget; }
    public SourceCoreApiImpl api() { return api; }

    private void registerCoreServices() {
        services.register(ConfigManager.class, configs, "core");
        services.register(Database.class, database, "core");
        services.register(AuditService.class, audit, "core");
        services.register(WarpPaymentCoordinator.class, warpPayments, "core");
        services.register(Localization.class, localization, "core");
        services.register(Messenger.class, messenger, "core");
        services.register(PlayerService.class, players, "core");
        services.register(AlertRepository.class, alertRepository, "core");
        services.register(AlertService.class, alerts, "core");
        services.register(CommandRegistry.class, commands, "core");
        services.register(MenuManager.class, menus, "core");
        services.register(EntityTracker.class, tracker, "core");
        services.register(ModuleManager.class, modules, "core");
        services.register(PerformanceBudget.class, performanceBudget, "core");
        services.register(SourceCoreApi.class, api, "core");
        services.register(SourceCoreApi.EconomyService.class, api.economy(), "core");
        services.register(SourceCoreApi.TaxService.class, api.taxes(), "core");
        services.register(SourceCoreApi.TraderIntegrationService.class, api.traders(), "core");
        services.register(SourceCoreApi.ItemDeliveryService.class, api.itemDelivery(), "core");
        services.register(SourceCoreApi.ModerationService.class, api.moderation(), "core");
        services.register(SourceCoreApiImpl.class, api, "core");
    }
}
