package com.zestiex.orbitalpotions.storage;

import com.zestiex.orbitalpotions.TestRegistryAccess;
import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.model.PoolEntry;
import com.zestiex.orbitalpotions.storage.StorageManager.DeleteResult;
import com.zestiex.orbitalpotions.storage.StorageManager.DeleteStatus;
import com.zestiex.orbitalpotions.storage.StorageManager.JoinLoadResult;
import com.zestiex.orbitalpotions.storage.StorageManager.SaveResult;
import com.zestiex.orbitalpotions.storage.StorageManager.UpdateResult;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageManagerTest {

    @TempDir
    Path tempDir;

    private PotionEffectType speed;
    private PotionEffectType haste;
    private PotionEffectType strength;
    private Map<String, PotionEffectType> registry;
    private StorageManager storageManager;

    private static PotionEffectType mockEffect(String key) {
        return TestRegistryAccess.effectType(key);
    }

    @BeforeEach
    void setUp() throws SQLException {
        speed = mockEffect("minecraft:speed");
        haste = mockEffect("minecraft:haste");
        strength = mockEffect("minecraft:strength");
        registry = Map.of(
                "minecraft:speed", speed,
                "minecraft:haste", haste,
                "minecraft:strength", strength
        );
        Logger logger = Logger.getLogger("StorageManagerTest-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        storageManager = new StorageManager(tempDir, logger, registry::get);
        storageManager.initialize();
    }

    @AfterEach
    void tearDown() {
        storageManager.shutdown();
    }

    @Test
    void assignsOnFirstJoinAndReturnsExistingWithoutRerolling() {
        UUID uuid = UUID.randomUUID();
        AtomicInteger supplierCalls = new AtomicInteger();

        JoinLoadResult first = storageManager.loadOrAssignEffectAsync(
                uuid,
                "Alice",
                () -> {
                    supplierCalls.incrementAndGet();
                    return Optional.of(new PoolEntry("Swiftness", "minecraft:speed", speed, 1));
                }
        ).join();

        assertTrue(first.newlyAssigned());
        assertEquals("Swiftness", first.poolName());
        assertNotNull(first.effect());
        assertEquals("minecraft:speed", first.effect().effectKey());
        assertEquals(1, first.effect().strength());
        assertEquals(1, supplierCalls.get());
        assertEquals("Alice", storageManager.getKnownPlayerNames().get(uuid));

        JoinLoadResult second = storageManager.loadOrAssignEffectAsync(
                uuid,
                "AliceRenamed",
                () -> {
                    supplierCalls.incrementAndGet();
                    return Optional.of(new PoolEntry("Haste", "minecraft:haste", haste, 2));
                }
        ).join();

        assertFalse(second.newlyAssigned());
        assertNull(second.poolName());
        assertNotNull(second.effect());
        assertEquals("minecraft:speed", second.effect().effectKey());
        assertEquals(1, second.effect().strength());
        assertEquals(1, supplierCalls.get());
        assertEquals("AliceRenamed", storageManager.getKnownPlayerNames().get(uuid));
    }

    @Test
    void saveReplacesExistingAndReportsPrevious() {
        UUID uuid = UUID.randomUUID();

        SaveResult first = storageManager.saveEffectAsync(uuid, "Bob", PermanentEffect.of(speed, 2)).join();
        assertNull(first.previousEffect());
        assertEquals("minecraft:speed", first.currentEffect().effectKey());
        assertEquals(2, first.currentEffect().strength());

        SaveResult replaced = storageManager.saveEffectAsync(uuid, "Bob", PermanentEffect.of(haste, 5)).join();
        assertNotNull(replaced.previousEffect());
        assertEquals("minecraft:speed", replaced.previousEffect().effectKey());
        assertEquals(2, replaced.previousEffect().strength());
        assertEquals("minecraft:haste", replaced.currentEffect().effectKey());
        assertEquals(5, replaced.currentEffect().strength());
    }

    @Test
    void updateOnlyModifiesExistingRecord() {
        UUID uuid = UUID.randomUUID();

        UpdateResult missing = storageManager.updateExistingEffectAsync(uuid, "Carol", PermanentEffect.of(speed, 1)).join();
        assertFalse(missing.updated());
        assertTrue(storageManager.loadEffectAsync(uuid).join().isEmpty());

        storageManager.saveEffectAsync(uuid, "Carol", PermanentEffect.of(speed, 1)).join();
        UpdateResult updated = storageManager.updateExistingEffectAsync(uuid, "Carol", PermanentEffect.of(strength, 3)).join();

        assertTrue(updated.updated());
        assertNotNull(updated.previousEffect());
        assertEquals("minecraft:speed", updated.previousEffect().effectKey());
        assertNotNull(updated.currentEffect());
        assertEquals("minecraft:strength", updated.currentEffect().effectKey());
        assertEquals(3, updated.currentEffect().strength());
    }

    @Test
    void deleteChecksExistenceAndEffectMatch() {
        UUID uuid = UUID.randomUUID();

        DeleteResult none = storageManager.deleteMatchingEffectAsync(uuid, speed).join();
        assertEquals(DeleteStatus.NO_EFFECT, none.status());

        storageManager.saveEffectAsync(uuid, "Dave", PermanentEffect.of(speed, 1)).join();

        DeleteResult mismatch = storageManager.deleteMatchingEffectAsync(uuid, haste).join();
        assertEquals(DeleteStatus.MISMATCH, mismatch.status());
        assertNotNull(mismatch.existingEffect());
        assertEquals("minecraft:speed", mismatch.existingEffect().effectKey());
        assertTrue(storageManager.loadEffectAsync(uuid).join().isPresent());

        DeleteResult deleted = storageManager.deleteMatchingEffectAsync(uuid, speed).join();
        assertEquals(DeleteStatus.DELETED, deleted.status());
        assertTrue(storageManager.loadEffectAsync(uuid).join().isEmpty());
    }

    @Test
    void persistsAcrossShutdownAndReinitializeAndManagesOnlineCache() throws SQLException {
        UUID uuid = UUID.randomUUID();
        PermanentEffect eff = PermanentEffect.of(haste, 4);
        storageManager.saveEffectAsync(uuid, "Eve", eff).join();
        storageManager.cacheEffect(uuid, eff);
        assertTrue(storageManager.getCachedEffect(uuid).isPresent());

        storageManager.evictCache(uuid);
        assertTrue(storageManager.getCachedEffect(uuid).isEmpty());

        storageManager.shutdown();
        Logger logger = Logger.getLogger("StorageManagerTest-Reopen-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        storageManager = new StorageManager(tempDir, logger, registry::get);
        storageManager.initialize();

        assertEquals("Eve", storageManager.getKnownPlayerNames().get(uuid));
        PermanentEffect loaded = storageManager.loadEffectAsync(uuid).join().orElseThrow();
        assertEquals("minecraft:haste", loaded.effectKey());
        assertEquals(4, loaded.strength());
    }
}
