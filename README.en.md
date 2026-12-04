# SourceCore

Modular utilities plugin for **Paper 1.21.11** (Java 21): player utilities, player info, AFK, personal preferences,
server tools, a performance module (**SourcePerformance**) and basic protections, with an admin GUI, a setup wizard
and two complete languages.

> Versión en español: [README.md](README.md)

## ⚠️ Build status

The project was written and reviewed **statically**: it has **not been compiled and the tests have not been run
locally**. The **first real compile happens in GitHub Actions** (`.github/workflows/build.yml`). Any compile or test
errors found there must be fixed from that output.

## Requirements

- Paper 1.21.11 (or API-compatible), Java 21
- Optional: **PlaceholderAPI** and **Spark** (when present, SourceCore does not duplicate Spark's profiling)

## Installation

1. Put `SourceCore-x.x.x.jar` in `plugins/` (from Releases or Actions artifacts).
2. Start the server: `config.yml`, `modules.yml`, `menus.yml`, `performance.yml`, `limits.yml`, `storage.yml`,
   `lang/es_ES.yml`, `lang/en_US.yml` and `data.db` (SQLite) are created.
3. Run `/sourcecore setup` for the 7-step wizard (profiles: Survival, SkyBlock, Factions, Creative, Minigames,
   General-purpose).

## Modules

Independent; toggle from `modules.yml`, `/sourcecore modules enable|disable <id>` or the GUI. Disabling releases the
module's commands, listeners, tasks and services.

| Id | Contents |
|---|---|
| `player-utilities` | Stations (`/craft /anvil /grindstone /loom /stonecutter /cartography /smithing`), `/enderchest /dispose /hat /heal /feed /fly /speed /god /ext /repair /more` |
| `player-info` | `/ping /seen /playtime /near /list /compass /depth /whois` |
| `preferences` | `/ptime /pweather /preferences /language`: personal time/weather, visibility, sounds, notifications, per-player language |
| `afk` | `/afk`. Timestamp-based detection (no per-player tasks), enter/exit events |
| `interactions` | Sitting on stairs |
| `server-utilities` | `/serverinfo /world /rules /help` |
| `guide` | `/guide` GUI with pages configured in `menus.yml` |
| `performance` | Monitor (TPS/MSPT/memory), dashboard, entity and chunk analyzers, optimization advisor, diagnostics, alerts |
| `entity-limiter` | Per-chunk entity limits (by category or type) |
| `item-stacking` | Ground item merging |
| `redstone-limiter` | Per-block / per-chunk mechanism activation limits (`ALERT` or `LIMIT` mode) |
| `block-limiter` | Per-chunk block limits (disabled by default) |
| `cleanup` | Safe item/mob cleanup with preview and confirmation |
| `protection` | Action rate limits, ender pearl rules, item validation. **Not an anticheat** |

## `/sourcecore` commands (aliases `/sc`, `/score`)

`help`, `info`, `setup`, `reload`, `settings`, `modules [list|enable|disable]`, `performance`,
`optimize [list|apply|confirm]`, `diagnose`, `entities`, `chunks`, `cleanup [items|mobs|preview|confirm]`, `alerts`,
`language`.

- Entity/chunk analyzers are incremental and **never force chunk loads**.
- `optimize apply` creates a pending request (60 s); `optimize confirm` applies it after making a backup.
- Cleanup always needs explicit confirmation.

## Admin GUI

Dashboard, modules, config editor (pending changes, validation, backups, rollback, restore defaults, per-setting
explanations), presets, limit editors, alerts, diagnostics, optimization, Language Manager and an in-game Translation
Editor (13 categories).

## Languages

Complete `es_ES` (default) and `en_US`. Fallback chain: player language → default → `es_ES` → `en_US`. Text is
MiniMessage. Custom languages can be created from the Language Manager (duplicate, edit, compare, export).

## API and events

```java
SourceCoreApi api = Bukkit.getServicesManager().load(SourceCoreApi.class);
```

Events: `AfkEnterEvent`, `AfkExitEvent`, `PreferenceChangedEvent`, `LanguageChangedEvent`, `PerformanceAlertEvent`,
`ModuleStateChangedEvent`.

## PlaceholderAPI

Identifier `sourcecore`; only placeholders of active modules respond: `%sourcecore_afk%`, `_idle_seconds`, `_ping`,
`_playtime`, `_god`, `_language`, `_sounds`, `_tps`, `_mspt`, `_memory_percent`.

## Permissions

Defaults are declared in `plugin.yml`.

- **Everyone**: `sourcecore.use`, `player`, `dispose`, `ping`, `seen`, `playtime`, `near`, `list`, `compass`, `depth`,
  `ptime`, `pweather`, `preferences`, `preferences.language`, `afk`, `sit`, `serverinfo`, `world`, `rules`, `help`,
  `guide`.
- **OP only**: `admin`, `setup`, `reload`, `modules`, `performance`, `optimize`, `diagnose`, `cleanup`, `alerts`,
  `language`, the other stations, `enderchest`, `hat`, `heal`, `feed`, `fly`, `speed`, `god`, `ext`, `repair`, `more`,
  `whois` and the `.others`, `.ip`, `.location`, `.seed`, `.all` variants.
- **Bypass (OP)**: `protection.bypass`, `limits.bypass`. **`afk.exempt`** defaults to `false`.

## Storage

SQLite (`data.db`) with versioned migrations, prepared statements and transactions, all run on a single dedicated
async thread, never on the main thread.

## Build

```bash
mvn -B clean verify
```

## Tests

JUnit tests cover pure logic and resource consistency: SQLite and migrations, player data, utilities, settings,
language files (identical keys, MiniMessage, placeholders), code↔language↔permissions↔modules↔commands consistency
and the API contract.

**Honest limitation:** the `pom.xml` has no server mock (e.g. MockBukkit), so behaviour that needs a live server (live
AFK, item merging, event-driven limits, runtime module lifecycle) is **not covered by automated tests** and must be
validated on a real Paper server.

## CI / Releases

`.github/workflows/build.yml` builds with Java 21, runs tests, verifies the JAR and uploads artifacts on pushes to
`main`/dev branches and PRs. The first successful push to `main` creates tag `vX.Y.Z` (from `pom.xml`) and a Release
with `SourceCore-x.x.x.jar` and `SourceCore-x.x.x-source.zip`; existing tags/releases are never duplicated. Bump the
`pom.xml` version for a new release.

## License

MIT, see [LICENSE](LICENSE).
