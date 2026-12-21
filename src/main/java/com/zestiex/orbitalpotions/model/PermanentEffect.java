package com.zestiex.orbitalpotions.model;

import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Represents a player's assigned permanent potion effect.
 *
 * @param effectKey  canonical namespaced Minecraft effect key (e.g. {@code minecraft:speed})
 * @param effectType resolved Paper/Bukkit {@link PotionEffectType}
 * @param strength   human-readable level bounded inclusively to {@code 1..256}
 */
public record PermanentEffect(
        @NotNull String effectKey,
        @NotNull PotionEffectType effectType,
        int strength
) {
    public static final int MIN_STRENGTH = 1;
    public static final int MAX_STRENGTH = 256;

    public PermanentEffect {
        Objects.requireNonNull(effectKey, "effectKey must not be null");
        Objects.requireNonNull(effectType, "effectType must not be null");
        if (effectKey.isBlank()) {
            throw new IllegalArgumentException("effectKey must not be blank");
        }
        if (strength < MIN_STRENGTH || strength > MAX_STRENGTH) {
            throw new IllegalArgumentException(
                    "strength must be between " + MIN_STRENGTH + " and " + MAX_STRENGTH + ", got " + strength
            );
        }
    }

    /**
     * Converts the 1-based display strength ({@code 1..256}) into Minecraft's 0-based amplifier ({@code 0..255}).
     */
    public int amplifier() {
        return strength - 1;
    }

    /**
     * Builds the infinite-duration {@link PotionEffect} instance applied to players.
     */
    public @NotNull PotionEffect toPotionEffect() {
        return new PotionEffect(
                effectType,
                PotionEffect.INFINITE_DURATION,
                amplifier(),
                false,
                true,
                true
        );
    }

    /**
     * Creates a {@link PermanentEffect} using the effect type's canonical namespaced key.
     */
    public static @NotNull PermanentEffect of(@NotNull PotionEffectType effectType, int strength) {
        Objects.requireNonNull(effectType, "effectType must not be null");
        return new PermanentEffect(effectType.key().asString(), effectType, strength);
    }
}
