package com.zestiex.orbitalpotions.model;

import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Represents a validated entry loaded from {@code potion-pool.json}.
 *
 * @param name       display name shown to players when randomly assigned
 * @param effectKey  canonical namespaced Minecraft effect key (e.g. {@code minecraft:speed})
 * @param effectType resolved Paper/Bukkit {@link PotionEffectType}
 * @param strength   human-readable level bounded inclusively to {@code 1..256}
 */
public record PoolEntry(
        @NotNull String name,
        @NotNull String effectKey,
        @NotNull PotionEffectType effectType,
        int strength
) {
    public PoolEntry {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(effectKey, "effectKey must not be null");
        Objects.requireNonNull(effectType, "effectType must not be null");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (effectKey.isBlank()) {
            throw new IllegalArgumentException("effectKey must not be blank");
        }
        if (strength < PermanentEffect.MIN_STRENGTH || strength > PermanentEffect.MAX_STRENGTH) {
            throw new IllegalArgumentException(
                    "strength must be between " + PermanentEffect.MIN_STRENGTH + " and "
                            + PermanentEffect.MAX_STRENGTH + ", got " + strength
            );
        }
    }

    /**
     * Converts this pool entry into a {@link PermanentEffect} suitable for persistence and application.
     */
    public @NotNull PermanentEffect toPermanentEffect() {
        return new PermanentEffect(effectKey, effectType, strength);
    }
}
