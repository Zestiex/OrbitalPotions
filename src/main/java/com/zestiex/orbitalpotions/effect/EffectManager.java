package com.zestiex.orbitalpotions.effect;

import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.storage.StorageManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Applies, updates, removes, verifies, and restores permanent potion effects on online players.
 */
public final class EffectManager {
    private final StorageManager storageManager;
    private final BiConsumer<Runnable, Long> taskScheduler;
    private final Set<UUID> internalModifications = ConcurrentHashMap.newKeySet();

    public EffectManager(@NotNull Plugin plugin, @NotNull StorageManager storageManager) {
        this(storageManager, (task, delayTicks) -> {
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            }
        });
    }

    public EffectManager(
            @NotNull StorageManager storageManager,
            @NotNull BiConsumer<Runnable, Long> taskScheduler
    ) {
        this.storageManager = Objects.requireNonNull(storageManager, "storageManager must not be null");
        this.taskScheduler = Objects.requireNonNull(taskScheduler, "taskScheduler must not be null");
    }

    /**
     * Returns {@code true} while this manager is actively mutating the player's potion effects,
     * allowing {@code EntityPotionEffectEvent} handlers to ignore plugin-initiated updates.
     */
    public boolean isInternalModification(@NotNull UUID playerUuid) {
        return internalModifications.contains(playerUuid);
    }

    /**
     * Checks whether {@code active} matches the permanent effect's type, infinite duration, and amplifier.
     */
    public boolean isPermanentEffectInstance(
            @Nullable PotionEffect active,
            @NotNull PermanentEffect permanent
    ) {
        return active != null
                && active.getType().equals(permanent.effectType())
                && active.isInfinite()
                && active.getAmplifier() == permanent.amplifier();
    }

    /**
     * Checks whether {@code active} matches both gameplay parameters and required visual flags
     * ({@code ambient = false}, {@code particles = true}, {@code icon = true}).
     */
    public boolean isExactPermanentMatch(
            @Nullable PotionEffect active,
            @NotNull PermanentEffect permanent
    ) {
        return isPermanentEffectInstance(active, permanent)
                && !active.isAmbient()
                && active.hasParticles()
                && active.hasIcon();
    }

    /**
     * Ensures the player currently has their cached permanent effect unless they are dead, offline,
     * or currently benefiting from a temporary higher-amplifier potion of the same type.
     */
    public void ensurePermanentEffect(@NotNull Player player) {
        if (!player.isOnline() || player.isDead()) {
            return;
        }

        UUID uuid = player.getUniqueId();
        Optional<PermanentEffect> cachedOpt = storageManager.getCachedEffect(uuid);
        if (cachedOpt.isEmpty()) {
            return;
        }

        PermanentEffect permanent = cachedOpt.get();
        PotionEffect active = player.getPotionEffect(permanent.effectType());

        // Preserve temporary higher-level potions until they expire or are cleared.
        if (active != null && !active.isInfinite() && active.getAmplifier() > permanent.amplifier()) {
            return;
        }

        if (isExactPermanentMatch(active, permanent)) {
            return;
        }

        runAsInternal(uuid, () -> {
            if (active != null) {
                player.removePotionEffect(permanent.effectType());
            }
            player.addPotionEffect(permanent.toPotionEffect());
        });
    }

    /**
     * Applies a newly assigned or updated permanent effect immediately, replacing any previous permanent effect.
     */
    public void applyAssignedEffect(
            @NotNull Player player,
            @Nullable PermanentEffect previousEffect,
            @NotNull PermanentEffect newEffect
    ) {
        if (!player.isOnline()) {
            return;
        }

        UUID uuid = player.getUniqueId();
        runAsInternal(uuid, () -> {
            if (previousEffect != null) {
                player.removePotionEffect(previousEffect.effectType());
            }
            player.removePotionEffect(newEffect.effectType());
            player.addPotionEffect(newEffect.toPotionEffect());
        });
    }

    /**
     * Removes the given permanent effect type from an online player without triggering self-cancellation.
     */
    public void removePermanentEffect(@NotNull Player player, @NotNull PotionEffectType effectType) {
        if (!player.isOnline()) {
            return;
        }

        runAsInternal(player.getUniqueId(), () -> player.removePotionEffect(effectType));
    }

    /**
     * Removes the given effect type only if the player currently has an infinite instance of it,
     * preserving normal finite temporary potions during offline {@code permremove} cleanup.
     */
    public void removeInfiniteEffect(@NotNull Player player, @NotNull PotionEffectType effectType) {
        if (!player.isOnline()) {
            return;
        }

        PotionEffect active = player.getPotionEffect(effectType);
        if (active != null && active.isInfinite()) {
            removePermanentEffect(player, effectType);
        }
    }

    /**
     * Schedules {@link #ensurePermanentEffect(Player)} after {@code delayTicks} on the server main thread.
     */
    public void scheduleRestore(@NotNull Player player, long delayTicks) {
        taskScheduler.accept(() -> ensurePermanentEffect(player), delayTicks);
    }

    /**
     * Clears transient internal tracking state during plugin shutdown.
     */
    public void clearState() {
        internalModifications.clear();
    }

    private void runAsInternal(UUID uuid, Runnable action) {
        internalModifications.add(uuid);
        try {
            action.run();
        } finally {
            internalModifications.remove(uuid);
        }
    }
}
