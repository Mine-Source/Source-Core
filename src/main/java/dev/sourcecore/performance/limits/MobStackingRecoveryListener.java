package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * Conserva las recompensas de los stacks que ya existen aunque el módulo de fusión se desactive.
 * Se registra durante toda la vida del plugin; los datos del stack permanecen en el PDC del mob.
 *
 * La recompensa adicional se genera un tick después del evento para observar la lista final de
 * drops tras los listeners de otros plugins. Este listener no modifica el evento en MONITOR.
 */
public final class MobStackingRecoveryListener implements Listener {

    private static final int MAX_EXPERIENCE_PER_DEATH = 1_000_000;
    private static final int MAX_EXPERIENCE_PER_ORB = 32_767;

    private final SourceCorePlugin plugin;
    private final NamespacedKey countKey;

    public MobStackingRecoveryListener(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.countKey = new NamespacedKey(plugin, "mob_stack_count");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        Integer stored = entity.getPersistentDataContainer().get(countKey, PersistentDataType.INTEGER);
        if (stored == null || stored <= 1) {
            return;
        }

        int count = Math.max(1, Math.min(256, stored));
        var config = plugin.configs().get("limits.yml");
        boolean multiplyDrops = config.getBoolean("mob-stacking.multiply-drops", true);
        boolean multiplyExperience = config.getBoolean("mob-stacking.multiply-experience", true);
        if (!multiplyDrops && !multiplyExperience) {
            return;
        }

        World world = entity.getWorld();
        Location location = entity.getLocation().clone();
        List<ItemStack> finalDrops = event.getDrops();
        if (world == null) {
            return;
        }

        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                if (!world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                    return;
                }
                if (multiplyDrops) {
                    addExtraDrops(world, location, finalDrops, count);
                }
                if (multiplyExperience) {
                    addExtraExperience(world, location, event.getDroppedExp(), count);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.SEVERE,
                        "No se pudieron completar las recompensas de un stack de MobStacking.", ex);
            }
        });
    }

    private void addExtraDrops(World world, Location location, List<ItemStack> drops, int count) {
        if (drops == null || drops.isEmpty() || count <= 1) {
            return;
        }
        // Lee la lista después de que todos los listeners hayan terminado de modificarla.
        List<ItemStack> finalSnapshot = new ArrayList<>(drops);
        for (ItemStack item : finalSnapshot) {
            if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                continue;
            }
            long remaining = (long) item.getAmount() * (count - 1L);
            int max = Math.max(1, item.getMaxStackSize());
            while (remaining > 0) {
                ItemStack copy = item.clone();
                int amount = (int) Math.min(max, remaining);
                copy.setAmount(amount);
                world.dropItemNaturally(location, copy);
                remaining -= amount;
            }
        }
    }

    private void addExtraExperience(World world, Location location, int baseExperience, int count) {
        if (baseExperience <= 0 || count <= 1) {
            return;
        }
        long total = Math.min(MAX_EXPERIENCE_PER_DEATH, (long) baseExperience * count);
        int remaining = (int) Math.max(0, total - baseExperience);
        while (remaining > 0) {
            int amount = Math.min(MAX_EXPERIENCE_PER_ORB, remaining);
            world.spawn(location, ExperienceOrb.class, orb -> orb.setExperience(amount));
            remaining -= amount;
        }
    }
}
