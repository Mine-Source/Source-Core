package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import dev.sourcecore.util.Platform;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;

/**
 * Apilamiento de objetos soltados. Fusiona stacks idénticos cercanos (misma metadata, encantamientos
 * y componentes: {@code ItemStack#isSimilar}) sin superar nunca el máximo de stack, buscando solo en el
 * índice espacial por chunk del rastreador. Todo ocurre en el hilo principal y en un único paso por
 * pareja, de modo que no puede duplicar ni perder objetos.
 */
public final class ItemStackingModule extends AbstractModule implements Listener {

    private static final int SPECIAL_PICKUP_DELAY = 32767;
    private static final long MAX_AGE_DIFFERENCE_TICKS = 200L;
    private static final int MAX_PENDING_CHECKS = 8192;
    private static final int CHECKS_PER_TASK = 64;
    private record PendingCheck(UUID id, int dueTick) {
    }

    private final Set<Material> whitelist = new HashSet<>();
    private final Set<Material> blacklist = new HashSet<>();
    private final Set<String> disabledWorlds = new HashSet<>();
    private double radius = 3.0;
    private int maxAmount;
    private int minAgeTicks;
    private int recheckTicks;
    private final LongAdder merged = new LongAdder();
    private final PriorityQueue<PendingCheck> pendingChecks = new PriorityQueue<>((a, b) -> Integer.compare(a.dueTick() - b.dueTick(), 0));
    private boolean queueScheduled;
    private boolean queueFailureLogged;

    public ItemStackingModule(SourceCorePlugin plugin) {
        super(plugin, "item-stacking");
    }

    @Override
    protected void start() {
        plugin.tracker().acquire();
        loadConfig();
        listen(this);
    }

    @Override
    protected void stop() {
        plugin.tracker().release();
        pendingChecks.clear();
        queueScheduled = false;
        queueFailureLogged = false;
        merged.reset();
    }

    @Override
    public void reload() {
        loadConfig();
    }

    public long mergedTotal() {
        return merged.sum();
    }

    private void loadConfig() {
        ConfigurationSection section = plugin.configs().get("limits.yml").getConfigurationSection("item-stacking");
        whitelist.clear();
        blacklist.clear();
        disabledWorlds.clear();
        radius = 3.0;
        maxAmount = 0;
        minAgeTicks = 0;
        recheckTicks = 20;
        if (section == null) {
            return;
        }
        radius = Math.max(0.5, Math.min(16.0, section.getDouble("radius", 3.0)));
        maxAmount = Math.max(0, Math.min(99_999, section.getInt("max-amount", 0)));
        minAgeTicks = Math.max(0, Math.min(72_000, section.getInt("min-age-ticks", 0)));
        recheckTicks = Math.max(0, Math.min(72_000, section.getInt("recheck-delay-ticks", 20)));
        read(section.getStringList("whitelist"), whitelist);
        read(section.getStringList("blacklist"), blacklist);
        disabledWorlds.addAll(section.getStringList("disabled-worlds"));
    }

    private void read(java.util.List<String> names, Set<Material> out) {
        for (String name : names) {
            Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
            if (material != null) {
                out.add(material);
            } else {
                plugin.getLogger().warning("limits.yml item-stacking: material desconocido '" + name + "'");
            }
        }
    }

    private boolean eligible(Item item) {
        if (disabledWorlds.contains(item.getWorld().getName())) {
            return false;
        }
        Material type = item.getItemStack().getType();
        if (type.isAir() || item.getItemStack().getAmount() <= 0 || blacklist.contains(type) || (!whitelist.isEmpty() && !whitelist.contains(type))) {
            return false;
        }
        // Entidades gestionadas por otros plugins (hologramas de objetos, decoración): no se tocan.
        return !Platform.hasCustomName(item) && !item.isCustomNameVisible() && item.hasGravity()
                && item.getPersistentDataContainer().getKeys().isEmpty() && item.getScoreboardTags().isEmpty()
                // Entidades especiales o persistentes pertenecen al plugin que las creó; no se fusionan.
                && !item.isPersistent() && Platform.itemWillAge(item) && !Platform.itemUnlimitedLifetime(item)
                && Platform.itemCanPlayerPickup(item) && Platform.itemCanMobPickup(item) && item.getOwner() == null
                && item.getPickupDelay() != SPECIAL_PICKUP_DELAY;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (!eligible(item)) {
            return;
        }
        // Cola diferida compartida: evita crear dos tareas Bukkit por cada objeto que aparece.
        if (pendingChecks.size() >= MAX_PENDING_CHECKS) {
            return; // Bajo una ráfaga extrema se omite la optimización, nunca se afecta al objeto.
        }
        UUID id = item.getUniqueId();
        long first = Math.max(1, minAgeTicks);
        int now = (int) Platform.currentTick();
        pendingChecks.add(new PendingCheck(id, now + (int) first));
        if (recheckTicks > 0 && pendingChecks.size() < MAX_PENDING_CHECKS) {
            pendingChecks.add(new PendingCheck(id, now + (int) (first + (long) recheckTicks)));
        }
        scheduleQueue();
    }

    private void scheduleQueue() {
        if (queueScheduled || pendingChecks.isEmpty() || !isActive()) {
            return;
        }
        int remaining = pendingChecks.peek().dueTick() - (int) Platform.currentTick();
        queueScheduled = true;
        later(this::processQueue, Math.max(1, remaining));
    }

    private void processQueue() {
        queueScheduled = false;
        int now = (int) Platform.currentTick();
        int processed = 0;
        int checksPerTask = plugin.performanceBudget().scaleWork(CHECKS_PER_TASK, 8);
        try {
            while (!pendingChecks.isEmpty() && now - pendingChecks.peek().dueTick() >= 0
                    && processed < checksPerTask) {
                UUID id = pendingChecks.poll().id();
                try {
                    mergeById(id);
                } catch (RuntimeException ex) {
                    if (!queueFailureLogged) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Falló una comprobación de ItemStacking; se omite ese objeto y la cola continúa.", ex);
                        queueFailureLogged = true;
                    }
                }
                processed++;
            }
        } finally {
            // Un objeto defectuoso no debe dejar el resto de la cola sin programar.
            scheduleQueue();
        }
    }

    private void mergeById(UUID id) {
        if (Bukkit.getEntity(id) instanceof Item item) {
            tryMerge(item);
        }
    }

    private int limitFor(ItemStack stack) {
        int vanilla = stack.getMaxStackSize();
        return maxAmount > 0 ? Math.min(maxAmount, vanilla) : vanilla;
    }

    private boolean compatible(Item a, Item b) {
        // Solo fusiona objetos asentados y no incendiados. Mezclar entidades en movimiento o con
        // estados físicos distintos puede alterar trayectorias, protección o el tiempo de destrucción.
        return a.getWorld().equals(b.getWorld())
                && a.isOnGround() && b.isOnGround()
                && a.getVelocity().lengthSquared() <= 0.01 && b.getVelocity().lengthSquared() <= 0.01
                && a.getFireTicks() <= 0 && b.getFireTicks() <= 0
                && a.isInvulnerable() == b.isInvulnerable()
                && a.isGlowing() == b.isGlowing()
                && a.isSilent() == b.isSilent()
                && a.isPersistent() == b.isPersistent()
                && Platform.itemWillAge(a) == Platform.itemWillAge(b)
                && Platform.itemCanPlayerPickup(a) == Platform.itemCanPlayerPickup(b)
                && Platform.itemCanMobPickup(a) == Platform.itemCanMobPickup(b)
                && Platform.itemHealth(a) == Platform.itemHealth(b)
                && Math.abs((long) a.getTicksLived() - b.getTicksLived()) <= MAX_AGE_DIFFERENCE_TICKS
                && Objects.equals(a.getOwner(), b.getOwner())
                && Objects.equals(a.getThrower(), b.getThrower())
                && a.getPickupDelay() == b.getPickupDelay()
                && Platform.itemUnlimitedLifetime(a) == Platform.itemUnlimitedLifetime(b)
                && a.getItemStack().isSimilar(b.getItemStack());
    }

    private void tryMerge(Item item) {
        if (!item.isValid() || item.isDead() || item.getTicksLived() < minAgeTicks || !eligible(item)) {
            return;
        }
        for (Item other : plugin.tracker().itemsNear(item.getLocation(), radius)) {
            if (other.getUniqueId().equals(item.getUniqueId()) || !other.isValid() || other.isDead()
                    || other.getTicksLived() < minAgeTicks || !eligible(other) || !compatible(item, other)) {
                continue;
            }
            ItemStack a = item.getItemStack();
            ItemStack b = other.getItemStack();
            int max = limitFor(a);
            boolean itemHasSpace = a.getAmount() < max;
            boolean otherHasSpace = b.getAmount() < max;
            if (!itemHasSpace && !otherHasSpace) {
                continue;
            }
            // Prefiere el stack con espacio; si ambos caben, el mayor absorbe al menor.
            Item target = !itemHasSpace ? other
                    : !otherHasSpace ? item
                    : a.getAmount() >= b.getAmount() ? item : other;
            Item source = target == item ? other : item;

            // Respeta a plugins de protección, economía de drops y control de stacks.
            ItemMergeEvent mergeEvent = new ItemMergeEvent(source, target);
            Bukkit.getPluginManager().callEvent(mergeEvent);
            if (mergeEvent.isCancelled() || !source.isValid() || !target.isValid()
                    || !eligible(source) || !eligible(target) || !compatible(source, target)
                    || source.getLocation().distanceSquared(target.getLocation()) > radius * radius) {
                continue;
            }

            // Un listener de ItemMergeEvent puede haber cambiado cualquiera de los dos stacks.
            ItemStack targetStack = target.getItemStack();
            ItemStack sourceStack = source.getItemStack();
            int currentMax = limitFor(targetStack);
            int space = currentMax - targetStack.getAmount();
            if (space <= 0 || sourceStack.getAmount() <= 0) {
                continue;
            }
            int moved = Math.min(space, sourceStack.getAmount());
            targetStack.setAmount(targetStack.getAmount() + moved);
            target.setItemStack(targetStack);
            target.setTicksLived(Math.max(1, Math.min(target.getTicksLived(), source.getTicksLived())));
            if (moved >= sourceStack.getAmount()) {
                source.remove();
            } else {
                sourceStack.setAmount(sourceStack.getAmount() - moved);
                source.setItemStack(sourceStack);
            }
            merged.increment();
            if (source == item) {
                return;
            }
        }
    }
}
