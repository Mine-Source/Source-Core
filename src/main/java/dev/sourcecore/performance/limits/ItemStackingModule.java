package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.core.AbstractModule;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

/**
 * Apilamiento de objetos soltados. Fusiona stacks idénticos cercanos (misma metadata, encantamientos
 * y componentes: {@code ItemStack#isSimilar}) sin superar nunca el máximo de stack, buscando solo en el
 * índice espacial por chunk del rastreador. Todo ocurre en el hilo principal y en un único paso por
 * pareja, de modo que no puede duplicar ni perder objetos.
 */
public final class ItemStackingModule extends AbstractModule implements Listener {

    private static final int SPECIAL_PICKUP_DELAY = 32767;

    private final Set<Material> whitelist = new HashSet<>();
    private final Set<Material> blacklist = new HashSet<>();
    private final Set<String> disabledWorlds = new HashSet<>();
    private double radius = 3.0;
    private int maxAmount;
    private int minAgeTicks;
    private int recheckTicks;
    private final LongAdder merged = new LongAdder();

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
        if (section == null) {
            return;
        }
        radius = Math.max(0.5, Math.min(16.0, section.getDouble("radius", 3.0)));
        maxAmount = Math.max(0, section.getInt("max-amount", 0));
        minAgeTicks = Math.max(0, section.getInt("min-age-ticks", 0));
        recheckTicks = Math.max(0, section.getInt("recheck-delay-ticks", 20));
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
        if (blacklist.contains(type) || (!whitelist.isEmpty() && !whitelist.contains(type))) {
            return false;
        }
        // Entidades gestionadas por otros plugins (hologramas de objetos, decoración): no se tocan.
        return item.customName() == null && !item.isCustomNameVisible() && item.hasGravity()
                && item.getPersistentDataContainer().getKeys().isEmpty()
                && item.getPickupDelay() != SPECIAL_PICKUP_DELAY;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (!eligible(item)) {
            return;
        }
        // Solo se guarda el UUID: la entidad se vuelve a buscar al ejecutar (puede haber desaparecido o descargado).
        UUID id = item.getUniqueId();
        long first = Math.max(1, minAgeTicks);
        later(() -> mergeById(id), first);
        if (recheckTicks > 0) {
            later(() -> mergeById(id), first + recheckTicks);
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
        return a.getWorld().equals(b.getWorld())
                && Objects.equals(a.getOwner(), b.getOwner())
                && Objects.equals(a.getThrower(), b.getThrower())
                && a.isUnlimitedLifetime() == b.isUnlimitedLifetime()
                && a.getItemStack().isSimilar(b.getItemStack());
    }

    private void tryMerge(Item item) {
        if (!item.isValid() || item.isDead() || !eligible(item)) {
            return;
        }
        for (Item other : plugin.tracker().itemsNear(item.getLocation(), radius)) {
            if (other.getUniqueId().equals(item.getUniqueId()) || !other.isValid() || other.isDead()
                    || !eligible(other) || !compatible(item, other)) {
                continue;
            }
            ItemStack a = item.getItemStack();
            ItemStack b = other.getItemStack();
            int max = limitFor(a);
            if (a.getAmount() >= max && b.getAmount() >= max) {
                continue;
            }
            // El stack más grande absorbe al más pequeño; el pequeño conserva el sobrante si no cabe.
            Item target = a.getAmount() >= b.getAmount() ? item : other;
            Item source = target == item ? other : item;
            ItemStack targetStack = target.getItemStack();
            ItemStack sourceStack = source.getItemStack();
            int space = max - targetStack.getAmount();
            if (space <= 0) {
                continue;
            }
            int moved = Math.min(space, sourceStack.getAmount());
            targetStack.setAmount(targetStack.getAmount() + moved);
            target.setItemStack(targetStack);
            target.setTicksLived(Math.max(1, Math.max(target.getTicksLived(), source.getTicksLived())));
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
