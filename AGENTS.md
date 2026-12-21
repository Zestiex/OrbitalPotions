# AGENTS.md — OrbitalPotions Codebase Map

Quick-orientation guide for AI coding agents working in `OrbitalPotions`. Use this map to jump straight to the exact file and line range instead of reading the whole repository (~2,900 LOC across source, tests, build, and workflow files).

## Project Snapshot

- **What it is:** Paper `1.21.11` Minecraft plugin (Java 21, Gradle Kotlin DSL) that assigns each player one permanent potion effect randomly from `potion-pool.json` on first join, persists it in SQLite (`players.db`), protects it from removal (death, totems, milk, honey, `/effect clear`, plugins, weaker overrides), and exposes OP-only `/potion` Brigadier commands.
- **Package root:** `com.zestiex.orbitalpotions`
- **Plugin descriptor:** `src/main/resources/paper-plugin.yml` (`api-version: '1.21.11'`, no `plugin.yml`, no `commands:` block)
- **Version source of truth:** `gradle.properties` (`version=1.0.0`) — supports `-Pversion=<ver>` CLI overrides
- **Runtime dependencies:** **None shaded.** `paper-api:1.21.11-R0.1-SNAPSHOT` is `compileOnly`; Gson, SQLite JDBC, Adventure/MiniMessage, and Brigadier are provided by Paper at runtime.

## Common Commands

```bash
./gradlew build --no-daemon                     # Compile (Java 21, -Xlint:deprecation), run 20 JUnit 5 tests, package JAR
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
| `README.md` | 382 | End-user and technical documentation plus release instructions. |
| `src/main/resources/paper-plugin.yml` | 7 | Paper plugin descriptor (`name`, `version: '${version}'`, `main`, `api-version: '1.21.11'`, `authors`). |
| `src/main/resources/potion-pool.json` | 62 | Default 12-entry JSON pool copied to `plugins/OrbitalPotions/potion-pool.json` on first startup. |

### Main Source (`src/main/java/com/zestiex/orbitalpotions/`)

| Path | Lines | Purpose | Key Symbols & Line Numbers |
| :--- | ---: | :--- | :--- |
| `OrbitalPotionsPlugin.java` | 100 | Plugin lifecycle entrypoint; wires managers, listener, Brigadier command, and reload-safe online player loading. | `onEnable()` **L27**, `onDisable()` **L60**, `loadAlreadyOnlinePlayers()` **L70** |
| `model/PermanentEffect.java` | 65 | Immutable record `(effectKey, effectType, strength)` enforcing `1..256` → amplifier `0..255` and building infinite `PotionEffect`. | `record PermanentEffect` **L16**, `amplifier()` **L40**, `toPotionEffect()` **L47**, `of(...)` **L61** |
| `model/PoolEntry.java` | 46 | Immutable record `(name, effectKey, effectType, strength)` for validated JSON pool entries. | `record PoolEntry` **L16**, `toPermanentEffect()` **L43** |
| `pool/PoolManager.java` | 297 | Generates default `potion-pool.json`, parses via Gson, validates fields strictly (rejects floats like `1.0`/`1.5`), resolves keys via `RegistryKey.MOB_EFFECT`, logs warnings without crashing, serves random selection over `volatile List<PoolEntry>`. | `load()` **L83**, `writeDefaultPoolFile()` **L140**, `parseEntry(...)` **L151**, `extractNonBlankString(...)` **L195**, `extractStrictStrength(...)` **L214**, `pickRandom()` **L246**, `getEntries()` **L255**, `getPoolSize()` **L259**, `findDisplayName(...)` **L266**, `getPoolFile()` **L276**, `resolveMobEffect(...)` **L283** |
| `storage/StorageManager.java` | 514 | Async SQLite persistence (`players.db`, WAL mode, `busy_timeout=5000`) on dedicated single-threaded executor `OrbitalPotions-SQLite` + `ConcurrentHashMap<UUID, PermanentEffect>` online cache + in-memory `knownPlayerNames` map for offline tab completion. | `initialize()` **L118**, `shutdown()` **L178**, `loadOrAssignEffectAsync(...)` **L239**, `saveEffectAsync(...)` **L290**, `updateExistingEffectAsync(...)` **L324**, `deleteMatchingEffectAsync(...)` **L360**, `loadEffectAsync(...)` **L390**, `selectRow(...)` **L401**, `resolveRow(...)` **L413**, `resolveRowQuiet(...)` **L424**, `getCachedEffect(...)` **L442**, `cacheEffect(...)` **L446**, `evictCache(...)` **L452**, `getKnownPlayerNames()` **L456**, `recordKnownPlayerName(...)` **L460**, `getDatabasePath()` **L467**, result records/enum **L476–L513** |
| `effect/EffectManager.java` | 169 | Mutates/verifies active `PotionEffect`s on players; tracks `internalModifications` so plugin-initiated changes bypass self-cancellation; preserves stronger temporary potions; schedules 1-tick restores. | `isInternalModification(...)` **L48**, `isPermanentEffectInstance(...)` **L55**, `isExactPermanentMatch(...)` **L69**, `ensurePermanentEffect(...)` **L83**, `applyAssignedEffect(...)` **L117**, `removePermanentEffect(...)` **L139**, `scheduleRestore(...)` **L150**, `clearState()` **L157**, `runAsInternal(...)` **L161** |
| `listener/EffectListener.java` | 231 | Handles player lifecycle and guards permanent effects against removal/downgrade while leaving unrelated effects (e.g. Honey Bottle clearing vanilla Poison when permanent effect isn't Poison) untouched. | `PROTECTED_REMOVAL_CAUSES` **L40**, `onPlayerJoin(...)` **L83**, `onPlayerQuit(...)` **L130**, `onPlayerRespawn(...)` **L135**, `onEntityResurrect(...)` **L143**, `onEntityPotionEffect(...)` **L151**, `isWeakerOrFinite(...)` **L227** |
| `command/PotionCommand.java` | 322 | OP-only Brigadier `/potion` command (`add`, `update`, `delete`) registered via `LifecycleEvents.COMMANDS`, using `ArgumentTypes.resource(RegistryKey.MOB_EFFECT)`, `IntegerArgumentType(1, 256)`, online/UUID/`getOfflinePlayerIfCached` resolution, and MiniMessage feedback. | `build()` **L62**, `executeAdd(...)` **L87**, `executeUpdate(...)` **L137**, `executeDelete(...)` **L183**, `handleDeleteResult(...)` **L211**, `suggestPlayers(...)` **L246**, `resolveTarget(...)` **L266**, `runOnMainThread(...)` **L298**, `sendSuccess(...)` **L304**, `sendError(...)` **L312**, `record TargetPlayer` **L320** |

### Tests (`src/test/`)

| Path | Lines | Tests | What It Covers |
| :--- | ---: | ---: | :--- |
| `java/com/zestiex/orbitalpotions/TestRegistryAccess.java` | 253 | — | Test-only `RegistryAccess` stub with lazy holder classes and `get`+`putIfAbsent` so `PotionEffectType` initializes outside a Paper server. |
| `resources/META-INF/services/io.papermc.paper.registry.RegistryAccess` | 1 | — | Registers `TestRegistryAccess` via `ServiceLoader` for tests only (excluded from release JAR). |
| `java/com/zestiex/orbitalpotions/model/PermanentEffectTest.java` | 56 | 3 | `1..256` bounds, amplifier conversion, `INFINITE_DURATION` + visual flags, null/blank rejection. |
| `java/com/zestiex/orbitalpotions/pool/PoolManagerTest.java` | 140 | 3 | Default file generation, invalid/instant entry warnings, malformed JSON & non-array root handling. |
| `java/com/zestiex/orbitalpotions/storage/StorageManagerTest.java` | 185 | 5 | Real SQLite in `@TempDir`: first-join assign vs. repeat join, `save`/replace, `update` only-if-existing, `delete` match/mismatch/missing, reopen persistence & cache eviction. |
| `java/com/zestiex/orbitalpotions/listener/EffectListenerTest.java` | 253 | 9 | Protected causes (`MILK`, `TOTEM`, `COMMAND`, `PLUGIN`), Honey Bottle (`FOOD`) with/without permanent Poison, higher temporary override + non-cancelling `EXPIRATION` restore, weaker/finite `Action.CHANGED` cancel, `DEATH` ignored + respawn/resurrect 1-tick restore, internal bypass, quit cache eviction. |

## Critical Invariants & Gotchas

1. **SQLite JDBC under Paper's isolated classloader:** `StorageManager.initialize()` explicitly calls `Class.forName("org.sqlite.JDBC")` before `DriverManager.getConnection(...)`. Do not remove it or shade `sqlite-jdbc`.
2. **Single-threaded async DB:** All SQLite reads/writes run on `OrbitalPotions-SQLite` (`Executors.newSingleThreadExecutor`) for causal ordering and zero `SQLITE_BUSY` contention. Gameplay listeners read only `onlineCache` (`ConcurrentHashMap`).
3. **Never cancel `Cause.EXPIRATION`:** In `EffectListener.onEntityPotionEffect`, cancelling `EXPIRATION` causes infinite expiration tick loops / NMS iterator issues. Always schedule a 1-tick restore via `effectManager.scheduleRestore(player, 1L)`.
4. **Internal modification bypass:** Always mutate player potion effects through `EffectManager` (`runAsInternal` wraps `internalModifications` in `try/finally`) so `/potion update` and `/potion delete` are not cancelled by `EffectListener` (`Cause.PLUGIN`).
5. **Fast join/quit cache leak guard:** Async join callbacks re-check `player.isOnline()` on the main thread before inserting into `onlineCache`; all scheduler hops guard with `plugin.isEnabled()`.
6. **Honey Bottle behavior:** `EffectListener` returns early if `!event.getModifiedType().equals(permanent.effectType())`. That preserves vanilla Honey Bottle Poison curing whenever the permanent effect is not Poison, while protecting permanent Poison.
7. **GitHub Actions security:** Keep all `${{ ... }}` expressions out of `run:` blocks in `.github/workflows/release.yml` (pass via `env:` instead).
8. **Test class initialization trap:** In `TestRegistryAccess`, keep `EmptyRegistryHolder` / `MobEffectRegistryHolder` lazy and use `get`+`putIfAbsent` (not `computeIfAbsent`) to avoid `Registry.<clinit>()` re-entrancy.

## Quick Edit Guide ("Where Do I Go For…")

| Task | File(s) & Location |
| :--- | :--- |
| Change default pool entries | `src/main/resources/potion-pool.json` (+ fallback JSON string in `PoolManager.java` L42–L55) |
| Change JSON validation rules | `PoolManager.java` (`parseEntry` L151, `extractNonBlankString` L195, `extractStrictStrength` L214) |
| Change effect visuals (`ambient`/`particles`/`icon`/duration) | `PermanentEffect.java` (`toPotionEffect` L47) and `EffectManager.java` (`isExactPermanentMatch` L69) |
| Change protected removal causes or override rules | `EffectListener.java` (`PROTECTED_REMOVAL_CAUSES` L40, `onEntityPotionEffect` L151) |
| Change respawn / totem restore delay | `EffectListener.java` (`onPlayerRespawn` L135, `onEntityResurrect` L143) |
| Change SQLite schema or queries | `StorageManager.java` (SQL constants L43–L85, CRUD methods L239–L399) |
| Add/modify `/potion` subcommands, permissions, or messages | `PotionCommand.java` (`build` L62, handlers L87–L244, messages L304–L318) |
| Change welcome message on first join | `EffectListener.java` (`onPlayerJoin` L113–L124) |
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
```

Pragmas: `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`.
