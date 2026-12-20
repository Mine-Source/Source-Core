package dev.sourcecore.api;

import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

/**
 * API pública de SourceCore. Se obtiene mediante el ServicesManager de Bukkit:
 * <pre>{@code
 * RegisteredServiceProvider<SourceCoreApi> rsp =
 *         Bukkit.getServicesManager().getRegistration(SourceCoreApi.class);
 * SourceCoreApi api = rsp == null ? null : rsp.getProvider();
 * }</pre>
 * Todos los métodos son seguros ante módulos desactivados: devuelven valores neutros.
 * Salvo que se indique lo contrario, se deben invocar desde el hilo principal.
 */
public interface SourceCoreApi {

    String version();

    ModuleService modules();

    PlayerInfoService players();

    AfkService afk();

    PreferenceService preferences();

    LanguageService language();

    PerformanceService performance();

    EntityService entities();

    UtilityService utilities();

    PermissionService permissions();

    EconomyService economy();

    /** UUID-based SourceMail bridge backed by the shared SQLite mailbox. */
    ChatMailService chatMail();

    /** Progressive tax preview bridge; returns a failed future while Treasury is disabled. */
    TaxService taxes();

    /** Optional NPC-to-trader lookup for external NPC providers. */
    TraderIntegrationService traders();

    interface TraderIntegrationService {
        CompletableFuture<Optional<String>> resolveNpc(String npcKey);
    }

    interface TaxService {
        CompletableFuture<BigDecimal> calculate(String kind, String currencyId, BigDecimal grossAmount, UUID subject);
    }

    /** Optional cosmetics catalog and equipped profile bridge. */
    CosmeticsService cosmetics();

    /** Optional UUID-based moderation status/history bridge. */
    ModerationService moderation();

    record PunishmentInfo(String id, UUID target, String targetName, String type, String reason,
                          long createdAt, Long expiresAt, boolean active) { }

    interface ModerationService {
        boolean isMuted(UUID player);

        CompletableFuture<List<PunishmentInfo>> history(UUID player, int limit);
    }

    record CosmeticInfo(String type, String id, String display, String value, String subtitle,
                        String permission, boolean enabled) { }

    interface CosmeticsService {
        /** Returns the player's currently equipped cosmetic only when its permission is satisfied. */
        Optional<CosmeticInfo> equipped(Player player, String type);

        /** Checks durable ownership (zero-price cosmetics are freely ownable). */
        boolean owns(UUID owner, String type, String id);

        /** Returns the raw catalog value, or an empty string when no permitted cosmetic is equipped. */
        String value(Player player, String type);
    }

    /** Shared durable item-delivery queue. Available while the Mailbox module is active. */
    ItemDeliveryService itemDelivery();

    interface ItemDeliveryService {
        boolean isAvailable();

        /**
         * Enqueue an item delivery using a caller-supplied idempotency key. Replaying the same
         * key and payload is safe; reusing it with different data fails closed. The ItemStack
         * is cloned and serialized during this call, so invoke enqueue on the server thread.
         */
        CompletableFuture<Void> enqueue(UUID owner, ItemStack item, int amount, String source, String operationId);

        CompletableFuture<Integer> pendingCount(UUID owner);
    }

    record ChatMailMessage(long id, UUID senderId, String senderName, UUID recipientId,
                           String recipientName, String message, long createdAt,
                           boolean read, boolean hasAttachment) { }

    interface ChatMailService {
        CompletableFuture<Boolean> send(UUID senderId, String senderName, UUID recipientId,
                                        String recipientName, String subject, String body);

        CompletableFuture<Boolean> sendAttachment(Player sender, String recipientName,
                                                  String subject, String body, ItemStack item);

        CompletableFuture<Boolean> claimAttachment(Player recipient, long messageId);

        CompletableFuture<Long> unreadCount(UUID recipientId);

        CompletableFuture<List<ChatMailMessage>> inbox(UUID recipientId, int limit);
    }

    interface ModuleService {
        Collection<String> ids();

        boolean isActive(String moduleId);
    }

    interface PlayerInfoService {
        int ping(Player player);

        /** Tiempo de juego en ticks. */
        long playtimeTicks(Player player);

        /** Primera conexión en milisegundos epoch, o 0 si se desconoce. */
        long firstJoinMillis(Player player);
    }

    interface AfkService {
        boolean isAfk(Player player);

        /** Cambia el estado AFK. Devuelve false si el módulo está desactivado o un evento lo canceló. */
        boolean setAfk(Player player, boolean afk);

        /** Milisegundos desde la última actividad detectada; -1 si el módulo está desactivado. */
        long idleMillis(Player player);
    }

    interface PreferenceService {
        boolean sounds(Player player);

        boolean notifications(Player player);

        boolean hidesPlayers(Player player);

        boolean actionBar(Player player);

        void setSounds(Player player, boolean value);

        void setNotifications(Player player, boolean value);

        void setActionBar(Player player, boolean value);

        void setHidePlayers(Player player, boolean value);
    }

    interface LanguageService {
        String languageOf(Player player);

        /** Cambia el idioma individual. Devuelve false si el idioma no existe o no está activado. */
        boolean setLanguage(Player player, String code);

        String defaultLanguage();

        Set<String> available();

        /** Mensaje localizado para el jugador (MiniMessage ya interpretado). */
        Component translate(Player player, String key);
    }

    interface PerformanceService {
        /** Última muestra del monitor; vacío si el módulo de rendimiento está desactivado. */
        Optional<PerformanceSnapshot> latest();
    }

    interface EntityService {
        /** Total de entidades seguidas (no incluye jugadores); 0 si el seguimiento está desactivado. */
        int totalTracked();

        /** Entidades seguidas por categoría (nombre de categoría -> cantidad). */
        Map<String, Integer> categoryTotals(World world);

        /** Entidades seguidas en un chunk (atribución aproximada para entidades móviles). */
        int trackedInChunk(World world, int chunkX, int chunkZ);

        /**
         * ¿Está completa la población inicial del seguimiento? Mientras sea false (justo tras activarlo), los
         * recuentos pueden ser incompletos. Siempre false si el seguimiento está desactivado.
         */
        boolean isTrackingComplete();
    }

    /**
     * Puente de permisos neutral: delega en el sistema de permisos Bukkit, que ya recibe
     * las decisiones de LuckPerms y otros proveedores compatibles sin acoplar el núcleo a ellos.
     */
    interface PermissionService {
        boolean has(CommandSender sender, String permission);

        boolean hasAny(CommandSender sender, Collection<String> permissions);

        boolean hasAll(CommandSender sender, Collection<String> permissions);

        boolean isOperator(CommandSender sender);
    }

    /**
     * Asynchronous account ledger. Account IDs are stable namespaced identifiers and currency IDs
     * are lowercase registry keys. Callers must not block the server thread on returned futures.
     * Each mutation requires a stable operation ID; replaying the same operation is idempotent.
     */
    record CurrencyInfo(String id, String name, String symbol, int decimals, BigDecimal startBalance,
                        boolean transferable, boolean isDefault, String color) {
    }

    record EconomyTransaction(long id, String operationId, String fromAccount, String toAccount,
                              String currencyId, BigDecimal amount, String reason, long createdAt,
                              String operationType, BigDecimal fee, BigDecimal tax) {
    }

    record EconomyPayment(EconomyOperationResult result, BigDecimal amount, BigDecimal fee,
                          BigDecimal tax, BigDecimal totalDebited) {
    }

    record EconomyTopBalance(String accountId, String playerName, BigDecimal balance) {
    }

    record EconomyPlayer(UUID uuid, String name) {
    }

    /** Durable funds held for a marketplace, auction, trade, or other escrow workflow. */
    record EconomyEscrow(String id, String ownerAccount, String beneficiaryAccount, String currencyId,
                         BigDecimal amount, String state, long createdAt, long updatedAt) { }

    interface EconomyService {
        Collection<CurrencyInfo> currencies();

        Optional<CurrencyInfo> currency(String currencyId);

        String defaultCurrency();

        String format(String currencyId, BigDecimal amount);

        CompletableFuture<BigDecimal> balance(String accountId, String currencyId);

        /** Creates missing player currency accounts exactly once, applying configured start balances. */
        CompletableFuture<Void> initializePlayer(UUID playerId);

        CompletableFuture<Optional<EconomyPlayer>> player(String name);

        CompletableFuture<Map<String, BigDecimal>> balances(UUID playerId);

        /** Newest-first journal entries touching the account. Limit is clamped to 1-100. */
        CompletableFuture<List<EconomyTransaction>> history(String accountId, String currencyId,
                int limit, long beforeId);

        CompletableFuture<List<EconomyTopBalance>> topBalances(String currencyId, int limit);

        CompletableFuture<EconomyOperationResult> setBalance(String accountId, String currencyId,
                BigDecimal targetBalance, String operationId, String actor, String reason);

        /** Atomic account-to-account transfer. The internal mint/burn account is not a valid endpoint. */
        CompletableFuture<EconomyOperationResult> transfer(String fromAccount, String toAccount,
                String currencyId, BigDecimal amount, String operationId, String reason);

        /**
         * Atomically moves funds into a namespaced escrow account. Repeating the same escrow ID
         * with identical owner/currency/amount is safe; conflicting reuse fails closed.
         */
        CompletableFuture<EconomyOperationResult> reserve(String escrowId, String ownerAccount,
                String currencyId, BigDecimal amount, String reason);

        /** Releases reserved funds to a beneficiary exactly once. */
        CompletableFuture<EconomyOperationResult> settle(String escrowId, String beneficiaryAccount, String reason);

        /** Returns unsettled funds to their original owner exactly once. */
        CompletableFuture<EconomyOperationResult> refund(String escrowId, String reason);

        /** Reads a durable escrow record, if it exists. */
        CompletableFuture<Optional<EconomyEscrow>> escrow(String escrowId);

        /** Player-to-player payment with configured transfer fees and progressive transfer tax. */
        CompletableFuture<EconomyPayment> pay(String fromPlayerAccount, String toPlayerAccount,
                String currencyId, BigDecimal amount, String operationId, String reason);

        /** Explicit system mint operation for a trusted integration. */
        CompletableFuture<EconomyOperationResult> deposit(String accountId, String currencyId,
                BigDecimal amount, String operationId, String reason);

        /** Explicit system burn operation for a trusted integration. */
        CompletableFuture<EconomyOperationResult> withdraw(String accountId, String currencyId,
                BigDecimal amount, String operationId, String reason);
    }

    enum EconomyOperationResult {
        APPLIED,
        ALREADY_APPLIED,
        INSUFFICIENT_FUNDS
    }

    interface UtilityService {
        String formatDuration(long seconds);

        boolean isGod(Player player);
    }
}
