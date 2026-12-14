package dev.sourcecore.config;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ProfilesTest {

    @Test
    void exposesUniqueProfilesAndFallsBackToGeneralPurpose() {
        assertFalse(Profiles.ALL.isEmpty());
        Set<String> ids = new HashSet<>();
        for (Profiles.Profile profile : Profiles.ALL) {
            assertTrue(ids.add(profile.id()), "Duplicate profile id: " + profile.id());
            assertNotNull(profile.icon());
            assertNotNull(profile.redstoneMode());
            assertTrue(profile.pearlCooldown() >= 0);
        }
        assertEquals("general-purpose", Profiles.get("unknown-profile").id());
        assertEquals("general-purpose", Profiles.get("general-purpose").id());
    }

    @Test
    void intensityScalingPreservesZeroAndRoundsPositiveLimits() {
        assertEquals(0, Profiles.Intensity.STRICT.scale(0));
        assertEquals(0, Profiles.Intensity.PERMISSIVE.scale(-10));
        assertEquals(1, Profiles.Intensity.STRICT.scale(1));
        assertEquals(7, Profiles.Intensity.STRICT.scale(10));
        assertEquals(10, Profiles.Intensity.BALANCED.scale(10));
        assertEquals(15, Profiles.Intensity.PERMISSIVE.scale(10));
    }

    @Test
    void everyProfileHasPositiveEntityAndBlockLimits() {
        for (Profiles.Profile profile : Profiles.ALL) {
            profile.entityPerChunk().forEach((category, limit) -> {
                assertFalse(category.isBlank(), "Blank entity category in " + profile.id());
                assertTrue(limit > 0, () -> "Invalid entity limit for " + profile.id() + "/" + category);
            });
            profile.blockPerChunk().forEach((material, limit) -> {
                assertFalse(material.isBlank(), "Blank block material in " + profile.id());
                assertTrue(limit > 0, () -> "Invalid block limit for " + profile.id() + "/" + material);
            });
        }
    }

    @Test
    void moduleDefaultsAndExplicitOverridesAreConsistent() {
        Profiles.Profile survival = Profiles.get("survival");
        Profiles.Profile skyblock = Profiles.get("skyblock");
        Profiles.Profile minigames = Profiles.get("minigames");

        assertTrue(Profiles.moduleEnabled(survival, "afk"));
        assertFalse(Profiles.moduleEnabled(survival, "block-limiter"));
        assertTrue(Profiles.moduleEnabled(skyblock, "block-limiter"));
        assertFalse(Profiles.moduleEnabled(minigames, "afk"));
        assertFalse(Profiles.moduleEnabled(minigames, "guide"));
        assertFalse(Profiles.moduleEnabled(minigames, "item-stacking"));
        assertTrue(Profiles.moduleEnabled(minigames, "performance"));
    }
}
