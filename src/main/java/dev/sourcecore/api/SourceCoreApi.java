package dev.sourcecore.api;

import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.Map;
import java.util.Optional;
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

    interface EconomyService {
        CompletableFuture<BigDecimal> balance(String accountId, String currencyId);
        CompletableFuture<EconomyOperationResult> transfer(String fromAccount, String toAccount,
                String currencyId, BigDecimal amount, String operationId, String reason);
        CompletableFuture<EconomyOperationResult> deposit(String accountId, String currencyId,
                BigDecimal amount, String operationId, String reason);
        CompletableFuture<EconomyOperationResult> withdraw(String accountId, String currencyId,
                BigDecimal amount, String operationId, String reason);
    }

    enum EconomyOperationResult { APPLIED, ALREADY_APPLIED, INSUFFICIENT_FUNDS }

    interface UtilityService {
        String formatDuration(long seconds);

        boolean isGod(Player player);
    }
}
