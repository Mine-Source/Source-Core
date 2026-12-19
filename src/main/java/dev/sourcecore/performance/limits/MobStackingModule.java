package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.api.event.EntityStackMergeEvent;
import dev.sourcecore.core.AbstractModule;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;

/**
 * Stacking virtual de criaturas: una entidad real representa un grupo y conserva su cantidad en PDC.
 * Solo procesa mobs simples, sanos y sin estado personalizado; las comprobaciones se difieren y limitan
 * por lote para no introducir escaneos globales por tick.
 */
public final class MobStackingModule extends AbstractModule implements Listener {

    private static final int MAX_PENDING = 8192;
    private static final int MAX_STACK_HARD_LIMIT = 256;
    private static final int MAX_NEARBY_CANDIDATES = 128;
    private static final int MAX_SCAN_CHUNKS_PER_TICK = 8;
    private static final int MAX_SCAN_QUEUE_CHUNKS = 8192;

    private record ChunkRef(UUID worldId, int x, int z) {
    }

    private final NamespacedKey countKey;
    private final NamespacedKey reasonKey;
    private final ArrayDeque<UUID> pending = new ArrayDeque<>();
    private final Set<UUID> queued = new HashSet<>();
    private final ArrayDeque<ChunkRef> scanQueue = new ArrayDeque<>();
    private Entity[] scanEntities;
    private int scanEntityIndex;
    private final Set<String> disabledWorlds = new HashSet<>();
    private final Set<EntityType> disabledEntities = new HashSet<>();
    private final Set<CreatureSpawnEvent.SpawnReason> allowedReasons = new HashSet<>();
    private final LongAdder mergedMembers = new LongAdder();
    private final LongAdder mergeOperations = new LongAdder();
    private final LongAdder spawnEvents = new LongAdder();
    private final LongAdder allowedSpawnEvents = new LongAdder();
    private final LongAdder rejectedSpawnReasons = new LongAdder();
    private final LongAdder acceptedSpawnEvents = new LongAdder();
    private final LongAdder rejectedEligibility = new LongAdder();
    private final Map<String, LongAdder> eligibilityRejections = new HashMap<>();

    private double radius = 4.0;
    private int maxStackSize = 64;
    private int batchSize = 64;
    private boolean queueScheduled;
    private boolean scanScheduled;
    private boolean failureLogged;

    public MobStackingModule(SourceCorePlugin plugin) {
        super(plugin, "mob-stacking");
        countKey = new NamespacedKey(plugin, "mob_stack_count");
        reasonKey = new NamespacedKey(plugin, "mob_stack_spawn_reason");
    }

    @Override
    protected void start() {
        loadConfig();
        listen(this);
    }

    @Override
    protected void stop() {
        pending.clear();
        queued.clear();
        scanQueue.clear();
        scanEntities = null;
        scanEntityIndex = 0;
        queueScheduled = false;
        scanScheduled = false;
        failureLogged = false;
        mergedMembers.reset();
        mergeOperations.reset();
    }

    @Override
    public void reload() {
        loadConfig();
        pending.clear();
        queued.clear();
        scanQueue.clear();
        scanEntities = null;
        scanEntityIndex = 0;
        queueScheduled = false;
        scanScheduled = false;
    }

    public long mergedMembers() {
        return mergedMembers.sum();
    }

    public long mergeOperations() {
        return mergeOperations.sum();
    }

    public int pendingChecks() {
        return pending.size();
    }

    public int pendingScanChunks() {
        return scanQueue.size();
    }

    /** Snapshot bounded to counters; safe to expose through the admin diagnostics command. */
    public String diagnostics() {
        StringBuilder details = new StringBuilder();
        eligibilityRejections.forEach((reason, count) -> {
            if (details.length() > 0) {
                details.append(',');
            }
            details.append(reason).append('=').append(count.sum());
        });
        return "spawnEvents=" + spawnEvents.sum()
                + ",allowedReason=" + allowedSpawnEvents.sum()
                + ",reasonRejected=" + rejectedSpawnReasons.sum()
                + ",accepted=" + acceptedSpawnEvents.sum()
                + ",eligibilityRejected=" + rejectedEligibility.sum()
                + ",rejections={" + details + "}";
    }

    private void recordEligibilityRejection(String reason) {
        rejectedEligibility.increment();
        eligibilityRejections.computeIfAbsent(reason, ignored -> new LongAdder()).increment();
    }

    private void loadConfig() {
        ConfigurationSection section = plugin.configs().get("limits.yml").getConfigurationSection("mob-stacking");
        disabledWorlds.clear();
        disabledEntities.clear();
        allowedReasons.clear();

        radius = 4.0;
        maxStackSize = 64;
        batchSize = 64;
        allowedReasons.add(CreatureSpawnEvent.SpawnReason.NATURAL);
        allowedReasons.add(CreatureSpawnEvent.SpawnReason.SPAWNER);

        if (section == null) {
            return;
        }

        double configuredRadius = section.getDouble("merge-radius", 4.0);
        radius = Double.isFinite(configuredRadius) ? Math.max(1.0, Math.min(16.0, configuredRadius)) : 4.0;
        maxStackSize = Math.max(2, Math.min(MAX_STACK_HARD_LIMIT,
                section.getInt("max-stack-size", 64)));
        batchSize = Math.max(1, Math.min(256, section.getInt("batch-size", 64)));

        List<String> configuredReasons = section.getStringList("allowed-spawn-reasons");
        if (section.contains("allowed-spawn-reasons")) {
            // An explicitly empty list means no automatic spawn reasons are allowed.
            allowedReasons.clear();
        }
        for (String reason : configuredReasons) {
            try {
                allowedReasons.add(CreatureSpawnEvent.SpawnReason.valueOf(reason.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("limits.yml mob-stacking: razón de aparición desconocida '" + reason + "'");
            }
        }
        disabledWorlds.addAll(section.getStringList("disabled-worlds"));
        for (String name : section.getStringList("disabled-entities")) {
            try {
                disabledEntities.add(EntityType.valueOf(name.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("limits.yml mob-stacking: tipo de entidad desconocido '" + name + "'");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        spawnEvents.increment();
        if (!allowedReasons.contains(event.getSpawnReason())) {
            rejectedSpawnReasons.increment();
            return;
        }
        allowedSpawnEvents.increment();
        LivingEntity entity = event.getEntity();
        String rejection = eligibilityFailure(entity);
        if (rejection != null) {
            recordEligibilityRejection(rejection);
            return;
        }
        entity.getPersistentDataContainer().set(reasonKey, PersistentDataType.STRING, event.getSpawnReason().name());
        acceptedSpawnEvents.increment();
        enqueue(entity.getUniqueId());
    }

    /**
     * Encola las criaturas de chunks que ya están cargados. No fuerza cargas y procesa un chunk por tick.
     * Útil para aplicar el módulo a mobs que existían antes de activarlo.
     *
     * @return cantidad de chunks cargados puestos en cola
     */
    public int scanLoadedChunks() {
        if (!isActive()) {
            return 0;
        }
        scanQueue.clear();
        scanEntities = null;
        scanEntityIndex = 0;
        boolean scanLimitReached = false;
        for (World world : Bukkit.getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                if (scanQueue.size() >= MAX_SCAN_QUEUE_CHUNKS) {
                    scanLimitReached = true;
                    break;
                }
                scanQueue.addLast(new ChunkRef(world.getUID(), chunk.getX(), chunk.getZ()));
            }
            if (scanLimitReached) {
                break;
            }
        }
        if (scanLimitReached) {
            plugin.getLogger().warning("MobStacking: el escaneo manual alcanzó el límite seguro de "
                    + MAX_SCAN_QUEUE_CHUNKS + " chunks cargados; el escaneo actual procesará únicamente los primeros "
                    + MAX_SCAN_QUEUE_CHUNKS + " chunks.");
        }
        if (!scanQueue.isEmpty() && !scanScheduled) {
            scanScheduled = true;
            later(this::processScanBatch, 1L);
        }
        return scanQueue.size();
    }

    private void processScanBatch() {
        scanScheduled = false;
        if (!isActive()) {
            scanEntities = null;
            scanEntityIndex = 0;
            return;
        }

        int processed = 0;
        int chunksVisited = 0;
        try {
            while (processed < batchSize && chunksVisited < MAX_SCAN_CHUNKS_PER_TICK) {
                if (scanEntities == null || scanEntityIndex >= scanEntities.length) {
                    ChunkRef ref = scanQueue.pollFirst();
                    if (ref == null) {
                        scanEntities = null;
                        scanEntityIndex = 0;
                        break;
                    }
                    chunksVisited++;
                    World world = Bukkit.getWorld(ref.worldId());
                    if (world == null || !world.isChunkLoaded(ref.x(), ref.z())) {
                        scanEntities = null;
                        scanEntityIndex = 0;
                        continue;
                    }
                    Chunk chunk = world.getChunkAt(ref.x(), ref.z());
                    if (!chunk.isEntitiesLoaded()) {
                        scanEntities = null;
                        scanEntityIndex = 0;
                        continue;
                    }
                    scanEntities = chunk.getEntities();
                    scanEntityIndex = 0;
                    if (scanEntities.length == 0) {
                        scanEntities = null;
                        continue;
                    }
                }

                Entity entity = scanEntities[scanEntityIndex++];
                processed++;
                if (entity instanceof LivingEntity living && entity.isValid() && living instanceof Mob
                        && worldEnabled(living) && eligible(living)) {
                    // Un escaneo explícito del administrador autoriza agrupar mobs cargados,
                    // independientemente de su motivo original de aparición.
                    living.getPersistentDataContainer().set(reasonKey, PersistentDataType.STRING, "MANUAL");
                    enqueue(living.getUniqueId());
                }
            }
        } catch (RuntimeException ex) {
            logFailure("Falló el escaneo incremental de MobStacking; continuará en el siguiente tick.", ex);
            scanEntities = null;
            scanEntityIndex = 0;
        }

        boolean moreEntities = scanEntities != null && scanEntityIndex < scanEntities.length;
        if ((moreEntities || !scanQueue.isEmpty()) && isActive()) {
            scanScheduled = true;
            later(this::processScanBatch, 1L);
        }
    }

    private boolean worldEnabled(Entity entity) {
        return entity.getWorld() != null && !disabledWorlds.contains(entity.getWorld().getName());
    }

    private void enqueue(UUID id) {
        if (!isActive() || queued.contains(id) || pending.size() >= MAX_PENDING) {
            return;
        }
        queued.add(id);
        pending.addLast(id);
        scheduleQueue();
    }

    private void scheduleQueue() {
        if (queueScheduled || pending.isEmpty() || !isActive()) {
            return;
        }
        queueScheduled = true;
        later(this::processQueue, 1L);
    }

    private void processQueue() {
        queueScheduled = false;
        int processed = 0;
        try {
            while (!pending.isEmpty() && processed < batchSize && isActive()) {
                UUID id = pending.pollFirst();
                queued.remove(id);
                processed++;
                try {
                    Entity entity = Bukkit.getEntity(id);
                    if (entity instanceof LivingEntity living && entity.isValid()) {
                        String rejection = eligibilityFailure(living);
                        if (rejection == null) {
                            tryMerge(living);
                        } else {
                            recordEligibilityRejection("queue-" + rejection);
                        }
                    }
                } catch (RuntimeException ex) {
                    logFailure("Falló una comprobación de MobStacking; la cola continuará.", ex);
                }
            }
        } finally {
            scheduleQueue();
        }
    }

    private boolean eligible(LivingEntity entity) {
        return eligibilityFailure(entity) == null;
    }

    /** Returns a stable rejection code so failed integration probes explain why an entity was skipped. */
    private String eligibilityFailure(LivingEntity entity) {
        if (entity.isDead()) return "dead";
        if (!worldEnabled(entity)) return "world-disabled";
        if (disabledEntities.contains(entity.getType())) return "entity-disabled";
        if (!(entity instanceof Mob mob)) return "not-mob";
        if (entity instanceof Boss) return "boss";
        if (entity.isPersistent()) return "persistent";
        if (entity.isInvulnerable()) return "invulnerable";
        if (mob.isLeashed()) return "leashed";
        if (mob.getTarget() != null) return "has-target";
        if (entity.getVehicle() != null) return "has-vehicle";
        if (!entity.getPassengers().isEmpty()) return "has-passengers";
        if (!entity.getScoreboardTags().isEmpty()) return "scoreboard-tags";
        if (!entity.getActivePotionEffects().isEmpty()) return "potion-effects";
        if (entity instanceof Tameable tameable && tameable.isTamed()) return "tamed";
        if (entity instanceof Ageable ageable && !ageable.isAdult()) return "baby";

        PersistentDataContainer data = entity.getPersistentDataContainer();
        for (NamespacedKey key : data.getKeys()) {
            if (!key.equals(countKey) && !key.equals(reasonKey)) {
                return "foreign-pdc";
            }
        }

        int count = stackCount(entity);
        String name = entity.getCustomName();
        if (count > 1) {
            if (!formatName(entity.getType(), count).equals(name) || !entity.isCustomNameVisible()) {
                return "custom-name";
            }
        } else if (name != null || entity.isCustomNameVisible()) {
            return "custom-name";
        }

        EntityEquipment equipment = entity.getEquipment();
        if (equipment != null) {
            ItemStack[] worn = {
                    equipment.getItemInMainHand(), equipment.getItemInOffHand(),
                    equipment.getHelmet(), equipment.getChestplate(),
                    equipment.getLeggings(), equipment.getBoots()
            };
            for (ItemStack item : worn) {
                if (item != null && !item.getType().isAir()) {
                    return "equipment";
                }
            }
        }

        var maxHealth = entity.getAttribute(Attribute.MAX_HEALTH);
        return maxHealth != null && entity.getHealth() < maxHealth.getValue() - 0.01
                ? "not-full-health" : null;
    }

    private void tryMerge(LivingEntity source) {
        int sourceCount = stackCount(source);
        if (sourceCount >= maxStackSize) {
            return;
        }

        Collection<Entity> nearby = source.getNearbyEntities(radius, radius, radius);
        LivingEntity bestTarget = null;
        int bestCount = 0;
        double bestDistance = Double.MAX_VALUE;

        int examined = 0;
        for (Entity candidate : nearby) {
            if (examined++ >= MAX_NEARBY_CANDIDATES) {
                break;
            }
            if (!(candidate instanceof LivingEntity target) || target.getUniqueId().equals(source.getUniqueId())
                    || !eligible(target) || !source.getWorld().equals(target.getWorld())
                    || source.getType() != target.getType()
                    || !sameSpawnReason(source, target)) {
                continue;
            }
            int targetCount = stackCount(target);
            if (targetCount >= maxStackSize) {
                continue;
            }
            double distance = source.getLocation().distanceSquared(target.getLocation());
            if (distance > radius * radius) {
                continue;
            }
            if (targetCount > bestCount || (targetCount == bestCount && distance < bestDistance)) {
                bestTarget = target;
                bestCount = targetCount;
                bestDistance = distance;
            }
        }

        if (bestTarget == null) {
            return;
        }

        int transfer = Math.min(sourceCount, maxStackSize - bestCount);
        if (transfer <= 0) {
            return;
        }

        EntityStackMergeEvent event = new EntityStackMergeEvent(source, bestTarget, transfer);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled() || !eligible(source) || !eligible(bestTarget)) {
            return;
        }

        // Recalcular después del evento público: un listener pudo cambiar o eliminar cualquiera de las entidades.
        sourceCount = stackCount(source);
        int targetCount = stackCount(bestTarget);
        if (sourceCount <= 0 || targetCount >= maxStackSize || !sameSpawnReason(source, bestTarget)) {
            return;
        }
        transfer = Math.min(sourceCount, maxStackSize - targetCount);
        updateStack(bestTarget, targetCount + transfer);
        int remainder = sourceCount - transfer;
        if (remainder <= 0) {
            queued.remove(source.getUniqueId());
            source.remove();
        } else {
            updateStack(source, remainder);
        }
        mergedMembers.add(transfer);
        mergeOperations.increment();
    }

    private boolean sameSpawnReason(LivingEntity first, LivingEntity second) {
        String a = first.getPersistentDataContainer().get(reasonKey, PersistentDataType.STRING);
        String b = second.getPersistentDataContainer().get(reasonKey, PersistentDataType.STRING);
        return a != null && a.equals(b);
    }

    private int stackCount(LivingEntity entity) {
        Integer count = entity.getPersistentDataContainer().get(countKey, PersistentDataType.INTEGER);
        return count == null ? 1 : Math.max(1, Math.min(MAX_STACK_HARD_LIMIT, count));
    }

    private void updateStack(LivingEntity entity, int count) {
        PersistentDataContainer data = entity.getPersistentDataContainer();
        if (count <= 1) {
            data.remove(countKey);
            entity.setCustomName(null);
            entity.setCustomNameVisible(false);
            return;
        }
        data.set(countKey, PersistentDataType.INTEGER, Math.min(maxStackSize, count));
        entity.setCustomName(formatName(entity.getType(), count));
        entity.setCustomNameVisible(true);
    }

    private String formatName(EntityType type, int count) {
        String name = type.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return "§f" + name + " §7×" + count;
    }

    private void logFailure(String message, RuntimeException ex) {
        if (!failureLogged) {
            failureLogged = true;
            plugin.getLogger().log(Level.WARNING, message, ex);
        }
    }
}
