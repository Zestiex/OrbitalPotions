# OrbitalPotions

A lightweight, production-ready **Paper `1.21.11`** Minecraft plugin written in **Java 21** that permanently grants every player a single random potion effect drawn from a configurable JSON pool. Permanent effects survive death, Totems of Undying, milk buckets, honey bottles, and `/effect clear`, while still letting normal temporary potions work alongside them.

---

## Table of Contents

- [For Server Owners & Players](#for-server-owners--players)
  - [Features](#features)
  - [Requirements](#requirements)
  - [Installation](#installation)
  - [Configuration (`potion-pool.json`)](#configuration-potion-pooljson)
  - [In-Game Mechanics](#in-game-mechanics)
  - [Operator Commands](#operator-commands)
  - [Troubleshooting & FAQ](#troubleshooting--faq)
- [Technical Documentation](#technical-documentation)
  - [Architecture Overview](#architecture-overview)
  - [Package & Class Breakdown](#package--class-breakdown)
  - [Threading, Async I/O & Concurrency Model](#threading-async-io--concurrency-model)
  - [Database Schema & Storage Design](#database-schema--storage-design)
  - [Event Protection State Machine](#event-protection-state-machine)
  - [Paper 1.21.11 API Integration](#paper-12111-api-integration)
  - [Building from Source & Testing](#building-from-source--testing)
  - [Releasing](#releasing)
  - [Project Layout](#project-layout)

---

## For Server Owners & Players

### Features

- **Automatic Join Check & Assignment:** Whenever a non-whitelisted player joins without a valid permanent effect (first join, after `/orbital-potion delete`, or if their stored effect key is no longer recognized), they automatically receive one random permanent potion effect from `potion-pool.json` and see a welcome message displaying their effect and level.
- **Exclusion Whitelist (`permremove`):** Operators can permanently exclude a player from automatic join assignment with `/orbital-potion permremove <player>`. Excluded players stay without an effect on join until an operator later assigns one via `/orbital-potion add`.
- **One Permanent Effect Per Player:** Each player can hold at most one permanent effect at a time, persisted across restarts in SQLite.
- **True Persistence:** Permanent effects survive:
  - Death and respawning
  - Totem of Undying pops
  - Drinking Milk Buckets
  - Drinking Honey Bottles (even if the player's permanent effect is Poison)
  - `/effect clear` commands
  - Removal by other plugins
- **Vanilla-Friendly Temporary Potions:** Players can drink, splash, or receive normal temporary potions alongside their permanent effect. If a player gets a **stronger temporary potion of the same type**, the stronger potion takes over until it expires or is cleared—then their permanent effect automatically comes back.
- **Honey Bottle Compatibility:** If a player's permanent effect is **not** Poison, drinking a Honey Bottle clears temporary vanilla Poison exactly like vanilla Minecraft.
- **Full Brigadier Operator Commands:** `/orbital-potion add`, `/orbital-potion update`, `/orbital-potion delete`, and `/orbital-potion permremove` with client-side tab completion, strict level bounds (`1`–`256`), and online/offline/UUID player support.
- **Zero Bloat:** Reuses Paper's bundled SQLite JDBC driver, Gson, Adventure/MiniMessage, and Brigadier libraries—no shaded dependencies.

### Requirements

- **Minecraft Server:** Paper `1.21.11` (uses native `io.papermc.paper` APIs and `paper-plugin.yml`; not intended for legacy CraftBukkit/Spigot servers)
- **Java Runtime:** Java `21` or newer

### Installation

1. Download the latest `OrbitalPotions-<version>.jar` from the GitHub **Releases** page, or [build](#building-from-source--testing) it from source.
2. Place the JAR into your server's `plugins/` folder.
3. Start (or restart) your Paper `1.21.11` server.
4. On first startup, OrbitalPotions automatically creates:
   - `plugins/OrbitalPotions/potion-pool.json` — the random effect pool
   - `plugins/OrbitalPotions/players.db` — the SQLite database storing player assignments and the exclusion whitelist
5. Optionally edit `plugins/OrbitalPotions/potion-pool.json` and restart the server to apply changes to the pool.

> **Note:** Editing `potion-pool.json` only affects future automatic assignments (new players or non-whitelisted players without a valid effect). Players who already have a saved effect in `players.db` keep their assigned effect unless changed via `/orbital-potion add`, `/orbital-potion update`, `/orbital-potion delete`, or `/orbital-potion permremove`.

### Configuration (`potion-pool.json`)

The pool file is located at `plugins/OrbitalPotions/potion-pool.json` and expects a **top-level JSON array** of effect entries.

#### Default Generated Example

On first launch, the plugin generates a pool containing 12 survival-friendly effects starting with Swiftness (`minecraft:speed`, strength `1`) and Haste (`minecraft:haste`, strength `2`):

```json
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
```

*(The actual bundled default also includes Strength I, Jump Boost II, Regeneration I, Resistance I, Fire Resistance I, Water Breathing I, Night Vision I, Dolphin's Grace I, Slow Falling I, and Luck I.)*

#### Field Reference

| Field | Type | Required | Description |
| :--- | :--- | :---: | :--- |
| `name` | `string` | Yes | Human-readable display name shown to players when randomly assigned (must not be blank). |
| `effect` | `string` | Yes | Namespaced Minecraft mob effect ID (e.g. `minecraft:speed`, `minecraft:night_vision`). Case-insensitive; resolved against Paper's `MOB_EFFECT` registry. |
| `strength` | `integer` | Yes | Display level from **`1` to `256`**. Must be an exact JSON integer (floats like `1.5` or strings like `"2"` are rejected). Converted internally to Minecraft amplifier `strength - 1` (`0..255`). |

#### Validation Behavior

Invalid entries **never crash server startup**. When OrbitalPotions loads `potion-pool.json`:
- Any invalid entry (non-object element, blank `name`, unknown `effect` key, missing/non-integer `strength`, or `strength` outside `1..256`) logs a clear `WARNING` identifying the array index and reason, then skips that entry and continues loading the rest.
- Instant effects (such as `minecraft:instant_health` or `minecraft:instant_damage`) load with a `WARNING` noting they do not persist as timed HUD buffs.
- If the JSON file is malformed, not a top-level array, or contains zero valid entries, a warning/error is logged and the pool defaults to empty (no random effects are assigned until fixed).

#### Common Minecraft 1.21.11 Effect Keys

| Display Name | Registry Key | Notes |
| :--- | :--- | :--- |
| Speed | `minecraft:speed` | Faster movement |
| Haste | `minecraft:haste` | Faster mining & attack speed |
| Strength | `minecraft:strength` | Bonus melee damage |
| Jump Boost | `minecraft:jump_boost` | Higher jumps & reduced fall damage |
| Regeneration | `minecraft:regeneration` | Passive health recovery |
| Resistance | `minecraft:resistance` | Reduced incoming damage |
| Fire Resistance | `minecraft:fire_resistance` | Fire and lava immunity |
| Water Breathing | `minecraft:water_breathing` | Underwater breathing |
| Night Vision | `minecraft:night_vision` | Clear vision in darkness |
| Dolphin's Grace | `minecraft:dolphins_grace` | Fast swimming |
| Slow Falling | `minecraft:slow_falling` | No fall damage, slow descent |
| Luck | `minecraft:luck` | Improved loot table rolls |
| Health Boost | `minecraft:health_boost` | Extra maximum hearts |
| Saturation | `minecraft:saturation` | Continuous hunger restoration |
| Glowing | `minecraft:glowing` | Permanent outline visible through walls |
| Poison | `minecraft:poison` | Protected even against Honey Bottles |

### In-Game Mechanics

| Scenario | Behavior |
| :--- | :--- |
| **Join Check (No Effect)** | Checks `players.db` asynchronously on every join. If the player is **not** on the exclusion whitelist and has no valid effect (first join, after `/orbital-potion delete`, or if their stored effect key is unrecognized), picks a random entry from `potion-pool.json`, saves it, caches it, applies it with infinite duration (`∞`), and sends a welcome message. |
| **Whitelisted Join (`permremove`)** | If the player is on the `effect_whitelist`, joining never auto-assigns an effect and any stale infinite effect left over from an offline `permremove` is stripped once (without touching normal finite temporary potions). |
| **Returning Join** | Loads the player's existing record from `players.db`, caches it, and ensures the effect is active on the player. |
| **Visuals & HUD** | Applied with infinite duration (`PotionEffect.INFINITE_DURATION` / `-1`), `ambient = false`, `particles = true`, and `icon = true`. |
| **Death & Respawn** | Death clears effects normally; OrbitalPotions reapplies the player's permanent effect 1 tick after `PlayerRespawnEvent`. |
| **Totem of Undying** | Cancels clearing of the permanent effect and schedules a 1-tick post-resurrection verification restore on `EntityResurrectEvent`. |
| **Milk Bucket** | Clears all temporary potions as usual while preserving the player's permanent effect. |
| **Honey Bottle** | If the permanent effect is **not** Poison, Honey Bottles cure temporary vanilla Poison normally. If the permanent effect **is** Poison, the permanent Poison is preserved/restored. |
| **`/effect clear`** | Clears temporary effects as usual; the permanent effect is blocked from removal (or restored 1 tick later if temporarily overridden). |
| **Higher Temporary Potion** | Drinking/receiving a temporary potion of the same type with a **higher level** overrides the permanent effect while active. When the temporary potion expires or is cleared (by milk, honey, totem, or command), the permanent effect is restored 1 tick later. |
| **Weaker / Finite Same-Type Potion** | Weak or finite effects of the same type at or below the permanent effect's amplifier are prevented from downgrading or shortening the infinite permanent effect. |
| **Disconnect** | Player is immediately evicted from the in-memory online cache on `PlayerQuitEvent`. |

### Operator Commands

All `/orbital-potion` commands are registered via Paper's Brigadier API and are **restricted strictly to server operators** (`source.getSender().isOp()`). Non-OP players do not see or have access to `/orbital-potion`.

All arguments provide tab completion:
- `<effect>` — Registry-backed Minecraft mob effect keys (client-validated)
- `<level>` — Integer strictly bounded to `1`–`256`
- `<player>` — Required target; tab-completes online player names and known player names cached from both `player_effects` and `effect_whitelist` in `players.db` (also accepts raw UUIDs and cached offline player names)

#### Command Syntax

| Command | Description |
| :--- | :--- |
| `/orbital-potion add <effect> <level> <player>` | Assigns `<effect>` at `<level>` (`1`–`256`) as `<player>`'s permanent effect. Replaces any existing permanent effect (cap is 1) and automatically removes `<player>` from the exclusion whitelist if they were previously excluded by `permremove`. |
| `/orbital-potion update <effect> <level> <player>` | Updates `<player>`'s **existing** permanent effect to `<effect>` at `<level>` (`1`–`256`). Reports an error if the player has no permanent effect instead of silently adding one. |
| `/orbital-potion delete <effect> <player>` | Temporarily deletes `<player>`'s permanent effect (from SQLite, cache, and active effects if online) **only if it matches `<effect>`**. Does **not** whitelist the player, so they will automatically receive a new random effect from `potion-pool.json` on their next join. *(Note: no `<level>` argument.)* |
| `/orbital-potion permremove <player>` | Removes any permanent effect `<player>` has (if online, clears it immediately; if offline, clears any stale infinite instance on next join) and adds them to the persistent **exclusion whitelist** (`effect_whitelist`). They will never automatically receive a random effect on join until an operator explicitly grants one with `/orbital-potion add`. |

#### `delete` vs `permremove`

- Use **`/orbital-potion delete <effect> <player>`** when you want to strip a player's current effect and let them re-roll a new random effect from `potion-pool.json` the next time they join.
- Use **`/orbital-potion permremove <player>`** when you want a player to stay effect-free permanently across joins, until an operator explicitly runs `/orbital-potion add <effect> <level> <player>`.

#### Examples

```text
/orbital-potion add minecraft:speed 2 Steve
/orbital-potion update minecraft:haste 3 Steve
/orbital-potion delete minecraft:haste Steve
/orbital-potion permremove Steve
/orbital-potion add minecraft:night_vision 1 069a79f4-44e9-4726-a5be-fca90e38aaf5
```

All command responses are formatted using Adventure **MiniMessage** with safe placeholder substitution (`Placeholder.unparsed`).

### Troubleshooting & FAQ

- **A new or deleted player joined and didn't receive an effect.**
  First check whether they were added to the exclusion whitelist via `/orbital-potion permremove <player>` (assigning an effect with `/orbital-potion add` lifts the exclusion automatically). Otherwise, check console logs for `PoolManager` warnings—`potion-pool.json` may contain malformed JSON or zero valid entries.
- **I used `/orbital-potion add` on a player with a level outside `1`–`256`.**
  Brigadier rejects out-of-range values client-side and server-side before execution. Valid display levels are `1` through `256` (mapping to internal amplifiers `0` through `255`).
- **Can a player have two permanent effects?**
  No. The database schema enforces one row per `player_uuid` (`PRIMARY KEY`), and `/orbital-potion add` replaces any previous permanent effect.
- **Where is player data stored?**
  `plugins/OrbitalPotions/players.db` (SQLite database in WAL mode). Note that `players.db-wal` and `players.db-shm` companion files may appear while the server is running—this is normal for SQLite WAL mode. Back up the directory when the server is stopped or via SQLite's backup API.
- **Why does `/orbital-potion add` (or `permremove`) not find an offline player?**
  Name lookup checks online players first, then `Bukkit.getOfflinePlayerIfCached(name)` (Paper's usercache). For players no longer in the server's usercache, pass their UUID directly.

---

## Technical Documentation

### Architecture Overview

OrbitalPotions separates configuration loading, asynchronous persistence, effect state mutation, event interception, and Brigadier command handling into dedicated components wired together by `OrbitalPotionsPlugin`.

```mermaid
flowchart TD
    Main["OrbitalPotionsPlugin (JavaPlugin)"]
    Pool["PoolManager (potion-pool.json / Gson)"]
    Storage["StorageManager (SQLite WAL + Online Cache)"]
    Effect["EffectManager (Apply / Restore / Internal Guard)"]
    Listener["EffectListener (Lifecycle + Event Protection)"]
    Cmd["PotionCommand (Brigadier /orbital-potion)"]
    DB[("players.db (SQLite)")]
    Executor["OrbitalPotions-SQLite (Single-Thread Executor)"]
    Cache["ConcurrentHashMap<UUID, PermanentEffect>"]

    Main --> Pool
    Main --> Storage
    Main --> Effect
    Main --> Listener
    Main --> Cmd

    Listener --> Pool
    Listener --> Storage
    Listener --> Effect
    Cmd --> Storage
    Cmd --> Effect
    Effect --> Storage

    Storage --> Executor
    Storage --> Cache
    Executor --> DB
```

### Package & Class Breakdown

| Class | Responsibility |
| :--- | :--- |
| `com.zestiex.orbitalpotions.OrbitalPotionsPlugin` | Lifecycle wiring (`onEnable` / `onDisable`), graceful disable if SQLite initialization fails, Brigadier registration via `LifecycleEvents.COMMANDS`, and reload-safe loading (including whitelist handling) for already-online players. |
| `com.zestiex.orbitalpotions.model.PermanentEffect` | Immutable Java 21 `record` holding `(effectKey, effectType, strength)`. Enforces `1 <= strength <= 256`, exposes `amplifier()` (`strength - 1`), and constructs `PotionEffect(type, INFINITE_DURATION, amplifier, false, true, true)`. |
| `com.zestiex.orbitalpotions.model.PoolEntry` | Immutable `record` representing a validated `potion-pool.json` object `(name, effectKey, effectType, strength)` with conversion to `PermanentEffect`. |
| `com.zestiex.orbitalpotions.pool.PoolManager` | Generates default `potion-pool.json`, parses JSON via Gson `JsonParser`, validates field types strictly (including rejecting floating-point JSON tokens like `1.0` and `1.5`), resolves keys via `RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT)`, logs warnings for invalid/instant entries, and serves thread-safe random selection via `ThreadLocalRandom` over an immutable `volatile List<PoolEntry>` snapshot. |
| `com.zestiex.orbitalpotions.storage.StorageManager` | Manages SQLite JDBC lifecycle (`Class.forName("org.sqlite.JDBC")`), configures WAL pragmas, owns the dedicated `OrbitalPotions-SQLite` executor, keeps `player_effects` and `effect_whitelist` mutually exclusive via transactions (`inTransaction`), performs async CRUD (`loadOrAssignEffectAsync`, `saveEffectAsync`, `updateExistingEffectAsync`, `permRemovePlayerAsync`, `isWhitelistedAsync`, `deleteMatchingEffectAsync`, `loadEffectAsync`), maintains `ConcurrentHashMap<UUID, PermanentEffect>` for online players, and caches `knownPlayerNames` from both tables in memory for disk-free tab completion. |
| `com.zestiex.orbitalpotions.effect.EffectManager` | Centralizes mutation and verification of active `PotionEffect`s on players. Guards plugin-initiated removals/applications with `internalModifications` (`ConcurrentHashMap.newKeySet()`) inside `try/finally` so self-updates bypass cancellation. Includes `removeInfiniteEffect` so offline `permremove` cleanup only removes infinite instances, preserves higher-amplifier temporary potions, and schedules 1-tick restoration tasks. |
| `com.zestiex.orbitalpotions.listener.EffectListener` | Handles `PlayerJoinEvent`, `PlayerQuitEvent`, `PlayerRespawnEvent`, `EntityResurrectEvent`, and `EntityPotionEffectEvent`. Respects the exclusion whitelist on join (clearing stale infinite effects once without assigning a new effect), protects only the player's cached permanent effect type while keeping unrelated effects vanilla, avoids cancelling `Cause.EXPIRATION`, and handles temporary higher-level overrides cleanly. |
| `com.zestiex.orbitalpotions.command.PotionCommand` | Constructs the OP-only `/orbital-potion` Brigadier tree (`ROOT_COMMAND = "orbital-potion"`) with `add`, `update`, `delete`, and `permremove` using `ArgumentTypes.resource(RegistryKey.MOB_EFFECT)` and `IntegerArgumentType.integer(1, 256)`. Resolves players via exact online lookup, UUID parse, and `Bukkit.getOfflinePlayerIfCached`. Sends MiniMessage feedback with `Placeholder.unparsed`. |

### Threading, Async I/O & Concurrency Model

- **Zero Main-Thread Database I/O:** Every SQLite query and write runs asynchronously on a dedicated single-threaded executor named `OrbitalPotions-SQLite`, returning `CompletableFuture`s.
- **Causal Ordering & Zero Lock Contention:** Using a single writer thread guarantees sequential execution of overlapping requests (for example, rapid `/orbital-potion add` followed by `/orbital-potion delete` or `/orbital-potion permremove`) and avoids SQLite `SQLITE_BUSY` contention.
- **Fast-Lookup Online Cache:** `EntityPotionEffectEvent` and other hot-path listeners only read `ConcurrentHashMap<UUID, PermanentEffect>` in memory—no DB lookups occur during gameplay events.
- **Main-Thread Re-entry Safety:** All Bukkit/Paper entity and player API mutations happen back on the server main thread via `Bukkit.getScheduler().runTask(...)` / `runTaskLater(...)`, guarded by `plugin.isEnabled()` to prevent `IllegalPluginAccessException` during shutdown.
- **Fast Join/Quit Race Guard:** After an async `loadOrAssignEffectAsync` completes on join, the main-thread callback re-checks `player.isOnline()`. If the player disconnected while SQLite was reading, the cache entry is evicted immediately instead of leaking.
- **Graceful Shutdown:** `StorageManager.shutdown()` stops accepting new tasks, awaits up to 5 seconds for in-flight DB writes to flush, forces shutdown only on timeout, closes the JDBC connection under `connectionLock`, and clears in-memory caches.

### Database Schema & Storage Design

Database file: `plugins/OrbitalPotions/players.db`

```sql
CREATE TABLE IF NOT EXISTS player_effects (
    player_uuid TEXT PRIMARY KEY NOT NULL,
    player_name TEXT,
    effect_key  TEXT NOT NULL,
    strength    INTEGER NOT NULL CHECK (strength >= 1 AND strength <= 256),
    updated_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS effect_whitelist (
    player_uuid        TEXT PRIMARY KEY NOT NULL,
    player_name        TEXT,
    removed_effect_key TEXT,
    added_at           INTEGER NOT NULL
);
```

SQLite connection pragmas applied on initialization:

```sql
PRAGMA journal_mode=WAL;
PRAGMA synchronous=NORMAL;
PRAGMA busy_timeout=5000;
```

- **Mutual Exclusivity:** `permRemovePlayerAsync` atomically deletes from `player_effects` and upserts into `effect_whitelist` inside a single SQLite transaction. `saveEffectAsync` (and defensively `updateExistingEffectAsync`) removes any row from `effect_whitelist` in the same transaction when setting an effect.
- **Offline `permremove` Cleanup:** `effect_whitelist.removed_effect_key` stores the effect key removed from `player_effects` so if the player was offline during `/orbital-potion permremove`, their next join resolves and strips any stale infinite instance saved in vanilla `playerdata` (via `EffectManager.removeInfiniteEffect`) and then clears `removed_effect_key` to `NULL`.
- **Paper Isolated Classloader Compatibility:** `StorageManager.initialize()` explicitly calls `Class.forName("org.sqlite.JDBC")` prior to `DriverManager.getConnection(...)` so Paper's isolated plugin classloader registers the bundled SQLite driver cleanly without shading `sqlite-jdbc` into the plugin JAR.
- **Resilient Unknown Effect Handling:** If a previously stored `effect_key` is later unrecognized by the server's registry, `loadOrAssignEffectAsync` logs a warning and automatically replaces it with a new valid entry from `potion-pool.json` (unless the player is whitelisted).

### Event Protection State Machine

| Event | Priority | Behavior |
| :--- | :--- | :--- |
| `PlayerJoinEvent` | `MONITOR` | Async `loadOrAssignEffectAsync`; on main thread verifies `player.isOnline()`. If whitelisted, evicts cache and clears any pending stale infinite effect (`removeInfiniteEffect`). Otherwise caches the existing or newly assigned effect, calls `ensurePermanentEffect`, and sends a welcome message if newly assigned. |
| `PlayerQuitEvent` | `MONITOR` | Immediately evicts player UUID from `onlineCache`. |
| `PlayerRespawnEvent` | `MONITOR` | Schedules `ensurePermanentEffect(player)` 1 tick later so entity state is initialized. |
| `EntityResurrectEvent` | `MONITOR` (`ignoreCancelled = true`) | For players with a cached effect, schedules `ensurePermanentEffect(player)` 1 tick later. |
| `EntityPotionEffectEvent` | `HIGHEST` (`ignoreCancelled = true`) | See decision matrix below. |

#### `EntityPotionEffectEvent` Decision Matrix

1. Skip non-players, players currently inside `EffectManager.internalModifications`, players without a cached effect, or events where `getModifiedType()` does not match the player's permanent effect type. *(This guarantees Honey Bottles clear vanilla Poison whenever the player's permanent effect is not Poison.)*
2. **`Action.REMOVED` or `Action.CLEARED`:**
   - `Cause.DEATH`: Do nothing (handled on `PlayerRespawnEvent` + 1 tick).
   - `Cause.EXPIRATION`: **Never cancel** (cancelling expiration events causes infinite expiration tick loops / NMS collection mutation issues). Schedule `ensurePermanentEffect` 1 tick later.
   - `Cause.MILK`, `Cause.TOTEM`, `Cause.COMMAND`, `Cause.PLUGIN`, `Cause.FOOD`, `Cause.UNKNOWN`:
     - If `oldEffect` matches the permanent instance (`type`, `isInfinite()`, `amplifier`): **cancel the event** (and schedule a 1-tick restore if visual flags like `ambient`/`particles`/`icon` differed).
     - Otherwise (e.g., a higher-level temporary override was cleared): allow the event to clear the temporary effect and schedule a 1-tick restore of the permanent effect.
3. **`Action.CHANGED`:**
   - If `cause == Cause.EXPIRATION` and `newEffect` is weaker or finite compared to permanent: schedule 1-tick restore; never cancel.
   - If `newEffect.getAmplifier() > permanent.amplifier()`: allow the event so stronger temporary potions work normally.
   - If `event.isOverride()` and `newEffect` is weaker or finite compared to permanent: **cancel the event** to protect the infinite permanent effect from downgrade or finite replacement.

### Paper 1.21.11 API Integration

- **Plugin Descriptor:** Uses `paper-plugin.yml` (`api-version: '1.21.11'`) with no legacy `plugin.yml` or `commands:` section.
- **Command Registration:** Registers `/orbital-potion` using `getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, ...)`.
- **Registry Argument & Lookup:** Uses `ArgumentTypes.resource(RegistryKey.MOB_EFFECT)` in Brigadier for native client-side completions/validation, and `RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT)` with Adventure `Key` for `potion-pool.json` parsing.
- **Adventure Messaging:** Uses `MiniMessage` with `Placeholder.unparsed(...)` across welcome and command feedback messages to prevent accidental tag injection.
- **Offline Player Resolution:** Prefers `Bukkit.getPlayerExact`, falls back to UUID parsing (`Bukkit.getPlayer` / `Bukkit.getOfflinePlayer`), then `Bukkit.getOfflinePlayerIfCached` (never performs blocking Mojang HTTP lookups on the main thread).
- **Zero Shaded Runtime Dependencies:** `paper-api:1.21.11-R0.1-SNAPSHOT` is declared `compileOnly`; the compiled plugin JAR contains only OrbitalPotions classes, `paper-plugin.yml`, and `potion-pool.json`.

### Building from Source & Testing

Requires **Java 21**. The repository includes the Gradle wrapper (`./gradlew`).

```bash
./gradlew build
```

The compiled plugin JAR is written to:

```text
build/libs/OrbitalPotions-1.0.0.jar
```

Compilation enables `-Xlint:deprecation` targeting Java release `21` and executes the JUnit 5 test suite:
- `PermanentEffectTest` — strength bounds (`1..256`), amplifier conversion (`0..255`), and `PotionEffect` flags.
- `PoolManagerTest` — default `potion-pool.json` generation, strict validation, warning logging for invalid/instant entries, and malformed JSON resilience.
- `StorageManagerTest` — real SQLite integration tests in `@TempDir` covering first-join assignment vs. repeat join, automatic reassignment after `delete`, `permremove` exclusion whitelist + one-shot `effectToClear` + atomic re-add removal, `save`/`replace`, `update` error-on-missing, `delete` existence/mismatch checks, reopen persistence of both tables, and cache eviction.
- `EffectListenerTest` — Mockito verification of `PlayerJoinEvent` auto-assign and whitelist skip (clearing only stale infinite effects), `MILK`, `TOTEM`, `COMMAND`, `PLUGIN`, `FOOD` (Honey Bottle with/without permanent Poison), `DEATH`, `EXPIRATION` non-cancellation + 1-tick restore, temporary higher-level overrides, weaker/finite `Action.CHANGED` cancellation, respawn/resurrect scheduling, internal modification bypass, and quit cache eviction.
- `PotionCommandTest` — verifies `PotionCommand.ROOT_COMMAND` is `"orbital-potion"`.

### Releasing

OrbitalPotions includes an automated GitHub Actions workflow ([`.github/workflows/release.yml`](.github/workflows/release.yml)) that builds with Java 21, runs the full test suite, verifies the plugin JAR exists, and publishes a GitHub Release with the built artifact attached, compatibility/installation notes, and auto-generated changelog notes (`--generate-notes`).

The default project version is stored in [`gradle.properties`](gradle.properties) (currently `version=1.0.0`).

#### Option 1: Push a Version Tag (`v*`)

1. Update `version=` in `gradle.properties` and commit the change to `main`.
2. Create and push a Git tag starting with `v` followed by a digit (for example, `v1.0.0` or `v1.1.0-rc.1`):

```bash
git tag v1.0.0
git push origin v1.0.0
```

#### Option 2: Manual Workflow Dispatch

1. Open the repository on GitHub and go to **Actions → Release → Run workflow**.
2. Choose the branch to build from.
3. Configure the optional inputs:
   - **`tag`** *(string, optional)*: Override the release tag. If left empty, it defaults to `v<version>` read from `gradle.properties`. Must match `^v[0-9]`.
   - **`prerelease`** *(boolean, optional, default `false`)*: Mark the published GitHub Release as a prerelease.
4. Click **Run workflow**. Manual runs pass `--target "${GITHUB_SHA}"` so the created tag points to the exact commit built.

### Project Layout

```text
OrbitalPotions/
├── .github/workflows/
│   └── release.yml
├── build.gradle.kts
├── gradle.properties
├── settings.gradle.kts
├── gradlew / gradlew.bat
├── gradle/wrapper/
├── AGENTS.md
├── README.md
└── src/
    ├── main/
    │   ├── java/com/zestiex/orbitalpotions/
    │   │   ├── OrbitalPotionsPlugin.java
    │   │   ├── command/PotionCommand.java
    │   │   ├── effect/EffectManager.java
    │   │   ├── listener/EffectListener.java
    │   │   ├── model/PermanentEffect.java
    │   │   ├── model/PoolEntry.java
    │   │   ├── pool/PoolManager.java
    │   │   └── storage/StorageManager.java
    │   └── resources/
    │       ├── paper-plugin.yml
    │       └── potion-pool.json
    └── test/
        ├── java/com/zestiex/orbitalpotions/
        │   ├── TestRegistryAccess.java
        │   ├── command/PotionCommandTest.java
        │   ├── listener/EffectListenerTest.java
        │   ├── model/PermanentEffectTest.java
        │   ├── pool/PoolManagerTest.java
        │   └── storage/StorageManagerTest.java
        └── resources/
            └── META-INF/services/
                └── io.papermc.paper.registry.RegistryAccess
```
