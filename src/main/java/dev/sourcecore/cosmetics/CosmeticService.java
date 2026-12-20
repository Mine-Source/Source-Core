package dev.sourcecore.cosmetics;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.EconomyAccounts;
import dev.sourcecore.api.event.CosmeticJoinTitleEvent;
import dev.sourcecore.api.SourceCoreApi.EconomyOperationResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import dev.sourcecore.util.Platform;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Shared cosmetics catalog and durable player ownership/equipment.
 * All event-facing reads use immutable snapshots; no SQL runs in chat or player events.
 */
public final class CosmeticService implements Listener {
    public enum Type {
        PREFIX, TAG, NAMECOLOR, CHATCOLOR, JOINMSG, QUITMSG, JOINTITLE, GLOW, PARTICLE, ARROWTRAIL
    }

    public record Item(Type type, String id, String display, String value, String subtitle,
                       BigDecimal price, Material icon, String permission, boolean enabled) { }

    public record PurchaseStatus(String purchaseId, String state, String currency, BigDecimal amount,
                                 String lastError, long updatedAt) { }

    public record Profile(Set<String> owned, Map<Type, String> equipped) {
        public Profile {
            owned = Set.copyOf(owned);
            equipped = Map.copyOf(equipped);
        }
        public boolean owns(Type type, String id) { return owned.contains(key(type, id)); }
        public String equippedId(Type type) { return equipped.get(type); }
    }

    private static final Set<String> ANIMATIONS = Set.of(
            "aurora", "orbit", "spiral", "halo", "wings", "runes",
            "inferno", "frost", "galaxy", "hearts", "volt", "totem"
    );
    private static final Map<String, String> NAMED_COLORS = Map.ofEntries(
            Map.entry("black", "#000000"), Map.entry("dark_blue", "#0000aa"),
            Map.entry("dark_green", "#00aa00"), Map.entry("dark_aqua", "#00aaaa"),
            Map.entry("dark_red", "#aa0000"), Map.entry("dark_purple", "#aa00aa"),
            Map.entry("gold", "#ffaa00"), Map.entry("gray", "#aaaaaa"),
            Map.entry("dark_gray", "#555555"), Map.entry("blue", "#5555ff"),
            Map.entry("green", "#55ff55"), Map.entry("aqua", "#55ffff"),
            Map.entry("red", "#ff5555"), Map.entry("light_purple", "#ff55ff"),
            Map.entry("yellow", "#ffff55"), Map.entry("white", "#ffffff"),
            Map.entry("negro", "#000000"), Map.entry("azul", "#5555ff"),
            Map.entry("verde", "#55ff55"), Map.entry("rojo", "#ff5555"),
            Map.entry("morado", "#aa00aa"), Map.entry("rosa", "#ff55ff"),
            Map.entry("dorado", "#ffaa00"), Map.entry("naranja", "#ff8800"),
            Map.entry("amarillo", "#ffff55"), Map.entry("gris", "#aaaaaa"),
            Map.entry("blanco", "#ffffff"), Map.entry("turquoise", "#40e0d0"),
            Map.entry("coral", "#ff7f50"), Map.entry("lavender", "#b57edc"),
            Map.entry("mint", "#98ffcc"), Map.entry("crimson", "#dc143c"),
            Map.entry("indigo", "#4b0082"), Map.entry("teal", "#008080"));
    private static final int MAX_ITEMS_PER_TYPE = 2000;
    private static final int MAX_TOTAL_ITEMS = 10000;
    private static final BigDecimal MAX_PRICE = new BigDecimal("1000000000000");
    private final SourceCorePlugin plugin;
    private volatile Map<Type, Map<String, Item>> catalog = Map.of();
    private final Map<UUID, Profile> profiles = new ConcurrentHashMap<>();
    private final Set<UUID> appliedGlow = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ArrowTrail> arrowTrails = new HashMap<>();
    private volatile String currency = "coins";
    private volatile boolean particlesEnabled;
    private volatile boolean arrowTrailsEnabled;
    private volatile int particlesPerPlayer = 4;
    private volatile int animationParticlesPerPlayer = 14;
    private volatile boolean animationsEnabled = true;
    private volatile long animationTick;
    private volatile int maxTrackedProjectiles = 512;
    private volatile boolean respectSourceGamesSession = true;
    private volatile boolean hideWhenSourceAdminVanished = true;
    private static final String JOINTITLE_METADATA = "sourcecosmetics:jointitle";
    private static final String JOINTITLE_SUBTITLE_METADATA = "sourcecosmetics:jointitle:subtitle";
    private static final String JOINTITLE_AUDIENCE_METADATA = "sourcecosmetics:jointitle:audience";
    private static final String SOURCE_GAMES_SESSION_METADATA = "sourcegames:active-session";
    private static final String SOURCE_ADMIN_VANISH_METADATA = "sourceadmin:vanished";
    private BukkitTask effectsTask;

    private record ArrowTrail(AbstractArrow arrow, UUID owner, String effect) { }
    private record Purchase(String id, UUID owner, Type type, String cosmeticId, String currency,
                            BigDecimal amount, boolean autoEquip, boolean manualReview) { }
    private volatile boolean autoEquip;
    private volatile boolean running;
    private volatile long generation;
    private volatile CompletableFuture<Void> legacyImport = CompletableFuture.completedFuture(null);

    public CosmeticService(SourceCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        generation++;
        running = true;
        CosmeticLegacyImporter.importCatalog(plugin);
        reload();
        legacyImport = CosmeticLegacyImporter.importPlayers(plugin, this)
                .thenCompose(count -> recoverPendingPurchases())
                .thenApply(count -> (Void) null);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (Player player : Bukkit.getOnlinePlayers()) refresh(player.getUniqueId());
    }

    public void stop() {
        running = false;
        generation++;
        HandlerList.unregisterAll(this);
        if (effectsTask != null) {
            effectsTask.cancel();
            effectsTask = null;
        }
        arrowTrails.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (appliedGlow.remove(player.getUniqueId()) && player.isGlowing()) player.setGlowing(false);
            player.removeMetadata(JOINTITLE_METADATA, plugin);
            player.removeMetadata(JOINTITLE_SUBTITLE_METADATA, plugin);
            player.removeMetadata(JOINTITLE_AUDIENCE_METADATA, plugin);
        }
        appliedGlow.clear();
        profiles.clear();
    }

    public void reload() {
        var config = plugin.configs().get("cosmetics.yml");
        String configuredCurrency = config.getString("currency", "coins");
        if (configuredCurrency == null || !configuredCurrency.matches("[a-zA-Z0-9_-]{1,32}")
                || plugin.api() == null || plugin.api().economy().currency(configuredCurrency).isEmpty()) {
            currency = plugin.api() == null ? "coins" : plugin.api().economy().defaultCurrency();
            plugin.getLogger().warning("cosmetics.yml currency is invalid; using " + currency + ".");
        } else {
            currency = configuredCurrency.toLowerCase(Locale.ROOT);
        }
        autoEquip = config.getBoolean("auto-equip-after-purchase", true);
        particlesEnabled = config.getBoolean("effects.particles.enabled", true);
        arrowTrailsEnabled = config.getBoolean("effects.arrow-trails.enabled", true);
        particlesPerPlayer = Math.max(1, Math.min(24, config.getInt("effects.particles.count-per-player", 4)));
        animationsEnabled = config.getBoolean("effects.animations.enabled", true);
        animationParticlesPerPlayer = Math.max(1, Math.min(24, config.getInt("effects.animations.particles-per-player", 14)));
        maxTrackedProjectiles = Math.max(1, Math.min(4096, config.getInt("effects.arrow-trails.max-tracked-projectiles", 512)));
        respectSourceGamesSession = config.getBoolean("effects.respect-sourcegames-session", true);
        hideWhenSourceAdminVanished = config.getBoolean("effects.hide-when-sourceadmin-vanished", true);
        Map<Type, Map<String, Item>> next = new EnumMap<>(Type.class);
        int total = 0;
        ConfigurationSection root = config.getConfigurationSection("catalog");
        boolean defaultPackEnabled = config.getBoolean("catalog.default-pack.enabled", true);
        Map<Type, Map<String, Item>> defaults = defaultPackEnabled
                ? CosmeticCatalogPack.defaults() : Map.of();
        for (Type type : Type.values()) {
            Map<String, Item> items = new HashMap<>(defaults.getOrDefault(type, Map.of()));
            ConfigurationSection section = root == null ? null : root.getConfigurationSection(type.name().toLowerCase(Locale.ROOT));
            if (section != null) {
                for (String rawId : section.getKeys(false)) {
                    String id = rawId.toLowerCase(Locale.ROOT);
                    if (!id.matches("[a-z0-9_-]{1,32}")) {
                        plugin.getLogger().warning("Skipping invalid cosmetic ID: " + rawId);
                        continue;
                    }
                    ConfigurationSection entry = section.getConfigurationSection(rawId);
                    if (entry == null) continue;
                    boolean replacingDefault = items.containsKey(id);
                    if (!replacingDefault && (items.size() >= MAX_ITEMS_PER_TYPE
                            || total + items.size() >= MAX_TOTAL_ITEMS)) {
                        plugin.getLogger().warning("Skipping cosmetic " + type + "/" + id
                                + ": configured catalog exceeds its bounded capacity.");
                        continue;
                    }
                    String display = bounded(entry.getString("display", id), 64);
                    String value = bounded(entry.getString("value", ""), 256);
                    String subtitle = bounded(entry.getString("subtitle", ""), 128);
                    if (value.isBlank()) continue;
                    boolean enabled = entry.getBoolean("enabled", true);
                    if ((type == Type.PARTICLE || type == Type.ARROWTRAIL) && !validEffect(value)) {
                        plugin.getLogger().warning("Disabling cosmetic " + type + "/" + id
                                + ": unsupported particle or animation value. Ownership is preserved.");
                        enabled = false;
                    }
                    BigDecimal price;
                    try {
                        price = new BigDecimal(entry.getString("price", "0"));
                        if (price.signum() < 0 || price.compareTo(MAX_PRICE) > 0) throw new NumberFormatException();
                    } catch (RuntimeException invalid) {
                        plugin.getLogger().warning("Skipping cosmetic " + type + "/" + id + ": invalid price.");
                        continue;
                    }
                    Material icon = Material.matchMaterial(entry.getString("icon", "NAME_TAG"));
                    if (icon == null || !icon.isItem() || icon.isAir()) icon = Material.NAME_TAG;
                    String permission = bounded(entry.getString("permission", ""), 128);
                    if (!permission.isEmpty() && !permission.matches("[a-zA-Z0-9._-]+")) permission = "";
                    items.put(id, new Item(type, id, display, value, subtitle, price, icon, permission, enabled));
                }
            }
            total += items.size();
            next.put(type, Map.copyOf(items));
        }
        catalog = Map.copyOf(next);
        refreshEffectsTask();
    }

    private void refreshEffectsTask() {
        if (!arrowTrailsEnabled) arrowTrails.clear();
        if (effectsTask != null) {
            effectsTask.cancel();
            effectsTask = null;
        }
        boolean hasGlowCatalog = catalog.getOrDefault(Type.GLOW, Map.of()).values().stream().anyMatch(Item::enabled);
        if (running && (particlesEnabled || arrowTrailsEnabled || hasGlowCatalog)) {
            effectsTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickEffects, 5L, 5L);
        }
    }

    private void tickEffects() {
        if (!running) return;
        long phase = ++animationTick;
        for (Player player : Bukkit.getOnlinePlayers()) {
            // Reconcile glow on the same bounded task so game/vanish transitions take effect
            // without allocating a task per player or interfering with unrelated metadata.
            applyGlow(player);
            if (!particlesEnabled || effectsSuppressed(player)) continue;
            Item item = equippedItem(player.getUniqueId(), Type.PARTICLE);
            if (item == null || !visibleTo(player, item)) continue;
            Location location = player.getLocation();
            if (location.getWorld() == null) continue;
            if (isAnimation(item.value())) {
                if (animationsEnabled) spawnAnimated(location.getWorld(), location, item.value(), phase, animationParticlesPerPlayer);
            } else {
                Particle particle = parseParticle(item.value());
                if (particle == null) continue;
                Location at = location.clone().add(0, 1.0, 0);
                at.getWorld().spawnParticle(particle, at, particlesPerPlayer, 0.25, 0.35, 0.25, 0.0);
            }
        }
        if (arrowTrailsEnabled && !arrowTrails.isEmpty()) {
            var iterator = arrowTrails.entrySet().iterator();
            while (iterator.hasNext()) {
                ArrowTrail trail = iterator.next().getValue();
                AbstractArrow arrow = trail.arrow();
                Player owner = Bukkit.getPlayer(trail.owner());
                if (owner != null && effectsSuppressed(owner)) {
                    iterator.remove();
                    continue;
                }
                if (!arrow.isValid() || arrow.isDead()) {
                    iterator.remove();
                    continue;
                }
                Location location = arrow.getLocation();
                if (location.getWorld() == null || !location.getWorld().isChunkLoaded(
                        location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                    iterator.remove();
                    continue;
                }
                if (isAnimation(trail.effect())) {
                    if (animationsEnabled && (phase & 1L) == 0L) {
                        spawnAnimated(location.getWorld(), location, trail.effect(), phase, 5);
                    }
                } else {
                    Particle particle = parseParticle(trail.effect());
                    if (particle != null) location.getWorld().spawnParticle(particle, location, 1, 0, 0, 0, 0);
                }
            }
        }
    }

    private boolean effectsSuppressed(Player player) {
        return player == null
                || (respectSourceGamesSession && player.hasMetadata(SOURCE_GAMES_SESSION_METADATA))
                || (hideWhenSourceAdminVanished && player.hasMetadata(SOURCE_ADMIN_VANISH_METADATA));
    }

    private static boolean isAnimation(String value) {
        return value != null && value.startsWith("anim:")
                && ANIMATIONS.contains(value.substring(5).toLowerCase(Locale.ROOT));
    }

    private static boolean validEffect(String value) {
        return isAnimation(value) || parseParticle(value) != null;
    }

    private void spawnAnimated(org.bukkit.World world, Location origin, String id, long phase, int budget) {
        if (world == null || origin == null || !isAnimation(id)) return;
        if (!world.isChunkLoaded(origin.getBlockX() >> 4, origin.getBlockZ() >> 4)) return;
        String key = id.substring(5).toLowerCase(Locale.ROOT);
        double t = phase * 0.22;
        double baseY = origin.getY() + 0.15;
        int count = Math.max(1, Math.min(24, budget));
        switch (key) {
            case "aurora" -> ring(world, origin, baseY + 0.25 + Math.sin(t) * 0.12, 0.72, count, Particle.END_ROD, t);
            case "orbit" -> {
                for (int i = 0; i < count; i++) { double a = t + Math.PI * 2 * i / count; point(world, origin, Math.cos(a) * 0.78, 0.85 + Math.sin(a * 2) * 0.28, Math.sin(a) * 0.78, Particle.PORTAL); }
            }
            case "spiral" -> {
                for (int i = 0; i < count; i++) { double a = t + i * 0.48; double y = 0.12 + (i / (double) count) * 1.65; point(world, origin, Math.cos(a) * (0.18 + y * 0.24), y, Math.sin(a) * (0.18 + y * 0.24), Particle.SOUL_FIRE_FLAME); }
            }
            case "halo" -> ring(world, origin, baseY + 2.05, 0.58, count, Particle.END_ROD, t);
            case "wings" -> {
                for (int i = 0; i < count / 2; i++) { double f = i / (double) Math.max(1, count / 2); double y = 0.55 + f; double x = 0.25 + f * 0.95; point(world, origin, x, y, Math.sin(t + f * 2) * 0.12, Particle.END_ROD); point(world, origin, -x, y, Math.sin(t + f * 2) * 0.12, Particle.END_ROD); }
            }
            case "runes" -> {
                for (int i = 0; i < count; i++) { double a = Math.PI * 2 * i / count + t * 0.35; double radius = i % 2 == 0 ? 0.72 : 0.48; point(world, origin, Math.cos(a) * radius, 0.45 + (i % 3) * 0.42, Math.sin(a) * radius, Particle.WITCH); }
            }
            case "inferno" -> {
                for (int i = 0; i < count; i++) { double a = t * 1.5 + i * 0.62; double y = 0.12 + (i / (double) count) * 1.5; point(world, origin, Math.cos(a) * 0.38, y, Math.sin(a) * 0.38, i % 2 == 0 ? Particle.FLAME : Particle.SOUL_FIRE_FLAME); }
            }
            case "frost" -> {
                for (int i = 0; i < count; i++) { double a = t + i * (Math.PI * 2 / count); point(world, origin, Math.cos(a) * 0.68, 0.35 + Math.sin(t + i) * 0.55, Math.sin(a) * 0.68, Particle.CHERRY_LEAVES); }
            }
            case "galaxy" -> { ring(world, origin, baseY + 0.45, 0.9, count / 2 + 1, Particle.PORTAL, -t); ring(world, origin, baseY + 1.15, 0.52, count / 2 + 1, Particle.END_ROD, t * 1.4); }
            case "hearts" -> {
                double pulse = 0.75 + Math.sin(t * 1.8) * 0.16;
                for (int i = 0; i < count; i++) { double a = Math.PI * 2 * i / count; point(world, origin, Math.cos(a) * pulse, 0.85 + Math.sin(a * 2) * 0.18, Math.sin(a) * pulse, Particle.HEART); }
            }
            case "volt" -> {
                for (int i = 0; i < count; i++) { double a = t * 1.7 + i * 2.4; double radius = 0.25 + (i % 3) * 0.22; point(world, origin, Math.cos(a) * radius, 0.25 + (i % 4) * 0.4, Math.sin(a) * radius, Particle.ELECTRIC_SPARK); }
            }
            case "totem" -> ring(world, origin, baseY + 0.9 + Math.sin(t) * 0.35, 0.65, count, Particle.TOTEM_OF_UNDYING, t);
            default -> { }
        }
    }

    private static void ring(org.bukkit.World world, Location origin, double y, double radius, int count, Particle particle, double phase) {
        int n = Math.max(1, count);
        for (int i = 0; i < n; i++) { double angle = phase + Math.PI * 2 * i / n; point(world, origin, Math.cos(angle) * radius, y - origin.getY(), Math.sin(angle) * radius, particle); }
    }

    private static void point(org.bukkit.World world, Location origin, double x, double y, double z, Particle particle) {
        world.spawnParticle(particle, origin.clone().add(x, y, z), 1, 0, 0, 0, 0);
    }

    private static Particle parseParticle(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            Particle particle = Particle.valueOf(value.trim().toUpperCase(Locale.ROOT));
            return particle.getDataType() == Void.class ? particle : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public String currency() { return currency; }
    public boolean autoEquip() { return autoEquip; }
    public List<Item> items(Type type) { return catalog.getOrDefault(type, Map.of()).values().stream()
            .filter(Item::enabled).sorted(java.util.Comparator.comparing(Item::id)).toList(); }
    public Item item(Type type, String id) {
        if (type == null || id == null) return null;
        return catalog.getOrDefault(type, Map.of()).get(id.toLowerCase(Locale.ROOT));
    }
    public Profile profile(UUID owner) {
        return owner == null ? new Profile(Set.of(), Map.of())
                : profiles.getOrDefault(owner, new Profile(Set.of(), Map.of()));
    }
    public boolean owns(UUID owner, Item item) {
        return item != null && (item.price().signum() == 0 || profile(owner).owns(item.type(), item.id()));
    }
    public boolean visibleTo(Player player, Item item) {
        return item != null && (item.permission().isBlank() || player.hasPermission(item.permission()));
    }
    public boolean equipped(UUID owner, Item item) {
        return item != null && item.id().equals(profile(owner).equippedId(item.type()));
    }
    public Optional<Item> equipped(Player player, Type type) {
        Item item = equippedItem(player.getUniqueId(), type);
        return visibleTo(player, item) ? Optional.ofNullable(item) : Optional.empty();
    }

    public boolean owns(UUID owner, Type type, String id) {
        if (owner == null) return false;
        Item item = item(type, id);
        return item != null && owns(owner, item);
    }

    public String value(UUID owner, Type type) {
        if (owner == null || type == null) return "";
        String id = profile(owner).equippedId(type);
        Item item = id == null ? null : item(type, id);
        return item == null || !item.enabled() ? "" : item.value();
    }
    public String value(Player player, Type type) {
        Item item = equippedItem(player.getUniqueId(), type);
        return item == null || !visibleTo(player, item) ? "" : item.value();
    }

    public CompletableFuture<Void> refresh(UUID owner) {
        long requestedGeneration = generation;
        return legacyImport.thenCompose(ignored -> plugin.database().supply(connection -> {
            Set<String> owned = new HashSet<>();
            Map<Type, String> equipped = new EnumMap<>(Type.class);
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT cosmetic_type,cosmetic_id FROM sourcecore_cosmetics_owned WHERE owner_uuid=?")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        Type type = parseType(rows.getString(1));
                        if (type != null) owned.add(key(type, rows.getString(2)));
                    }
                }
            }
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT cosmetic_type,cosmetic_id FROM sourcecore_cosmetics_equipped WHERE owner_uuid=?")) {
                query.setString(1, owner.toString());
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        Type type = parseType(rows.getString(1));
                        if (type != null) equipped.put(type, rows.getString(2));
                    }
                }
            }
            return new Profile(owned, equipped);
        })).thenAccept(profile -> {
            if (running && requestedGeneration == generation) {
                profiles.put(owner, profile);
                plugin.runSync(() -> {
                    Player online = Bukkit.getPlayer(owner);
                    if (online != null) {
                        applyGlow(online);
                        publishJoinTitleMetadata(online, false);
                    }
                });
            }
        });
    }

    private CompletableFuture<Void> refreshIfOnline(UUID owner) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        plugin.runSync(() -> {
            Player online = Bukkit.getPlayer(owner);
            if (online == null) {
                profiles.remove(owner);
                result.complete(null);
                return;
            }
            refresh(owner).whenComplete((ignored, failure) -> {
                if (failure == null) result.complete(null);
                else result.completeExceptionally(failure);
            });
        });
        return result;
    }

    public CompletableFuture<EconomyOperationResult> buy(Player player, Item item) {
        if (item == null || !item.enabled() || !visibleTo(player, item)) return CompletableFuture.failedFuture(
                new IllegalArgumentException("Cosmetic is unavailable or not permitted."));
        UUID owner = player.getUniqueId();
        return refresh(owner).thenCompose(ignored -> {
            if (owns(owner, item)) return CompletableFuture.completedFuture(EconomyOperationResult.ALREADY_APPLIED);
            return preparePurchase(owner, item).thenCompose(purchase -> purchase == null
                    ? CompletableFuture.completedFuture(EconomyOperationResult.ALREADY_APPLIED)
                    : purchase.manualReview() ? CompletableFuture.completedFuture(null) : settlePurchase(purchase));
        }).thenCompose(result -> refreshIfOnline(owner).thenApply(ignored -> result));
    }

    private CompletableFuture<Purchase> preparePurchase(UUID owner, Item item) {
        return plugin.database().transaction(connection -> {
            try (PreparedStatement owned = connection.prepareStatement(
                    "SELECT 1 FROM sourcecore_cosmetics_owned WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=?")) {
                owned.setString(1, owner.toString());
                owned.setString(2, item.type().name());
                owned.setString(3, item.id());
                try (ResultSet rows = owned.executeQuery()) {
                    if (rows.next()) return null;
                }
            }
            try (PreparedStatement pending = connection.prepareStatement(
                    "SELECT purchase_id,owner_uuid,cosmetic_type,cosmetic_id,currency,amount,auto_equip,state "
                            + "FROM sourcecore_cosmetics_purchases WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=? "
                            + "AND state IN ('PREPARED','MANUAL_REVIEW') ORDER BY created_at DESC LIMIT 1")) {
                pending.setString(1, owner.toString());
                pending.setString(2, item.type().name());
                pending.setString(3, item.id());
                try (ResultSet rows = pending.executeQuery()) {
                    if (rows.next()) {
                        String purchaseId = rows.getString(1);
                        if ("MANUAL_REVIEW".equals(rows.getString(8))) {
                            return new Purchase(purchaseId, owner, item.type(), item.id(), currency, item.price(), false, true);
                        }
                        try {
                            return new Purchase(purchaseId, UUID.fromString(rows.getString(2)),
                                    Type.valueOf(rows.getString(3)), rows.getString(4), rows.getString(5),
                                    new BigDecimal(rows.getString(6)), rows.getInt(7) != 0, false);
                        } catch (RuntimeException corrupt) {
                            try (PreparedStatement quarantine = connection.prepareStatement(
                                    "UPDATE sourcecore_cosmetics_purchases SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                                            + "WHERE purchase_id=? AND state='PREPARED'")) {
                                quarantine.setLong(1, System.currentTimeMillis());
                                quarantine.setString(2, "Corrupt purchase payload; manual review required.");
                                quarantine.setString(3, purchaseId);
                                quarantine.executeUpdate();
                            }
                            return new Purchase(purchaseId, owner, item.type(), item.id(), currency, item.price(), false, true);
                        }
                    }
                }
            }
            String purchaseId = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO sourcecore_cosmetics_purchases(purchase_id,owner_uuid,cosmetic_type,cosmetic_id,"
                            + "currency,amount,auto_equip,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,'PREPARED',?,?)")) {
                insert.setString(1, purchaseId);
                insert.setString(2, owner.toString());
                insert.setString(3, item.type().name());
                insert.setString(4, item.id());
                insert.setString(5, currency);
                insert.setString(6, item.price().toPlainString());
                insert.setInt(7, autoEquip ? 1 : 0);
                insert.setLong(8, now);
                insert.setLong(9, now);
                insert.executeUpdate();
            }
            return new Purchase(purchaseId, owner, item.type(), item.id(), currency, item.price(), autoEquip, false);
        });
    }

    private CompletableFuture<EconomyOperationResult> settlePurchase(Purchase purchase) {
        String operationId = "cosmetic-buy:" + purchase.id();
        return plugin.api().economy().transfer(EconomyAccounts.player(purchase.owner()), EconomyAccounts.treasury(),
                purchase.currency(), purchase.amount(), operationId,
                "Cosmetic purchase " + purchase.type() + "/" + purchase.cosmeticId())
                .thenCompose(result -> plugin.database().transaction(connection -> {
                    String state;
                    String error = null;
                    if (result == EconomyOperationResult.APPLIED || result == EconomyOperationResult.ALREADY_APPLIED) {
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT OR IGNORE INTO sourcecore_cosmetics_owned(owner_uuid,cosmetic_type,cosmetic_id,created_at) VALUES(?,?,?,?)")) {
                            insert.setString(1, purchase.owner().toString());
                            insert.setString(2, purchase.type().name());
                            insert.setString(3, purchase.cosmeticId());
                            insert.setLong(4, System.currentTimeMillis());
                            insert.executeUpdate();
                        }
                        Item current = item(purchase.type(), purchase.cosmeticId());
                        if (purchase.autoEquip() && current != null) equipWithin(connection, purchase.owner(), current);
                        state = "COMPLETED";
                    } else if (result == EconomyOperationResult.INSUFFICIENT_FUNDS) {
                        state = "FAILED";
                        error = "Insufficient funds; no ownership was granted.";
                    } else {
                        state = "MANUAL_REVIEW";
                        error = "Unexpected economy result: " + result;
                    }
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE sourcecore_cosmetics_purchases SET state=?,updated_at=?,last_error=? "
                                    + "WHERE purchase_id=? AND state='PREPARED'")) {
                        update.setString(1, state);
                        update.setLong(2, System.currentTimeMillis());
                        update.setString(3, error);
                        update.setString(4, purchase.id());
                        update.executeUpdate();
                    }
                    return result;
                }));
    }

    private CompletableFuture<Integer> recoverPendingPurchases() {
        return plugin.database().supply(connection -> {
            List<Purchase> pending = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT purchase_id,owner_uuid,cosmetic_type,cosmetic_id,currency,amount,auto_equip "
                            + "FROM sourcecore_cosmetics_purchases WHERE state='PREPARED' ORDER BY created_at ASC LIMIT 100");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String purchaseId = rows.getString(1);
                    try {
                        pending.add(new Purchase(purchaseId, UUID.fromString(rows.getString(2)),
                                Type.valueOf(rows.getString(3)), rows.getString(4), rows.getString(5),
                                new BigDecimal(rows.getString(6)), rows.getInt(7) != 0, false));
                    } catch (RuntimeException corrupt) {
                        try (PreparedStatement quarantine = connection.prepareStatement(
                                "UPDATE sourcecore_cosmetics_purchases SET state='MANUAL_REVIEW',updated_at=?,last_error=? "
                                        + "WHERE purchase_id=? AND state='PREPARED'")) {
                            quarantine.setLong(1, System.currentTimeMillis());
                            quarantine.setString(2, "Corrupt owner, type or amount; manual recovery required.");
                            quarantine.setString(3, purchaseId);
                            quarantine.executeUpdate();
                        }
                        plugin.getLogger().log(Level.SEVERE,
                                "Corrupt cosmetic purchase journal " + purchaseId + " was quarantined for manual review.", corrupt);
                    }
                }
            }
            if (pending.size() == 100) plugin.getLogger().warning(
                    "Cosmetic purchase recovery reached its 100-operation startup batch; remaining operations will be recovered on the next startup or player retry.");
            return pending;
        }).thenCompose(pending -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (Purchase purchase : pending) {
                chain = chain.thenCompose(count -> settlePurchase(purchase).handle((result, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Cosmetic purchase recovery remains pending for " + purchase.id(), failure);
                        return count;
                    }
                    return count + 1;
                }));
            }
            return chain;
        });
    }

    public CompletableFuture<Boolean> equip(Player player, Item item) {
        if (item == null || !item.enabled() || !visibleTo(player, item)) return CompletableFuture.completedFuture(false);
        UUID owner = player.getUniqueId();
        return legacyImport.thenCompose(imported -> plugin.database().transaction(connection -> {
            if (item.price().signum() == 0) {
                try (PreparedStatement ownFree = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sourcecore_cosmetics_owned(owner_uuid,cosmetic_type,cosmetic_id,created_at) VALUES(?,?,?,?)")) {
                    ownFree.setString(1, owner.toString());
                    ownFree.setString(2, item.type().name());
                    ownFree.setString(3, item.id());
                    ownFree.setLong(4, System.currentTimeMillis());
                    ownFree.executeUpdate();
                }
            } else {
                try (PreparedStatement owned = connection.prepareStatement(
                        "SELECT 1 FROM sourcecore_cosmetics_owned WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=?")) {
                    owned.setString(1, owner.toString());
                    owned.setString(2, item.type().name());
                    owned.setString(3, item.id());
                    try (ResultSet rows = owned.executeQuery()) {
                        if (!rows.next()) return false;
                    }
                }
            }
            equipWithin(connection, owner, item);
            return true;
        })).thenCompose(changed -> refresh(owner).thenApply(ignored -> changed));
    }

    public CompletableFuture<Optional<PurchaseStatus>> purchaseStatus(UUID owner, Type type, String id) {
        if (owner == null || type == null || id == null) return CompletableFuture.completedFuture(Optional.empty());
        return plugin.database().supply(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT purchase_id,state,currency,amount,last_error,updated_at FROM sourcecore_cosmetics_purchases "
                            + "WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=? ORDER BY created_at DESC LIMIT 1")) {
                query.setString(1, owner.toString());
                query.setString(2, type.name());
                query.setString(3, id);
                try (ResultSet rows = query.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    BigDecimal amount;
                    try { amount = new BigDecimal(rows.getString(4)); }
                    catch (RuntimeException invalid) { amount = BigDecimal.ZERO; }
                    return Optional.of(new PurchaseStatus(rows.getString(1), rows.getString(2), rows.getString(3),
                            amount, rows.getString(5), rows.getLong(6)));
                }
            }
        });
    }

    public CompletableFuture<Boolean> grant(UUID owner, Item item) {
        if (owner == null || item == null) return CompletableFuture.completedFuture(false);
        return legacyImport.thenCompose(imported -> plugin.database().transaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sourcecore_cosmetics_owned(owner_uuid,cosmetic_type,cosmetic_id,created_at) VALUES(?,?,?,?)")) {
                insert.setString(1, owner.toString());
                insert.setString(2, item.type().name());
                insert.setString(3, item.id());
                insert.setLong(4, System.currentTimeMillis());
                return insert.executeUpdate() > 0;
            }
        })).thenCompose(changed -> refreshIfOnline(owner).thenApply(ignored -> changed));
    }

    public CompletableFuture<Boolean> revoke(UUID owner, Item item) {
        if (owner == null || item == null) return CompletableFuture.completedFuture(false);
        return legacyImport.thenCompose(imported -> plugin.database().transaction(connection -> {
            try (PreparedStatement deleteEquipped = connection.prepareStatement(
                    "DELETE FROM sourcecore_cosmetics_equipped WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=?")) {
                deleteEquipped.setString(1, owner.toString());
                deleteEquipped.setString(2, item.type().name());
                deleteEquipped.setString(3, item.id());
                deleteEquipped.executeUpdate();
            }
            try (PreparedStatement deleteOwned = connection.prepareStatement(
                    "DELETE FROM sourcecore_cosmetics_owned WHERE owner_uuid=? AND cosmetic_type=? AND cosmetic_id=?")) {
                deleteOwned.setString(1, owner.toString());
                deleteOwned.setString(2, item.type().name());
                deleteOwned.setString(3, item.id());
                return deleteOwned.executeUpdate() > 0;
            }
        })).thenCompose(changed -> refreshIfOnline(owner).thenApply(ignored -> changed));
    }

    private static void equipWithin(java.sql.Connection connection, UUID owner, Item item) throws java.sql.SQLException {
        try (PreparedStatement upsert = connection.prepareStatement(
                "INSERT INTO sourcecore_cosmetics_equipped(owner_uuid,cosmetic_type,cosmetic_id,updated_at) VALUES(?,?,?,?) "
                        + "ON CONFLICT(owner_uuid,cosmetic_type) DO UPDATE SET cosmetic_id=excluded.cosmetic_id,updated_at=excluded.updated_at")) {
            upsert.setString(1, owner.toString());
            upsert.setString(2, item.type().name());
            upsert.setString(3, item.id());
            upsert.setLong(4, System.currentTimeMillis());
            upsert.executeUpdate();
        }
    }

    public CompletableFuture<Void> unequip(Player player, Type type) {
        UUID owner = player.getUniqueId();
        return legacyImport.thenCompose(imported -> plugin.database().transaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM sourcecore_cosmetics_equipped WHERE owner_uuid=? AND cosmetic_type=?")) {
                delete.setString(1, owner.toString());
                delete.setString(2, type.name());
                delete.executeUpdate();
            }
            return null;
        })).thenCompose(ignored -> refresh(owner));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        refresh(event.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        refresh(player.getUniqueId()).whenComplete((ignored, failure) -> plugin.runSync(() -> {
            if (!player.isOnline() || !plugin.modules().isActive("cosmetics")) return;
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not load cosmetics for " + player.getName(), failure);
                return;
            }
            publishJoinTitleMetadata(player, true);
            Item title = equippedItem(player.getUniqueId(), Type.JOINTITLE);
            if (!plugin.modules().isActive("chat") && title != null && visibleTo(player, title)) {
                Component main = plugin.localization().parse(title.value(), Placeholder.unparsed("player", player.getName()));
                Component sub = title.subtitle().isBlank() ? Component.empty()
                        : plugin.localization().parse(title.subtitle(), Placeholder.unparsed("player", player.getName()));
                String audience = plugin.configs().get("cosmetics.yml").getString("titles.audience", "self");
                if ("all".equalsIgnoreCase(audience)) {
                    for (Player viewer : Bukkit.getOnlinePlayers()) viewer.sendTitle(
                            Platform.legacy(main), Platform.legacy(sub), 10, 60, 10);
                } else {
                    player.sendTitle(Platform.legacy(main), Platform.legacy(sub), 10, 60, 10);
                }
            }
        }));
        Item join = equippedItem(player.getUniqueId(), Type.JOINMSG);
        if (join != null && visibleTo(player, join)) event.setJoinMessage(Platform.legacy(plugin.localization().parse(join.value(),
                Placeholder.unparsed("player", player.getName()))));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        arrowTrails.entrySet().removeIf(entry -> entry.getValue().owner().equals(player.getUniqueId()));
        Item quit = equippedItem(player.getUniqueId(), Type.QUITMSG);
        if (quit != null && visibleTo(player, quit)) event.setQuitMessage(Platform.legacy(plugin.localization().parse(quit.value(),
                Placeholder.unparsed("player", player.getName()))));
        appliedGlow.remove(player.getUniqueId());
        player.removeMetadata(JOINTITLE_METADATA, plugin);
        player.removeMetadata(JOINTITLE_SUBTITLE_METADATA, plugin);
        player.removeMetadata(JOINTITLE_AUDIENCE_METADATA, plugin);
        profiles.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (!running || !arrowTrailsEnabled || !(event.getEntity() instanceof AbstractArrow arrow)
                || !(arrow.getShooter() instanceof Player shooter)) return;
        if (arrowTrails.size() >= maxTrackedProjectiles) return;
        Item item = equippedItem(shooter.getUniqueId(), Type.ARROWTRAIL);
        if (item == null || !visibleTo(shooter, item)) return;
        if (effectsSuppressed(shooter)) return;
        if (validEffect(item.value())) arrowTrails.put(arrow.getUniqueId(), new ArrowTrail(arrow, shooter.getUniqueId(), item.value()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProjectileHit(ProjectileHitEvent event) {
        ArrowTrail trail = arrowTrails.remove(event.getEntity().getUniqueId());
        if (trail == null || !particlesEnabled) return;
        Location location = event.getEntity().getLocation();
        if (location.getWorld() == null || !location.getWorld().isChunkLoaded(
                location.getBlockX() >> 4, location.getBlockZ() >> 4)) return;
        if (isAnimation(trail.effect())) {
            if (animationsEnabled) spawnAnimated(location.getWorld(), location, trail.effect(), ++animationTick, 8);
        } else {
            Particle particle = parseParticle(trail.effect());
            if (particle != null) location.getWorld().spawnParticle(particle, location, 5, 0.05, 0.05, 0.05, 0);
        }
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        String style = value(event.getPlayer().getUniqueId(), Type.CHATCOLOR);
        if (style.isBlank()) return;
        String rendered = colorizeChat(style, event.getMessage());
        if (!rendered.equals(event.getMessage())) event.setMessage(rendered);
    }

    /** Safe catalog preview; messages remain unparsed player text and effects are described, not executed. */
    public Component preview(Item item) {
        if (item == null) return Component.empty();
        return switch (item.type()) {
            case NAMECOLOR -> previewColor(item.value(), "Jugador");
            case CHATCOLOR -> previewColor(item.value(), "Vista previa del chat");
            case PARTICLE, ARROWTRAIL -> Component.text("Animación: "
                    + (item.value().startsWith("anim:") ? item.value().substring(5) : item.value()));
            case GLOW -> Component.text("Brillo: " + item.value());
            case PREFIX, TAG, JOINMSG, QUITMSG, JOINTITLE -> {
                if (item.value().contains("<")) {
                    yield plugin.localization().parse(item.value(), Placeholder.unparsed("player", "Jugador"));
                }
                yield LegacyComponentSerializer.legacyAmpersand().deserialize(item.value());
            }
        };
    }

    public Component previewSubtitle(Item item) {
        if (item == null || item.subtitle().isBlank()) return Component.empty();
        if (item.subtitle().contains("<")) {
            return plugin.localization().parse(item.subtitle(), Placeholder.unparsed("player", "Jugador"));
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(item.subtitle());
    }

    private static Component previewColor(String style, String sample) {
        if (style.matches("(?i)(?:&[0-9a-fk-or]){1,8}")) {
            return LegacyComponentSerializer.legacyAmpersand().deserialize(style + sample);
        }
        String template = colorTemplate(style, "sample");
        if (template == null) return Component.text(sample);
        return MiniMessage.miniMessage().deserialize(template, Placeholder.unparsed("sample", sample));
    }

    /** MiniMessage component for the equipped name color, including hex gradients and rainbow. */
    public Component styledName(Player player) {
        String style = value(player.getUniqueId(), Type.NAMECOLOR);
        if (style.isBlank()) return player.displayName();
        String displayName = PlainTextComponentSerializer.plainText().serialize(player.displayName());
        if (style.matches("(?i)(?:&[0-9a-fk-or]){1,8}")) {
            return LegacyComponentSerializer.legacyAmpersand().deserialize(style + displayName);
        }
        String template = colorTemplate(style, "player");
        if (template != null) return MiniMessage.miniMessage().deserialize(template,
                Placeholder.unparsed("player", displayName));
        if (style.startsWith("<") && style.endsWith(">")) {
            return MiniMessage.miniMessage().deserialize(style + "<player>",
                    Placeholder.unparsed("player", displayName));
        }
        return player.displayName();
    }

    /** Equipped prefix/tag values are parsed as components before insertion into the chat format. */
    public Component styledValue(Player player, Type type) {
        String raw = value(player.getUniqueId(), type);
        if (raw.isBlank()) return Component.empty();
        if (!raw.contains("<")) return LegacyComponentSerializer.legacyAmpersand().deserialize(raw);
        return plugin.localization().parse(raw, Placeholder.unparsed("player", player.getName()));
    }

    private static String colorizeChat(String style, String message) {
        if (style.matches("(?i)(?:&[0-9a-fk-or]){1,8}")) {
            return ChatColor.translateAlternateColorCodes('&', style) + message;
        }
        String template = colorTemplate(style, "message");
        if (template == null) return message;
        return LegacyComponentSerializer.legacySection().serialize(MiniMessage.miniMessage().deserialize(
                template, Placeholder.unparsed("message", message)));
    }

    private static String colorTemplate(String style, String placeholder) {
        if (style == null || style.isBlank()) return null;
        String raw = style.trim().toLowerCase(Locale.ROOT);
        if (raw.startsWith("&#")) raw = raw.substring(1);
        String token = "<" + placeholder + ">";
        if (raw.equals("rainbow") || raw.equals("arcoiris") || raw.equals("arcoíris")
                || raw.equals("<rainbow>")) return "<rainbow>" + token + "</rainbow>";
        if (raw.startsWith("<gradient:") && raw.endsWith(">")) return raw + token + "</gradient>";
        if (raw.startsWith("<") && raw.endsWith(">") && !raw.startsWith("</")) return raw + token;

        List<String> colors = new ArrayList<>();
        for (String part : raw.split("\\s*>\\s*")) {
            String value = part.trim();
            String hex = value.matches("#?[0-9a-f]{6}") ? (value.startsWith("#") ? value : "#" + value)
                    : NAMED_COLORS.get(value.replace(' ', '_'));
            if (hex == null) return null;
            colors.add(hex);
            if (colors.size() > 8) return null;
        }
        if (colors.isEmpty()) return null;
        if (colors.size() == 1) return "<color:" + colors.get(0) + ">" + token + "</color>";
        return "<gradient:" + String.join(":", colors) + ">" + token + "</gradient>";
    }

    private Item equippedItem(UUID owner, Type type) {
        String id = profile(owner).equippedId(type);
        Item item = id == null ? null : item(type, id);
        return item == null || !item.enabled() ? null : item;
    }

    private void applyGlow(Player player) {
        Item glow = effectsSuppressed(player) ? null : equippedItem(player.getUniqueId(), Type.GLOW);
        if (glow != null && visibleTo(player, glow)) {
            if (!player.isGlowing()) {
                player.setGlowing(true);
                appliedGlow.add(player.getUniqueId());
            }
        } else if (appliedGlow.remove(player.getUniqueId()) && player.isGlowing()) {
            player.setGlowing(false);
        }
    }

    private void publishJoinTitleMetadata(Player player, boolean announceJoin) {
        Item title = equippedItem(player.getUniqueId(), Type.JOINTITLE);
        if (title == null || !visibleTo(player, title)) {
            player.removeMetadata(JOINTITLE_METADATA, plugin);
            player.removeMetadata(JOINTITLE_SUBTITLE_METADATA, plugin);
            player.removeMetadata(JOINTITLE_AUDIENCE_METADATA, plugin);
            return;
        }
        Component main = plugin.localization().parse(title.value(), Placeholder.unparsed("player", player.getName()));
        player.setMetadata(JOINTITLE_METADATA, new FixedMetadataValue(plugin, Platform.legacy(main)));
        if (title.subtitle().isBlank()) player.removeMetadata(JOINTITLE_SUBTITLE_METADATA, plugin);
        else player.setMetadata(JOINTITLE_SUBTITLE_METADATA,
                new FixedMetadataValue(plugin, Platform.legacy(plugin.localization().parse(title.subtitle(),
                        Placeholder.unparsed("player", player.getName())))));
        String audience = plugin.configs().get("cosmetics.yml").getString("titles.audience", "self");
        String resolvedAudience = "all".equalsIgnoreCase(audience) ? "all" : "self";
        player.setMetadata(JOINTITLE_AUDIENCE_METADATA, new FixedMetadataValue(plugin, resolvedAudience));
        if (announceJoin) {
            Bukkit.getPluginManager().callEvent(new CosmeticJoinTitleEvent(player,
                    Platform.legacy(main), title.subtitle().isBlank() ? ""
                            : Platform.legacy(plugin.localization().parse(title.subtitle(),
                                    Placeholder.unparsed("player", player.getName()))),
                    resolvedAudience));
        }
    }

    private static Type parseType(String raw) {
        if (raw == null) return null;
        try { return Type.valueOf(raw.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static String key(Type type, String id) { return type.name() + ":" + id; }
    private static String bounded(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit ? value : value.substring(0, limit);
    }
}
