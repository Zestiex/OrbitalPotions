# AGENTS.md — OrbitalPotions Codebase Map

Quick-orientation guide for AI coding agents working in `OrbitalPotions`. Use this map to jump straight to the exact file and line range instead of reading the whole repository (~3,400 LOC across source, tests, build, and workflow files).

## Project Snapshot

- **What it is:** Paper `1.21.11` Minecraft plugin (Java 21, Gradle Kotlin DSL) that checks players on every join and assigns one permanent potion effect randomly from `potion-pool.json` if they lack a valid effect and are not on the `effect_whitelist`, persists assignments and exclusions in SQLite (`players.db`), protects permanent effects from removal (death, totems, milk, honey, `/effect clear`, plugins, weaker overrides), and exposes OP-only `/orbital-potion` Brigadier commands (`add`, `update`, `delete`, `permremove`).
- **Package root:** `com.zestiex.orbitalpotions`
- **Plugin descriptor:** `src/main/resources/paper-plugin.yml` (`api-version: '1.21.11'`, no `plugin.yml`, no `commands:` block)
- **Version source of truth:** `gradle.properties` (`version=1.0.0`) — supports `-Pversion=<ver>` CLI overrides
- **Runtime dependencies:** **None shaded.** `paper-api:1.21.11-R0.1-SNAPSHOT` is `compileOnly`; Gson, SQLite JDBC, Adventure/MiniMessage, and Brigadier are provided by Paper at runtime.

## Common Commands

```bash
./gradlew build --no-daemon                     # Compile (Java 21, -Xlint:deprecation), run 25 JUnit 5 tests, package JAR
./gradlew build --no-daemon -Pversion=1.0.1     # Build with an overridden version (updates paper-plugin.yml & JAR name)
./gradlew test --no-daemon                      # Run unit tests only
```

Output JAR: `build/libs/OrbitalPotions-<version>.jar`

## Complete File Map

### Build, CI & Config

| Path | Lines | Purpose |
| :--- | ---: | :--- |
| `gradle.properties` | 1 | Default project version (`version=1.0.0`). |
| `settings.gradle.kts` | 1 | Root project name (`OrbitalPotions`). |
| `build.gradle.kts` | 47 | Java 21 toolchain, Paper repo, `compileOnly` Paper API, JUnit 5/Mockito/SQLite test deps, `processResources` expansion of `${version}` into `paper-plugin.yml`, `-Xlint:deprecation`, `-XX:+EnableDynamicAgentLoading`. |
| `.github/workflows/release.yml` | 150 | Automated release on `push.tags: ['v*']` or `workflow_dispatch` (`tag`, `prerelease` inputs). Uses `env:` for all `${{ ... }}` values, validates `^v[0-9]`, builds/tests, attaches JAR, publishes via `gh release create --generate-notes`. |
| `README.md` | 403 | End-user and technical documentation, `/orbital-potion` command reference (including `delete` vs `permremove`), and release instructions. |
| `src/main/resources/paper-plugin.yml` | 7 | Paper plugin descriptor (`name`, `version: '${version}'`, `main`, `api-version: '1.21.11'`, `authors`). |
| `src/main/resources/potion-pool.json` | 62 | Default 12-entry JSON pool copied to `plugins/OrbitalPotions/potion-pool.json` on first startup. |

### Main Source (`src/main/java/com/zestiex/orbitalpotions/`)

| Path | Lines | Purpose | Key Symbols & Line Numbers |
| :--- | ---: | :--- | :--- |
| `OrbitalPotionsPlugin.java` | 107 | Plugin lifecycle entrypoint; wires managers, listener, Brigadier command, and reload-safe online player loading (including exclusion whitelist handling). | `onEnable()` **L27**, `onDisable()` **L60**, `loadAlreadyOnlinePlayers()` **L70** |
| `model/PermanentEffect.java` | 65 | Immutable record `(effectKey, effectType, strength)` enforcing `1..256` → amplifier `0..255` and building infinite `PotionEffect`. | `record PermanentEffect` **L16**, `amplifier()` **L40**, `toPotionEffect()` **L47**, `of(...)` **L61** |
| `model/PoolEntry.java` | 46 | Immutable record `(name, effectKey, effectType, strength)` for validated JSON pool entries. | `record PoolEntry` **L16**, `toPermanentEffect()` **L43** |
| `pool/PoolManager.java` | 297 | Generates default `potion-pool.json`, parses via Gson, validates fields strictly (rejects floats like `1.0`/`1.5`), resolves keys via `RegistryKey.MOB_EFFECT`, logs warnings without crashing, serves random selection over `volatile List<PoolEntry>`. | `load()` **L83**, `writeDefaultPoolFile()` **L140**, `parseEntry(...)` **L151**, `extractNonBlankString(...)` **L195**, `extractStrictStrength(...)` **L214**, `pickRandom()` **L246**, `getEntries()` **L255**, `getPoolSize()` **L259**, `findDisplayName(...)` **L266**, `getPoolFile()` **L276**, `resolveMobEffect(...)` **L283** |
| `storage/StorageManager.java` | 704 | Async SQLite persistence (`players.db`, WAL mode, `busy_timeout=5000`) on dedicated single-threaded executor `OrbitalPotions-SQLite`, keeping `player_effects` and `effect_whitelist` mutually exclusive via transactions, plus `ConcurrentHashMap<UUID, PermanentEffect>` online cache and `knownPlayerNames` map preloaded from both tables. | `initialize()` **L148**, `shutdown()` **L198**, `loadOrAssignEffectAsync(...)` **L260**, `saveEffectAsync(...)` **L344**, `updateExistingEffectAsync(...)` **L384**, `permRemovePlayerAsync(...)` **L427**, `isWhitelistedAsync(...)` **L468**, `deleteMatchingEffectAsync(...)` **L476**, `loadEffectAsync(...)` **L506**, `preloadPlayerNames(...)` **L517**, `inTransaction(...)` **L534**, `selectRow(...)` **L553**, `selectWhitelistRow(...)` **L565**, `deleteWhitelistRow(...)` **L577**, `resolveRow(...)` **L584**, `resolveRowQuiet(...)` **L595**, `getCachedEffect(...)` **L613**, `cacheEffect(...)` **L617**, `evictCache(...)` **L623**, `getKnownPlayerNames()` **L627**, `recordKnownPlayerName(...)` **L631**, `getDatabasePath()` **L638**, result records/enum **L647–L703** |
| `effect/EffectManager.java` | 184 | Mutates/verifies active `PotionEffect`s on players; tracks `internalModifications` so plugin-initiated changes bypass self-cancellation; removes only infinite instances on offline `permremove` join cleanup; preserves stronger temporary potions; schedules 1-tick restores. | `isInternalModification(...)` **L48**, `isPermanentEffectInstance(...)` **L55**, `isExactPermanentMatch(...)` **L69**, `ensurePermanentEffect(...)` **L83**, `applyAssignedEffect(...)` **L117**, `removePermanentEffect(...)` **L139**, `removeInfiniteEffect(...)` **L151**, `scheduleRestore(...)` **L165**, `clearState()` **L172**, `runAsInternal(...)` **L176** |
| `listener/EffectListener.java` | 239 | Handles player lifecycle (auto-assign missing effect on join unless whitelisted, clear pending stale infinite effect for whitelisted joins) and guards permanent effects against removal/downgrade while leaving unrelated effects (e.g. Honey Bottle clearing vanilla Poison when permanent effect isn't Poison) untouched. | `PROTECTED_REMOVAL_CAUSES` **L40**, `onPlayerJoin(...)` **L83**, `onPlayerQuit(...)` **L138**, `onPlayerRespawn(...)` **L143**, `onEntityResurrect(...)` **L151**, `onEntityPotionEffect(...)` **L159**, `isWeakerOrFinite(...)` **L235** |
| `command/PotionCommand.java` | 383 | OP-only Brigadier `/orbital-potion` command (`add`, `update`, `delete`, `permremove`) registered via `LifecycleEvents.COMMANDS`, using `ArgumentTypes.resource(RegistryKey.MOB_EFFECT)`, `IntegerArgumentType(1, 256)`, online/UUID/`getOfflinePlayerIfCached` resolution, and MiniMessage feedback. | `ROOT_COMMAND` **L43**, `build()` **L65**, `executeAdd(...)` **L94**, `executeUpdate(...)` **L151**, `executeDelete(...)` **L197**, `executePermRemove(...)` **L225**, `handleDeleteResult(...)` **L272**, `suggestPlayers(...)` **L307**, `resolveTarget(...)` **L327**, `runOnMainThread(...)` **L359**, `sendSuccess(...)` **L365**, `sendError(...)` **L373**, `record TargetPlayer` **L381** |

### Tests (`src/test/`)

| Path | Lines | Tests | What It Covers |
| :--- | ---: | ---: | :--- |
| `java/com/zestiex/orbitalpotions/TestRegistryAccess.java` | 253 | — | Test-only `RegistryAccess` stub with lazy holder classes and `get`+`putIfAbsent` so `PotionEffectType` initializes outside a Paper server. |
| `resources/META-INF/services/io.papermc.paper.registry.RegistryAccess` | 1 | — | Registers `TestRegistryAccess` via `ServiceLoader` for tests only (excluded from release JAR). |
| `java/com/zestiex/orbitalpotions/command/PotionCommandTest.java` | 13 | 1 | Verifies `PotionCommand.ROOT_COMMAND` is `"orbital-potion"`. |
| `java/com/zestiex/orbitalpotions/model/PermanentEffectTest.java` | 56 | 3 | `1..256` bounds, amplifier conversion, `INFINITE_DURATION` + visual flags, null/blank rejection. |
| `java/com/zestiex/orbitalpotions/pool/PoolManagerTest.java` | 140 | 3 | Default file generation, invalid/instant entry warnings, malformed JSON & non-array root handling. |
| `java/com/zestiex/orbitalpotions/storage/StorageManagerTest.java` | 293 | 7 | Real SQLite in `@TempDir`: first-join assign vs. repeat join, reassign on join after `delete`, `permremove` exclusion whitelist + one-shot `effectToClear` + atomic re-add removal + whitelist persistence across reopen, `save`/replace, `update` only-if-existing, `delete` match/mismatch/missing, reopen persistence & cache eviction. |
| `java/com/zestiex/orbitalpotions/listener/EffectListenerTest.java` | 335 | 11 | `PlayerJoinEvent` auto-assign when missing and whitelist skip (clears only stale infinite effect, leaves finite temp potion intact), protected causes (`MILK`, `TOTEM`, `COMMAND`, `PLUGIN`), Honey Bottle (`FOOD`) with/without permanent Poison, higher temporary override + non-cancelling `EXPIRATION` restore, weaker/finite `Action.CHANGED` cancel, `DEATH` ignored + respawn/resurrect 1-tick restore, internal bypass, quit cache eviction. |

## Critical Invariants & Gotchas

1. **SQLite JDBC under Paper's isolated classloader:** `StorageManager.initialize()` explicitly calls `Class.forName("org.sqlite.JDBC")` before `DriverManager.getConnection(...)`. Do not remove it or shade `sqlite-jdbc`.
2. **Single-threaded async DB & transactional mutual exclusivity:** All SQLite reads/writes run on `OrbitalPotions-SQLite` (`Executors.newSingleThreadExecutor`). `player_effects` and `effect_whitelist` are kept mutually exclusive via `inTransaction(...)`: `permRemovePlayerAsync` deletes from `player_effects` and upserts `effect_whitelist`; `saveEffectAsync` (and defensively `updateExistingEffectAsync`) deletes from `effect_whitelist`. Gameplay listeners read only `onlineCache` (`ConcurrentHashMap`).
3. **Never cancel `Cause.EXPIRATION`:** In `EffectListener.onEntityPotionEffect`, cancelling `EXPIRATION` causes infinite expiration tick loops / NMS iterator issues. Always schedule a 1-tick restore via `effectManager.scheduleRestore(player, 1L)`.
4. **Internal modification bypass:** Always mutate player potion effects through `EffectManager` (`runAsInternal` wraps `internalModifications` in `try/finally`) so `/orbital-potion update`, `/orbital-potion delete`, `/orbital-potion permremove`, and offline cleanup are not cancelled by `EffectListener` (`Cause.PLUGIN`).
5. **Safe offline `permremove` cleanup:** `effect_whitelist.removed_effect_key` stores the removed effect key so the player's next join can strip any stale infinite effect saved in vanilla `playerdata` via `EffectManager.removeInfiniteEffect` (which checks `active.isInfinite()` so finite temporary potions are untouched), then clears `removed_effect_key` to `NULL`.
6. **Fast join/quit cache leak guard:** Async join callbacks re-check `player.isOnline()` on the main thread before inserting into `onlineCache`; all scheduler hops guard with `plugin.isEnabled()`.
7. **Honey Bottle behavior:** `EffectListener` returns early if `!event.getModifiedType().equals(permanent.effectType())`. That preserves vanilla Honey Bottle Poison curing whenever the permanent effect is not Poison, while protecting permanent Poison.
8. **GitHub Actions security:** Keep all `${{ ... }}` expressions out of `run:` blocks in `.github/workflows/release.yml` (pass via `env:` instead).
9. **Test class initialization trap:** In `TestRegistryAccess`, keep `EmptyRegistryHolder` / `MobEffectRegistryHolder` lazy and use `get`+`putIfAbsent` (not `computeIfAbsent`) to avoid `Registry.<clinit>()` re-entrancy.

## Quick Edit Guide ("Where Do I Go For…")

| Task | File(s) & Location |
| :--- | :--- |
| Change default pool entries | `src/main/resources/potion-pool.json` (+ fallback JSON string in `PoolManager.java` L42–L55) |
| Change JSON validation rules | `PoolManager.java` (`parseEntry` L151, `extractNonBlankString` L195, `extractStrictStrength` L214) |
| Change effect visuals (`ambient`/`particles`/`icon`/duration) | `PermanentEffect.java` (`toPotionEffect` L47) and `EffectManager.java` (`isExactPermanentMatch` L69) |
| Change protected removal causes or override rules | `EffectListener.java` (`PROTECTED_REMOVAL_CAUSES` L40, `onEntityPotionEffect` L159) |
| Change respawn / totem restore delay | `EffectListener.java` (`onPlayerRespawn` L143, `onEntityResurrect` L151) |
| Change join check or whitelist handling | `StorageManager.java` (`loadOrAssignEffectAsync` L260, `permRemovePlayerAsync` L427), `EffectListener.java` (`onPlayerJoin` L83), `OrbitalPotionsPlugin.java` (`loadAlreadyOnlinePlayers` L70) |
| Change SQLite schema or queries | `StorageManager.java` (SQL constants L43–L115, CRUD methods L260–L515) |
| Add/modify `/orbital-potion` subcommands, permissions, or messages | `PotionCommand.java` (`ROOT_COMMAND` L43, `build` L65, handlers L94–L305, messages L365–L379) |
| Change welcome message on assignment | `EffectListener.java` (`onPlayerJoin` L121–L132) |
| Bump release version or change release notes | `gradle.properties` (L1) and `.github/workflows/release.yml` (L120–L132) |
| Add unit tests needing `PotionEffectType` | Use `TestRegistryAccess.effectType("minecraft:...")` (do not `Mockito.mock(PotionEffectType.class)`) |

## SQLite Schema (`players.db`)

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

Pragmas: `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`.
