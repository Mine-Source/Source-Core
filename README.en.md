# SourceCore

Modular utilities plugin for **Paper, Spigot and Purpur 1.21.11** (Java 21): player utilities, player information, AFK, personal
preferences, server tools, a performance module (**SourcePerformance**), basic protections, a GUI-first admin panel,
a setup wizard and two complete languages.

> Versión en español (guía completa para principiantes): [README.md](README.md)


> **Pre-production status:** The pre-production branch prepares **SourceCore 1.0.8**. It is still an open pull request and has not been merged into `main` or published as a Release. [GitHub Actions run #49315410384](https://github.com/Mine-Source/Source-Core/actions/runs/49315410384), on exact HEAD `2ea2d0b3cf756f354f6a37512142f2d0bb9542b1`, passed **all 10/10 jobs**: the Java 21 build, **60 JUnit tests (0 failures)**, Spigot API compile audit, YAML and ES/EN localization checks, artifact integrity verification, Paper smoke test, and all six Paper, Spigot and Purpur 1.21.11 combinations on x86_64 and ARM64. Temporary-server integration checks passed with two simulated Minecraft clients, covering message privacy, permissions, menus, and preferences persisted across reconnects. The `SourceCore-1.0.8` artifact was generated and verified. No release was published. These checks are not real-player acceptance tests. **No real-player acceptance testing or reproducible live-load benchmarks have been completed.** Follow the [manual pre-production test plan](PREPRODUCTION-TEST-PLAN.md) before production. Spanish-language end-user guides are available in [docs/](docs/README.md).

## Requirements and compatibility

- **Paper, Spigot and Purpur 1.21.11**, **Java 21**. These three server implementations are covered by the automated compatibility matrix on x86_64 and ARM64. **Folia and plain Bukkit are not supported.** SourceCore avoids a direct NMS dependency; compatibility-sensitive server operations are isolated behind a platform layer.
- Optional: **PlaceholderAPI** (placeholders) and **Spark** (detected and recommended for profiling; SourceCore does
  not duplicate it).
- No database to install: the **SQLite driver is bundled in the JAR** (Maven Shade, JDBC services preserved).
- SourceCore has no dependency on any other plugin, including other "Source" plugins. Its API is exposed through
  Bukkit's `ServicesManager`.

## Installation

1. Put `SourceCore-x.x.x.jar` in `plugins/` and **restart** the server (do not use `/reload`).
2. These files are created in `plugins/SourceCore/`: `config.yml`, `modules.yml`, `menus.yml`, `performance.yml`,
   `limits.yml`, `storage.yml`, `lang/es_ES.yml`, `lang/en_US.yml`, `data.db` (SQLite) and `backups/`.
3. Run `/sourcecore setup` for the 7-step wizard. Nothing is written until you press **Finish** on the last step.

Wizard profiles: **Survival, SkyBlock, Factions, Creative, Minigames, General-purpose**, with an intensity of
Strict (×0.7), Balanced (×1.0) or Permissive (×1.5). Entity limits per chunk (hostile / animal / water / ambient):

| Profile | Limits | Other changes |
|---|---|---|
| Survival | 80 / 60 / 40 / 20 | — |
| SkyBlock | 40 / 40 / 20 / 10 (+ villagers 40) | enables `block-limiter` (hopper 40, chest 100, piston 50, cactus 100) |
| Factions | 60 / 40 / 30 / 15 | enables `block-limiter` and `redstone-limiter`; ender pearl cooldown 10 s |
| Creative | 120 / 100 / 60 / 30 (+ villagers 100) | — |
| Minigames | 100 / 80 / 50 / 25 | disables `afk`, `guide`, `entity-limiter`, `item-stacking`, `redstone-limiter`, `block-limiter` |
| General-purpose | 80 / 80 / 40 / 20 | block limits hopper 100, chest 200, piston 100, cactus 200 |

All profiles keep the redstone limiter in `ALERT` mode.

## Modules

Independent; toggle them in `modules.yml`, with `/sourcecore modules enable|disable <id>` or in the GUI. Disabling a
module releases its commands, listeners, tasks and services.

| Id | Default | Contents |
|---|---|---|
| `player-utilities` | on | `/craft /anvil /grindstone /loom /stonecutter /cartography /smithing /enchanting /enderchest /dispose /hat /heal /feed /fly /speed /god /ext /repair /more` |
| `player-info` | on | `/ping /seen /playtime /near /list /compass /depth /whois` |
| `preferences` | on | `/ptime /pweather /preferences /language`: personal time and weather, visibility, sounds, notifications, per-player language |
| `afk` | on | `/afk`; timestamp-based detection (no per-player tasks); enter/exit events |
| `interactions` | on | Sit on stairs, slabs and extra solid blocks; bounded safe-release search uses loaded chunks only and never teleports to a distant surface |
| `server-utilities` | on | `/serverinfo /world /rules /help` |
| `guide` | on | `/guide` GUI; page commands are configured in `menus.yml` and should use `sourcecore:<command>` to avoid command conflicts |
| `performance` | on | Monitor (TPS, MSPT, memory, GC, CPU when the JVM provides it), dashboard, entity and chunk analyzers, diagnostics, alerts, optimization advisor |
| `entity-limiter` | on | Per-chunk / per-radius / per-world limits on creature spawns |
| `item-stacking` | on | Merges nearby dropped items without losing units |
| `redstone-limiter` | on | Per-block / per-chunk activation limits (`ALERT` by default, or `LIMIT`) |
| `block-limiter` | **off** | Per-chunk block limits (denies placement only) |
| `cleanup` | on | Safe item/mob cleanup with preview, confirmation and batching |
| `protection` | on | Action rate limits, ender pearl rules, oversized stack handling. **Not an anticheat** |

## Protection details

Oversized item stacks are inspected once on player join (deferred by one tick), as well as on inventory clicks and item pickups. There are no recurring per-player scans. When automatic splitting is enabled,
SourceCore preserves every unit and returns overflow to the inventory or drops leftovers beside the player. To avoid
memory exhaustion from maliciously huge stack amounts, automatic splitting is capped at **256 additional stacks per inventory scan** (and never more than 256 for one
anomalous stack). If the remaining budget is exhausted the original stack is left untouched and a console warning asks for manual
review; SourceCore will not allocate thousands or millions of item stacks in one tick.

## Commands

`/sourcecore` (aliases `/sc`, `/score`): `help`, `info`, `setup`, `reload`, `settings`, `modules [list|enable|disable]`,
`performance`, `optimize [list|apply|confirm]`, `diagnose`, `entities`, `chunks`, `cleanup [items|mobs|preview|confirm]`,
`alerts`, `language`. Tab completion included.

- Entity/chunk analyzers are incremental and **never force chunk loads**.
- `optimize apply` creates a pending request (60 s); `optimize confirm` backs up the files and applies it.
- Cleanup always needs explicit confirmation and never removes excluded items or entities near players.

**Built-in commands:** `commands.override-builtin` is **`false` by default**. SourceCore does not replace any existing
command (vanilla, Paper or other plugins). If a name such as `/help` is taken, the SourceCore one stays available as
`/sourcecore:help`. With `true`, built-in server commands with the same name are replaced while the module is active
and restored when it is disabled; other plugins' commands are never touched.

## GUI and configuration

Everything important can be managed from `/sourcecore` (GUI-first): dashboard, modules, a settings editor
(**14 categories, 94 settings**: General, Players, AFK, Interactions, Preferences, Performance, Entities, Items,
Redstone, Blocks, Cleanup, Protection, Languages, Storage), presets, backups, limit editors (entities by category /
type / radius / world, blocks, redstone), list editors, alerts, diagnostics, optimization, protection panel, language
manager and in-game translation editor.

- Toggles: click. Numbers: left click +step, right click −step, **Shift+left** type the value in chat (`cancel`
  aborts), **Shift+right** reset to default. Choices: click to cycle. Lists: add through a selector, right click to remove.
- Settings editor changes are **pending** until you press Save. Saving **validates** values, **creates a backup** and
  keeps the rest of the file. Limit editors apply instantly (also validated and backed up).
- Backups: `backups.keep` (default 10 per file). Restore from Tools → Backups.
- Invalid YAML is preserved as `*.broken-*` and restored from the bundled JAR. Config files and the backup directory reject symlinks; a reload with errors does not partially apply the remaining files.
- Changes to `storage.yml` require a server restart. `/sourcecore reload` and the backup GUI detect this and warn; the live SQLite connection is never silently switched.

### Menu customization (`menus.yml`)

Menus can be customized without code. **Texts are never written in `menus.yml`**: they use language keys.

```yaml
menus:
  tools:                          # menu id
    rows: 4                       # 1-6 (paged menus always have 6)
    title: gui.tools.title        # language key for another title (optional)
    filler: false                 # false | true | MATERIAL (default: style.filler)
    decorations:
      - {slot: 0, material: BLACK_STAINED_GLASS_PANE}
    items:
      tools-cleanup:              # language key gui.tools.cleanup without "gui." and with dashes
        slot: 10
        material: SPONGE
        visible: true             # false = hidden and not clickable
        glow: false
        lang: gui.tools.cleanup   # alternative base key (<lang>.name / <lang>.lore)
```

Customizable menus: `dashboard`, `settings`, `settingscategory`, `modules`, `performance`, `diagnose`, `entities`,
`chunks`, `optimize`, `protection`, `alerts`, `cleanup`, `tools`, `presets`, `backups`, `serverinfo`, `limitseditor`,
`languagemanager`, `languagedetail`, `translationcategory`, `translationkeys`, `wizard`, `preferences`, `guide`,
`confirm`, `selector`. Element order is set by `slot`; navigation buttons (`common-back`, `common-close`,
`common-prev`, `common-next`, `common-page`) are customized the same way. Defaults are written in the bundled file;
invalid values are ignored. Apply with `/sourcecore reload`.

What `menus.yml` can and cannot change:

- Per menu: **rows** (1-6), **title** (another language key), **filler** and **decorations**. Paged menus always have 6 rows.
- Per element: **slot, material, visibility, glow and language key**, including dynamic elements: modules
  (`module-<id>`), profiles (`profile-<id>`), languages (`language-<code>`), performance indicators (`tps`, `mspt`,
  `memory`, `gc`, `cpu`...), settings (`setting-<id>`), guide pages (`page-<id>`). A group id (`module`, `profile`,
  `language`, `entry`, `setting`...) changes material, glow, visibility or language of all of them at once.
- `slot` only applies to elements with their own fixed id; in dynamic lists and grids (list entries, one icon per
  world...) the menu decides. A slot outside the inventory hides the element.
- Draw order: buttons, then **decorations** (free slots only), then **filler** (whatever is still free). `filler: false`
  disables filling.
- It does **not** change texts (they live in `lang/`), what a button does, or add new buttons, and it is not an
  in-game editor: edit the file and run `/sourcecore reload`.

## Feature details

### Entity type diagnostics and hotspot navigation

`/sourcecore entities [world]` shows categories and the top 10 exact entity types per world. `/sourcecore chunks info [world] [x] [z]` displays category and exact type counts using tracker data only. In the hotspot menu, click opens diagnostics; Shift-click teleports only if the chunk is already loaded and never force-loads it.

The monitor refreshes the global hotspot ranking at most once per minute; opening `/sourcecore chunks` requests a fresh view immediately.

### Limit and ItemStacking editors

Tools exposes category and exact-type limits, per-world and radius scopes, plus BlockLimiter and RedstoneLimiter editors. The ItemStacking editor manages radius, maximum stack amount, minimum age, retry delay, whitelist, blacklist and disabled worlds. An empty whitelist allows all materials; once materials are added, only those are merged. BlockLimiter keeps up to 512 recent changes in memory, with material activity totals and safe navigation to coordinates only when their chunk is already loaded.

### Per-world exact type limits

In addition to category limits, `entity-limiter.per-world.types.<world>` lets you set a cap for a specific entity type (for example `VILLAGER: 30`). World names containing `.`, `%`, or starting with `~sc~` use the `~sc~` key prefix; `.` is escaped as `%2E` and `%` as `%25`. An exact type limit takes priority over that world's category limit. An explicit `0` override disables the inherited world limit for that category or exact type; an undeclared key inherits the global world default. Configure it in Tools → World and type limits. Per-type counters are maintained incrementally and each limit lookup is O(1); no entity scans are triggered.

- **Player utilities:** `/fly` and `/speed` values are stored in vanilla player data, so SourceCore **restores them on
  quit** and when the module is disabled (flight is only removed in Survival/Adventure; Creative and Spectator keep
  theirs). `/god` is memory-only. `/whois` IP and location need extra permissions.
- **Preferences:** stored in SQLite and applied on join; server switches `preferences.allow-time|weather|hide-players|language`.
- **AFK:** `afk.timeout-seconds` (300), check interval, rotation detection, chat/command/interaction activity,
  Creative/Spectator/vehicle exemptions, broadcasts, TAB prefix that only restores the previous list name if nobody
  else changed it.
- **Sitting:** seats are keyed by **world + coordinates**; two free blocks above are required; the seat armor stand is
  invisible and **non-persistent**, and is removed on dismount, quit, death, teleport, block break and shutdown,
  returning the player to a safe spot.
- **Entity limiter:** controls **living creatures only** (it uses `CreatureSpawnEvent`); items, XP orbs, vehicles,
  projectiles and armor stands are analyzed but cannot be limited. Only the spawn reasons in
  `limited-spawn-reasons` are limited (**default: `NATURAL` only**); spawners, breeding, eggs, commands, golems, raids,
  etc. are untouched unless you add them. Defaults are high (hostile 80, animal 80, water 40, ambient 20, other 80 per
  chunk). It cancels new spawns only and never removes existing entities. It has no bypass permission (spawns are
  not tied to a player): use `exempt-types` and `disabled-worlds`.
- **Entity tracker:** event-driven (`EntityAddToWorldEvent`, `EntityRemoveFromWorldEvent`, `EntityTeleportEvent`) plus a
  bounded per-tick reconciliation (`analyzer.tracker-cycle-ticks`, default 40 = about 2 s) so entities that cross
  chunks are re-indexed. Paper has no chunk-change event, so per-chunk counts of **moving** entities can lag by that
  much. Each tick's work has a time budget (`analyzer.tracker-budget-micros`, 750 µs): with very many entities the real
  cycle gets longer instead of overloading the tick (a console warning is logged once). It never scans the whole server
  at once and never loads chunks.
- **Initial population:** when tracking starts, already-loaded entities are counted over several ticks
  (`analyzer.tracker-populate-budget-micros`, 1000 µs; the budget also counts the entities inside each chunk). Until it
  finishes, entity commands and menus warn that data is incomplete. The entity limiter **does not enforce any spawn
  limits until initial population is complete**; creature spawns are allowed during that interval. This avoids
  synchronous chunk scans inside `CreatureSpawnEvent` and prevents decisions based on incomplete counters. Other
  plugins can check `entities().isTrackingComplete()` in the API.
- **Per-radius limits:** counting is conservative and chunk-based, not an exact per-entity distance check. The spawn
  chunk and every neighboring chunk that intersects the circle are included. This can overcount entities outside the
  exact radius within edge chunks and deny a few extra spawns near boundaries, but it avoids undercounting nearby
  chunks and letting spawns through at the edge.
- **Item stacking:** merges nearby identical items only after both stacks reach the configured minimum age; both entities must be settled, gravity-enabled and not burning. Their invulnerability, glow, silence, persistence, aging, pickup permissions, health, owner, thrower, pickup delay, lifetime and ItemStack contents must match. Persistent, non-aging, unlimited-lifetime, owner-bound, non-pickup or scoreboard-tagged items are never merged. SourceCore fires and respects Bukkit `ItemMergeEvent`, so plugins can cancel a merge. Age difference must be at most 200 ticks; the merged stack keeps the younger age within that tolerance. Every unit is preserved. Each spatial lookup examines at most 128 candidates and rotates its starting chunk to avoid starving neighboring chunks; extremely dense areas may defer some merges to later checks, but the budget never deletes or alters items.
- **Redstone limiter:** `ALERT` by default; `LIMIT` cancels activations over the window threshold. No destructive actions. Counter memory is capped at 65,536 keys per scope; once full, new keys are treated as exceeded (`LIMIT` blocks them, `ALERT` raises the normal alert) until old counters expire.

**3D redstone regions:** in addition to global per-block and per-chunk limits, `redstone-limiter.regions` supports up to 128 cuboid regions per world with inclusive X/Y/Z coordinates and per-mechanism thresholds. Regional limits apply alongside global limits; world, block and chunk exemptions take precedence. `piston-max-moved-blocks` optionally cancels piston extensions/retractions that move more than the configured threshold (0 = disabled). Create, edit and delete regions in Tools → Redstone regions; per-mechanism thresholds are edited from that menu. This does not force-load chunks or scan blocks.
- **Block limiter:** off by default; denies placement above the limit. Supports per-chunk limits, square per-area limits (up to 3 chunks radius) and per-world per-chunk overrides, all editable in the GUI. In `block-limiter.worlds.<world>.<material>`, a positive value replaces the global limit and an explicit `0` disables that material's inherited per-chunk limit in that world; a missing key inherits the global value. The per-area limit remains independent. It also checks player bucket empty/fill events and dispenser fluid placement for water, lava and powder snow; droppers that only eject buckets are not treated as fluid placement. It only inspects already-loaded chunks and never forces chunk loads; unloaded neighbors are excluded from area counts, so this is not an exact world-wide block total. The first count of a chunk and uncached chunks in an area are scanned synchronously on the main thread; radius 3 can inspect up to 49 loaded chunks during one placement. On busy servers, start with radius 0 or 1 and measure before increasing it. If WorldEdit or another plugin changes blocks without Bukkit events, run `/sourcecore reload` during low activity to invalidate cached counts; chunks are rescanned lazily when needed. Bypass: `sourcecore.limits.bypass`.
- **Cleanup:** preview + explicit confirmation, protection radius around players, minimum item age and batched deletion; it is never automatic. `cleanup.protect-valuable-items` is on by default (including for older config files) and protects common stackable resources such as diamonds, emeralds, ingots and rare fragments. `exclude-items` is an additional custom material list. Oversized stacks, non-stackable items, ItemMeta-bearing items, named/PDC items, owner-bound, persistent, unlimited-lifetime, non-aging or non-pickup items and any item with a positive pickup delay are protected. Baby, boss, tamed, persistent, equipped, named, leashed, mounted, PDC-marked or scoreboard-tagged mobs are protected too; foxes with trusted players are treated as pets. Execution uses exactly the candidate UUIDs shown in the preview and rechecks protection before removal. A safe cap of 20,000 candidates applies per operation; narrow the selection or split larger cleanups. Preview scanning is synchronous and only inspects loaded entities, so use it during low activity.
- **Protection:** action limits cover block/entity interactions (including armor stands), inventory clicks and drags, commands, drops and block placement. They use a continuously refilling token bucket: the initial burst is capped at the configured limit and then refills at that per-second rate, avoiding the near-double burst at fixed-window boundaries. Attempts are counted even when another plugin cancels the event; requests without tokens are cancelled (nobody is kicked). Also includes ender pearl cooldown, endermite
  blocking and pearl-disabled worlds; **oversized stacks are split** into valid stacks, handled on the next tick (never
  inside the event), leftovers go to the inventory or, if full, to the ground next to the player. If another plugin cancels the item spawn, SourceCore falls back to the player's ender chest; if that is full too, it logs a critical recovery failure for manual intervention.
  Main inventory, armor, off hand and cursor are checked. Detected on join, inventory clicks and item pickups, logged and
  alerted. With `split-oversized: false` stacks are only detected (nothing is modified and it does not count as a split).
  Bypass: `sourcecore.protection.bypass`.
- **Performance metrics:** TPS, MSPT, heap, GC time share and process CPU load. If the JVM does not provide CPU load the
  panel shows "-". Use **Spark** for deep profiling.
- **Optimization advisor:** 16 rules (view/simulation distance, spawn ranges, tracking/activation ranges, hopper check and Paper options…). Each
  explains the reason, impact and gameplay change. Nothing is applied without individual confirmation, and files are
  backed up first. Some changes need a restart. It deliberately never recommends disabling Paper's hopper move event,
  because Paper warns that doing so breaks protection plugins and other listeners of InventoryMoveItemEvent.

## Languages

`es_ES` (default) and `en_US`, both complete (identical key sets). Fallback chain: player language → server default →
`es_ES` → `en_US`. Text is MiniMessage; `<placeholders>` between angle brackets are replaced at runtime, do not remove
them. Language Manager: set default, enable/disable, edit, missing keys, compare, preview, duplicate, export, restore
(bundled) or delete (custom). The Translation Editor has 13 categories: general, commands, errors, player, afk,
performance, entities, protection, alerts, gui, confirm, notify, system. If a language file contains invalid YAML, SourceCore preserves it with a `.broken-*` suffix; bundled `es_ES`/`en_US` files are restored from the JAR so the locale remains available. The `lang` directory and import/export operations reject symlinks that could escape the plugin data directory.

## Permissions

Defaults are declared in `plugin.yml` (67 nodes, all prefixed `sourcecore.`).

- **Everyone (`true`):** `use`, `player`, `dispose`, `ping`, `ping.others`, `seen`, `playtime`, `playtime.others`, `near`,
  `list`, `compass`, `depth`, `ptime`, `pweather`, `preferences`, `preferences.language`, `afk`, `sit`, `serverinfo`,
  `world`, `rules`, `help`, `guide`.
- **OP only:** `admin` (parent of the administrative nodes), `setup`, `reload`, `modules`, `performance`, `optimize`,
  `diagnose`, `cleanup`, `alerts`, `language`, the stations, `enderchest`, `hat`, `heal`, `feed`, `fly`, `speed`, `god`,
  `ext`, `repair`, `more`, `whois`, and the `.others`, `.ip`, `.location`, `.seed`, `.all` variants.
- **Bypass (OP):** `protection.bypass`, `limits.bypass` (block limiter). **`afk.exempt`** defaults to `false`.

## PlaceholderAPI

Identifier `sourcecore`. Only placeholders of **active modules** respond (otherwise they return nothing):
`%sourcecore_afk%`, `_idle_seconds` (afk), `_ping`, `_playtime` (player-info), `_god` (player-utilities), `_language`,
`_sounds` (preferences), `_tps`, `_mspt`, `_memory_percent` (performance).

## API and events

```java
SourceCoreApi api = Bukkit.getServicesManager().load(SourceCoreApi.class);
api.preferences().setSounds(player, false);
api.preferences().setNotifications(player, true);
api.preferences().setActionBar(player, true);
api.preferences().setHidePlayers(player, false);
api.language().setLanguage(player, "en_US");
```

Services: `modules()`, `players()`, `afk()`, `preferences()`, `language()`, `performance()`, `entities()`,
`utilities()`; all are safe when the matching module is disabled. The service is registered on enable and removed on
disable. Events (`dev.sourcecore.api.event`): `AfkEnterEvent`, `AfkExitEvent`, `PreferenceChangedEvent`,
`LanguageChangedEvent`, `PerformanceAlertEvent`, `ModuleStateChangedEvent`.

## Storage

SQLite (`data.db`): versioned migrations, prepared statements, transactions, WAL mode, and **every operation on a single
dedicated async thread** (never the main thread). The driver is bundled by Maven Shade with
`ServicesResourceTransformer` and registered through the plugin class loader (`Class.forName("org.sqlite.JDBC")`).
Paper/Spigot server APIs and PlaceholderAPI are `provided` and are not packaged.

## Build and releases (GitHub Actions)

`.github/workflows/build.yml` runs Java 21 compilation, JUnit tests, workflow/resource YAML and ES/EN localization checks, JAR verification, Paper, Spigot and Purpur x86_64 and ARM64 server jobs, and simulated-client smoke checks. Build and pull-request validation use read-only permissions and never publish a release. Publishing requires an explicit `vX.Y.Z` tag and waits for the entire `Build` workflow—including all six server/architecture combinations—to succeed. `.github/workflows/release.yml` then rebuilds and tests the exact validated commit, checks that the tag matches the Maven version, verifies the JAR and publishes its SHA-256 checksum. Only the final publish job receives `contents: write`.

## Known limitations

- The candidate branch is compiled with Java 21 and checked through GitHub Actions. This version has not yet completed acceptance testing with real players on a production-like compatible server; simulated CI clients do not replace that test.
- The entity limiter only controls creature spawns; there is no mob stacking. Counts include loaded entities only;
  SourceCore never forces chunk loads. Cross-world teleports are checked when the destination chunk is already loaded;
  otherwise local chunk/radius limits are skipped and only the world limit is checked.
- Per-chunk counts of moving entities are not instant, and per-radius limits are a chunk-based approximation.
- Oversized stacks are checked once on join and then on inventory clicks and item pickups; no recurring inventory scans run.
- Protection is not an anticheat and does not work at packet level.
- Folia and plain Bukkit are not supported; the supported server targets are Paper, Spigot and Purpur 1.21.11.

## License

MIT, see [LICENSE](LICENSE).
