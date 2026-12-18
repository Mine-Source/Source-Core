# Phase 1 — Commit-pinned repository audit (initial pass)

Audit date: 2026-12-17. This is a structural/source inventory, not a feature-complete behavioral audit or production certification. Counts below come from recursive Git trees on each repository's `main`; all trees were returned with `truncated=false`. Re-fetch every tree before using these SHAs for later migration work.

## Repository baselines

| Repository | Main tree SHA | Files | Main Java | Test Java | YAML |
|---|---|---:|---:|---:|---:|
| Source-Core | `e4a313ae528613e6adeb2b6fd60b6d1720947fef` | 140 | 100 | 16 | 11 |
| Source-Economy | `bb6ba4cff82270a55c4ebb5f0b5d87453fc51a65` | 146 | 111 | 8 | 8 |
| Source-Warp | `dcc967a74dcce2ac9ca408595b5780e3c081333d` | 137 | 83 | 6 | 45 |
| Source-Admin | `4c29ca3d514118e807b188613215566e12259856` | 242 | 167 | 25 | 27 |
| Source-Chat | `ea390340f263cd9d5cd2d1294be38cb78dae92c4` | 126 | 57 | 8 | 48 |
| Source-Cosmetics | `578aad369e472b49cf5554ea2c600f578657c906` | 36 | 26 | 1 | 7 |
| Source-Games | `3782bd92a233d339a19a5c0f30c6eeb19744ee17` | 61 | 42 | 1 | 15 |
| MineSource-Universe | `129045a68079c1b38ee3e7a0de4a2735c5786568` | 21 | 0 | 0 | 2 |

No tracked `.db`, `.sqlite`, or `.sql` files were found in these trees. This does **not** mean the plugins do not create runtime databases; database locations, schemas, migration histories, YAML player data and serialized formats still require code-level inspection.

## Functional inventory from source layout

### Source-Core
Existing foundations include plugin bootstrap; basic module manager; command registry; configuration/settings; GUI framework and admin menus; localization; PlaceholderAPI hook; SQLite database, migrations, player repository/service; performance diagnostics and alerts; entity tracker; cleanup; block/entity/item/redstone limit modules; protection and public API/events. It already has 16 Java test files. The current core is not yet proven to provide a general dependency graph/service registry or all shared contracts required by the unified architecture. Inspect implementations before reusing or replacing them.

### Source-Economy
Distinct domains visible in source include economy/wallet, ledger, currencies, transactions, mailbox, bank, auctions, analytics, bazaar/market, companies, player shops, showcase, sinks/taxes, stocks, trade, traders, treasury, Vault and PlaceholderAPI bridges, plus a separate GUI framework. High-priority migration risk: preserve ledger invariants, transaction atomicity, account/currency semantics, mailbox delivery/recovery and every market-related data model. Do not reimplement or flatten these as a simple balance API.

### Source-Warp
Commands cover homes, server/player warps, portals, teleport, TPA and main/admin flows. Services and repositories include homes, player warps, portals, server warps, spawn, RTP, back/history, safe-spot checks, cooldowns, permissions, economy and Vault, PlaceholderAPI and WorldGuard adapters. Its resources include a large menu catalogue (45 YAML files in the repository overall), messages, sounds, categories, teleport and economy configuration. Migration must preserve location/world identity and safe-teleport rules.

### Source-Admin
Contains bootstrap/core module management, configuration/language/permission/service registries, SQLite migration and repositories, a substantial GUI suite, player tools, audit, community/helpop/reports/suggestions, moderation cases, permissions, CoreProtect integration, and punishment adapters for AdvancedBan, LibertyBans and LiteBans. Also includes LuckPerms and PlaceholderAPI bridges. Preserve provider capability checks and ensure optional providers do not prevent startup when absent.

### Source-Chat
Contains channels, chat listeners, commands, filters and multilingual filter resources, moderation, mail, chat bots, Discord gateway/webhook paths, profiles/preferences, announcements, join/quit/death messages, menus and chat games. Resource inventory is broad (48 YAML files). It overlaps with Admin moderation/community and Games/chat-game concepts; define ownership boundaries rather than migrate duplicate features twice.

### Source-Cosmetics
Contains catalog/store/importer, ownership/equip-related services, cosmetic types, shop, styling/text, effects/events, menus, admin and player commands, PlaceholderAPI expansion and a bridge. Small repository, but it must be reconciled with Source-Chat's chat/name formatting and Source-Economy's purchase/transaction services.

### Source-Games
Contains arenas, sessions, event manager, minigame registry and implementations (including parkour, spleef, TNT run, dropper, boxing, sumo, knockback and block party), map/world control, safety rules, backups/block journal, pending-session store, stats database, rewards, GUI, PlaceholderAPI. High-risk areas: world mutation rollback, player inventory/state restoration, pending session recovery and reward idempotency.

## Platform and build-system findings

The user's current platform decision is Paper primary and Spigot mandatory; other forks are deferred and Folia is unsupported.

- Source-Core POM has Paper default profile and a `spigot-audit` profile. It currently declares JUnit and Mockito test dependencies and has existing tests; preserve these unless separately reviewed. Do not add more test-framework scaffolding as a substitute for server runtime validation.
- Source-Economy POM has Paper and Spigot profiles. Its current build workflow also contains Purpur build/runtime checks; remove Purpur from the final unified product's required matrix, but do not modify the historical source repo solely to satisfy the new scope.
- Source-Admin POM has a Spigot profile and a Purpur profile. Its default server API is Paper.
- Source-Warp POM directly depends on Paper API and has no Spigot compile profile in the inspected main POM.
- Source-Chat POM directly depends on Paper API and has no Spigot compile profile in the inspected main POM.
- Source-Cosmetics POM directly depends on Paper API and has no Spigot compile profile in the inspected main POM.
- Source-Games POM directly depends on Paper API and has no Spigot compile profile in the inspected main POM.

Therefore, the old projects' stated/assumed compatibility must not be inherited automatically. SourceCore must be validated against Spigot from its own shared code and platform adapter boundary. Paper-only API references in migrated code need to be isolated or replaced.

## CI and open-PR observations (snapshot; re-fetch before action)

Open PRs observed:
- Source-Core: #21 architecture/continuity docs (Draft); #20 virtual MobStacker (Draft); #19 shared QA test bench (Draft); #16 concurrent preferences test (ready); #15 shared assurance runner (ready).
- Source-Economy: #34 shared assurance (ready); #33 SQLite driver isolation (ready).
- Source-Warp: #11 shared synthetic Paper assurance (ready).
- Source-Admin: #11 shared assurance (ready).
- Source-Chat: #52 shared assurance (ready); #51 platform-neutral backend contract (Draft); #50 mail GUI integration (Draft); #49 moderation expansion (Draft); #48 chatbot/Discord hardening (Draft); #47 moderation corpus (Draft); #46 moderation coverage (Draft); #45 admin boundary (Draft).
- Source-Cosmetics: #13 shared assurance (ready); #12 ecosystem integration audit (Draft).
- Source-Games: #6 shared assurance (ready); #4 integration/session isolation audit (Draft).
- MineSource-Universe: #4 universal assurance runner v3 (Draft).

Recent workflow observations at the queried commit SHAs:
- Source-Core MobStacker PR head `67b1cc8a972a0999af7e7854c9db88eb08249d5c`: Build and Release and Simulated Player Load Test both completed successfully (run IDs 50176852960 and 50176852761). This is useful evidence for that PR's tested scope only, not a complete plugin certification.
- Source-Admin assurance PR head `8d778210f03c912b35f342999a38fe1fa675c3ed`: assurance, Spigot runtime smoke, standalone integration and API compatibility jobs observed successful.
- Latest queried shared-assurance build runs failed at the step named `Shared synthetic-player production assurance` in Source-Economy (50010318510), Source-Warp (50010537567), Source-Chat (50010188755), Source-Cosmetics (50010347899) and Source-Games (50010332751). The job logs have now been inspected; these are concrete failed assertions, not a generic build or Maven failure:
  - **Economy — 12 assertions:** GUI sweep reached configured limits (20 menus / 100 buttons) with queued states remaining in 11 GUI roots; transfer scenario's expected balance message did not match the actual `[Eco] Saldo de SourceQAGuest: | Monedas: $100.00` transcript.
  - **Warp — 9 assertions:** GUI path replay could not reopen several menu paths; two button identities changed between opening and replay; configured traversal ended at 20/40 menus with 1 state remaining despite reaching 1000 button interactions.
  - **Chat — 21 assertions:** private-message scenario lacks required cleanup; 10 runtime commands (`ayuda`, `comandos`, `dc`, `discord`, `guia`, `info`, `pagina`, `servidor`, `tienda`, `web`) are absent from the manifest inventory; GUI path/button replay is unstable; `/mail` did not open an inventory; private-message reply failed because the target had private messages disabled.
  - **Cosmetics — 2 assertions:** GUI traversal hit 120/120 button cap with 102 states remaining; diagnostics reported 81 config errors, including invalid/unsupported formatting values in namecolor/chatcolor catalog entries.
  - **Games — 3 assertions:** GUI path replay could not reopen three admin menu paths.
  These results expose a mixture of incomplete test budgets, manifest/scenario defects, GUI replay instability and likely product/configuration defects. They must be triaged separately; do not weaken or bypass the assurance gate to make the runs green.
- Universe main currently exposes a reusable Java assurance workflow, JSON schema and manifest template. The reusable workflow validates a manifest and runs Maven goals; the template's inventory/scenario arrays are empty. The main tree contains no Java runtime runner. PR #4 is still Draft in the observed snapshot. Treat Universe as a useful contract/CI foundation, not a completed universal server certification lab.

## Migration blockers and risks to resolve before implementation

1. **Paper/Spigot API drift:** Warp, Chat, Cosmetics and Games have Paper-only Maven dependencies in their current main POMs; migrated code needs a Spigot compile gate and API usage audit.
2. **Shared-domain duplication:** multiple projects have their own GUI, config, language, command, player, economy and storage layers. Extract contracts and adapters; do not merge frameworks wholesale.
3. **Ownership collisions:** Chat/Admin moderation, Chat/Games minigames, Cosmetics/Chat formatting, Economy/Cosmetics purchases, Warp/Economy charges, and Admin/SourceCore diagnostics need explicit service ownership.
4. **Persistence unknowns:** no database file is committed; inspect all SQL statements, schema versions, data directories, YAML player stores, config migration code, serialization and plugin lifecycle before designing importers.
5. **QA signal gap:** several shared-assurance builds fail at one common synthetic-player step. Obtain detailed logs and isolate whether this is runner contract, scenario setup or plugin behavior before relying on that gate.
6. **Universe maturity:** empty manifest template and absence of runner runtime on main mean the assurance kit must be validated end-to-end and its evidence artifacts inspected before being treated as certification.

## Next audit actions

1. Triage the five failed assurance runs into runner-budget/replay defects, manifest omissions, scenario setup problems and real product/configuration defects; fix the manifests and products without relaxing required coverage.
2. Complete command, permission, plugin descriptor, database schema, YAML persistence and optional dependency inventories for every source repo.
3. Run a source-level Paper-only API scan for Warp, Chat, Cosmetics and Games and define the common Bukkit/Spigot boundary.
4. Produce the feature-parity/ownership matrix and migration map into SourceCore modules.
5. Re-audit MineSource-Universe PR #4 and define which runtime scenarios it can actually execute on Paper and Spigot.

## Audit limitations

This pass inventories repository structure, POMs, selected workflows, open PRs and recent workflow summaries. It does not yet prove runtime correctness, feature parity, data migration safety, security or performance. No source repository main branch was modified and no PR was merged during this audit.


## Shared QA runner change under validation

- Source-Core PR #15 branch `qa/universal-production-assurance` was updated at commit `eacb32a91948d122ed40181e95cbe33a5af5e4cb`.
- Change: run declared player scenarios before feature/GUI probes. The previous order ran GUI sweeps first; the sweep clicks controls, and a settings button such as `/togglemsg` can persistently change player preferences before a later scenario expects its default state.
- This specifically addresses a confirmed test-order contamination path behind Source-Chat's private-message scenario. It does **not** fix the missing scenario cleanup declaration, command inventory omissions, GUI path replay failures, GUI coverage budgets, or cosmetics diagnostics.
- CI for PR #15 head `eacb32a91948d122ed40181e95cbe33a5af5e4cb` was queued at the last check (Build and Release, Assurance Kit Validation, Security Analysis). Do not treat the change as validated until these runs complete.


## Cosmetics diagnostics source inspection

- Inspected `Doctor.java`, `Cosmetics.java`, `CatalogPack.java`, `Styler.java` and `CType.java` on Source-Cosmetics main.
- `NAMECOLOR` and `CHATCOLOR` values are intentionally color specifications that are converted through `Styler.spec` and `QuickSetup.build` into MiniMessage color/gradient markup. The diagnostics report's 81 invalid config values therefore needs deeper tracing through the generated `cosmetics/namecolor.yml` and `cosmetics/chatcolor.yml` contents and the strict parser; do not assume that raw palette strings themselves are stored in the final YAML.
- This is recorded as an unresolved runtime configuration/diagnostics defect until the generated data and exact offending entries are captured from the assurance artifact. Do not patch the catalog or disable Doctor validation without that evidence.


## 2026-12-17 Panama / 2026-12-18 UTC — refreshed platform compatibility evidence

The following default-branch commits and POM blob SHAs were re-fetched during the resume audit. These are the exact source snapshots for this compatibility matrix:

| Legacy repository | `main` commit | `pom.xml` blob | Server API declaration / Maven profile evidence |
|---|---|---|---|
| Source-Warp | `dcc967a74dcce2ac9ca408595b5780e3c081333d` | `52509f41b9554178910fb038f0fd67616b8743b7` | Direct `io.papermc.paper:paper-api`; no Maven `<profiles>` block. |
| Source-Chat | `ea390340f263cd9d5cd2d1294be38cb78dae92c4` | `4bc417dbba4696481ff1b3354bfa5c0c41ef6628` | Direct `io.papermc.paper:paper-api`; no Maven `<profiles>` block. |
| Source-Cosmetics | `578aad369e472b49cf5554ea2c600f578657c906` | `02ba0a82d7bcb0c04da821ef1f8baffe20578080` | Direct `io.papermc.paper:paper-api`; no Maven `<profiles>` block. |
| Source-Games | `3782bd92a233d339a19a5c0f30c6eeb19744ee17` | `95d0b071e47ee2f8d55c7ef461eb59b1c50b7940` | Direct `io.papermc.paper:paper-api`; no Maven `<profiles>` block. |
| Source-Admin | `4c29ca3d514118e807b188613215566e12259856` | `0498e1c268ff3c416842f8bc151fad048666c3bd` | Defines `spigot-compatibility` and `purpur-compatibility` profiles; profile-selected server API. |
| Source-Economy | `bb6ba4cff82270a55c4ebb5f0b5d87453fc51a65` | `51a41654bf3d832a45826e8e426ddbbd72364996` | Defines `paper-api` and `spigot-api` profiles. |

### Migration consequence

- Warp, Chat, Cosmetics and Games cannot be treated as Spigot-buildable by simply moving their packages into SourceCore. Their dependency and source API boundaries must be audited and adapted before a mandatory Spigot build can pass.
- Admin and Economy have explicit compatibility profiles, but their profile-specific source usage still requires compile/runtime verification after integration; a profile's presence is not proof of API portability.
- This is a POM-level result only. A complete Java import/API usage scan and per-feature adapter map remain outstanding. No legacy repository was modified.
