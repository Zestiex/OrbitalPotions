package com.zestiex.orbitalpotions.pool;

import com.zestiex.orbitalpotions.TestRegistryAccess;
import com.zestiex.orbitalpotions.model.PoolEntry;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PoolManagerTest {

    @TempDir
    Path tempDir;

    private static PotionEffectType mockEffect(String key, boolean instant) {
        return TestRegistryAccess.effectType(key);
    }

    private static Map<String, PotionEffectType> defaultRegistry() {
        return Map.ofEntries(
                Map.entry("minecraft:speed", mockEffect("minecraft:speed", false)),
                Map.entry("minecraft:haste", mockEffect("minecraft:haste", false)),
                Map.entry("minecraft:strength", mockEffect("minecraft:strength", false)),
                Map.entry("minecraft:jump_boost", mockEffect("minecraft:jump_boost", false)),
                Map.entry("minecraft:regeneration", mockEffect("minecraft:regeneration", false)),
                Map.entry("minecraft:resistance", mockEffect("minecraft:resistance", false)),
                Map.entry("minecraft:fire_resistance", mockEffect("minecraft:fire_resistance", false)),
                Map.entry("minecraft:water_breathing", mockEffect("minecraft:water_breathing", false)),
                Map.entry("minecraft:night_vision", mockEffect("minecraft:night_vision", false)),
                Map.entry("minecraft:dolphins_grace", mockEffect("minecraft:dolphins_grace", false)),
                Map.entry("minecraft:slow_falling", mockEffect("minecraft:slow_falling", false)),
                Map.entry("minecraft:luck", mockEffect("minecraft:luck", false)),
                Map.entry("minecraft:instant_health", mockEffect("minecraft:instant_health", true))
        );
    }

    private static Logger capturingLogger(List<LogRecord> records) {
        Logger logger = Logger.getLogger("PoolManagerTest-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    @Test
    void generatesDefaultPoolFileAndLoadsAllDefaultEntries() {
        Map<String, PotionEffectType> registry = defaultRegistry();
        List<LogRecord> logs = new ArrayList<>();
        PoolManager manager = new PoolManager(tempDir, capturingLogger(logs), registry::get);

        manager.load();

        assertTrue(Files.exists(tempDir.resolve(PoolManager.POOL_FILE_NAME)));
        assertEquals(registry.size() - 1, manager.getPoolSize());
        assertEquals("Swiftness", manager.findDisplayName("minecraft:speed").orElseThrow());
        assertEquals("Haste", manager.findDisplayName("minecraft:haste").orElseThrow());
        assertTrue(manager.pickRandom().isPresent());
    }

    @Test
    void skipsInvalidEntriesWithWarningsAndKeepsValidOnes() throws IOException {
        Map<String, PotionEffectType> registry = defaultRegistry();
        List<LogRecord> logs = new ArrayList<>();
        String json = """
                [
                  { "name": "Valid Speed", "effect": "minecraft:speed", "strength": 1 },
                  { "name": "Valid Max", "effect": "MINECRAFT:HASTE", "strength": 256 },
                  { "name": "Instant Warn", "effect": "minecraft:instant_health", "strength": 1 },
                  { "name": "   ", "effect": "minecraft:speed", "strength": 1 },
                  { "name": "Unknown", "effect": "minecraft:does_not_exist", "strength": 1 },
                  { "name": "Too Low", "effect": "minecraft:speed", "strength": 0 },
                  { "name": "Too High", "effect": "minecraft:speed", "strength": 257 },
                  { "name": "Float", "effect": "minecraft:speed", "strength": 1.5 },
                  { "name": "DecimalZero", "effect": "minecraft:speed", "strength": 1.0 },
                  { "name": "StringStrength", "effect": "minecraft:speed", "strength": "2" },
                  "not-an-object"
                ]
                """;
        Files.writeString(tempDir.resolve(PoolManager.POOL_FILE_NAME), json, StandardCharsets.UTF_8);

        PoolManager manager = new PoolManager(tempDir, capturingLogger(logs), registry::get);
        manager.load();

        List<PoolEntry> entries = manager.getEntries();
        assertEquals(3, entries.size());
        assertEquals("Valid Speed", entries.get(0).name());
        assertEquals(1, entries.get(0).strength());
        assertEquals("minecraft:haste", entries.get(1).effectKey());
        assertEquals(256, entries.get(1).strength());

        long warningCount = logs.stream().filter(r -> r.getLevel().equals(Level.WARNING)).count();
        assertTrue(warningCount >= 9, "Expected warnings for skipped entries and instant effect, got " + warningCount);
    }

    @Test
    void handlesMalformedJsonAndNonArrayRootWithoutCrashing() throws IOException {
        Map<String, PotionEffectType> registry = defaultRegistry();
        List<LogRecord> logs = new ArrayList<>();

        Files.writeString(tempDir.resolve(PoolManager.POOL_FILE_NAME), "{ not valid json", StandardCharsets.UTF_8);
        PoolManager manager = new PoolManager(tempDir, capturingLogger(logs), registry::get);
        manager.load();
        assertEquals(0, manager.getPoolSize());
        assertEquals(Optional.empty(), manager.pickRandom());

        Files.writeString(tempDir.resolve(PoolManager.POOL_FILE_NAME), "{\"name\":\"object\"}", StandardCharsets.UTF_8);
        manager.load();
        assertEquals(0, manager.getPoolSize());
        assertFalse(manager.pickRandom().isPresent());
    }
}
