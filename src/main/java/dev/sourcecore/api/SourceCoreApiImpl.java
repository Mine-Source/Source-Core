package dev.sourcecore.api;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.cosmetics.CosmeticService;
import dev.sourcecore.chat.ChatAttachmentService;
import dev.sourcecore.api.event.ChatMailReceivedEvent;
import dev.sourcecore.economy.EconomyLedger;
import dev.sourcecore.economy.EconomyCurrencyRegistry;
import dev.sourcecore.economy.MailboxService;
import dev.sourcecore.economy.TreasuryService;
import dev.sourcecore.economy.TraderService;
import dev.sourcecore.module.afk.AfkModule;
import dev.sourcecore.module.community.PunishmentModule;
import dev.sourcecore.module.playerutils.PlayerUtilitiesModule;
import dev.sourcecore.module.preferences.PreferencesModule;
import dev.sourcecore.performance.EntityTracker;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.util.Chunks;
import dev.sourcecore.util.Durations;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.inventory.ItemStack;

/** Implementación de {@link SourceCoreApi}. Cada servicio es seguro si su módulo está desactivado. */
public final class SourceCoreApiImpl implements SourceCoreApi {

    private final SourceCorePlugin plugin;

    private final ItemDeliveryService itemDelivery = new ItemDeliveryService() {
        private MailboxService service() {
            return plugin.services().find(MailboxService.class).orElse(null);
        }

        @Override
        public boolean isAvailable() {
            MailboxService service = service();
            return service != null && service.isAvailable();
        }

        @Override
        public CompletableFuture<Void> enqueue(UUID owner, ItemStack item, int amount, String source, String operationId) {
            MailboxService service = service();
            return service == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("The SourceCore item mailbox module is not active."))
                    : service.enqueue(owner, item, amount, source, operationId);
        }

        @Override
        public CompletableFuture<Integer> pendingCount(UUID owner) {
            MailboxService service = service();
            return service == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("The SourceCore item mailbox module is not active."))
                    : service.pendingCount(owner);
        }
    };

    private final CosmeticsService cosmetics = new CosmeticsService() {
        private CosmeticService service() {
            return plugin.services().find(CosmeticService.class).orElse(null);
        }

        private CosmeticService.Type type(String raw) {
            if (raw == null) return null;
            try { return CosmeticService.Type.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT)); }
            catch (IllegalArgumentException invalid) { return null; }
        }

        @Override
        public Optional<CosmeticInfo> equipped(Player player, String rawType) {
            CosmeticService service = service();
            CosmeticService.Type type = type(rawType);
            if (service == null || type == null || player == null) return Optional.empty();
            return service.equipped(player, type).map(item -> new CosmeticInfo(
                    item.type().name().toLowerCase(java.util.Locale.ROOT), item.id(), item.display(),
                    item.value(), item.subtitle(), item.permission(), item.enabled()));
        }

        @Override
        public boolean owns(UUID owner, String rawType, String id) {
            CosmeticService service = service();
            CosmeticService.Type type = type(rawType);
            return service != null && type != null && service.owns(owner, type, id);
        }

        @Override
        public String value(Player player, String rawType) {
            CosmeticService service = service();
            CosmeticService.Type type = type(rawType);
            return service == null || type == null || player == null ? "" : service.value(player, type);
        }
    };

    private final ModerationService moderation = new ModerationService() {
        private PunishmentModule service() {
            return plugin.modules().active(PunishmentModule.class);
        }

        @Override
        public boolean isMuted(UUID player) {
            PunishmentModule service = service();
            return service != null && service.isMuted(player);
        }

        @Override
        public CompletableFuture<List<PunishmentInfo>> history(UUID player, int limit) {
            PunishmentModule service = service();
            if (service == null) return CompletableFuture.completedFuture(List.of());
            return service.history(player, limit).thenApply(entries -> entries.stream()
                    .map(entry -> new PunishmentInfo(entry.id(), entry.target(), entry.targetName(), entry.type(),
                            entry.reason(), entry.createdAt(), entry.expiresAt(), entry.active()))
                    .toList());
        }
    };

    private final ChatMailService chatMail = new ChatMailService() {
        @Override
        public CompletableFuture<Boolean> send(UUID senderId, String senderName, UUID recipientId,
                                               String recipientName, String subject, String body) {
            if (!plugin.modules().isActive("chat")) return CompletableFuture.completedFuture(false);
            if (senderId == null || recipientId == null || senderId.equals(recipientId)
                    || !safePlayerName(senderName) || !safePlayerName(recipientName)
                    || subject == null || body == null || subject.isBlank() || body.isBlank()
                    || subject.length() > 64 || body.length() > 500
                    || hasControls(subject) || hasControls(body)) {
                return CompletableFuture.completedFuture(false);
            }
            long now = System.currentTimeMillis();
            String message = "[" + subject.trim() + "] " + body.trim();
            return plugin.database().transaction(connection -> {
                try (PreparedStatement blocked = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_chat_ignores WHERE owner_uuid=? AND ignored_uuid=?")) {
                    blocked.setString(1, recipientId.toString());
                    blocked.setString(2, senderId.toString());
                    try (ResultSet row = blocked.executeQuery()) { if (row.next()) return false; }
                }
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE sender_uuid=? AND created_at>=?")) {
                    count.setString(1, senderId.toString());
                    count.setLong(2, now - 86_400_000L);
                    try (ResultSet row = count.executeQuery()) { if (row.next() && row.getInt(1) >= 100) return false; }
                }
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE recipient_uuid=? "
                                + "AND deleted_by_recipient=0 AND read_at IS NULL")) {
                    count.setString(1, recipientId.toString());
                    try (ResultSet row = count.executeQuery()) { if (row.next() && row.getInt(1) >= 100) return false; }
                }
                try (PreparedStatement total = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_chat_mail")) {
                    try (ResultSet row = total.executeQuery()) {
                        if (row.next() && row.getInt(1) >= 5000) return false;
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO sourcecore_chat_mail(sender_uuid,sender_name,recipient_uuid,recipient_name,message,created_at) "
                                + "VALUES(?,?,?,?,?,?)")) {
                    insert.setString(1, senderId.toString());
                    insert.setString(2, senderName);
                    insert.setString(3, recipientId.toString());
                    insert.setString(4, recipientName);
                    insert.setString(5, message);
                    insert.setLong(6, now);
                    return insert.executeUpdate() == 1;
                }
            }).thenApply(sent -> {
                if (sent) plugin.runSync(() -> {
                    Player online = Bukkit.getPlayer(recipientId);
                    if (online != null) online.sendMessage(Component.text(
                            "Tienes un nuevo correo de " + senderName + ". Usa /mail inbox.",
                            net.kyori.adventure.text.format.NamedTextColor.GOLD));
                    Bukkit.getPluginManager().callEvent(new ChatMailReceivedEvent(
                            senderId, senderName, recipientId, recipientName, subject, false));
                });
                return sent;
            });
        }

        @Override
        public CompletableFuture<Boolean> sendAttachment(Player sender, String recipientName,
                                                         String subject, String body, ItemStack item) {
            if (!plugin.modules().isActive("chat")) return CompletableFuture.completedFuture(false);
            ChatAttachmentService service = plugin.services().find(ChatAttachmentService.class).orElse(null);
            if (service == null) return CompletableFuture.failedFuture(
                    new IllegalStateException("The SourceMail attachment service is not active."));
            return service.send(sender, recipientName, subject, body, item);
        }

        @Override
        public CompletableFuture<Boolean> claimAttachment(Player recipient, long messageId) {
            if (!plugin.modules().isActive("chat")) return CompletableFuture.completedFuture(false);
            ChatAttachmentService service = plugin.services().find(ChatAttachmentService.class).orElse(null);
            if (service == null) return CompletableFuture.failedFuture(
                    new IllegalStateException("The SourceMail attachment service is not active."));
            return service.claim(recipient, messageId);
        }

        @Override
        public CompletableFuture<Long> unreadCount(UUID recipientId) {
            if (recipientId == null || !plugin.modules().isActive("chat")) return CompletableFuture.completedFuture(0L);
            return plugin.database().supply(connection -> {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sourcecore_chat_mail WHERE recipient_uuid=? "
                                + "AND deleted_by_recipient=0 AND read_at IS NULL")) {
                    query.setString(1, recipientId.toString());
                    try (ResultSet row = query.executeQuery()) { return row.next() ? row.getLong(1) : 0L; }
                }
            });
        }

        @Override
        public CompletableFuture<List<ChatMailMessage>> inbox(UUID recipientId, int requestedLimit) {
            if (recipientId == null || !plugin.modules().isActive("chat")) return CompletableFuture.completedFuture(List.of());
            int limit = Math.max(1, Math.min(100, requestedLimit));
            return plugin.database().supply(connection -> {
                java.util.ArrayList<ChatMailMessage> result = new java.util.ArrayList<>();
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT m.id,m.sender_uuid,m.sender_name,m.recipient_uuid,m.recipient_name,m.message,m.created_at,"
                                + "(m.read_at IS NOT NULL),EXISTS(SELECT 1 FROM sourcecore_chat_mail_attachments a "
                                + "WHERE a.mail_id=m.id AND a.state IN ('AVAILABLE','CLAIM_PREPARED','CLAIM_ADDED')) "
                                + "FROM sourcecore_chat_mail m WHERE m.recipient_uuid=? AND m.deleted_by_recipient=0 "
                                + "ORDER BY m.created_at DESC,m.id DESC LIMIT ?")) {
                    query.setString(1, recipientId.toString());
                    query.setInt(2, limit);
                    try (ResultSet rows = query.executeQuery()) {
                        while (rows.next()) result.add(new ChatMailMessage(rows.getLong(1),
                                UUID.fromString(rows.getString(2)), rows.getString(3),
                                UUID.fromString(rows.getString(4)), rows.getString(5), rows.getString(6),
                                rows.getLong(7), rows.getInt(8) == 1, rows.getInt(9) == 1));
                    }
                }
                return List.copyOf(result);
            });
        }

        private boolean safePlayerName(String value) {
            return value != null && value.matches("[A-Za-z0-9_]{3,16}");
        }

        private boolean hasControls(String value) {
            return value.chars().anyMatch(Character::isISOControl);
        }
    };

    private final EconomyLedger economy;
    private final EconomyCurrencyRegistry currencies;
    private final TaxService taxes = (kind, currencyId, grossAmount, subject) -> {
        TreasuryService treasury = plugin.services().find(TreasuryService.class).orElse(null);
        return treasury == null
                ? CompletableFuture.failedFuture(new IllegalStateException("Treasury tax service is disabled."))
                : treasury.computeTax(kind, currencyId, grossAmount, subject);
    };
    private final TraderIntegrationService traders = npcKey -> {
        TraderService service = plugin.services().find(TraderService.class).orElse(null);
        return service == null ? CompletableFuture.completedFuture(Optional.empty())
                : service.traderForNpc(npcKey);
    };
    private final ModuleService modules = new ModuleService() {
        @Override
        public Collection<String> ids() {
            return plugin.modules().ids();
        }

        @Override
        public boolean isActive(String moduleId) {
            return plugin.modules().isActive(moduleId);
        }
    };
    private final PlayerInfoService players = new PlayerInfoService() {
        @Override
        public int ping(Player player) {
            return player.getPing();
        }

        @Override
        public long playtimeTicks(Player player) {
            return dev.sourcecore.storage.PlayerService.playtimeTicks(player);
        }

        @Override
        public long firstJoinMillis(Player player) {
            PlayerData data = plugin.players().get(player.getUniqueId());
            return data == null ? 0L : data.firstJoin();
        }
    };
    private final AfkService afk = new AfkService() {
        @Override
        public boolean isAfk(Player player) {
            AfkModule module = plugin.modules().active(AfkModule.class);
            return module != null && module.isAfk(player);
        }

        @Override
        public boolean setAfk(Player player, boolean value) {
            AfkModule module = plugin.modules().active(AfkModule.class);
            return module != null && module.setAfk(player, value, false);
        }

        @Override
        public long idleMillis(Player player) {
            AfkModule module = plugin.modules().active(AfkModule.class);
            return module == null ? -1L : module.idleMillis(player);
        }
    };
    private final PreferenceService preferences = new PreferenceService() {
        @Override
        public boolean sounds(Player player) {
            PlayerData data = plugin.players().get(player.getUniqueId());
            return data == null || data.sounds();
        }

        @Override
        public boolean notifications(Player player) {
            PlayerData data = plugin.players().get(player.getUniqueId());
            return data == null || data.notifications();
        }

        @Override
        public boolean hidesPlayers(Player player) {
            PlayerData data = plugin.players().get(player.getUniqueId());
            return data != null && data.hidePlayers();
        }

        @Override
        public boolean actionBar(Player player) {
            PlayerData data = plugin.players().get(player.getUniqueId());
            return data == null || data.actionbar();
        }

        @Override
        public void setSounds(Player player, boolean value) {
            PreferencesModule module = plugin.modules().active(PreferencesModule.class);
            if (module != null) {
                module.setSounds(player, value);
            }
        }

        @Override
        public void setNotifications(Player player, boolean value) {
            PreferencesModule module = plugin.modules().active(PreferencesModule.class);
            if (module != null) {
                module.setNotifications(player, value);
            }
        }

        @Override
        public void setActionBar(Player player, boolean value) {
            PreferencesModule module = plugin.modules().active(PreferencesModule.class);
            if (module != null) {
                module.setActionBar(player, value);
            }
        }

        @Override
        public void setHidePlayers(Player player, boolean value) {
            PreferencesModule module = plugin.modules().active(PreferencesModule.class);
            if (module != null) {
                module.setHidePlayers(player, value);
            }
        }
    };
    private final LanguageService language = new LanguageService() {
        @Override
        public String languageOf(Player player) {
            return plugin.messenger().language(player);
        }

        @Override
        public boolean setLanguage(Player player, String code) {
            PreferencesModule module = plugin.modules().active(PreferencesModule.class);
            return module != null && module.setLanguage(player, code);
        }

        @Override
        public String defaultLanguage() {
            return plugin.localization().defaultLanguage();
        }

        @Override
        public Set<String> available() {
            return plugin.enabledLanguages();
        }

        @Override
        public Component translate(Player player, String key) {
            return plugin.messenger().component(player, key);
        }
    };
    private final PerformanceService performance = new PerformanceService() {
        @Override
        public Optional<PerformanceSnapshot> latest() {
            PerformanceModule module = plugin.modules().active(PerformanceModule.class);
            return module == null ? Optional.empty() : module.latest();
        }
    };
    private final EntityService entities = new EntityService() {
        @Override
        public int totalTracked() {
            EntityTracker tracker = plugin.tracker();
            return tracker.isRunning() ? tracker.totalTracked() : 0;
        }

        @Override
        public Map<String, Integer> categoryTotals(World world) {
            Map<String, Integer> out = new LinkedHashMap<>();
            if (world == null || !plugin.tracker().isRunning()) {
                return out;
            }
            plugin.tracker().categoryTotals(world.getUID()).forEach((category, count) -> out.put(category.name(), count));
            return out;
        }

        @Override
        public int trackedInChunk(World world, int chunkX, int chunkZ) {
            if (world == null || !plugin.tracker().isRunning()) {
                return 0;
            }
            return plugin.tracker().chunkTotal(world.getUID(), Chunks.key(chunkX, chunkZ));
        }

        @Override
        public boolean isTrackingComplete() {
            return plugin.tracker().isPopulated();
        }
    };
    private final PermissionService permissions = new PermissionService() {
        @Override
        public boolean has(CommandSender sender, String permission) {
            return sender != null && permission != null && !permission.isBlank()
                    && sender.hasPermission(permission.trim());
        }

        @Override
        public boolean hasAny(CommandSender sender, Collection<String> permissions) {
            if (sender == null || permissions == null || permissions.isEmpty()) {
                return false;
            }
            for (String permission : permissions) {
                if (has(sender, permission)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean hasAll(CommandSender sender, Collection<String> permissions) {
            if (sender == null || permissions == null || permissions.isEmpty()) {
                return false;
            }
            for (String permission : permissions) {
                if (!has(sender, permission)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean isOperator(CommandSender sender) {
            return sender != null && sender.isOp();
        }
    };
    private final UtilityService utilities = new UtilityService() {
        @Override
        public String formatDuration(long seconds) {
            return Durations.format(seconds);
        }

        @Override
        public boolean isGod(Player player) {
            PlayerUtilitiesModule module = plugin.modules().active(PlayerUtilitiesModule.class);
            return module != null && module.isGod(player.getUniqueId());
        }
    };

    public SourceCoreApiImpl(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.currencies = new EconomyCurrencyRegistry(plugin.database(), plugin.configs().get("economy.yml"));
        this.economy = new EconomyLedger(plugin, plugin.database(), currencies);
    }

    @Override
    public String version() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public ModuleService modules() {
        return modules;
    }

    @Override
    public PlayerInfoService players() {
        return players;
    }

    @Override
    public AfkService afk() {
        return afk;
    }

    @Override
    public PreferenceService preferences() {
        return preferences;
    }

    @Override
    public LanguageService language() {
        return language;
    }

    @Override
    public PerformanceService performance() {
        return performance;
    }

    @Override
    public EntityService entities() {
        return entities;
    }

    @Override
    public UtilityService utilities() {
        return utilities;
    }

    @Override
    public PermissionService permissions() {
        return permissions;
    }

    @Override
    public EconomyService economy() {
        return economy;
    }

    @Override
    public ChatMailService chatMail() {
        return chatMail;
    }

    @Override
    public TaxService taxes() {
        return taxes;
    }

    @Override
    public TraderIntegrationService traders() {
        return traders;
    }

    @Override
    public ItemDeliveryService itemDelivery() {
        return itemDelivery;
    }

    @Override
    public CosmeticsService cosmetics() {
        return cosmetics;
    }

    @Override
    public ModerationService moderation() {
        return moderation;
    }

    /** Internal module access to the transaction-scoped ledger implementation. */
    public EconomyLedger economyLedger() {
        return economy;
    }

    /** Internal module access to the canonical currency registry. */
    public EconomyCurrencyRegistry currencyRegistry() {
        return currencies;
    }
}
