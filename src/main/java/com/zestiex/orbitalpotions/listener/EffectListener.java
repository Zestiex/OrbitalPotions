package com.zestiex.orbitalpotions.listener;

import com.zestiex.orbitalpotions.effect.EffectManager;
import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.pool.PoolManager;
import com.zestiex.orbitalpotions.storage.StorageManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent.Action;
import org.bukkit.event.entity.EntityPotionEffectEvent.Cause;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles player lifecycle events and protects permanent potion effects against unwanted removal.
 */
public final class EffectListener implements Listener {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private static final Set<Cause> PROTECTED_REMOVAL_CAUSES = EnumSet.of(
            Cause.MILK,
            Cause.TOTEM,
            Cause.COMMAND,
            Cause.PLUGIN,
            Cause.FOOD,
            Cause.UNKNOWN
    );

    private final PoolManager poolManager;
    private final StorageManager storageManager;
    private final EffectManager effectManager;
    private final Logger logger;
    private final Consumer<Runnable> mainThreadExecutor;

    public EffectListener(
            @NotNull Plugin plugin,
            @NotNull PoolManager poolManager,
            @NotNull StorageManager storageManager,
            @NotNull EffectManager effectManager
    ) {
        this(poolManager, storageManager, effectManager, plugin.getLogger(), task -> {
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, task);
            }
        });
    }

    public EffectListener(
            @NotNull PoolManager poolManager,
            @NotNull StorageManager storageManager,
            @NotNull EffectManager effectManager,
            @NotNull Logger logger,
            @NotNull Consumer<Runnable> mainThreadExecutor
    ) {
        this.poolManager = Objects.requireNonNull(poolManager, "poolManager must not be null");
        this.storageManager = Objects.requireNonNull(storageManager, "storageManager must not be null");
        this.effectManager = Objects.requireNonNull(effectManager, "effectManager must not be null");
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
        this.mainThreadExecutor = Objects.requireNonNull(mainThreadExecutor, "mainThreadExecutor must not be null");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(@NotNull PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String playerName = player.getName();

        storageManager.loadOrAssignEffectAsync(uuid, playerName, poolManager::pickRandom)
                .whenComplete((result, throwable) -> {
                    if (throwable != null) {
                        logger.log(
                                Level.SEVERE,
                                "Failed to load or assign permanent potion effect for " + playerName + " (" + uuid + ").",
                                throwable
                        );
                        return;
                    }

                    mainThreadExecutor.accept(() -> {
                        if (!player.isOnline()) {
                            storageManager.evictCache(uuid);
                            return;
                        }

                        if (result.whitelisted()) {
                            storageManager.evictCache(uuid);
                            if (result.effectToClear() != null) {
                                effectManager.removeInfiniteEffect(player, result.effectToClear());
                            }
                            return;
                        }

                        PermanentEffect effect = result.effect();
                        if (effect == null) {
                            return;
                        }

                        storageManager.cacheEffect(uuid, effect);
                        effectManager.ensurePermanentEffect(player);

                        if (result.newlyAssigned()) {
                            String displayName = result.poolName() != null ? result.poolName() : effect.effectKey();
                            Component message = MINI_MESSAGE.deserialize(
                                    "<gold>OrbitalPotions</gold> <dark_gray>»</dark_gray> "
                                            + "<gray>You have been granted the permanent effect</gray> "
                                            + "<aqua><name></aqua> <yellow>Level <level></yellow>"
                                            + "<gray>.</gray>",
                                    Placeholder.unparsed("name", displayName),
                                    Placeholder.unparsed("level", String.valueOf(effect.strength()))
                            );
                            player.sendMessage(message);
                        }
                    });
                });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(@NotNull PlayerQuitEvent event) {
        storageManager.evictCache(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(@NotNull PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (storageManager.getCachedEffect(player.getUniqueId()).isPresent()) {
            effectManager.scheduleRestore(player, 1L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityResurrect(@NotNull EntityResurrectEvent event) {
        if (event.getEntity() instanceof Player player
                && storageManager.getCachedEffect(player.getUniqueId()).isPresent()) {
            effectManager.scheduleRestore(player, 1L);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityPotionEffect(@NotNull EntityPotionEffectEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }

        UUID uuid = player.getUniqueId();
        if (effectManager.isInternalModification(uuid)) {
            return;
        }

        PermanentEffect permanent = storageManager.getCachedEffect(uuid).orElse(null);
        if (permanent == null) {
            return;
        }

        // Only protect the player's assigned permanent effect type. All other effects (including
        // temporary Poison cleared by Honey Bottles when the permanent effect isn't Poison) stay vanilla.
        if (!event.getModifiedType().equals(permanent.effectType())) {
            return;
        }

        Action action = event.getAction();
        Cause cause = event.getCause();

        if (action == Action.REMOVED || action == Action.CLEARED) {
            if (cause == Cause.DEATH) {
                return;
            }

            // Never cancel EXPIRATION events to avoid infinite expiration tick loops in NMS.
            if (cause == Cause.EXPIRATION) {
                effectManager.scheduleRestore(player, 1L);
                return;
            }

            if (PROTECTED_REMOVAL_CAUSES.contains(cause)) {
                PotionEffect oldEffect = event.getOldEffect();
                if (effectManager.isPermanentEffectInstance(oldEffect, permanent)) {
                    event.setCancelled(true);
                    if (!effectManager.isExactPermanentMatch(oldEffect, permanent)) {
                        effectManager.scheduleRestore(player, 1L);
                    }
                } else {
                    // A temporary higher-level override was removed (e.g. milk, honey bottle, totem, /effect clear);
                    // let it clear naturally and restore the permanent effect 1 tick later.
                    effectManager.scheduleRestore(player, 1L);
                }
            }
            return;
        }

        if (action == Action.CHANGED) {
            PotionEffect newEffect = event.getNewEffect();
            if (newEffect == null) {
                return;
            }

            if (cause == Cause.EXPIRATION) {
                if (isWeakerOrFinite(newEffect, permanent)) {
                    effectManager.scheduleRestore(player, 1L);
                }
                return;
            }

            // Allow temporary potions of the same type with a strictly higher amplifier.
            if (newEffect.getAmplifier() > permanent.amplifier()) {
                return;
            }

            // Prevent weaker or finite effects from overriding the infinite permanent effect.
            if (event.isOverride() && isWeakerOrFinite(newEffect, permanent)) {
                event.setCancelled(true);
            }
        }
    }

    private static boolean isWeakerOrFinite(PotionEffect candidate, PermanentEffect permanent) {
        return candidate.getAmplifier() < permanent.amplifier()
                || (candidate.getAmplifier() == permanent.amplifier() && !candidate.isInfinite());
    }
}
