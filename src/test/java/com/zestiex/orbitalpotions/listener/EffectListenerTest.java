package com.zestiex.orbitalpotions.listener;

import com.zestiex.orbitalpotions.TestRegistryAccess;
import com.zestiex.orbitalpotions.effect.EffectManager;
import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.pool.PoolManager;
import com.zestiex.orbitalpotions.storage.StorageManager;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent.Action;
import org.bukkit.event.entity.EntityPotionEffectEvent.Cause;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EffectListenerTest {

    @TempDir
    Path tempDir;

    private PotionEffectType speed;
    private PotionEffectType poison;
    private StorageManager storageManager;
    private EffectManager effectManager;
    private EffectListener listener;
    private List<ScheduledTask> scheduledTasks;
    private Player player;
    private UUID playerUuid;

    private record ScheduledTask(Runnable runnable, long delayTicks) {
    }

    private static PotionEffectType mockEffect(String key) {
        return TestRegistryAccess.effectType(key);
    }

    @BeforeEach
    void setUp() throws SQLException {
        speed = mockEffect("minecraft:speed");
        poison = mockEffect("minecraft:poison");
        Map<String, PotionEffectType> registry = Map.of(
                "minecraft:speed", speed,
                "minecraft:poison", poison
        );
        Logger logger = Logger.getLogger("EffectListenerTest-" + System.nanoTime());
        logger.setUseParentHandlers(false);

        storageManager = new StorageManager(tempDir, logger, registry::get);
        storageManager.initialize();

        scheduledTasks = new ArrayList<>();
        effectManager = new EffectManager(storageManager, (runnable, delay) ->
                scheduledTasks.add(new ScheduledTask(runnable, delay)));

        PoolManager poolManager = new PoolManager(tempDir, logger, registry::get);
        listener = new EffectListener(poolManager, storageManager, effectManager, logger, Runnable::run);

        playerUuid = UUID.randomUUID();
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerUuid);
        when(player.isOnline()).thenReturn(true);
        when(player.isDead()).thenReturn(false);
    }

    @AfterEach
    void tearDown() {
        storageManager.shutdown();
        effectManager.clearState();
    }

    @Test
    void cancelsRemovalOfPermanentEffectForProtectedCauses() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        for (Cause cause : List.of(Cause.MILK, Cause.TOTEM, Cause.COMMAND, Cause.PLUGIN)) {
            Action action = (cause == Cause.MILK || cause == Cause.TOTEM) ? Action.CLEARED : Action.REMOVED;
            EntityPotionEffectEvent event = new EntityPotionEffectEvent(
                    player, permanentSpeed.toPotionEffect(), null, cause, action, false
            );
            listener.onEntityPotionEffect(event);
            assertTrue(event.isCancelled(), "Expected cancellation for cause " + cause);
        }
    }

    @Test
    void honeyBottleClearsVanillaPoisonWhenPermanentEffectIsNotPoison() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        PotionEffect tempPoison = new PotionEffect(poison, 200, 0, false, true, true);
        EntityPotionEffectEvent event = new EntityPotionEffectEvent(
                player, tempPoison, null, Cause.FOOD, Action.REMOVED, false
        );
        listener.onEntityPotionEffect(event);

        assertFalse(event.isCancelled());
        assertTrue(scheduledTasks.isEmpty());
    }

    @Test
    void honeyBottlePreservesPermanentPoison() {
        PermanentEffect permanentPoison = PermanentEffect.of(poison, 1);
        storageManager.cacheEffect(playerUuid, permanentPoison);

        EntityPotionEffectEvent event = new EntityPotionEffectEvent(
                player, permanentPoison.toPotionEffect(), null, Cause.FOOD, Action.REMOVED, false
        );
        listener.onEntityPotionEffect(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void allowsHigherTemporaryOverrideAndRestoresOnExpirationWithoutCancelling() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        PotionEffect higherTemp = new PotionEffect(speed, 600, 1, false, true, true);
        EntityPotionEffectEvent upgradeEvent = new EntityPotionEffectEvent(
                player, permanentSpeed.toPotionEffect(), higherTemp, Cause.POTION_DRINK, Action.CHANGED, true
        );
        listener.onEntityPotionEffect(upgradeEvent);
        assertFalse(upgradeEvent.isCancelled());

        EntityPotionEffectEvent expireEvent = new EntityPotionEffectEvent(
                player, higherTemp, null, Cause.EXPIRATION, Action.REMOVED, false
        );
        listener.onEntityPotionEffect(expireEvent);
        assertFalse(expireEvent.isCancelled(), "EXPIRATION must never be cancelled");
        assertEquals(1, scheduledTasks.size());
        assertEquals(1L, scheduledTasks.getFirst().delayTicks());

        // Running the scheduled restore task applies the permanent effect back.
        when(player.getPotionEffect(speed)).thenReturn(null);
        scheduledTasks.getFirst().runnable().run();
        verify(player).addPotionEffect(permanentSpeed.toPotionEffect());
    }

    @Test
    void clearingTemporaryHigherOverrideSchedulesOneTickRestore() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        PotionEffect higherTemp = new PotionEffect(speed, 600, 2, false, true, true);
        EntityPotionEffectEvent clearTemp = new EntityPotionEffectEvent(
                player, higherTemp, null, Cause.MILK, Action.CLEARED, false
        );
        listener.onEntityPotionEffect(clearTemp);

        assertFalse(clearTemp.isCancelled());
        assertEquals(1, scheduledTasks.size());
        assertEquals(1L, scheduledTasks.getFirst().delayTicks());
    }

    @Test
    void cancelsWeakerOrFiniteOverrideOnChangedAction() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 2);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        PotionEffect weaker = new PotionEffect(speed, 600, 0, false, true, true);
        EntityPotionEffectEvent weakerEvent = new EntityPotionEffectEvent(
                player, permanentSpeed.toPotionEffect(), weaker, Cause.POTION_DRINK, Action.CHANGED, true
        );
        listener.onEntityPotionEffect(weakerEvent);
        assertTrue(weakerEvent.isCancelled());

        PotionEffect sameAmplifierFinite = new PotionEffect(speed, 600, 1, false, true, true);
        EntityPotionEffectEvent finiteEvent = new EntityPotionEffectEvent(
                player, permanentSpeed.toPotionEffect(), sameAmplifierFinite, Cause.POTION_DRINK, Action.CHANGED, true
        );
        listener.onEntityPotionEffect(finiteEvent);
        assertTrue(finiteEvent.isCancelled());
    }

    @Test
    void ignoresDeathRemovalAndSchedulesRestoreOnRespawnAndResurrect() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        EntityPotionEffectEvent deathEvent = new EntityPotionEffectEvent(
                player, permanentSpeed.toPotionEffect(), null, Cause.DEATH, Action.CLEARED, false
        );
        listener.onEntityPotionEffect(deathEvent);
        assertFalse(deathEvent.isCancelled());
        assertTrue(scheduledTasks.isEmpty());

        PlayerRespawnEvent respawnEvent = mock(PlayerRespawnEvent.class);
        when(respawnEvent.getPlayer()).thenReturn(player);
        listener.onPlayerRespawn(respawnEvent);
        assertEquals(1, scheduledTasks.size());
        assertEquals(1L, scheduledTasks.getFirst().delayTicks());

        EntityResurrectEvent resurrectEvent = mock(EntityResurrectEvent.class);
        when(resurrectEvent.getEntity()).thenReturn(player);
        listener.onEntityResurrect(resurrectEvent);
        assertEquals(2, scheduledTasks.size());
        assertEquals(1L, scheduledTasks.get(1).delayTicks());
    }

    @Test
    void bypassesCancellationDuringInternalPluginModification() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        EntityPotionEffectEvent[] captured = new EntityPotionEffectEvent[1];
        org.mockito.Mockito.doAnswer(invocation -> {
            EntityPotionEffectEvent event = new EntityPotionEffectEvent(
                    player, permanentSpeed.toPotionEffect(), null, Cause.PLUGIN, Action.REMOVED, false
            );
            captured[0] = event;
            listener.onEntityPotionEffect(event);
            return null;
        }).when(player).removePotionEffect(speed);

        effectManager.removePermanentEffect(player, speed);
        assertFalse(captured[0].isCancelled());
        assertFalse(effectManager.isInternalModification(playerUuid));
    }

    @Test
    void evictsCacheOnQuit() {
        PermanentEffect permanentSpeed = PermanentEffect.of(speed, 1);
        storageManager.cacheEffect(playerUuid, permanentSpeed);

        PlayerQuitEvent quitEvent = mock(PlayerQuitEvent.class);
        when(quitEvent.getPlayer()).thenReturn(player);
        listener.onPlayerQuit(quitEvent);

        assertTrue(storageManager.getCachedEffect(playerUuid).isEmpty());
    }
}
