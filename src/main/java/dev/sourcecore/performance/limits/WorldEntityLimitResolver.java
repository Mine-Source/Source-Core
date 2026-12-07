package dev.sourcecore.performance.limits;

import dev.sourcecore.util.EntityCategory;
import org.bukkit.entity.EntityType;

import java.util.Map;

/** Resuelve la precedencia de límites por mundo preservando los overrides explícitos a cero. */
final class WorldEntityLimitResolver {

    record Resolved(boolean exactType, int maximum) {
    }

    private WorldEntityLimitResolver() {
    }

    static Resolved resolve(Map<EntityCategory, Integer> categoryOverrides,
                            Map<EntityType, Integer> typeOverrides,
                            Map<EntityCategory, Integer> defaults,
                            EntityCategory category, EntityType type) {
        if (typeOverrides != null && typeOverrides.containsKey(type)) {
            return new Resolved(true, typeOverrides.get(type));
        }
        if (categoryOverrides != null && categoryOverrides.containsKey(category)) {
            return new Resolved(false, categoryOverrides.get(category));
        }
        if (defaults != null && defaults.containsKey(category)) {
            return new Resolved(false, defaults.get(category));
        }
        return null;
    }

    static boolean exceeded(Resolved limit, int current) {
        return limit != null && limit.maximum() > 0 && current >= limit.maximum();
    }
}
