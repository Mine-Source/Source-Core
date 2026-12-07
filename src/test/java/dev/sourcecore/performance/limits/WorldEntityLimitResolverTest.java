package dev.sourcecore.performance.limits;

import dev.sourcecore.util.EntityCategory;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorldEntityLimitResolverTest {

    @Test
    void exactTypeLimitHasPriorityOverWorldCategoryLimit() {
        var resolved = WorldEntityLimitResolver.resolve(
                Map.of(EntityCategory.HOSTILE, 80), Map.of(EntityType.ZOMBIE, 12),
                Map.of(EntityCategory.HOSTILE, 100), EntityCategory.HOSTILE, EntityType.ZOMBIE);
        assertEquals(new WorldEntityLimitResolver.Resolved(true, 12), resolved);
        assertTrue(WorldEntityLimitResolver.exceeded(resolved, 12));
        assertFalse(WorldEntityLimitResolver.exceeded(resolved, 11));
    }

    @Test
    void explicitZeroTypeOverrideDisablesInheritedWorldCategoryLimitForThatType() {
        var resolved = WorldEntityLimitResolver.resolve(
                Map.of(EntityCategory.HOSTILE, 80), Map.of(EntityType.ZOMBIE, 0),
                Map.of(EntityCategory.HOSTILE, 100), EntityCategory.HOSTILE, EntityType.ZOMBIE);
        assertEquals(new WorldEntityLimitResolver.Resolved(true, 0), resolved);
        assertFalse(WorldEntityLimitResolver.exceeded(resolved, 10_000));
    }

    @Test
    void explicitZeroCategoryOverrideDisablesGlobalWorldDefault() {
        var resolved = WorldEntityLimitResolver.resolve(
                Map.of(EntityCategory.HOSTILE, 0), Map.of(),
                Map.of(EntityCategory.HOSTILE, 100), EntityCategory.HOSTILE, EntityType.ZOMBIE);
        assertEquals(new WorldEntityLimitResolver.Resolved(false, 0), resolved);
        assertFalse(WorldEntityLimitResolver.exceeded(resolved, 10_000));
    }

    @Test
    void undeclaredWorldOverrideInheritsGlobalWorldDefault() {
        var resolved = WorldEntityLimitResolver.resolve(
                Map.of(), Map.of(), Map.of(EntityCategory.HOSTILE, 100),
                EntityCategory.HOSTILE, EntityType.ZOMBIE);
        assertEquals(new WorldEntityLimitResolver.Resolved(false, 100), resolved);
        assertTrue(WorldEntityLimitResolver.exceeded(resolved, 100));
    }

    @Test
    void positiveWorldCategoryOverrideReplacesGlobalDefault() {
        var resolved = WorldEntityLimitResolver.resolve(
                Map.of(EntityCategory.HOSTILE, 40), Map.of(),
                Map.of(EntityCategory.HOSTILE, 100), EntityCategory.HOSTILE, EntityType.ZOMBIE);
        assertEquals(new WorldEntityLimitResolver.Resolved(false, 40), resolved);
        assertTrue(WorldEntityLimitResolver.exceeded(resolved, 40));
        assertFalse(WorldEntityLimitResolver.exceeded(resolved, 39));
    }
}
