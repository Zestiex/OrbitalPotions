package com.zestiex.orbitalpotions.storage;

import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.model.PoolEntry;
import com.zestiex.orbitalpotions.pool.PoolManager;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages asynchronous SQLite persistence ({@code players.db}) and the online player effect cache.
 * All database operations execute off the server main thread on a dedicated single-threaded executor
 * to preserve causal ordering and prevent SQLite write contention.
 */
public final class StorageManager {
    public static final String DATABASE_FILE_NAME = "players.db";

    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS player_effects (
                player_uuid TEXT PRIMARY KEY NOT NULL,
                player_name TEXT,
                effect_key  TEXT NOT NULL,
                strength    INTEGER NOT NULL CHECK (strength >= 1 AND strength <= 256),
                updated_at  INTEGER NOT NULL
            )
            """;

    private static final String CREATE_WHITELIST_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS effect_whitelist (
                player_uuid        TEXT PRIMARY KEY NOT NULL,
                player_name        TEXT,
                removed_effect_key TEXT,
                added_at           INTEGER NOT NULL
            )
            """;

    private static final String SELECT_ALL_NAMES_SQL =
            "SELECT player_uuid, player_name FROM player_effects WHERE player_name IS NOT NULL";

    private static final String SELECT_ALL_WHITELIST_NAMES_SQL =
            "SELECT player_uuid, player_name FROM effect_whitelist WHERE player_name IS NOT NULL";

    private static final String SELECT_BY_UUID_SQL =
            "SELECT effect_key, strength FROM player_effects WHERE player_uuid = ?";

    private static final String SELECT_WHITELIST_BY_UUID_SQL =
            "SELECT removed_effect_key FROM effect_whitelist WHERE player_uuid = ?";

    private static final String UPSERT_SQL = """
            INSERT INTO player_effects (player_uuid, player_name, effect_key, strength, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(player_uuid) DO UPDATE SET
                player_name = COALESCE(excluded.player_name, player_effects.player_name),
                effect_key = excluded.effect_key,
                strength = excluded.strength,
                updated_at = excluded.updated_at
            """;

    private static final String UPSERT_WHITELIST_SQL = """
            INSERT INTO effect_whitelist (player_uuid, player_name, removed_effect_key, added_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(player_uuid) DO UPDATE SET
                player_name = COALESCE(excluded.player_name, effect_whitelist.player_name),
                removed_effect_key = COALESCE(excluded.removed_effect_key, effect_whitelist.removed_effect_key),
                added_at = excluded.added_at
            """;

    private static final String UPDATE_NAME_SQL =
            "UPDATE player_effects SET player_name = ? WHERE player_uuid = ? AND (player_name IS NULL OR player_name <> ?)";

    private static final String UPDATE_WHITELIST_NAME_SQL =
            "UPDATE effect_whitelist SET player_name = ? WHERE player_uuid = ? AND (player_name IS NULL OR player_name <> ?)";

    private static final String CLEAR_WHITELIST_REMOVED_EFFECT_SQL =
            "UPDATE effect_whitelist SET removed_effect_key = NULL WHERE player_uuid = ?";

    private static final String UPDATE_EFFECT_SQL = """
            UPDATE player_effects
            SET player_name = COALESCE(?, player_name),
                effect_key = ?,
                strength = ?,
                updated_at = ?
            WHERE player_uuid = ?
            """;

    private static final String DELETE_BY_UUID_SQL =
            "DELETE FROM player_effects WHERE player_uuid = ?";

    private static final String DELETE_WHITELIST_BY_UUID_SQL =
            "DELETE FROM effect_whitelist WHERE player_uuid = ?";

    private final Path dataDirectory;
    private final Path databasePath;
    private final Logger logger;
    private final Function<String, @Nullable PotionEffectType> effectResolver;

    private final ConcurrentHashMap<UUID, PermanentEffect> onlineCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> knownPlayerNames = new ConcurrentHashMap<>();
    private final Object connectionLock = new Object();

    private ExecutorService dbExecutor;
    private Connection connection;

    public StorageManager(@NotNull Path dataDirectory, @NotNull Logger logger) {
        this(dataDirectory, logger, PoolManager::resolveMobEffect);
    }

    public StorageManager(
            @NotNull Path dataDirectory,
            @NotNull Logger logger,
            @NotNull Function<String, @Nullable PotionEffectType> effectResolver
    ) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory must not be null");
        this.databasePath = dataDirectory.resolve(DATABASE_FILE_NAME);
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
        this.effectResolver = Objects.requireNonNull(effectResolver, "effectResolver must not be null");
    }

    /**
     * Initializes the SQLite driver, opens {@code players.db}, configures WAL pragmas, creates the schema,
     * preloads known player names for offline tab completion, and starts the single-threaded DB executor.
     */
    public void initialize() throws SQLException {
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException ex) {
            throw new SQLException("Failed to create data directory: " + dataDirectory, ex);
        }

        try {
            // Explicitly load the driver class so DriverManager discovers it under Paper's isolated plugin classloader.
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new SQLException("SQLite JDBC driver (org.sqlite.JDBC) is not available on the classpath.", ex);
        }

        synchronized (connectionLock) {
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + databasePath.toAbsolutePath());
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA journal_mode=WAL;");
                stmt.execute("PRAGMA synchronous=NORMAL;");
                stmt.execute("PRAGMA busy_timeout=5000;");
                stmt.execute(CREATE_TABLE_SQL);
                stmt.execute(CREATE_WHITELIST_TABLE_SQL);
            } catch (SQLException ex) {
                closeQuietly(conn);
                throw ex;
            }

            knownPlayerNames.clear();
            try (Statement stmt = conn.createStatement()) {
                preloadPlayerNames(stmt, SELECT_ALL_NAMES_SQL, "player_effects");
                preloadPlayerNames(stmt, SELECT_ALL_WHITELIST_NAMES_SQL, "effect_whitelist");
            } catch (SQLException ex) {
                closeQuietly(conn);
                throw ex;
            }

            this.connection = conn;
            this.dbExecutor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "OrbitalPotions-SQLite");
                thread.setDaemon(false);
                return thread;
            });
        }

        logger.info("Initialized SQLite storage at " + databasePath.toAbsolutePath() + ".");
    }

    /**
     * Flushes pending async tasks, shuts down the DB executor, closes the SQLite connection, and clears caches.
     */
    public void shutdown() {
        ExecutorService executor;
        synchronized (connectionLock) {
            executor = this.dbExecutor;
            this.dbExecutor = null;
        }

        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    logger.warning("SQLite executor did not terminate within 5 seconds; forcing shutdown.");
                    executor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        synchronized (connectionLock) {
            if (this.connection != null) {
                closeQuietly(this.connection);
                this.connection = null;
            }
        }

        onlineCache.clear();
        knownPlayerNames.clear();
    }

    private void closeQuietly(Connection conn) {
        try {
            conn.close();
        } catch (SQLException ex) {
            logger.log(Level.WARNING, "Failed to close SQLite connection cleanly.", ex);
        }
    }

    private <T> CompletableFuture<T> submitAsync(SqlSupplier<T> task) {
        ExecutorService executor = this.dbExecutor;
        if (executor == null || executor.isShutdown()) {
            return CompletableFuture.failedFuture(new IllegalStateException("StorageManager is not initialized."));
        }
        return CompletableFuture.supplyAsync(() -> {
            synchronized (connectionLock) {
                if (this.connection == null) {
                    throw new CompletionException(new IllegalStateException("SQLite connection is closed."));
                }
                try {
                    return task.get(this.connection);
                } catch (SQLException ex) {
                    throw new CompletionException(ex);
                }
            }
        }, executor);
    }

    /**
     * Loads the player's stored permanent effect, or assigns and saves a random entry from the pool if the
     * player has no valid effect and is not on the {@code effect_whitelist}.
     */
    public @NotNull CompletableFuture<JoinLoadResult> loadOrAssignEffectAsync(
            @NotNull UUID uuid,
            @Nullable String playerName,
            @NotNull Supplier<Optional<PoolEntry>> randomSupplier
    ) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(randomSupplier, "randomSupplier must not be null");
        String sanitizedName = sanitizeName(playerName);

        return submitAsync(conn -> {
            WhitelistRow whitelist = selectWhitelistRow(conn, uuid);
            if (whitelist != null) {
                PotionEffectType effectToClear = null;
                if (sanitizedName != null || (whitelist.removedEffectKey() != null && !whitelist.removedEffectKey().isBlank())) {
                    String rawRemovedKey = whitelist.removedEffectKey();
                    effectToClear = inTransaction(conn, txConn -> {
                        if (sanitizedName != null) {
                            try (PreparedStatement updateName = txConn.prepareStatement(UPDATE_WHITELIST_NAME_SQL)) {
                                updateName.setString(1, sanitizedName);
                                updateName.setString(2, uuid.toString());
                                updateName.setString(3, sanitizedName);
                                updateName.executeUpdate();
                            }
                        }
                        if (rawRemovedKey != null && !rawRemovedKey.isBlank()) {
                            try (PreparedStatement clearRemoved = txConn.prepareStatement(CLEAR_WHITELIST_REMOVED_EFFECT_SQL)) {
                                clearRemoved.setString(1, uuid.toString());
                                clearRemoved.executeUpdate();
                            }
                            return effectResolver.apply(rawRemovedKey);
                        }
                        return null;
                    });
                    if (sanitizedName != null) {
                        knownPlayerNames.put(uuid, sanitizedName);
                    }
                }
                return new JoinLoadResult(null, false, null, true, effectToClear);
            }

            StoredRow existing = selectRow(conn, uuid);
            if (existing != null) {
                PermanentEffect resolved = resolveRow(uuid, existing);
                if (resolved != null) {
                    if (sanitizedName != null) {
                        try (PreparedStatement update = conn.prepareStatement(UPDATE_NAME_SQL)) {
                            update.setString(1, sanitizedName);
                            update.setString(2, uuid.toString());
                            update.setString(3, sanitizedName);
                            update.executeUpdate();
                        }
                        knownPlayerNames.put(uuid, sanitizedName);
                    }
                    return new JoinLoadResult(resolved, false, null, false, null);
                }
            }

            Optional<PoolEntry> selectedOpt = randomSupplier.get();
            if (selectedOpt.isEmpty()) {
                return new JoinLoadResult(null, false, null, false, null);
            }

            PoolEntry selected = selectedOpt.get();
            long now = System.currentTimeMillis();
            try (PreparedStatement upsert = conn.prepareStatement(UPSERT_SQL)) {
                upsert.setString(1, uuid.toString());
                upsert.setString(2, sanitizedName);
                upsert.setString(3, selected.effectKey());
                upsert.setInt(4, selected.strength());
                upsert.setLong(5, now);
                upsert.executeUpdate();
            }

            if (sanitizedName != null) {
                knownPlayerNames.put(uuid, sanitizedName);
            }
            return new JoinLoadResult(selected.toPermanentEffect(), true, selected.name(), false, null);
        });
    }

    /**
     * Inserts or replaces the player's permanent effect in SQLite and removes them from {@code effect_whitelist}
     * if they were previously excluded.
     */
    public @NotNull CompletableFuture<SaveResult> saveEffectAsync(
            @NotNull UUID uuid,
            @Nullable String playerName,
            @NotNull PermanentEffect effect
    ) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(effect, "effect must not be null");
        String sanitizedName = sanitizeName(playerName);

        return submitAsync(conn -> {
            SaveResult result = inTransaction(conn, txConn -> {
                boolean removedFromWhitelist = deleteWhitelistRow(txConn, uuid);

                StoredRow existing = selectRow(txConn, uuid);
                PermanentEffect previous = existing != null ? resolveRowQuiet(existing) : null;

                long now = System.currentTimeMillis();
                try (PreparedStatement upsert = txConn.prepareStatement(UPSERT_SQL)) {
                    upsert.setString(1, uuid.toString());
                    upsert.setString(2, sanitizedName);
                    upsert.setString(3, effect.effectKey());
                    upsert.setInt(4, effect.strength());
                    upsert.setLong(5, now);
                    upsert.executeUpdate();
                }

                return new SaveResult(previous, effect, removedFromWhitelist);
            });

            if (sanitizedName != null) {
                knownPlayerNames.put(uuid, sanitizedName);
            }
            return result;
        });
    }

    /**
     * Updates the player's existing permanent effect. Does nothing and returns {@code updated = false}
     * if the player has no record in SQLite.
     */
    public @NotNull CompletableFuture<UpdateResult> updateExistingEffectAsync(
            @NotNull UUID uuid,
            @Nullable String playerName,
            @NotNull PermanentEffect newEffect
    ) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(newEffect, "newEffect must not be null");
        String sanitizedName = sanitizeName(playerName);

        return submitAsync(conn -> {
            UpdateResult result = inTransaction(conn, txConn -> {
                StoredRow existing = selectRow(txConn, uuid);
                if (existing == null) {
                    return new UpdateResult(false, null, null);
                }

                deleteWhitelistRow(txConn, uuid);

                PermanentEffect previous = resolveRowQuiet(existing);
                long now = System.currentTimeMillis();
                try (PreparedStatement update = txConn.prepareStatement(UPDATE_EFFECT_SQL)) {
                    update.setString(1, sanitizedName);
                    update.setString(2, newEffect.effectKey());
                    update.setInt(3, newEffect.strength());
                    update.setLong(4, now);
                    update.setString(5, uuid.toString());
                    update.executeUpdate();
                }

                return new UpdateResult(true, previous, newEffect);
            });

            if (result.updated() && sanitizedName != null) {
                knownPlayerNames.put(uuid, sanitizedName);
            }
            return result;
        });
    }

    /**
     * Removes any permanent effect for the player and adds them to {@code effect_whitelist} so future joins
     * never auto-assign an effect until an operator assigns one via command.
     */
    public @NotNull CompletableFuture<PermRemoveResult> permRemovePlayerAsync(
            @NotNull UUID uuid,
            @Nullable String playerName
    ) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        String sanitizedName = sanitizeName(playerName);

        return submitAsync(conn -> {
            PermRemoveResult result = inTransaction(conn, txConn -> {
                StoredRow existing = selectRow(txConn, uuid);
                PermanentEffect previousEffect = existing != null ? resolveRowQuiet(existing) : null;
                String previousEffectKey = existing != null ? existing.effectKey() : null;
                boolean alreadyWhitelisted = selectWhitelistRow(txConn, uuid) != null;

                try (PreparedStatement delete = txConn.prepareStatement(DELETE_BY_UUID_SQL)) {
                    delete.setString(1, uuid.toString());
                    delete.executeUpdate();
                }

                long now = System.currentTimeMillis();
                try (PreparedStatement upsert = txConn.prepareStatement(UPSERT_WHITELIST_SQL)) {
                    upsert.setString(1, uuid.toString());
                    upsert.setString(2, sanitizedName);
                    upsert.setString(3, previousEffectKey);
                    upsert.setLong(4, now);
                    upsert.executeUpdate();
                }

                return new PermRemoveResult(previousEffect, previousEffectKey, alreadyWhitelisted);
            });

            if (sanitizedName != null) {
                knownPlayerNames.put(uuid, sanitizedName);
            }
            return result;
        });
    }

    /**
     * Returns whether the given player UUID is currently on the {@code effect_whitelist}.
     */
    public @NotNull CompletableFuture<Boolean> isWhitelistedAsync(@NotNull UUID uuid) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        return submitAsync(conn -> selectWhitelistRow(conn, uuid) != null);
    }

    /**
     * Deletes the player's permanent effect only if it exists and matches {@code expectedType}.
     */
    public @NotNull CompletableFuture<DeleteResult> deleteMatchingEffectAsync(
            @NotNull UUID uuid,
            @NotNull PotionEffectType expectedType
    ) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(expectedType, "expectedType must not be null");
        String expectedKey = expectedType.key().asString();

        return submitAsync(conn -> {
            StoredRow existing = selectRow(conn, uuid);
            if (existing == null) {
                return new DeleteResult(DeleteStatus.NO_EFFECT, null);
            }

            PermanentEffect resolved = resolveRowQuiet(existing);
            if (!existing.effectKey().equalsIgnoreCase(expectedKey)) {
                return new DeleteResult(DeleteStatus.MISMATCH, resolved, existing.effectKey());
            }

            try (PreparedStatement delete = conn.prepareStatement(DELETE_BY_UUID_SQL)) {
                delete.setString(1, uuid.toString());
                delete.executeUpdate();
            }
            return new DeleteResult(DeleteStatus.DELETED, resolved, existing.effectKey());
        });
    }

    /**
     * Loads the player's stored permanent effect without assigning a new one if absent.
     */
    public @NotNull CompletableFuture<Optional<PermanentEffect>> loadEffectAsync(@NotNull UUID uuid) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        return submitAsync(conn -> {
            StoredRow row = selectRow(conn, uuid);
            if (row == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(resolveRow(uuid, row));
        });
    }

    private void preloadPlayerNames(Statement stmt, String sql, String tableName) throws SQLException {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String rawUuid = rs.getString("player_uuid");
                String name = rs.getString("player_name");
                if (rawUuid == null || name == null || name.isBlank()) {
                    continue;
                }
                try {
                    knownPlayerNames.put(UUID.fromString(rawUuid), name);
                } catch (IllegalArgumentException ignored) {
                    logger.warning("Ignoring malformed UUID in " + tableName + " table: " + rawUuid);
                }
            }
        }
    }

    private <T> T inTransaction(Connection conn, SqlSupplier<T> work) throws SQLException {
        boolean previousAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            T result = work.get(conn);
            conn.commit();
            return result;
        } catch (SQLException | RuntimeException ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            conn.setAutoCommit(previousAutoCommit);
        }
    }

    private @Nullable StoredRow selectRow(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement select = conn.prepareStatement(SELECT_BY_UUID_SQL)) {
            select.setString(1, uuid.toString());
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new StoredRow(rs.getString("effect_key"), rs.getInt("strength"));
            }
        }
    }

    private @Nullable WhitelistRow selectWhitelistRow(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement select = conn.prepareStatement(SELECT_WHITELIST_BY_UUID_SQL)) {
            select.setString(1, uuid.toString());
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new WhitelistRow(rs.getString("removed_effect_key"));
            }
        }
    }

    private boolean deleteWhitelistRow(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement delete = conn.prepareStatement(DELETE_WHITELIST_BY_UUID_SQL)) {
            delete.setString(1, uuid.toString());
            return delete.executeUpdate() > 0;
        }
    }

    private @Nullable PermanentEffect resolveRow(UUID uuid, StoredRow row) {
        PermanentEffect resolved = resolveRowQuiet(row);
        if (resolved == null) {
            logger.warning(
                    "Stored effect key '" + row.effectKey() + "' for player " + uuid
                            + " (strength " + row.strength() + ") could not be resolved in the mob effect registry."
            );
        }
        return resolved;
    }

    private @Nullable PermanentEffect resolveRowQuiet(StoredRow row) {
        if (row.effectKey() == null || row.effectKey().isBlank()) {
            return null;
        }
        if (row.strength() < PermanentEffect.MIN_STRENGTH || row.strength() > PermanentEffect.MAX_STRENGTH) {
            return null;
        }
        PotionEffectType type = effectResolver.apply(row.effectKey());
        if (type == null) {
            return null;
        }
        return new PermanentEffect(type.key().asString(), type, row.strength());
    }

    private static @Nullable String sanitizeName(@Nullable String name) {
        return (name == null || name.isBlank()) ? null : name.trim();
    }

    public @NotNull Optional<PermanentEffect> getCachedEffect(@NotNull UUID uuid) {
        return Optional.ofNullable(onlineCache.get(uuid));
    }

    public void cacheEffect(@NotNull UUID uuid, @NotNull PermanentEffect effect) {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(effect, "effect must not be null");
        onlineCache.put(uuid, effect);
    }

    public void evictCache(@NotNull UUID uuid) {
        onlineCache.remove(uuid);
    }

    public @NotNull Map<UUID, String> getKnownPlayerNames() {
        return Collections.unmodifiableMap(knownPlayerNames);
    }

    public void recordKnownPlayerName(@NotNull UUID uuid, @Nullable String playerName) {
        String sanitized = sanitizeName(playerName);
        if (sanitized != null) {
            knownPlayerNames.put(uuid, sanitized);
        }
    }

    public @NotNull Path getDatabasePath() {
        return databasePath;
    }

    @FunctionalInterface
    private interface SqlSupplier<T> {
        T get(Connection connection) throws SQLException;
    }

    private record StoredRow(String effectKey, int strength) {
    }

    private record WhitelistRow(@Nullable String removedEffectKey) {
    }

    public record JoinLoadResult(
            @Nullable PermanentEffect effect,
            boolean newlyAssigned,
            @Nullable String poolName,
            boolean whitelisted,
            @Nullable PotionEffectType effectToClear
    ) {
        public JoinLoadResult(@Nullable PermanentEffect effect, boolean newlyAssigned, @Nullable String poolName) {
            this(effect, newlyAssigned, poolName, false, null);
        }
    }

    public record SaveResult(
            @Nullable PermanentEffect previousEffect,
            @NotNull PermanentEffect currentEffect,
            boolean removedFromWhitelist
    ) {
        public SaveResult(@Nullable PermanentEffect previousEffect, @NotNull PermanentEffect currentEffect) {
            this(previousEffect, currentEffect, false);
        }
    }

    public record UpdateResult(
            boolean updated,
            @Nullable PermanentEffect previousEffect,
            @Nullable PermanentEffect currentEffect
    ) {
    }

    public record PermRemoveResult(
            @Nullable PermanentEffect previousEffect,
            @Nullable String previousEffectKey,
            boolean alreadyWhitelisted
    ) {
    }

    public enum DeleteStatus {
        DELETED,
        NO_EFFECT,
        MISMATCH
    }

    public record DeleteResult(
            @NotNull DeleteStatus status,
            @Nullable PermanentEffect existingEffect,
            @Nullable String storedEffectKey
    ) {
        public DeleteResult(@NotNull DeleteStatus status, @Nullable PermanentEffect existingEffect) {
            this(status, existingEffect, existingEffect != null ? existingEffect.effectKey() : null);
        }
    }
}
