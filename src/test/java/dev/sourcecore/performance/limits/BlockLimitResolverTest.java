package dev.sourcecore.performance.limits;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlockLimitResolverTest {

    @Test
    void explicitWorldZeroDisablesInheritedGlobalPerChunkLimit() {
        assertEquals(0, BlockLimitResolver.resolve(
                Map.of(Material.HOPPER, 100), Map.of(Material.HOPPER, 0), Material.HOPPER));
    }

    @Test
    void missingWorldOverrideInheritsGlobalLimit() {
        assertEquals(100, BlockLimitResolver.resolve(
                Map.of(Material.HOPPER, 100), Map.of(), Material.HOPPER));
    }

    @Test
    void positiveWorldOverrideReplacesGlobalLimit() {
        assertEquals(40, BlockLimitResolver.resolve(
                Map.of(Material.HOPPER, 100), Map.of(Material.HOPPER, 40), Material.HOPPER));
    }

    @Test
    void missingGlobalAndWorldLimitsRemainUnlimited() {
        assertEquals(0, BlockLimitResolver.resolve(Map.of(), Map.of(), Material.HOPPER));
    }
}
