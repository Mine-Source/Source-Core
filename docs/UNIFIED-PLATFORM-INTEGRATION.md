# Unified SourceCore Platform — Integration Architecture

## Decision

SourceCore becomes the single distributable plugin for the Mine-Source server ecosystem. Source Economy, Source Warp, Source Admin, Source Chat, Source Cosmetics, and Source Games are treated as feature domains to migrate into SourceCore modules—not as runtime plugin dependencies.

The target artifact is one `SourceCore.jar`. Existing projects remain intact as migration references until every domain has been inventoried, migrated, and validated. No source repository is deleted or overwritten as part of this work.

## Goals and non-goals

### Goals
- Preserve the user-facing capabilities, commands, permissions, GUIs, configuration options, integrations, and persistent player/server data of all six projects.
- Replace duplicated infrastructure with shared SourceCore services.
- Keep domains independently configurable and safely disableable.
- Preserve Paper and Spigot support for the unified plugin. Other forks are out of scope for now; do not add Folia support.
- Keep optional third-party integrations optional and fail safely when their provider is absent.
- Add new SourceCore performance, entity, cleanup, minion, and protection systems alongside the migrated domains.
- Use MineSource-Universe only after checking its actual capabilities and matching each test to a declared, supported scenario.

### Non-goals
- Blindly copying packages or merging POM files.
- Making one domain depend on another domain being enabled unless that dependency is explicit and validated.
- Deleting old repositories, changing their releases, or silently discarding old configuration/database data.
- Treating a successful compile, runner self-test, or smoke test as full production certification.

## Target module map

| Domain | Source project | Initial migration boundary |
|---|---|---|
| Core platform | Source-Core | Module lifecycle, commands, GUI framework, localization, player data, SQLite, API, integrations, performance and protection |
| Economy | Source-Economy | Wallets, ledger, transfers, currencies, bank, market, auctions, shops, player shops, traders, treasury, stocks, companies, showcase, analytics and Vault/PAPI bridges |
| Travel | Source-Warp | Homes, warps, player warps, portals, spawn, RTP, TPA, teleport history/back, safe-location checks and optional WorldGuard/economy bridges |
| Administration | Source-Admin | Staff tools, player management, permissions, moderation cases, reports, helpop, suggestions, audit, maintenance, punishments and optional provider bridges |
| Communication | Source-Chat | Channels, private messages, ignore, staff chat, filters, moderation, announcements, mail, chat bots, profiles, chat games, Discord and privacy controls |
| Cosmetics | Source-Cosmetics | Catalog/store, ownership, equip state, chat/name colors, prefixes, tags, join/quit messages and titles, particles, trails, glow and effects |
| Games | Source-Games | Arenas, events, sessions, minigames, maps/world control, safety rules, rewards, statistics, backups and pending-session recovery |

This is a migration inventory, not a claim that every listed feature is already production-ready. Each feature must be mapped to its current implementation and known gaps before migration.

## Shared platform services

1. **Module lifecycle and dependency graph** — stable module IDs, declared required/optional capabilities, startup ordering, rollback on failed enable, reverse-order shutdown, and safe disable without data deletion.
2. **Command registry** — one registration path, namespaced canonical commands, compatibility aliases, permission metadata, tab completion, and collision detection. Conflicting commands such as `/mail`, `/helpop`, `/staffchat`, `/rules`, `/ping`, `/nick`, `/lang`, `/pay`, `/games`, and `/shop` must be resolved deliberately.
3. **Permission service** — SourceCore permission identifiers plus optional LuckPerms/provider adapters; no module may silently broaden access during migration.
4. **Economy service** — one internal transaction API for transfers, charges, refunds, rewards, and balance reads. Games, Cosmetics, Warp, Chat and other modules call the service rather than implement their own money backend.
5. **Player/profile service** — shared UUID identity, preferences, locale, profile metadata, and bounded asynchronous persistence.
6. **Storage platform** — one SQLite connection/transaction policy with table namespaces and explicit schema ownership. Existing plugin databases require import/migration plans, integrity checks, backups, idempotency and rollback; do not merge files or tables by filename.
7. **GUI framework** — shared inventory lifecycle, click validation, pagination, text input, confirmation, navigation, permissions and localization. Domain menus remain owned by their modules.
8. **Message/localization service** — Spanish-first and English translations, MiniMessage/Adventure policy, and explicit recipient routing (console, player, private group, public audience).
9. **Integration registry** — optional adapters for PlaceholderAPI, Vault, LuckPerms, WorldGuard, CoreProtect, punishment providers, Discord and other supported services. Adapters must declare capabilities and absence behavior.
10. **Scheduler/task service** — bounded work, platform-safe scheduling, cancellation and cleanup. Never introduce Folia support by accident.
11. **Audit/event/API layer** — stable public contracts, versioning, cancellable events where appropriate, audit trails for sensitive actions and compatibility shims during migration.

## Platform compatibility policy

**Current scope decision (2026-12-17): Paper is the primary platform and Spigot is the mandatory compatibility target. Purpur and all other forks are deferred until the user explicitly reopens that scope. Folia is unsupported.**

The unified plugin's declared target is Paper and Spigot only. Other forks will be evaluated separately later. Each migrated feature must be classified as:
- platform-neutral Bukkit API;
- shared Paper/Spigot API;
- Paper-only capability with a guarded adapter and an explicit unavailable state on Spigot; or
- optional external integration.

A Paper-only capability must not cause the whole plugin to fail loading on Spigot. Compile/runtime matrices must verify the declared support, and no module may claim compatibility merely because the JAR compiles. Folia remains unsupported.

## Data and compatibility migration

- Inventory every database, table, YAML file, default, migration, key, and serialized payload in the source projects.
- Give each domain a stable schema namespace and migration version.
- Import from old plugin data directories without deleting or modifying the source.
- Use a dry-run report, backup, checksums/counts, transactional import, idempotent rerun, and post-import integrity verification.
- Preserve old configuration semantics through a versioned importer; emit a report for renamed, deprecated, or untranslatable settings.
- Preserve commands, aliases and permissions where possible. Where names collide, document the canonical command and compatibility route before implementation.
- Do not enable a migrated module automatically if its data import or required dependency is unresolved.

## Migration sequence

### Stage 0 — Baseline and inventory
- Freeze a source snapshot (commit SHA) for each project.
- Build a complete feature/command/permission/configuration/database/integration inventory.
- Record open PRs and known CI failures; do not merge QA-only changes blindly.
- Identify duplicate code and behavior that must remain distinct.

### Stage 1 — Platform foundations
- Add dependency-aware module lifecycle and service registration.
- Define shared command, permission, localization, GUI, storage, economy, player-profile and integration contracts.
- Add module health/diagnostics and explicit capability checks.
- Keep the existing Core modules operational throughout.

### Stage 2 — Domain migrations
- Migrate Economy first as the shared financial contract, then Warp, Admin, Chat, Cosmetics and Games.
- Each domain lands as its own feature branch/PR with a feature parity checklist and no unrelated rewrites.
- Replace internal cross-domain calls with service interfaces; preserve independent module activation.
- Migrate data importers before enabling modules on existing servers.

### Stage 3 — New SourceCore systems
- Complete adaptive performance protection and diagnostics.
- Complete intelligent cleanup using native Paper/Minecraft facilities where available, with preview, protections, per-world policy and bounded work.
- Complete entity engine: existing limits, item stacking and virtual MobStacker with safe recovery.
- Add offline minion simulation only after persistence, idempotency and economy transaction contracts are stable.
- Complete exploit protection, regional limiters, redstone/piston/dispenser controls and audit trails without duplicating vanilla/server facilities.

### Stage 4 — Assurance and release
- Audit MineSource-Universe before use; pin a reviewed runner revision and its hash.
- Generate a manifest from the final unified plugin descriptor and explicitly inventory all commands, permissions, menus, integrations, events, storage and configuration.
- Run build/static/dependency checks, Paper/Spigot runtime tests, GUI allowlist tests, synthetic actor scenarios, privacy checks, database fault/recovery tests, adversarial tests and sustained performance campaigns.
- Keep each assurance result tied to an exact source SHA, server build, Java version, manifest hash and evidence artifact.
- Release only when all mandatory gates pass and remaining limitations are documented.

## Current repository observations (2026-12-17)

- SourceCore has a basic `Module`/`ModuleManager`, command registry, GUI framework, localization, SQLite storage, API and performance/protection modules. PR #21 now adds a declared module dependency contract, topological lifecycle resolution, blocked-dependency reporting and an owner-scoped typed service registry. Existing modules still declare no dependencies until their real contracts are audited.
- SourceCore currently targets Paper/Spigot and Java 21. Other forks are deferred. Its existing database is already security-conscious; it should be extended through namespaced repositories and migrations, not replaced casually.
- The source projects use different Java packages, plugin descriptors, command names, permission namespaces, SQLite/configuration layouts and dependency scopes. A package copy alone would create conflicts and duplicate services.
- SourceChat, SourceCosmetics and SourceGames declare Paper APIs in their current POM/plugin descriptors. Their Paper-specific calls need an audit and capability boundaries before the unified plugin can promise Spigot support.
- SourceAdmin has optional provider integrations and a Spigot compatibility profile. SourceWarp has its own economy abstraction and several travel domains. SourceEconomy has a broad set of financial modules and its own transaction/storage implementation.
- MineSource-Universe main has a smaller baseline than its open draft runner PR. PR #4 (`feat(qa): establish universal production assurance runner v3`) is still Draft and not merged. Its description reports useful v3 contracts, Paper/Spigot runtime provisioning, synthetic clients, GUI allowlists and SQLite/fuzzing foundations, but explicitly lists incomplete production gates: complete plugin manifests/scenarios, full Paper/Spigot pilots, Purpur automatic provisioning, deeper persistence fault injection, replay/rate-flood fuzzing and sustained load/soak/JFR. Therefore Universe must not yet be treated as a complete certification authority.
- SourceCore PR #20 (virtual MobStacker) remains Draft. Build, Spigot smoke, Paper smoke and ARM64 smoke checks have passed on the inspected head; release is skipped and the overall status must not be treated as a complete production certification. Keep the PR open for code review and remaining checks.

## Runtime foundation implemented in PR #21

The integration branch now contains the first runtime primitives needed to migrate legacy domains safely:

- **Typed service registry:** one registration per service type, explicit owner (core or a module ID), typed lookup (find / require), duplicate-provider rejection, and owner-based cleanup. Modules can register their public contracts with their own ID; disabling or failing to start a module unregisters all services it owns.
- **Declared module dependencies:** every module can override dependencies(). The default is an empty set so existing modules preserve their current behavior until dependencies are audited and declared.
- **Dependency-aware startup:** the manager computes a topological order, rejects unknown IDs and cycles, and blocks modules whose required modules are missing, disabled or inactive.
- **Safe shutdown:** disabling a required module first disables active dependents in reverse dependency order. Module-owned services and commands are released even if the module's own disable routine throws.
- **Core service publication:** ConfigManager, Database, AuditService, Localization, Messenger, PlayerService, AlertRepository, AlertService, CommandRegistry, MenuManager, EntityTracker, ModuleManager and SourceCoreApi are published before module startup.
- **Reload behavior:** active modules reload in dependency order; a module that cannot apply its configuration is disabled fail-closed, and its dependents are also stopped.

The unified migration is underway but is not feature-complete. The active PR #21 now contains runtime modules from all six target domains: SourceEconomy, SourceWarp, SourceAdmin, SourceChat, SourceCosmetics and SourceGames. SourceGames has a dedicated runtime adapter with arenas, game sessions, menus/listeners, legacy statistics import and rewards routed through the shared economy API. Cosmetics supports all twelve named legacy particle animation patterns and animated arrow trails. Admin includes an optional read-only CoreProtect v13+ history adapter. Economy includes shared-ledger circulation snapshots and alerts. Existing legacy repositories and databases are preserved; no legacy source project or user data is deleted as part of this work.

Full feature parity is still pending. Economy still needs durable auction listing creation/buy-now/cancel/expiry settlement, player trade sessions, Bazaar matching, company lifecycle/payroll/products/dividends, stock exchange orders/history and showcase entities. Admin still needs provider-neutral LiteBans/AdvancedBan/LibertyBans adapters. Chat still needs Discord/chat-game surfaces and remaining moderation/profile parity. Cosmetics still needs wardrobe presets/loadouts, limited-circulation serials and the full catalog editor. Warp still needs a final comparison of advanced player-warp and portal action parity. Legacy metadata that cannot yet be executed safely remains preserved rather than silently discarded.




## Partial domain slices implemented in PR #21

- **Warp:** shared safe teleport pipeline, homes/back/spawn/TPA, public server warps, player-owned public/private warps and bounded RTP.
- **Admin/community:** shared audit journal, reports with claim/view/resolve, HelpOP ticket threads/transcripts, suggestions/voting, private player notes, version-aware player inventory snapshots with rollback restore, persistent staff freeze, maintenance countdown/bypass, and native per-world gamerule editing including `playersSleepingPercentage`.
- **Chat:** private messaging/reply, persistent ignore, staff chat, explicit global/trade/help/staff channels, offline mail with retention, and configurable normal-chat filters/anti-spam.
- These are intentionally documented as partial migrations. They do not establish full feature parity with the original repositories.


### Public tax preview API

`SourceCoreApi.taxes().calculate(kind, currencyId, grossAmount, subjectUuid)` exposes the shared progressive tax calculator to other SourceCore modules and third-party plugins. It is a preview/calculation API only; transaction paths must still use the tax-aware ledger hooks so tax, balances and operation receipts commit atomically. The returned future fails while the Treasury module is disabled.


### Public NPC trader resolver

`SourceCoreApi.traders().resolveNpc(npcKey)` asynchronously resolves a stable NPC provider key to an enabled/registered trader ID. External NPC plugins can use this bridge without SourceCore linking against Citizens or another NPC implementation. An empty optional means no binding or the Traders module is unavailable.

## Optional PlaceholderAPI bridge

The PAPI expansion is registered only when PlaceholderAPI is present. Placeholder requests read immutable snapshots; they do not query SQLite or touch mutable Bukkit state on the requesting thread.

Available placeholders include:
- `%sourcecore_tps%`, `%sourcecore_mspt%`, `%sourcecore_memory_percent%`
- `%sourcecore_afk%`, `%sourcecore_idle_seconds%`, `%sourcecore_ping%`, `%sourcecore_playtime%`
- `%sourcecore_god%`, `%sourcecore_language%`, `%sourcecore_sounds%`
- `%sourcecore_minions_count%`, `%sourcecore_minions_active%`, `%sourcecore_minions_stored%`

Minion placeholders are backed by a grouped SQLite summary refreshed asynchronously at a bounded interval and published as an immutable UUID-keyed cache. When the Minions module is disabled, those placeholders return no value rather than performing fallback database work.


## Shared cosmetics module

The unified `cosmetics` module stores ownership and one equipped item per cosmetic type in SourceCore SQLite. It uses a durable purchase journal plus the shared economy ledger: each attempt receives a persisted purchase ID, payment uses a stable idempotency key, and ownership/equipment plus completion state commit atomically. Interrupted PREPARED purchases are recovered on startup; insufficient-funds attempts can be retried with a new purchase ID, and MANUAL_REVIEW rows block duplicate charges. The catalog is configured in `cosmetics.yml`; the GUI supports categories, pagination, purchase, equip and unequip.

Supported types in this implementation:
- Prefix and tag values (available as PlaceholderAPI values for chat/tab integrations).
- Name color and chat color (chat color accepts bounded legacy color codes).
- Join/quit messages, join titles, vanilla glow, ambient particles, twelve named animated particle patterns and arrow projectile trails (including animated trails). Glow cleanup only reverses glow that SourceCore itself applied; particle and projectile work uses one bounded shared scheduler and does not force-load chunks.

PlaceholderAPI values (identifier `sourcecore`):
- `%sourcecore_cosmetics_prefix%`
- `%sourcecore_cosmetics_tag%`
- `%sourcecore_cosmetics_namecolor%`
- `%sourcecore_cosmetics_chatcolor%`
- `%sourcecore_cosmetics_joinmsg%`
- `%sourcecore_cosmetics_quitmsg%`
- `%sourcecore_cosmetics_jointitle%`, `%sourcecore_cosmetics_glow%`, `%sourcecore_cosmetics_particle%`, `%sourcecore_cosmetics_arrowtrail%`

The one-time importer merges supported catalog entries and UUID-keyed ownership/equipment from legacy `plugins/SourceCosmetics` and `plugins/SourceChat` files. It creates a backup before changing the new SourceCore catalog, fingerprints both catalog and player-data imports to prevent removed entries/ownership from silently reappearing, defers ownership import when a supported item is missing from the imported catalog, and never edits or deletes the legacy files. Unsupported legacy effect types are not converted automatically. If the old cosmetics plugin used name-derived identity mode (including auto mode on offline-mode servers), player-data import is deferred and purchase/equip/grant/revoke operations fail closed rather than trusting the UUID-shaped legacy key; keep the old data as a recovery source until identity reconciliation is implemented. Unreadable source files, changed post-import fingerprints, missing catalog entries and safety-cap overflow also fail closed.

Loadout presets, limited-circulation serials, admin testing, and the full legacy catalog editor are still pending. Unknown animation/effect values remain disabled without deleting player ownership.


### Public cosmetics API

Third-party plugins can obtain `SourceCoreApi` through Bukkit's ServicesManager and use `api.cosmetics()`:
- `equipped(Player, type)` returns the permitted equipped cosmetic's type/id/display/value metadata.
- `owns(UUID, type, id)` checks durable ownership (including zero-price items).
- `value(Player, type)` returns the permitted equipped value or an empty string.

The bridge is module-aware and returns neutral values while Cosmetics is disabled. It does not expose mutable internal catalog/config objects or allow callers to bypass purchases and staff permissions.


## Public moderation bridge

The public `SourceCoreApi.moderation()` bridge exposes UUID-based mute status and asynchronous punishment history. It returns neutral values when the Punishments module is disabled. History entries include the stable punishment ID, target UUID/name, type, reason, creation time, optional expiry and active state.

The native Punishments module is the current fallback authority. Provider-specific LiteBans, AdvancedBan and LibertyBans adapters are not yet connected in SourceCore; do not treat the presence of those plugins as provider integration.
## Rules for every migration PR

- One domain or one shared foundation per PR.
- No direct commits to `main`.
- No source project is deleted or rewritten during migration.
- No feature is silently dropped; document intentional replacements and compatibility changes.
- No new JUnit/Surefire/`src/test` expansion as a substitute for the user's preferred GitHub/Universe validation workflow. Existing tests and build checks are not removed without a separate evidence-based decision.
- CI failures are reported, not hidden; no certification claims without matching evidence.


### Shared permission bridge (implemented)

- The public `SourceCoreApi.PermissionService` delegates permission decisions to Bukkit's `CommandSender#hasPermission` and `isOp` contracts.
- This intentionally avoids a hard dependency on LuckPerms, Vault or another permission plugin. Compatible providers already integrate with Bukkit's permission checks.
- Consumers can ask for one permission, any of a collection, all of a collection, or operator status. Null senders, blank permission nodes and empty collections fail closed.
- Rank/group creation and provider-specific administration remain separate adapter capabilities for the future Source-Admin migration; this bridge does not pretend Bukkit's permission check API can create groups.



## SourceGames runtime integration

The SourceGames domain now runs inside SourceCore as a dedicated runtime adapter. Arena and map recovery/configuration files remain under the SourceCore data folder; player statistics use the canonical SourceCore SQLite database and are imported from the legacy statistics database through a bounded, fingerprinted, read-only migration. Game rewards use the shared Economy API and pending offline rewards have bounded recovery handling. The module includes the game registry, event/session manager, menu/input services, placeholders, world/lobby controls, block journal, backups and configuration migration. This is a runtime integration, not a separate plugin or separate economy authority.

## Economy circulation analytics

The economy-analytics module writes exact-decimal snapshots to the existing analytics table, reports supply and account distribution, tracks transaction volume and calculates 24-hour supply movement/velocity. Configurable low-treasury, supply-growth and player-concentration alerts are deduplicated. The /ecostats command is a read-only operational surface; the full legacy analytics dashboard/rankings remain pending.

## Optional CoreProtect history adapter

When CoreProtect v13+ is installed, SourceCore can query read-only block/entity/container/item activity for a bounded historical window through the provider's public API, using reflection and its own classloader. CoreProtect remains optional. The integration exposes history and loaded-chunk-only navigation; it does not expose rollback or destructive CoreProtect operations.



## SourceChat announcement groups

The announcements module reads independent YAML groups from the SourceCore data folder and supports bounded sequential or weighted-random delivery through chat, title, actionbar, sound and bossbar. Group/message filters include online-player counts, permissions, worlds and exclusions. Player notification preferences are respected. Legacy SourceChat announcement files are copied once without modifying the originals or overwriting existing SourceCore files. Arbitrary console commands from legacy announcement entries are preserved as data but never executed by this module.



## Optional economy money sinks

The economy-sinks module supports prorated upkeep for player shops and player-owned companies plus optional offline inactivity decay. It is enabled as a module but its sink policy is inert by default: economy.yml sets sinks.enabled=false and every fee/decay value to zero. When explicitly configured, charges use the shared idempotent ledger; shop upkeep failure closes the shop, online players are excluded from inactivity decay, and work is bounded per pass. The default destination is the Treasury; system burn requires explicit BURN configuration. /sinks reload only reloads settings and never triggers an immediate charge.



## SourceChat literal FAQ chatbots

The optional chatbots module supports exact, starts-with and contains literal triggers, bounded private responses and per-player cooldowns. It does not evaluate regular expressions, dispatch console commands, speak publicly or call external AI services. Legacy chat-bots.yml is copied once without modifying the original or overwriting an existing SourceCore config. The module starts after chat-filters so blocked messages cannot trigger a bot.
