package dev.sourcecore.performance.limits;

import org.bukkit.Material;

import java.util.Map;

/** Resolves per-world block limits without confusing an explicit zero with a missing override. */
final class BlockLimitResolver {

    private BlockLimitResolver() {
    }

    static int resolve(Map<Material, Integer> global, Map<Material, Integer> world, Material material) {
        if (world != null && world.containsKey(material)) {
            return world.get(material);
        }
        return global.getOrDefault(material, 0);
    }
}
