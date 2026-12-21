package com.zestiex.orbitalpotions.model;

import com.zestiex.orbitalpotions.TestRegistryAccess;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermanentEffectTest {

    private static PotionEffectType mockEffectType(String key) {
        return TestRegistryAccess.effectType(key);
    }

    @Test
    void convertsStrengthToAmplifierAndBuildsInfinitePotionEffect() {
        PotionEffectType speed = mockEffectType("minecraft:speed");

        PermanentEffect levelOne = PermanentEffect.of(speed, 1);
        assertEquals("minecraft:speed", levelOne.effectKey());
        assertEquals(0, levelOne.amplifier());

        PotionEffect potionOne = levelOne.toPotionEffect();
        assertEquals(speed, potionOne.getType());
        assertEquals(PotionEffect.INFINITE_DURATION, potionOne.getDuration());
        assertTrue(potionOne.isInfinite());
        assertEquals(0, potionOne.getAmplifier());
        assertFalse(potionOne.isAmbient());
        assertTrue(potionOne.hasParticles());
        assertTrue(potionOne.hasIcon());

        PermanentEffect levelMax = PermanentEffect.of(speed, 256);
        assertEquals(255, levelMax.amplifier());
        assertEquals(255, levelMax.toPotionEffect().getAmplifier());
    }

    @Test
    void rejectsOutOfRangeStrength() {
        PotionEffectType speed = mockEffectType("minecraft:speed");
        assertThrows(IllegalArgumentException.class, () -> PermanentEffect.of(speed, 0));
        assertThrows(IllegalArgumentException.class, () -> PermanentEffect.of(speed, -1));
        assertThrows(IllegalArgumentException.class, () -> PermanentEffect.of(speed, 257));
    }

    @Test
    void rejectsBlankKeyOrNullArguments() {
        PotionEffectType speed = mockEffectType("minecraft:speed");
        assertThrows(IllegalArgumentException.class, () -> new PermanentEffect("  ", speed, 1));
        assertThrows(NullPointerException.class, () -> new PermanentEffect(null, speed, 1));
        assertThrows(NullPointerException.class, () -> new PermanentEffect("minecraft:speed", null, 1));
    }
}
