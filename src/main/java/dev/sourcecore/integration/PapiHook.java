package dev.sourcecore.integration;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.cosmetics.CosmeticService;
import dev.sourcecore.api.PerformanceSnapshot;
import dev.sourcecore.module.afk.AfkModule;
import dev.sourcecore.minion.MinionService;
import dev.sourcecore.module.playerutils.PlayerUtilitiesModule;
import dev.sourcecore.performance.PerformanceModule;
import dev.sourcecore.storage.PlayerData;
import dev.sourcecore.storage.PlayerService;
import dev.sourcecore.util.Durations;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Expansión opcional de PlaceholderAPI. PlaceholderAPI puede resolver placeholders desde tareas asíncronas;
 * por eso las consultas solo leen snapshots inmutables publicados desde el hilo principal. En la petición se usa
 * únicamente el UUID inmutable del jugador recibido; nunca se consulta su estado Bukkit en el hilo solicitante.
 */
public final class PapiHook extends PlaceholderExpansion {

    private record PlayerSnapshot(String afk, String idleSeconds, String ping, String playtime,
                                  String god, String language, String sounds, String minionsCount,
                                  String minionsActive, String minionsStored, String cosmeticPrefix,
                                  String cosmeticTag, String cosmeticNameColor, String cosmeticChatColor,
                                  String cosmeticJoinMessage, String cosmeticQuitMessage,
                                  String cosmeticJoinTitle, String cosmeticGlow, String cosmeticParticle,
                                  String cosmeticArrowTrail) {
    }

    private final SourceCorePlugin plugin;
    private volatile Map<UUID, PlayerSnapshot> playerSnapshots = Map.of();
    private volatile PerformanceSnapshot performanceSnapshot;
    private BukkitTask refreshTask;

    public PapiHook(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "sourcecore";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SourceCore";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    /** Inicia la captura síncrona que alimenta los placeholders seguros para consultas asíncronas. */
    public void startSnapshots() {
        refreshSnapshots();
        refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshSnapshots, 20L, 20L);
    }

    /** Detiene la captura y desregistra la expansión. */
    public void shutdown() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        playerSnapshots = Map.of();
        performanceSnapshot = null;
        super.unregister();
    }

    private void refreshSnapshots() {
        if (!plugin.isEnabled()) {
            return;
        }
        AfkModule afk = plugin.modules().active(AfkModule.class);
        PlayerUtilitiesModule utilities = plugin.modules().active(PlayerUtilitiesModule.class);
        boolean playerInfo = plugin.modules().isActive("player-info");
        boolean preferences = plugin.modules().isActive("preferences");
        MinionService minions = plugin.services().find(MinionService.class).orElse(null);
        CosmeticService cosmetics = plugin.services().find(CosmeticService.class).orElse(null);

        Map<UUID, PlayerSnapshot> next = new HashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            String afkValue = afk == null ? null : Boolean.toString(afk.isAfk(player));
            String idle = afk == null ? null : Long.toString(afk.idleMillis(player) / 1000L);
            String ping = playerInfo ? Integer.toString(player.getPing()) : null;
            String playtime = playerInfo ? Durations.ticks(PlayerService.playtimeTicks(player)) : null;
            String god = utilities == null ? null : Boolean.toString(utilities.isGod(id));
            String language = preferences ? plugin.messenger().language(player) : null;
            PlayerData data = preferences ? plugin.players().get(id) : null;
            String sounds = preferences ? Boolean.toString(data == null || data.sounds()) : null;
            MinionService.MinionSummary minionSummary = minions == null ? null : minions.summary(id);
            String minionCount = minionSummary == null ? null : Integer.toString(minionSummary.total());
            String minionActive = minionSummary == null ? null : Integer.toString(minionSummary.active());
            String minionStored = minionSummary == null ? null : Long.toString(minionSummary.stored());
            String cosmeticPrefix = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.PREFIX);
            String cosmeticTag = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.TAG);
            String cosmeticNameColor = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.NAMECOLOR);
            String cosmeticChatColor = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.CHATCOLOR);
            String cosmeticJoinMessage = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.JOINMSG);
            String cosmeticQuitMessage = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.QUITMSG);
            String cosmeticJoinTitle = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.JOINTITLE);
            String cosmeticGlow = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.GLOW);
            String cosmeticParticle = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.PARTICLE);
            String cosmeticArrowTrail = cosmetics == null ? null : cosmetics.value(player, CosmeticService.Type.ARROWTRAIL);
            next.put(id, new PlayerSnapshot(afkValue, idle, ping, playtime, god, language, sounds,
                    minionCount, minionActive, minionStored, cosmeticPrefix, cosmeticTag, cosmeticNameColor,
                    cosmeticChatColor, cosmeticJoinMessage, cosmeticQuitMessage, cosmeticJoinTitle, cosmeticGlow,
                    cosmeticParticle, cosmeticArrowTrail));
        }
        playerSnapshots = Map.copyOf(next);

        PerformanceModule performance = plugin.modules().active(PerformanceModule.class);
        performanceSnapshot = performance == null ? null : performance.latest().orElse(null);
    }

    @Override
    public @Nullable String onPlaceholderRequest(Player player, @NotNull String params) {
        String key = params.toLowerCase(Locale.ROOT);
        if (key.equals("tps") || key.equals("mspt") || key.equals("memory_percent")) {
            PerformanceSnapshot snapshot = performanceSnapshot;
            if (snapshot == null) {
                return null;
            }
            return switch (key) {
                case "tps" -> PerformanceModule.fmt(snapshot.tps());
                case "mspt" -> PerformanceModule.fmt(snapshot.mspt());
                default -> PerformanceModule.fmt(snapshot.heapUsedPercent());
            };
        }
        if (player == null) {
            return null;
        }
        // getUniqueId() solo identifica la clave del snapshot; no se leen estado ni propiedades mutables del jugador.
        PlayerSnapshot snapshot = playerSnapshots.get(player.getUniqueId());
        if (snapshot == null) {
            return null;
        }
        return switch (key) {
            case "afk" -> snapshot.afk();
            case "idle_seconds" -> snapshot.idleSeconds();
            case "ping" -> snapshot.ping();
            case "playtime" -> snapshot.playtime();
            case "god" -> snapshot.god();
            case "language" -> snapshot.language();
            case "sounds" -> snapshot.sounds();
            case "minions_count" -> snapshot.minionsCount();
            case "minions_active" -> snapshot.minionsActive();
            case "minions_stored" -> snapshot.minionsStored();
            case "cosmetics_prefix" -> snapshot.cosmeticPrefix();
            case "cosmetics_tag" -> snapshot.cosmeticTag();
            case "cosmetics_namecolor" -> snapshot.cosmeticNameColor();
            case "cosmetics_chatcolor" -> snapshot.cosmeticChatColor();
            case "cosmetics_joinmsg" -> snapshot.cosmeticJoinMessage();
            case "cosmetics_quitmsg" -> snapshot.cosmeticQuitMessage();
            case "cosmetics_jointitle" -> snapshot.cosmeticJoinTitle();
            case "cosmetics_glow" -> snapshot.cosmeticGlow();
            case "cosmetics_particle" -> snapshot.cosmeticParticle();
            case "cosmetics_arrowtrail" -> snapshot.cosmeticArrowTrail();
            default -> null;
        };
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer offline, @NotNull String params) {
        return offline instanceof Player online ? onPlaceholderRequest(online, params) : onPlaceholderRequest(null, params);
    }
}
