package com.zestiex.orbitalpotions.pool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.model.PoolEntry;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.key.InvalidKeyException;
import net.kyori.adventure.key.Key;
import org.bukkit.Registry;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Loads, validates, and serves random selections from {@code potion-pool.json}.
 */
public final class PoolManager {
    public static final String POOL_FILE_NAME = "potion-pool.json";

    private static final String DEFAULT_POOL_JSON = """
            [
              {
                "name": "Swiftness",
                "effect": "minecraft:speed",
                "strength": 1
              },
              {
                "name": "Haste",
                "effect": "minecraft:haste",
                "strength": 2
              }
            ]
            """;

    private final Path dataDirectory;
    private final Path poolFile;
    private final Logger logger;
    private final Function<String, @Nullable PotionEffectType> effectResolver;

    private volatile List<PoolEntry> entries = List.of();

    public PoolManager(@NotNull Path dataDirectory, @NotNull Logger logger) {
        this(dataDirectory, logger, PoolManager::resolveMobEffect);
    }

    public PoolManager(
            @NotNull Path dataDirectory,
            @NotNull Logger logger,
            @NotNull Function<String, @Nullable PotionEffectType> effectResolver
    ) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory must not be null");
        this.poolFile = dataDirectory.resolve(POOL_FILE_NAME);
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
        this.effectResolver = Objects.requireNonNull(effectResolver, "effectResolver must not be null");
    }

    /**
     * Generates the default {@code potion-pool.json} if missing, then parses and validates all entries.
     * Invalid entries emit warnings and are skipped without crashing startup.
     */
    public void load() {
        try {
            Files.createDirectories(dataDirectory);
            if (Files.notExists(poolFile)) {
                writeDefaultPoolFile();
            }
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to prepare " + poolFile + "; potion pool will be empty.", ex);
            this.entries = List.of();
            return;
        }

        JsonElement root;
        try (Reader reader = Files.newBufferedReader(poolFile, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader);
        } catch (IOException | JsonParseException ex) {
            logger.log(Level.SEVERE, "Failed to parse " + POOL_FILE_NAME + "; potion pool will be empty.", ex);
            this.entries = List.of();
            return;
        }

        if (root == null || !root.isJsonArray()) {
            logger.warning(POOL_FILE_NAME + " must contain a top-level JSON array; potion pool will be empty.");
            this.entries = List.of();
            return;
        }

        JsonArray array = root.getAsJsonArray();
        List<PoolEntry> validEntries = new ArrayList<>();
        int invalidCount = 0;

        for (int i = 0; i < array.size(); i++) {
            Optional<PoolEntry> parsed = parseEntry(array.get(i), i);
            if (parsed.isPresent()) {
                validEntries.add(parsed.get());
            } else {
                invalidCount++;
            }
        }

        this.entries = List.copyOf(validEntries);

        if (validEntries.isEmpty()) {
            logger.warning(
                    "Loaded 0 valid entries from " + POOL_FILE_NAME
                            + " (" + invalidCount + " invalid). New players will not receive a random effect until fixed."
            );
        } else if (invalidCount > 0) {
            logger.warning(
                    "Loaded " + validEntries.size() + " valid effect(s) from " + POOL_FILE_NAME
                            + " (" + invalidCount + " invalid entr" + (invalidCount == 1 ? "y" : "ies") + " skipped)."
            );
        } else {
            logger.info("Loaded " + validEntries.size() + " valid effect(s) from " + POOL_FILE_NAME + ".");
        }
    }

    private void writeDefaultPoolFile() throws IOException {
        try (InputStream resource = PoolManager.class.getResourceAsStream("/" + POOL_FILE_NAME)) {
            if (resource != null) {
                Files.copy(resource, poolFile);
            } else {
                Files.writeString(poolFile, DEFAULT_POOL_JSON, StandardCharsets.UTF_8);
            }
        }
        logger.info("Generated default " + POOL_FILE_NAME + " at " + poolFile.toAbsolutePath() + ".");
    }

    private Optional<PoolEntry> parseEntry(JsonElement element, int index) {
        if (element == null || !element.isJsonObject()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: expected a JSON object.");
            return Optional.empty();
        }

        JsonObject obj = element.getAsJsonObject();

        String name = extractNonBlankString(obj, "name", index);
        if (name == null) {
            return Optional.empty();
        }

        String rawEffect = extractNonBlankString(obj, "effect", index);
        if (rawEffect == null) {
            return Optional.empty();
        }

        Integer strength = extractStrictStrength(obj, index);
        if (strength == null) {
            return Optional.empty();
        }

        String normalizedKey = rawEffect.trim().toLowerCase(Locale.ROOT);
        PotionEffectType effectType = effectResolver.apply(normalizedKey);
        if (effectType == null) {
            logger.warning(
                    "Skipping " + POOL_FILE_NAME + " entry [" + index + "] ('" + name
                            + "'): unknown or invalid mob effect key '" + rawEffect + "'."
            );
            return Optional.empty();
        }

        if (effectType.isInstant()) {
            logger.warning(
                    POOL_FILE_NAME + " entry [" + index + "] ('" + name + "', " + effectType.key().asString()
                            + ") is an instant effect and will not persist as a timed HUD buff."
            );
        }

        String canonicalKey = effectType.key().asString();
        return Optional.of(new PoolEntry(name.trim(), canonicalKey, effectType, strength));
    }

    private @Nullable String extractNonBlankString(JsonObject obj, String field, int index) {
        JsonElement element = obj.get(field);
        if (element == null || !element.isJsonPrimitive()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: missing or non-string '" + field + "'.");
            return null;
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (!primitive.isString()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: '" + field + "' must be a string.");
            return null;
        }
        String value = primitive.getAsString();
        if (value == null || value.isBlank()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: '" + field + "' must not be blank.");
            return null;
        }
        return value;
    }

    private @Nullable Integer extractStrictStrength(JsonObject obj, int index) {
        JsonElement element = obj.get("strength");
        if (element == null || !element.isJsonPrimitive()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: missing or non-integer 'strength'.");
            return null;
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (!primitive.isNumber()) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: 'strength' must be an integer between "
                    + PermanentEffect.MIN_STRENGTH + " and " + PermanentEffect.MAX_STRENGTH + ".");
            return null;
        }
        String raw = primitive.getAsString();
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: 'strength' value '" + raw
                    + "' is not an exact integer.");
            return null;
        }
        if (value < PermanentEffect.MIN_STRENGTH || value > PermanentEffect.MAX_STRENGTH) {
            logger.warning("Skipping " + POOL_FILE_NAME + " entry [" + index + "]: 'strength' value " + value
                    + " is out of range (" + PermanentEffect.MIN_STRENGTH + ".." + PermanentEffect.MAX_STRENGTH + ").");
            return null;
        }
        return value;
    }

    /**
     * Selects a random valid entry from the loaded pool, or {@link Optional#empty()} if the pool is empty.
     */
    public @NotNull Optional<PoolEntry> pickRandom() {
        List<PoolEntry> snapshot = this.entries;
        if (snapshot.isEmpty()) {
            return Optional.empty();
        }
        int idx = ThreadLocalRandom.current().nextInt(snapshot.size());
        return Optional.of(snapshot.get(idx));
    }

    public @NotNull List<PoolEntry> getEntries() {
        return entries;
    }

    public int getPoolSize() {
        return entries.size();
    }

    /**
     * Looks up a configured display name for the given canonical effect key, if present in the pool.
     */
    public @NotNull Optional<String> findDisplayName(@NotNull String effectKey) {
        String normalized = effectKey.toLowerCase(Locale.ROOT);
        for (PoolEntry entry : entries) {
            if (entry.effectKey().equalsIgnoreCase(normalized)) {
                return Optional.of(entry.name());
            }
        }
        return Optional.empty();
    }

    public @NotNull Path getPoolFile() {
        return poolFile;
    }

    /**
     * Resolves a namespaced Minecraft mob effect key via Paper's {@link RegistryKey#MOB_EFFECT} registry.
     */
    public static @Nullable PotionEffectType resolveMobEffect(@NotNull String rawKey) {
        if (rawKey.isBlank()) {
            return null;
        }
        String normalized = rawKey.trim().toLowerCase(Locale.ROOT);
        Key key;
        try {
            key = Key.key(normalized);
        } catch (InvalidKeyException ex) {
            return null;
        }
        Registry<PotionEffectType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT);
        return registry.get(key);
    }
}
