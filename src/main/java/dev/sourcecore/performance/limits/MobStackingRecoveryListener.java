package dev.sourcecore.performance.limits;

import dev.sourcecore.SourceCorePlugin;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/**
 * Conserva las recompensas de los stacks que ya existen aunque el módulo de fusión se desactive.
 * Se registra durante toda la vida del plugin; los datos del stack permanecen en el PDC del mob.
 */
public final class MobStackingRecoveryListener implements Listener {

    private static final int MAX_EXPERIENCE_PER_DEATH = 1_000_000;
    private final SourceCorePlugin plugin;
    private final NamespacedKey countKey;

    public MobStackingRecoveryListener(SourceCorePlugin plugin) {
        this.plugin = plugin;
        this.countKey = new NamespacedKey(plugin, "mob_stack_count");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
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

        if (multiplyDrops) {
            multiplyDrops(event.getDrops(), count);
        }
        if (multiplyExperience) {
            long total = (long) event.getDroppedExp() * count;
            event.setDroppedExp((int) Math.min(MAX_EXPERIENCE_PER_DEATH, total));
        }
    }

    private void multiplyDrops(List<ItemStack> drops, int count) {
        if (drops.isEmpty() || count <= 1) {
            return;
        }
        List<ItemStack> original = new ArrayList<>(drops);
        drops.clear();
        for (ItemStack item : original) {
            if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                continue;
            }
            long remaining = (long) item.getAmount() * count;
            int max = Math.max(1, item.getMaxStackSize());
            while (remaining > 0) {
                ItemStack copy = item.clone();
                int amount = (int) Math.min(max, remaining);
                copy.setAmount(amount);
                drops.add(copy);
                remaining -= amount;
            }
        }
    }
}
