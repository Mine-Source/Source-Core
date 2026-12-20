## Resume checkpoint — 2026-12-19 — games catalog, SQLite isolation and company stock custody

- Existing integration remains on `integration/unified-platform-foundation`, PR #21 only; keep it open, Draft and unmerged.
- Added the SourceGames player-facing mode catalogue recovered selectively from closed-unmerged Source-Games PR #5: `/games play <mode>`, tab completion, a configurable GUI catalogue, Spanish/English text, and selection that opens sign-ups only when the mode is enabled, the recovery gate is ready, the event phase is IDLE and a valid arena exists.
- Reviewed Source-Economy PR #33 and applied its relevant isolation fix to SourceCore: Shade relocates `org.sqlite` to `dev.sourcecore.lib.sqlite`, and the shared database explicitly loads the relocated driver. PR #33's unrelated staging/GUI audit scripts were not copied.
- Company product creation no longer accepts synthetic initial stock. The service rejects nonzero stock and the GUI no longer asks staff to type a quantity, preventing stock from being minted without inventory custody. Durable inventory-backed restocking is still outstanding and must be implemented before Company parity is complete.
- Cosmetics already suppresses particles/animations and arrow trails while players carry `sourcegames:active-session` or `sourceadmin:vanished` metadata; its settings are configurable and enabled by default. Continue auditing the remaining cross-module contracts and title handoff.
- No build, tests, simulations, server runs or GitHub Actions were executed. Do not start validation until the user authorizes it.
- Outstanding scope remains substantial across all six domains: Economy custody and market lifecycle; Warp legacy portal/GUI/effect parity; Admin punishment-provider adapters and staff recovery; Chat inbound Discord, moderation, names/MOTD/tokens/chat games/mail attachments; Cosmetics full legacy parity; Games DB-backed pending-item rewards, active-session recovery and full legacy catalogue/events. Do not mark this project complete until those are implemented.

---

## Resume checkpoint — 2026-12-19 (latest code session)

- Working branch: `integration/unified-platform-foundation`; PR #21 remains the only integration PR and must stay open, Draft and unmerged.
- Latest code work in this session: corrected Bazaar market-order liquidity to use unfilled quantities; restored bounded, decimal-based stock price discovery; scheduled that task with the Stocks module lifecycle; exposed Bazaar, Stocks and Trade controls in `economy.yml`.
- The branch contains unvalidated programming changes. No builds, tests, simulations, server runs or GitHub Actions were launched in this session. Do not inherit CI evidence from earlier SHAs as validation of this head.
- SourceCore already contains Bazaar, Stocks, Showcase and Trade modules/services and invokes the SourceChat committed-attachment importer from `SocialChatModule`; continue reviewing for behavioral parity and correctness rather than recreating these modules.
- Keep the six migration targets unchanged: Source-Economy, Source-Warp, Source-Admin, Source-Chat, Source-Cosmetics and Source-Games. Source-AnticheatVolt remains completely out of scope.
- Next action: continue static feature-parity review of the six existing SourceCore domains and their legacy repositories/PRs; fix concrete omissions in the existing branch only. No new branches or PRs.

---

## Final resume pointer — latest documentation checkpoint

- Latest PR #21 branch commit before this pointer: e40c54a96e28bebe904c54dc5d1f5c906f121404. This includes the refreshed POM compatibility matrix, quantitative load-artifact findings, and MobStacking test-coverage review in the work log.
- The last code-bearing SourceCore commit remains e07cc57216c0276c04273e3c9ff90dd1aa6b396e. Its build and sustained synthetic-load workflows passed. Later commits on PR #21 are documentation-only; the latest observed rerun for documentation commit aca567e8aca81dacac142104e6fb2069cc6ac957 had Build and Release in progress and Simulated Player Load Test queued at the time of this checkpoint.
- PR #21 remains open, Draft, unmerged. PR #15 and #20 remain open; no merge or main-branch write was performed.
- The next active task is to verify the current PR #21 CI, then implement the missing MobStacking behavioral assertions and continue the Java-level Paper/Spigot API inventory.
# SourceCore — Project Continuity and Recovery

## Latest resume checkpoint — refreshed compatibility audit

- PR #21 architecture branch is open, Draft, unmerged. Functional commit e07cc57216c0276c04273e3c9ff90dd1aa6b396e passed build, Paper 1.26.3, Spigot, ARM64 and 35-client / ~12-minute synthetic load with SQLite restart validation (see quantitative evidence below).
- The load artifact review recorded 20.0 TPS, 3.8 ms final one-minute average tick time, 48.66% mean CPU, 17.14% mean memory, clean server logs/shutdown and successful restart persistence checks. This is bounded CI evidence, not a soak or full certification.
- Refreshed Phase 1 compatibility audit at docs/audits/PHASE-1-INITIAL-REPOSITORY-AUDIT.md: POMs are pinned to the latest observed legacy main commits. Warp, Chat, Cosmetics and Games each declare Paper API directly and have no Maven profiles; Admin has Spigot/Purpur profiles; Economy has Paper/Spigot profiles. Full source API scan remains pending.
- PR #15 exact head 681be8b96cef5799703a462fa11a7a18a006a699: build, kit validation and security analysis all succeeded.
- PR #20 exact head d404d401e8de530d095ac36b443ebf354bb1b417: build succeeded; isolated merge/recovery behavior still needs exact-head load evidence.
- Source-Chat PR #52 exact head 4c421a4e1a1d7e71b275df060b3d4ad355f339d0: build, kit validation and security analysis succeeded.
- Docs-only commits were added to PR #21 to refresh the recovery checkpoint, quantitative evidence and platform audit. CI runs created by intermediate documentation commits were superseded/cancelled by subsequent commits; validate only checks matching the final branch head.
- No PR was merged and no main branch was changed.

### Next action

1. Verify build and simulated-load CI against the final PR #21 head after these audit-document commits.
2. Continue the Java-level Paper-only API scan and feature/command/permission/storage inventory for all six legacy repos.
3. Add isolated MobStacking merge, stack-cap, recovery and third-party reward-conservation evidence.
4. Use the inventory to finish shared SourceCore contracts and then begin staged migrations. Do not infer dependencies or mark the project production-ready.

## Latest checkpoint — 2026-12-17 Panama / 2026-12-18 UTC

- **Current architecture branch head:** `e07cc57216c0276c04273e3c9ff90dd1aa6b396e` on `integration/unified-platform-foundation`; PR [#21](https://github.com/Mine-Source/Source-Core/pull/21) remains open, Draft, unmerged.
- **PR #21 exact-head CI:** Build and Release run [50207153187](https://github.com/Mine-Source/Source-Core/actions/runs/50207153187) succeeded. Jobs `build`, `paper-26-3-smoke`, `spigot-smoke`, and `arm64-smoke` all succeeded; `release` was skipped as expected for an unmerged PR. Simulated Player Load Test [50207153114](https://github.com/Mine-Source/Source-Core/actions/runs/50207153114) succeeded, including ramp-up/sustained synthetic-player workload, clean stop, SQLite integrity, saved player records, restart against existing DB, post-restart integrity, and server-error rejection. Diagnostic artifact `sourcecore-load-test-50207153114` exists and expires 2027-01-01.
- **PR #15 exact-head CI:** branch `qa/universal-production-assurance`, head `681be8b96cef5799703a462fa11a7a18a006a699`, remains open and unmerged. Build [50206946759](https://github.com/Mine-Source/Source-Core/actions/runs/50206946759), assurance-kit validation [50206946758](https://github.com/Mine-Source/Source-Core/actions/runs/50206946758), and security analysis [50206946787](https://github.com/Mine-Source/Source-Core/actions/runs/50206946787) all succeeded.
- **PR #20 MobStacking:** latest observed head `d404d401e8de530d095ac36b443ebf354bb1b417`, open Draft, unmerged. Build [50189069078](https://github.com/Mine-Source/Source-Core/actions/runs/50189069078) succeeded. No current-head isolated merge/recovery load-test evidence was found in the queried run list; do not mark behavior certified.
- **Source-Chat PR #52:** head `4c421a4e1a1d7e71b275df060b3d4ad355f339d0`; build [50187412108](https://github.com/Mine-Source/Source-Chat/actions/runs/50187412108), assurance-kit validation [50187412009](https://github.com/Mine-Source/Source-Chat/actions/runs/50187412009), and security analysis [50187412169](https://github.com/Mine-Source/Source-Chat/actions/runs/50187412169) succeeded. This is not full feature certification.
- **Scope truth:** PR #21 now contains runtime foundation changes (service registry, dependency-aware module lifecycle, adaptive performance budget, bounded cleanup preview), but none of the six legacy feature domains has been migrated into the unified JAR. Full production certification is not achieved.
- **No merges or main-branch writes were made.**

### Quantitative load artifact review — run 50207153114

- Inspected the exact-head artifact `sourcecore-load-test-50207153114.zip` (server.log, restart.log, server-log-tail.txt, process-metrics.txt).
- The synthetic client run connected 35 distinct clients (`LoadBot00` through `LoadBot34`) and sustained the workload for approximately 12 minutes. Paper reported 20.0 TPS in each periodic one-minute sample; the final tick-time report showed 3.8 ms average over one minute (maximum observed spike 127.2 ms).
- Twenty process samples: mean CPU 48.66%, range 34.8–80.3%; mean memory 17.14%, range 16.8–17.2%; RSS mean approximately 2.63 GiB, range approximately 2.58–2.64 GiB.
- No `[ERROR]`, `[SEVERE]`, Java exception or fatal marker was found in the primary server log. The only startup warnings were expected CI offline-mode and Paper-version notices.
- Shutdown completed cleanly. The server restarted against the existing database; SourceCore loaded and reported 13/14 modules active, and the restart workflow completed SQLite integrity and persisted-player-record checks.
- Interpretation: positive baseline evidence for this bounded synthetic workload and persistence/restart path. It is not a soak test, a broad feature-coverage test, or proof of production readiness; no claim is made about real-world player behavior or all hardware.

### Next action from this checkpoint

1. Inspect the load-test artifact from run 50207153114 and record quantitative evidence (player count, duration, TPS/MSPT, memory, server log findings) rather than relying only on a green job.
2. Continue Phase 1 commit-pinned feature/command/permission/storage/integration inventories and Paper-only API scan for the six legacy repositories.
3. Add behavioral evidence for MobStacking merge/recovery/drop conservation on its exact latest head before considering PR #20 ready.
4. Continue Phase 2 shared contracts only after the remaining inventory identifies actual consumer requirements; do not guess module dependencies.
5. Keep all work on PR branches; do not merge drafts or claim full production readiness.


> This file is the canonical resume point after a connection loss, conversation reset, or handoff. Update it whenever a meaningful task starts, changes state, is blocked, or finishes.

## Project objective

Deliver one `SourceCore.jar` containing the migrated capabilities of Source-Economy, Source-Warp, Source-Admin, Source-Chat, Source-Cosmetics, and Source-Games, plus the agreed new SourceCore systems. Preserve functionality and data; do not blindly copy projects or erase the original repositories.

## Fixed decisions

- **Platforms:** Paper is primary; Spigot compatibility is mandatory. Purpur and other forks are deferred. Folia is unsupported.
- **Artifact:** one distributable `SourceCore.jar`; feature domains are independently configurable modules, not runtime plugin dependencies.
- **Architecture:** shared services for modules, commands, permissions, players/profiles, economy transactions, SQLite/storage, GUI, localization, integrations, scheduling, audit/events/API.
- **Migration safety:** preserve old repositories and source data; backup, dry-run, idempotency, integrity verification and rollback for imports.
- **Workflow:** no direct commits to `main`; use branches and PRs. Do not merge drafts or claim production readiness without evidence.
- **Validation:** GitHub Actions and MineSource-Universe simulations are preferred. Do not expand JUnit/Surefire/`src/test` as a substitute for runtime/CI validation; do not remove existing tests blindly.
- **Concurrency:** up to three independent workstreams may proceed in parallel, but shared files and dependent architecture changes must be serialized.

## Six-phase master plan

| Phase | Scope | Exit condition |
|---|---|---|
| 1. Audit and QA foundation | Audit all seven repos; inventory features, commands, permissions, GUIs, configs, storage, integrations and open PRs; improve MineSource-Universe | Baselines and inventories tied to commit SHAs; runner limitations and supported scenarios documented |
| 2. SourceCore foundation | Dependency-aware module lifecycle, service registry, shared APIs, storage/migrations, GUI/localization, command and permission contracts, Paper/Spigot adapters | Core contracts implemented and validated on Paper and Spigot |
| 3. Six project migrations | Economy, Warp, Admin, Chat, Cosmetics, Games as independent modules; parity and data importers | Feature parity matrix complete; migration dry-runs and runtime scenarios pass |
| 4. Intelligent performance systems | Performance diagnostics/protection, entity engine, virtual stacking, native-first cleanup/ClearLag-like alerts | Bounded workloads, safe recovery, per-world controls and measured runtime behavior |
| 5. Automation and advanced protection | Minions with offline simulation, redstone/block/hopper/piston/dispenser limiters, exploit and item/inventory protection | Persistence, idempotency, anti-abuse and performance scenarios pass |
| 6. Final assurance and release | Full Paper/Spigot matrix, migration rehearsals, recovery, load/soak, documentation and release | All mandatory gates pass for exact release SHA; limitations disclosed |

## Workstream policy

Three workstreams are allowed only when dependencies do not overlap:

1. **Audit/inventory:** source repositories, feature parity, data and compatibility.
2. **QA infrastructure:** MineSource-Universe scenarios, ephemeral Paper/Spigot runtime and evidence artifacts.
3. **Core foundation:** SourceCore architecture and isolated contracts.

Do not run concurrent edits against the same file, module contract, database schema, or branch. Every workstream must report its branch, PR, base SHA, head SHA, changed files, CI status, blockers and next action.

## Current verified checkpoint

**Checkpoint date:** 2026-12-17 (Panama local date)  
**Repository:** `Mine-Source/Source-Core`  
**Default branch:** `main`  
**Working branch:** `integration/unified-platform-foundation`  
**Current working branch head:** `6891a7f3d8bd7b6e63bab7fd37ba486188488831`  
**Architecture PR:** [#21](https://github.com/Mine-Source/Source-Core/pull/21) — open, Draft, not merged. It now contains runtime foundation work, not just documentation.

### Verified implementation in PR #21

- Owner-scoped typed `ServiceRegistry`; core services are registered before module startup.
- Dependency-aware module lifecycle: declared dependency graph, topological startup, missing/cycle blocking, reverse-order shutdown, and module-owned service cleanup. Existing modules still declare no dependencies until their actual service contracts are audited.
- Adaptive performance budget with NORMAL / DEGRADED / CRITICAL tiers, configurable thresholds, sustained samples, minimum tier duration and per-signal recovery hysteresis.
- Adaptive budget scales only SourceCore-owned work: entity tracker scan/population budgets, item-stacking queue batches and cleanup batches. Critical tier defers non-critical hotspot ranking; gameplay rules and entity state are not automatically changed.
- Performance GUI displays adaptive tier, reason and work percentage; Spanish and English strings are present.
- Cleanup preview scans are bounded to 100,000 inspected entities and 20,000 candidates. A limit hit blocks confirmation/execution rather than silently cleaning a partial result.

### PR #21 CI evidence

- Previous head `8dc1a69d4bdfa94cdaeaf6c39b6d695516eea13`: Build and Release passed, including build, Spigot smoke, Paper 1.26.3 smoke and ARM64 smoke; release was skipped as expected. Simulated-player load passed (runs 50191103682 and 50191103771).
- Current head `6891a7f3d8bd7b6e63bab7fd37ba486188488831`: new adaptive-recovery hysteresis change is awaiting fresh CI. Simulated-player load run 50207068678 was queued at the last check. Do not inherit the previous head's success as proof for this new SHA.

### Related open work (re-check before acting)

- [Source-Core PR #15 — shared production assurance runner](https://github.com/Mine-Source/Source-Core/pull/15): open, not merged; head `681be8b96cef5799703a462fa11a7a18a006a699`. Fixed over-escaped numeric regex in `/list` player-count assertion. Assurance-kit validation passed; build and security analysis were still running (50206946759 / 50206946787). Confirm runtime assertion on this exact SHA.
- [Source-Core PR #20 — virtual MobStacker](https://github.com/Mine-Source/Source-Core/pull/20): open, Draft; observed head `d404d401e8de530d095ac36b443ebf354bb1b417`. Re-fetch checks and inspect recovery/drop behavior before treating it as ready.
- [Source-Chat PR #52 — assurance manifest](https://github.com/Mine-Source/Source-Chat/pull/52): open, not merged; head `4c421a4e1a1d7e71b275df060b3d4ad355f339d0`. Build, security analysis and assurance-kit validation passed at that head; this is not full cross-plugin certification.
- [MineSource-Universe PR #4 — universal assurance runner](https://github.com/Mine-Source/MineSource-Universe/pull/4): open, Draft; observed head `ad73184cd4b8525f0358d7411136346f90c72908`. Not a complete certification system.
- The six legacy source repositories remain migration references. Re-fetch their current heads before beginning each migration.

### Phase status

- Phase 1 — **IN PROGRESS**: initial structural audit and first QA triage are recorded; full feature/data/permission/command inventories and Universe validation remain incomplete.
- Phase 2 — **IN PROGRESS**: service registry and dependency-aware lifecycle exist; shared API contracts, storage migration framework, command/permission boundaries and Paper/Spigot adapter architecture remain to be completed.
- Phase 3 — **NOT STARTED** as a unified migration: no legacy feature domain has been fully migrated into SourceCore.
- Phase 4 — **IN PROGRESS**: adaptive performance budget and bounded cleanup preview are implemented; entity engine, native-first cleanup integration, per-world controls and measured sustained-load evidence remain incomplete.
- Phases 5–6 — **NOT STARTED** as delivery phases. Existing standalone features/PRs do not count as completed unified migrations or certification.

### Immediate next actions

1. Verify PR #21 CI for head `6891a7f3d8bd7b6e63bab7fd37ba486188488831` and PR #15 CI for head `681be8b96cef5799703a462fa11a7a18a006a699`.
2. Continue Phase 1 triage of Economy/Warp/Cosmetics/Games GUI replay, configuration diagnostics and test-manifest coverage without weakening QA gates.
3. Finish commit-pinned feature, command, permission, storage and integration inventories across all six legacy repositories.
4. Audit Paper-only API usage and design Spigot adapters before moving any module code.

## Recovery protocol

When resuming after interruption:

1. Read this file first, then `WORK-LOG.md` and `DECISIONS.md`.
2. Re-fetch GitHub state; never assume the recorded branch, PR, SHA, workflow, or merge status is still current.
3. Inspect open PRs and workflow runs before writing code.
4. Compare the current repository head with the recorded head. If it changed, inspect the diff and preserve all new work.
5. Resume the first incomplete **Immediate next action**; do not restart completed tasks or silently skip blockers.
6. Before ending a work session, append a work-log entry and update this checkpoint with exact SHAs, PRs, CI evidence, changed files, blockers and one next action.

## Task status vocabulary

- `NOT STARTED`: no implementation work.
- `IN PROGRESS`: work exists but exit criteria are not met.
- `BLOCKED`: cannot proceed; blocker and owner/action must be recorded.
- `READY FOR REVIEW`: implementation complete, evidence attached, PR open.
- `DONE`: exit criteria verified against an exact commit SHA.
- `DEFERRED`: explicitly postponed by scope decision.

Never use “done”, “certified”, “production-ready”, or “passed” without the matching evidence and exact revision.


## Latest checkpoint — 2026-12-17

- **Phase 1:** initial commit-pinned structural audit completed and recorded at [docs/audits/PHASE-1-INITIAL-REPOSITORY-AUDIT.md](audits/PHASE-1-INITIAL-REPOSITORY-AUDIT.md).
- Audit pinned all eight repository main trees and recorded file/Java/test/YAML counts, major functional domains, open PRs and recent CI observations.
- Critical finding: latest queried shared-assurance build runs fail in Economy, Warp, Chat, Cosmetics and Games at the common `Shared synthetic-player production assurance` step. Root cause not yet exposed by job summaries; exact logs/scenario must be obtained before patching.
- Platform finding: current main POMs for Warp, Chat, Cosmetics and Games directly depend on Paper API and do not expose a Spigot compile profile. Economy and Admin have Spigot profiles; Core has a Spigot audit profile.
- MineSource-Universe main currently has a reusable workflow/schema/template but its template has empty inventory/scenario arrays and no Java runtime runner in its main tree. PR #4 remains Draft in the observed snapshot.
- No source project main branch was changed. No PR was merged. No runtime code was modified in this audit.
- **Current working branch head after audit:** `8b6f297f79094e14f4bed3faeffd1df6e050d067`.
- **Next action:** obtain exact failure logs/scenarios from the five failed shared-assurance runs, then complete descriptor/command/permission/storage inventories and Paper-only API scan. Do not make blind changes to the legacy repositories.


### QA log triage — 2026-12-17

The five shared-assurance failures were opened at job-log level and classified:
- Economy run 50010318510: 12 assertions (GUI traversal budget exhausted in 11 roots; transfer expected-message mismatch).
- Warp run 50010537567: 9 assertions (GUI path replay failures, button identity drift, 20/40 menus reached).
- Chat run 50010188755: 21 assertions (scenario cleanup missing, 10 commands missing from manifest, GUI replay/identity failures, /mail GUI probe mismatch, recipient private-message preference disabled).
- Cosmetics run 50010347899: 2 assertions (GUI traversal budget exhausted; 81 diagnostic config errors, including invalid color formatting).
- Games run 50010332751: 3 assertions (GUI path replay failures in admin menu).

These are not all the same defect. Keep the QA gate strict; triage runner behavior, test manifests and product/config defects independently. **Next:** inspect the exact manifest, descriptor, menu implementation and config defaults for each assertion family before making any change.


### Shared QA runner fix in validation

- Updated Source-Core PR #15 branch `qa/universal-production-assurance` at `eacb32a91948d122ed40181e95cbe33a5af5e4cb`: stateful player scenarios now run before GUI sweeps and feature probes, preventing GUI interactions from contaminating scenario preconditions.
- CI runs observed queued: 50181810402 (Build and Release), 50181810394 (MineSource Assurance Kit Validation), 50181810316 (Security Analysis).
- This fix is pending CI and does not resolve the remaining independent assertions in the five plugin assurance reports.


### Cosmetics QA follow-up

- Source-Cosmetics source inspection confirmed that palette specs are converted by `Styler.spec` / `QuickSetup.build` into MiniMessage values before persistence. The 81 reported diagnostics need the exact generated YAML entries/artifact to determine whether the issue is migration, generated value, or Doctor validation. No speculative patch applied.


## Latest checkpoint — QA isolation and manifest updates

- Source-Core shared assurance branch head: `da5ac5ad61b011fbebd18a83d671ccadfd315f93` (PR #15, state open, draft=false).
- Source-Chat assurance manifest branch head: `d4c293887342d3b8f03d88318f41f303f8155f58` (PR #52, state open, draft=false).
- Architecture/continuity branch head: `623909f5d1804b4ac8acbc6d26b5086a72ec2cb9` (PR #21, state open, draft=true).
- Shared QA runner now runs stateful scenarios before feature/GUI probes; validates every GUI root before executing any GUI button sweeps; and supports manifest-declared dynamic command aliases in runtime command inventory.
- Source-Chat manifest now lists its 10 programmatic aliases and marks the private-message scenario's transient last-message state as non-persistent. ProfileStore serializes preferences but not last-message session context.
- CI for current Source-Core runner head: [{"id":50182111141,"name":"Analyze Universal Runner Security","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111141"},{"id":50182111111,"name":"Build and Release","status":"in_progress","conclusion":null,"url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111111"},{"id":50182111107,"name":"MineSource Assurance Kit Validation","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111107"}].
- CI for current Source-Chat manifest head: [{"id":50182126769,"name":"Build & Release","status":"in_progress","conclusion":null,"url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126769"},{"id":50182126748,"name":"Analyze Universal Runner Security","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126748"},{"id":50182126628,"name":"MineSource Assurance Kit Validation","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126628"}].
- **Next:** wait for these checks, inspect any remaining failed assertions, then continue full command/permission/data and Paper-only API inventories. PR #15/#52 remain unmerged unless GitHub says otherwise.


## Latest checkpoint — 2026-12-17 GUI assurance and MobStacking

- PR #15 runner branch head: 62a0ca38f0fa34e7f43c18f3e7b94b2db9c40c77. It now keeps GUI discovery read-only for un-fixtured controls, recognizes more navigation labels, prefers custom item names, and fingerprints custom labels. Security and kit validation passed; build/runtime assurance remained in progress (run 50184521713).
- Source-Chat PR #52 head: 1e83f787d77ece29bcbb924b0c1202894a25b636. GUI budget raised to 30 menus / 250 actions. Security and kit validation passed; build/runtime assurance remained in progress (run 50184460343).
- Source-Core MobStacking PR #20 head: 8e0f9d4aaa78eb5d6ebfc17c1f57a7edb87c4e41. Added MobStacking settings GUI and Spanish/English localization, linked it from ToolsMenu, and made an explicit empty spawn-reason list mean no automatic spawn reasons. Build and simulated-player checks are pending/in progress (runs 50184837098 and 50184837084).
- Previous Source-Chat QA report showed the crawler itself was mutating settings/modules during discovery; do not revert the read-only guard. Continue to require explicit fixtures before exercising destructive or state-changing buttons.
- Next: verify latest CI results; if Chat still fails, inspect the new report and distinguish product defects from harness defects. Review MobStacking compile/runtime results and add behavioral fixtures for merge/recovery, stack caps, spawn-reason filters, and plugin event cancellation.
- PR #15, #20, #21 and #52 are still open; do not merge automatically. No main branch was modified. None of the projects has complete production certification.

## Runtime foundation checkpoint — 2026-12-17

- PR #21 now implements owner-scoped typed service registration, module dependency declarations, topological startup, missing/cycle blocking, reverse dependency shutdown, and cleanup of module-owned services.
- Core service registry is populated before modules start with ConfigManager, Database, Localization, Messenger, PlayerService, AlertRepository, AlertService, CommandRegistry, MenuManager, EntityTracker, ModuleManager and SourceCoreApi.
- All existing modules still use the default empty dependency set. Do not invent dependencies; add them only after auditing actual service/API requirements of each migrated domain.
- Current PR #21 head at this checkpoint: fbd0fe5c1f11f82f3bdfc8a2cbfe08dc84a936a9. Latest Build and Release and simulated-player validation are pending (50187134740 / 50187134743).
- Shared runner PR #15 head bde6739ecad0b23f04f38dac46c16b22f2827bf4 passed assurance-kit validation and security analysis; build/runtime assurance is pending.
- Source-Cosmetics and Source-Games passed their latest 2c26 runner reports, but both had zero GUI button actions executed because rich item components were not decoded. Runner PR #15 now has recursive component decoding; rerun all plugin QA manifests against the new runner before treating GUI coverage as meaningful.
- MobStacking PR #20 now has an isolated Paper integration probe for merging two nearby zombies. Confirm the load-test workflow run completes on the latest PR head and inspect its actual stats output.
- No PR has been merged and no main branch has been modified. Full legacy module migration and production certification remain outstanding.

## Checkpoint 2026-12-18 — MobStacking validation resumed
- Source-Core PR #20 remains open and draft; latest verified head at this checkpoint: `8e9bbf616080a16956286c921361f291843726c9`.
- Previous load-test artifact showed the two cow fixtures were not equivalent: the first summon explicitly set `PersistenceRequired:0b`, while the second omitted it. Production eligibility deliberately rejects persistent mobs. The fixture now sets `NoAI:1b,PersistenceRequired:0b` on both summoned cows; this is a test-fixture correction, not yet a proven MobStacking fix.
- PR #20 Actions for the corrected head were queued/pending at checkpoint time: Build and Release run `50220384355`; Simulated Player Load Test run(s) `50220384360` and `50220378818`. Results must be checked before claiming success.
- The separate queue cap `MAX_SCAN_QUEUE_CHUNKS=8192` remains in place. It bounds stored scan references, not the allocation/iteration cost of Bukkit's `World#getLoadedChunks()` array.
- Next: inspect corrected-head CI and load-test artifact/transcript; if the two cows still do not merge, instrument the test fixture/command response and trace eligibility, scan enqueue, and merge counters before changing production logic. Then validate reward conservation, merge cancellation, max-stack remainder, and module disable/re-enable recovery.
- No PRs merged; `main` unchanged.


## Checkpoint 2026-12-18 — MobStacking spawn-reason probe
- PR #20's corrected-head load test still failed at commit `8e9bbf616080a16956286c921361f291843726c9`. Artifact/log evidence: both cows were successfully summoned; after the scan completed, the exact stats were `Fusiones: 0 | criaturas absorbidas: 0 | cola: 0 | chunks por escanear: 0`. This confirms the earlier PersistenceRequired mismatch was not the only cause.
- Code inspection found a test-path mismatch: `allowed-spawn-reasons` defaults to NATURAL and SPAWNER, while the CI fixture uses `/summon` (COMMAND). Manual scan is a separate path and its eligibility filters still reject persistent entities. The test's scan result did not expose enough information to prove which filter caused the zero merge.
- New isolated CI experiment is committed to PR #20: `5c1713cd62613acdc0e0a74cdfaf3a9c318d4c5e` stages a copy of `limits.yml` and adds COMMAND only to that temporary test server's `mob-stacking.allowed-spawn-reasons`; `68ab6c16f6528b788f8309b0522a6d0d15c84d57` removes manual scanning from the test and checks the automatic CreatureSpawnEvent queue. Production defaults remain NATURAL and SPAWNER; `src/main/resources/limits.yml` is unchanged.
- At checkpoint update time, PR #20 Actions for `68ab6c16...` were running/queued: Build and Release `50222566190`, load tests `50222566127` and `50222564030`. Check their final conclusions and artifacts before asserting the automatic spawn path works.
- If this still fails, inspect the captured player command output and add bounded eligibility-rejection diagnostics (especially persistent state, spawn reason, and PDC keys) before changing production eligibility rules.
- PR #21 exact head before this checkpoint: `20965288a94a2257e0ff39e2fd2ce5c1cb25f622`; Build and Release `50220449386` and simulated load `50220449415` succeeded. No PRs merged; `main` unchanged.

## Checkpoint 2026-12-18 — MobStacking CI failure isolated for diagnostics
- Latest completed PR #20 validation at head `68ab6c16f6528b788f8309b0522a6d0d15c84d57`: Build and Release passed (run `50222566190`, including Spigot, Paper, Purpur, ARM64 and Paper 26.3 smoke jobs), but simulated-player load failed (run `50222566127`).
- The failed load artifact `sourcecore-load-test-50222566127` confirms the server stayed at 20 TPS with 35 simulated players and no critical SourceCore startup/runtime errors. The functional probe summoned two cows with `NoAI:1b,PersistenceRequired:0b`, but stats remained `Fusiones: 0 | criaturas absorbidas: 0 | cola: 0`. The current failure is a behavioral test failure, not a compile/startup failure.
- The automatic CreatureSpawnEvent path still has no direct evidence explaining why the fixtures were skipped. PR #20 now adds bounded counters to MobStacking's existing admin stats: observed creature spawn events, allowed/rejected spawn reasons, accepted spawns, eligibility rejection totals and rejection codes (persistent, PDC, custom name, equipment, etc.). No eligibility rule or production spawn-reason default was relaxed.
- Diagnostic implementation commits on `feature/sourcecore-mob-stacking`: `87cfcbb8b58836afaabccfacca96b0e59f56d210` (bounded counters and reason-coded eligibility checks), `97bf4b03b2ef0c4e3dc891f18771fcbf7bc454a9` (admin stats output), `cfb2223365fdf9089d565660eed388137d37b38d` (English localization), and `e763e7da71614b5cb754d53f4016a60f8d9bfb31` (Spanish localization).
- CI has started for the diagnostic head: Build and Release PR run `50225893276` queued; simulated-player PR run `50225893223` in progress; push-triggered simulated-player run `50225890668` queued. Inspect these exact-head runs and the updated artifact before any production behavior change.
- PR #21 head `9a96135ede3ffb9717feaf6a65fe8b712064c210` passed Build and Release run `50222612564` and simulated-player load run `50222612554`. The latter completed its workload, SQLite integrity/persistence checks, and restart verification successfully.
- No PRs merged; `main` unchanged. MobStacking is not certified; the six legacy feature domains have not yet been migrated into SourceCore.


## Checkpoint 2026-12-18 — implementation-first sequencing

- User explicitly changed the execution order: complete the SourceCore programming scope first; defer the comprehensive test/simulation/certification campaign until the implementation is functionally complete.
- During implementation, retain only essential compile/static feedback and avoid spending work sessions repeatedly diagnosing full runtime/load-test failures. Do not hide or weaken workflows; let existing CI run, record failures, and return to them during the final assurance phase unless a failure blocks safe continued development.
- Implementation order:
  1. Finish shared core contracts and lifecycle: module/service registry, commands/permissions, storage/repositories/migrations, player/profile, localization, GUI, scheduler/platform capabilities, integration/event/audit APIs.
  2. Finish SourceCore-native systems: adaptive performance protection, entity engine and item/mob stacking, native-first cleanup/alerts, exploit protection, block/redstone/hopper/piston/dispenser controls.
  3. Migrate the six legacy domains into internal modules in this order: Economy (financial contracts), Warp (teleport), Admin (permissions/moderation), Chat, Cosmetics, Games. Each migration preserves command/permission/GUI/config/data behavior and includes an importer design; no legacy repository/data is deleted.
  4. Implement minions only after economy transaction, storage and offline-idempotency contracts are in place.
  5. Complete docs/config/locales and compatibility adapters; then freeze feature work and run the full test matrix.
- Programming is not considered complete merely because interfaces or menu placeholders exist: each feature must have real command/event/service/GUI behavior, persistence, permissions, configuration, localization and safe module lifecycle as applicable.
- Keep all work on PR branches. Do not merge or modify `main` without explicit approval. Keep a single canonical resume pointer in this file and append work-log checkpoints.
- Current PR #21 head before this checkpoint: `4a0eafbd59a64b185917703fc56f5ef5ef0fc5eb`. Current PR #20 diagnostic commits are on `feature/sourcecore-mob-stacking`; its latest CI is still in progress. Comprehensive tests are deferred by the new sequencing policy; no production certification is claimed.


## Checkpoint 2026-12-18 — shared permission contract implemented

- User's implementation-first instruction remains active: finish programming before the comprehensive QA campaign. Do not spend coding sessions on repeated load-test triage unless safety/data-loss/security or a compile blocker requires it. Do not disable or weaken workflows.
- Added public `SourceCoreApi.PermissionService` and its implementation. It delegates to Bukkit `CommandSender#hasPermission` / `isOp`, which keeps the core provider-neutral and works with permission plugins integrated through Bukkit. Supports single, any-of and all-of permission checks; null/blank/empty inputs fail closed.
- Explicitly documented that this is a permission-check bridge, not a group/rank creation API. Source-Admin provider adapters and GUI group management still need to be implemented during the Admin migration.
- PR #21 latest head: `dbad8c108cc0811df9cc106b304d7f313d75f22e`; Build and Release run `50226572306` and Simulated Player Load Test run `50226572291` were pending at last check. PR #21 remains open Draft.
- PR #20 latest head: `e763e7da71614b5cb754d53f4016a60f8d9bfb31`; its Build and Release run `50225893276` and Simulated Player Load Test run `50225893223` were still running. MobStacking is not marked complete.
- Next coding action: define the shared financial transaction/economy contract against the audited Source-Economy behavior, then migrate the actual economy module and persistence without replacing legacy data. Do not add guessed methods or dependencies.
- No PRs merged; `main` unchanged.


## Checkpoint 2026-12-18 — shared economy ledger foundation

- PR #21 remains open Draft and unmerged. Latest PR head after the economy ledger work: `b7dce0efe6d1f2d918b8c2a9b6683312592e4769` before the continuity update below; verify the live PR head before resuming.
- Added a functional shared account ledger in `dev.sourcecore.economy.EconomyLedger`, exposed through `SourceCoreApi.EconomyService` and registered in the internal typed service registry.
- Added SQLite schema migration 3 with isolated `sourcecore_economy_accounts` and `sourcecore_economy_transactions` tables. Existing SourceCore and legacy Source-Economy tables are not rewritten.
- Ledger supports asynchronous exact-`BigDecimal` balance reads, atomic account transfers, explicit deposit/mint and withdrawal/burn, insufficient-funds rejection, and idempotency keys. Reusing a key with different transaction details fails closed. Direct transfers cannot access the internal mint/burn account.
- Limits are explicit: configured currency registry and currency-specific scale rules, account authorization/ownership, historical reporting, fee/tax routing, Vault/PAPI bridges, escrow workflows, legacy data import, commands and GUIs are not yet implemented. This is a shared transaction primitive, not completion of the Economy migration.
- Comprehensive tests remain deferred by user instruction. Existing CI is not disabled or weakened; only investigate a compile or safety/data-integrity blocker before final QA.
- Next programming action: implement currency registry and account initialization/import mapping against the complete Source-Economy schema, then migrate the actual economy module feature-by-feature without replacing its database.
- No PRs merged; `main` unchanged.

## Checkpoint 2026-12-18 — economy migration and bank module

- PR #21 remains open Draft and unmerged. The economy and bank work is on `integration/unified-platform-foundation`; verify the live PR head before resuming. No changes to `main`.
- Extended the shared economy API and ledger: currency registry, offline player lookup, multi-currency balances, one-time player start balances, audited set-balance, exact `/baltop`, player payments with fee/tax settlement and permission-based tax exemptions.
- Added SQLite migrations 4-15 for currency metadata, tax rules, import accounting, exact leaderboard sort keys, pending-item/mailbox/item-operation state, analytics/alerts/notifications and namespaced schemas for all known legacy Economy domain tables.
- Expanded the read-only legacy importer to copy the player directory, currencies, balances, journal, audit, taxes, pending delivery state, analytics and all known bank/market/auction/bazaar/trader/treasury/company/stock/pshop/vault/showcase tables. It fingerprints the source and does not alter or delete the old database. Imported domain data is preserved; corresponding runtime features are still pending unless explicitly listed below.
- Added an internal Bank module and typed service registration: personal/shared accounts, owner/admin/member permissions, deposits, withdrawals, transfers to players or banks, statements, audited member changes, close-and-settle, and scheduled idempotent interest. Added localized bank GUI workflows and configurable menu layouts.
- Economy commands currently implemented: balance (including offline targets), pay, baltop, and administrative give/take/set. Remaining Economy runtime domains include auctions, markets/shops, bazaar, traders, treasury, companies, stock exchange, player shops, showcases, vault, and full pending-mailbox workflows.
- Comprehensive tests/simulations/load/soak certification remain deferred until all programming is complete, as requested. Existing CI is not disabled or weakened; investigate only a compile or critical data-safety blocker before final QA.
- Next coding action: continue migrating the remaining Economy domains on the shared ledger and imported tables, then proceed through Warp, Admin, Chat, Cosmetics and Games. Do not merge PRs or modify `main`.

## Checkpoint 2026-12-18 — durable mailbox delivery

- Added `MailboxService` and registered it as a lifecycle-owned typed service under the Economy module.
- The service writes idempotent mailbox receipts and pending rows into the imported namespaced schema, serializes item stacks with bounded Bukkit object streams, and delivers in bounded batches.
- Delivery uses inventory PDC tokens, a saved baseline, transactional claims, playerdata saves and exact acknowledgement. Startup/join reconciliation releases claims with no persisted delivery, acknowledges only the persisted tagged amount, strips orphan markers, and quarantines ambiguous counts instead of risking duplicate items.
- Inventory-changing actions are temporarily blocked while a delivery claim is unresolved. Failed playerdata saves keep the claim locked and retry; they do not acknowledge unsaved inventory.
- This covers pending-item delivery. Durable item-removal reservations for auctions/market/trader transactions and escrow recovery are still pending.
- No tests or simulations were run; comprehensive QA remains deferred until all programming is complete. No PRs merged; `main` unchanged.

## Checkpoint 2026-12-18 — shared mailbox API

- Exposed `SourceCoreApi.itemDelivery()` as a public, lifecycle-aware service contract for internal modules and external Source ecosystem plugins.
- Implemented availability, idempotent enqueue and pending item count through the existing durable mailbox service. When Economy is disabled the facade fails explicitly; it does not silently drop items.
- Added player command `/mailbox` with permission `sourcecore.economy.mailbox`, localized English/Spanish empty/pending messages and automatic delivery on join.
- Hardened mailbox retry scheduling so asynchronous callbacks do not try to create Bukkit tasks after plugin shutdown.
- Programming remains in progress. No comprehensive tests/simulations were run; all final QA remains deferred until the programming and migrations are complete.

## Checkpoint 2026-12-18 — personal vault runtime

- Added `VaultService` and `VaultModule` to SourceCore, with lifecycle-managed service registration and an explicit dependency on Economy.
- Implemented `/vault`, `/vault <page>`, `/vault <player>` (admin), `/vault unlock <page>`, and `/vault unlock <player> <page>` (admin/free).
- Added configurable page count, free pages, currency, per-page prices, blacklist and shulker-box restriction. Default: one free page, eight total pages, prices 1k/2k/4k/8k/16k/32k/64k coins.
- Uses the existing `sourcecore_economy_vault_pages` and `sourcecore_economy_vault_items` schema. Unlock payment uses an idempotency key so a crash after debit but before page-row creation can be retried without a second charge.
- Added paginated 54-slot GUI with 45 storage slots, one-editor lock per owner, click/drag/shift-click persistence, corrupt-item placeholders, and retry of failed page snapshots.
- Added plugin permissions and English/Spanish command/messages. Module is enabled by default and depends on Economy.
- This is not a complete Source-Economy migration: auction house, markets/shops, bazaar, traders, treasury, companies, stocks, player shops and showcases still require runtime migration.
- Comprehensive tests/simulations/load/soak remain deferred until programming and migrations are complete. No PRs merged; `main` unchanged.

## Current resume pointer — 2026-12-18 (implementation-first)

- Active branch: `integration/unified-platform-foundation`; Source-Core PR #21 is open, Draft and unmerged. Latest verified head after the auction read-side migration: `8f95b81af5ef5935e1adbd60ce4c2e7e2c97d64d`.
- Do not run comprehensive tests/simulations/load/soak until programming and migrations are complete. Do not disable or weaken workflows, modify `main`, or merge the PR.
- Economy foundation now includes shared exact-decimal ledger/currencies/payments, bank, mailbox delivery/API, transaction history, personal vault and the new durable escrow lifecycle (reserve, settle, refund, read). Migration 16 creates the escrow table. Escrow account balances are blocked from direct transfer/deposit/withdraw/set and nested routing.
- Escrow is only a shared primitive; auction house, market/shops, bazaar, traders, treasury, companies, stock exchange, player shops, showcases, analytics and provider bridges still need actual runtime migration (commands/events/GUI/persistence/permissions/config/locales/lifecycle).
- The six legacy projects are not yet fully unified in SourceCore. Continue Economy first, then Warp, Admin, Chat, Cosmetics and Games; implement the SourceCore-native performance/entity/cleanup/exploit/limiter/minion systems as specified. Do not claim feature parity until each domain is genuinely implemented.
- Latest vault work remains unbuilt and untested. No tests/builds were run for the escrow change; final QA remains deferred by user instruction.
- Next coding step: migrate auction lifecycle against the audited legacy Source-Economy implementation, using the new escrow and mailbox contracts for bid reservation, outbid refunds, settlement and item delivery; then continue remaining Economy domains.


## Checkpoint 2026-12-18 — auction-house read-side migration

- Implemented the first safe runtime slice of the legacy Auction House on `integration/unified-platform-foundation`.
- Existing namespaced tables are reused: `sourcecore_economy_auctions`, `sourcecore_economy_auction_bids`, and `sourcecore_economy_auction_favorites`. The legacy importer already copies the corresponding legacy tables into these namespaced tables; no schema duplication was added.
- Added `AuctionService` for bounded active-listing queries, category filtering, lookup and transactional favorites. Added `AuctionModule` depending on `economy`, command `/ah` (list/view/favorite/favorites), module registration, default enablement and permission declaration.
- This is deliberately read-only for money/items. Do **not** implement bid, buy-now, cancel, expiry settlement or item withdrawal as a direct sequence of independent calls. Next implementation must first add a durable auction-operation/saga journal and reconciliation that coordinates escrow state, auction row state and idempotent mailbox delivery across crashes/restarts. Legacy bid balances may exist in the old shared auction escrow account and need an explicit import/reconciliation policy before activating new bidding.
- No build/tests/simulations were run per the implementation-first instruction. Keep all validation for the final QA phase; do not weaken workflows.
- Current branch and PR head must be re-fetched from GitHub before further edits. PR #21 remains the working review target; do not merge or modify `main`.


## Resume checkpoint — 2026-12-18 — auction recovery journal

- PR #21 is open, Draft, unmerged. Current implementation branch is `integration/unified-platform-foundation`.
- Added migration 17: `sourcecore_economy_auction_operations`, auction `current_escrow_id`, bid `escrow_id`, recovery indexes and one-pending-operation-per-auction guard.
- Added `dev.sourcecore.economy.AuctionOperationJournal`: idempotent PREPARED intent insertion, CAS state transitions, bounded recoverable queue and MANUAL_REVIEW handling.
- The journal is not yet wired to auction commands. Auction writes remain disabled. Next implementation task: build a single recovery-aware auction orchestrator that coordinates journal transitions, escrow reserve/refund/settlement, auction CAS updates and idempotent mailbox delivery; first reconcile legacy shared bid escrow and safely decode legacy item payloads. Do not enable bidding until these are complete.
- Tests/builds/simulations remain intentionally deferred until programming freeze.
- Latest known commits for this work: `6f4e3572da424da200857d23e5da7178f519ec4d`, `fca9c7397f743d6bd26024850f39f5c08b3b9611`, `f2b70ca789dc82a1211af97231ff0f81371f5fa3`.


## Resume checkpoint — 2026-12-18 — crash-aware auction bidding

- Added migration 17 and `AuctionOperationJournal` as recorded above.
- Added `AuctionBidCoordinator` and `/ah bid <id> <amount>`. The new bid path uses escrow reservation, compare-and-set auction updates, a journal transition committed atomically with the bid row, previous-escrow refund and startup recovery. Minimum increment and anti-sniping are configurable in `economy.yml`.
- Legacy auctions with an existing bidder but no `current_escrow_id` are intentionally blocked from further bids until the old shared `escrow:AH` funds are reconciled. Never infer how much of that shared account belongs to a particular bidder.
- Still disabled: listing creation, buy-now, cancellation, expiry settlement, item delivery and legacy item deserialization. These need a single durable operation workflow coordinating item removal/delivery and escrow, plus bounded safe conversion of the legacy BukkitObjectOutputStream payloads.
- Latest code commits in this slice: `6dffe5124a32742795da24b562d28486b8ba2c40`, `a8e14587b33e323c8bc81f503e145814e85fbfd5`, `4ede54d5707d89f8788d4ee17b563204a2852ade`, `99dff423733316eff9f7f4c720082cf2199138be`, `54adbd67781e17589583f50fac4bb8613e39fa1e`, `477148352a60e64891ad795cc923b565abe8c20e`, `2f0763fc1a6e2e46b75b2710aa65032ef6c76701`, `12c235ea6796ce2a7f5fcff50b7c4ee2257543e1`.
- No build or tests have been run; final QA phase remains deferred.


## Resume checkpoint — 2026-12-18 — auction bid runtime slice

- Auction House now exposes `/ah bid <id> <amount>` using `AuctionBidCoordinator`. The journaled bid flow reserves a dedicated escrow, CAS-updates auction + bid history + APPLIED journal state atomically, refunds the previous bidder only after verifying escrow ownership against bid history, and completes the operation.
- Startup recovery processes unfinished BID operations in bounded batches (250). Policy settings in `economy.yml` control minimum increment and anti-sniping and are refreshed on module reload.
- Safety behavior: legacy active auctions with a bidder but no individual escrow reference are blocked; inconsistent bidder/currentBid/escrow state is blocked; offers at/above buy-now are rejected because buy-now is not yet implemented.
- Still disabled: listing creation, buy-now, cancellation, expiry settlement and item delivery. Legacy `BukkitObjectInputStream` item payloads must be converted through a bounded safe migration strategy; old shared `escrow:AH` balance must be reconciled explicitly before enabling imported bids.
- No build/tests/simulations run; defer all QA until programming freeze.
- Latest implementation/doc commits in this slice: `6644da3c7fa74fa0654d389f5c6e7b0fc395e6a9`, `1e43ca0d44f4f920959aedbe0b95ace38db6778b`, `45ab204b573325dbbe9e8304ff2f5a4fb63c2734`, `510f0a7ff97a3c1fb56b554477b5ca290d47dd95`, `c6685da2e3746aea9f64357698dacddb9f24f735`, `3dc64c6881aa2a7a62004855d377b200f8c241d5`.


## Exact branch pointer — 2026-12-18

- Verified Git ref `refs/heads/integration/unified-platform-foundation` and PR #21 head: `33120981154b42a0a852dbcfd92db12e682b520e`.
- GitHub PR endpoint reports `mergeable=true`, `mergeable_state=clean`; the wrapper PR-info endpoint returned a stale `mergeable=false`/older head during the same check. Treat the exact branch ref above as authoritative and re-check before any future branch operation.
- PR #21 remains open, Draft and unmerged. No writes were made to `main`.


## Resume checkpoint — 2026-12-18 — virtual minion engine

- Migration 18 creates `sourcecore_minions` and `sourcecore_minion_operations`; migration 19 adds a unique world-coordinate index.
- Added `MinionService` + `MinionModule`, registered as module `minions` depending on `economy`; enabled by default. Config file `minions.yml` is registered in `ConfigManager.FILES`.
- Commands: `/minion place miner|farmer`, `list`, `pause <id>`, `resume <id>`, `remove <id>`. Minions are virtual DB records, not spawned entities. Offline output is elapsed-cycle math; no chunk loads/entity ticking. Output uses the shared durable mailbox with per-cycle idempotency keys and startup recovery.
- Bounded: 100 minions scanned per pass, 4 catch-up cycles per minion per pass by default, 288 max catch-up cycles; one production pass in flight. Item enqueue runs on the server thread.
- Current supported outputs are COBBLESTONE (miner) and WHEAT (farmer). This is a virtual resource generator, not block mining or crop simulation. Still to implement: GUI, upgrades, recipe/production configuration, and any actual world-interaction mode (must remain opt-in and safe).
- No tests/builds/simulations run. Continue programming first.


## Resume checkpoint — 2026-12-18 — minion purchase escrow

- Migration 20 adds `sourcecore_minion_purchases` with durable purchase state, escrow reference and recovery index.
- Creating a minion now requires an economy purchase: defaults in `minions.yml` are miner=1000 coins, farmer=1500 coins. Flow: PREPARED journal -> escrow reserve -> minion insert + CREATED journal in one DB transaction -> escrow settle to treasury -> COMPLETED. Creation failure refunds the held escrow.
- Recovery handles stale PREPARED/RESERVED/CREATED purchases after five minutes: refund interrupted pre-creation reservations; settle created minions; detect already-settled escrows; unexpected states become MANUAL_REVIEW. Recovery is run during the normal bounded service tick.
- Continue hardening this service and implement GUI/upgrade recipes; do not run QA until programming freeze.


## Resume checkpoint — 2026-12-18 — minion GUI and tiers

- Minion module now has a six-row management GUI: create miner/farmer, left-click pause/resume, middle-click upgrade, right-click remove. `/minion upgrade <id>` is also available.
- Upgrade uses a stable economy transfer ID `minion-upgrade:<minionId>:<targetLevel>`; retrying after a DB failure does not charge twice. Upgrades increase output amount up to 64 and reduce interval by 15 seconds per level down to 30 seconds. Defaults: max level 5, base cost 500 coins, multiplier 2.
- Creation is escrow-funded with durable purchase recovery; defaults: miner 1000 coins, farmer 1500 coins. Config `minions.yml` controls costs, max per player, production interval/output, catch-up bounds and upgrade prices.
- Remaining minion limitations: virtual production only (no block/crop interaction), fixed miner/farmer outputs, no fuel/storage tiers, and no dedicated upgrade operation journal yet (stable ledger operation IDs make retries idempotent).
- Continue with static review and remaining SourceCore/legacy module migrations; do not start tests until final QA.

## Resume checkpoint — 2026-12-18 — minion storage and recovery

- Branch: integration/unified-platform-foundation; PR #21 remains open, Draft and unmerged. Latest code/documentation checkpoint before this entry: 86dc781dbb8499785babcff265a25b19b82fc05d. Re-fetch the branch ref before any further write.
- Migrations 22–24 now add persisted next-cycle timestamps, a complete minion upgrade journal, virtual storage capacity/content, and durable collection recovery.
- Production accrues into bounded SQLite-backed storage rather than immediately delivering every cycle. Defaults: 576 stored units, +288 capacity per upgrade. /minion collect <id> transfers the stored resource into the shared mailbox using a stable operation ID and crash recovery.
- Pause/resume uses next_cycle_at and no longer accrues production while paused. Production no longer depends on mailbox availability. Full stores advance cycles without accumulating an unbounded backlog.
- Upgrade payment, target level, output amount, interval and storage capacity are journaled before charging; recovery replays the stable ledger operation and applies the target atomically. Purchase, upgrade, pending production-delivery and collection recovery are isolated per operation.
- English/Spanish messages and GUI labels were added. Configuration and work log were updated.
- Supported virtual outputs remain COBBLESTONE and WHEAT. No world blocks/crops are changed, no entities are spawned, and no chunks are loaded. Actual world-interaction modes and richer recipes remain unimplemented.
- No builds/tests/simulations run. User requested programming first and tests last; continue implementation and static review without launching QA until programming freeze.
- Next action: continue the SourceCore feature inventory/migration and complete the remaining auction item/funds lifecycle and legacy module contracts; do not merge to main.

## Resume checkpoint — 2026-12-18 — automatic cleanup

- Branch: integration/unified-platform-foundation; PR #21 remains open, Draft and unmerged. Code head before this documentation entry: 0d1fddf8aa3b99e9c806a59612f7f9a29c9468a8. Re-fetch the branch ref before the next edit.
- Cleanup now supports optional automatic runs, disabled by default. Config: cleanup.auto.enabled, interval-minutes, countdown-seconds, world (empty means all loaded worlds), items and mobs.
- Each automatic run uses the same bounded preview, candidate cap, valuable-item/proximity protections, final per-entity revalidation and adaptive batch execution as manual cleanup. Exceeding preview safety bounds skips the run; no partial destructive execution.
- Countdown warnings are localized in English/Spanish and sent to online players (respecting notification preferences) and console. Manual cleanup remains preview-and-confirm.
- Scheduler is replaced safely on reload and canceled on module shutdown; no test/build/simulation has been run.
- Continue coding the remaining SourceCore systems and six legacy-domain migrations. Do not merge main or start final QA until programming freeze.

## Resume checkpoint — 2026-12-18 — MobStacking integrated

- Branch: integration/unified-platform-foundation; PR #21 remains open, Draft and unmerged. Code/documentation head before this entry: 5eb26dae58e4e6d1822f116b4f8587750b5ad8f2. Re-fetch branch ref before the next edit.
- MobStackingModule, MobStackingRecoveryListener and public EntityStackMergeEvent have been added to SourceCore. Module registered but disabled by default because it changes gameplay.
- /sourcecore stacker stats and /sourcecore stacker scan are available behind sourcecore.performance. The Tools GUI and Modules GUI open the mob stacking settings editor.
- Spawn checks are bounded/queued; existing loaded mobs are only scanned after an explicit admin command. Scan queue cap is 8,192 chunks, up to 8 chunks/tick and a bounded entity batch. No force-loads.
- Permanent recovery listener preserves multiplied drops/XP for already-stacked mobs even if MobStackingModule is disabled. It caps XP per death and only spawns extra drops if the original chunk is still loaded.
- Config and GUI are localized English/Spanish; mob stacking is opt-in. No build/tests/simulations run.
- Continue programming remaining SourceCore systems and legacy migrations. Do not merge main or run final QA until programming freeze.

## Resume checkpoint — 2026-12-18 — cleanup automation and mob stack GUI

- Latest verified branch ref before this entry: f49cfa977836425012333d616df8c6eb078ee070. PR #21 remains open, Draft and unmerged; no changes to main.
- Cleanup automatic mode is opt-in, has a bounded preview and a countdown, can be enabled from CleanupMenu, and reloads its scheduler safely. Errors during preview/countdown cancel the run; no partial candidate list is executed.
- MobStacking editor is reachable from Tools and Modules manager. GUI translations are now in the correct gui.tools, gui.mob-stacking and gui.modules.mob-stacking namespaces.
- MobStacking stays disabled by default. /sourcecore stacker stats|scan and permanent reward recovery are integrated. No tests/builds/simulations have run.
- Continue remaining SourceCore development and legacy domain migrations; keep QA deferred until programming freeze and do not merge main.

## Resume checkpoint — 2026-12-18 — minion fuel

- Latest verified code/documentation ref before this entry: 9edc85b89f1006d401b539d94e8325f087f680d8. PR #21 remains open, Draft and unmerged; main is unchanged.
- Minion migrations now extend through version 25. Added fuel expiry and a unique durable fuel purchase journal.
- Optional economy-backed fuel is disabled by default. Configure fuel.enabled, currency, cost-per-hour and max-hours-per-refuel; command is /minion refuel <id> <hours>.
- Fuel purchases use stable ledger operation IDs and journal recovery. Removal is blocked while fuel/purchase/upgrade/collection operations are pending.
- Production checks the due time of each cycle against fuel expiry. Fueled cycles accumulate into bounded storage; unfueled cycles are recorded and advance time without output/backlog. GUI shows remaining fuel.
- This is virtual economy fuel, not item/coal fuel; it does not change behavior unless explicitly enabled. No build/tests/simulations run.
- Continue the remaining domain migrations and static code work; QA only after programming freeze. Do not merge main.

## Resume checkpoint — 2026-12-18 — minion fuel safeguards

- Code head before this entry: 14436de6564bf5e41828fbf97c9fea7e400d4481. Re-fetch branch ref before the next write.
- Fuel purchase concurrency is serialized per minion; a stale fuel snapshot or another PREPARED fuel operation blocks a second purchase, preventing lost purchased time. Recovery can race the initiating command safely because the economy operation ID is idempotent.
- Minion deletion is blocked while purchase, upgrade, fuel or collection operations are pending. GUI now shows virtual anchor world/coordinates as well as storage and fuel state.
- Fuel remains optional, economy-backed, and disabled by default. No tests/builds/simulations have run.

## Resume checkpoint — 2026-12-18 — minion transaction batching

- Code head before this entry: a6416c8f8a0d7a0998808fdad49ff6b850d971b0. Re-fetch branch ref before the next write.
- Minion catch-up now processes up to the configured cycles-per-pass in one SQLite transaction per minion. Each cycle's operation journal, fuel eligibility, bounded storage update, monotonic processed-cycle counter and next due timestamp are committed atomically.
- The transaction rolls back all cycles if any compare-and-set update fails. This reduces DB churn during offline catch-up while preserving the configured caps and idempotency.
- Fuel remains economy-backed and optional. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — minion fuel UX and batching

- Latest code ref before this entry: 5d18e6bfe904080637e4743459b44767b9a4d394. Re-fetch branch ref before further edits.
- Minion creation explains the initial fuel requirement when fuel mode is enabled. Paginated GUI shows anchor coordinates, stored resources and fuel state. /minion collect and /minion refuel are localized and listed in usage/completion.
- Catch-up cycles for one minion are committed in one SQLite transaction with per-cycle fuel checks, bounded storage and monotonic schedule advancement.
- Fuel purchases are serialized per minion and recovered through the shared economy ledger with stable operation IDs. Minion deletion blocks while any purchase/upgrade/fuel/collection journal is pending.
- No builds/tests/simulations run. Continue programming and defer final QA until the code freeze.

## Resume checkpoint — 2026-12-18 — minion service publication

- Code head before this entry: d707a3062a83e019a024e4d17b5b76beef09ce8d.
- MinionModule publishes its active MinionService through the owner-scoped ServiceRegistry using owner ID minions. The module manager's owner cleanup removes the provider on stop/failure.
- This is internal SourceCore module discovery, not yet a versioned external plugin API.
- No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — minion consistency and bounded history

- Code head before this entry: 7010f8e99a55fc8c600581275452c41a68c0c371. Re-fetch branch ref before any next write.
- Batched production revalidates amount, interval, fuel expiry, processed-cycle counter and next due timestamp inside the same SQLite transaction. Concurrent upgrade/refuel/pause/resume causes a safe no-op and fresh retry, not stale output or schedule drift.
- Per-minion cycle journals retain the latest 1,000 terminal rows; PREPARED legacy deliveries are never pruned. Removing a minion deletes terminal cycle rows only after checking pending operation journals.
- Initial storage display is clamped consistently with the database value. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — mailbox and collection idempotency

- Code head before this entry: bc4a9277bc51fb8689dcb7b846b1f73d9562c8b9. Re-fetch branch ref before further writes.
- Mailbox idempotency identity is operation ID, owner, serialized payload hash and amount; source label is immutable provenance only. Recovery may use another label without conflict or duplicate delivery.
- Minion collection retry first resumes an existing PREPARED collection journal, then returns empty only when no pending collection exists and stored amount is zero.
- Corrupt collection/fuel journal entries are quarantined MANUAL_REVIEW and isolated from unrelated recovery. Minion deletion remains blocked while PREPARED or MANUAL_REVIEW operations reference it.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — mailbox recovery audit

- Code head before this entry: da1d7f65aec734f0dbc4ef3f166bd9d1bc5cb15d. Re-fetch branch ref before the next write.
- Mailbox delivery uses persisted claim tokens and inventory baselines. Ambiguous claim reconciliation is quarantined rather than blindly reissued.
- Receipt idempotency now uses operation ID + owner + payload hash + amount; source is immutable provenance metadata. Minion collection recovery reuses its original source label and operation ID.
- Retrying /minion collect reuses a PREPARED journaled collection; corrupt collection/fuel entries become MANUAL_REVIEW and remain preserved. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — PlaceholderAPI minion metrics

- Code head before this entry: ea934d01671dc14a5927cab8296f129fc643afe3.
- Optional PAPI bridge now exposes %sourcecore_minions_count%, %sourcecore_minions_active% and %sourcecore_minions_stored%.
- MinionService maintains an immutable owner summary cache via a grouped asynchronous SQLite query, refreshed no more than every 30 seconds. PAPI resolution reads only cached snapshots and does not access SQLite.
- The PAPI bridge returns null for minion placeholders when the Minions module is disabled. Failed cache refreshes are throttled.
- No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — PAPI cache lifecycle

- Code head before this entry: d8bf3ae53f1d0b31892eaeb39426ba3b9ddccce0.
- Minion summary refresh uses a generation counter so results from a prior module lifetime are discarded after stop/restart. A failed refresh is retried on the next 30-second window, not every tick.
- PAPI minion placeholders consume only the immutable cached summary; no SQL or blocking calls occur on placeholder request threads.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — administrative audit journal

- Added SQLite migration 26 for `sourcecore_audit_log` and indexed actor/action history.
- `AuditService` provides bounded async record/recent/by-actor queries, input sanitization, 90-day retention and a 100,000-record cap.
- `/sourcecore audit recent [amount]` and `/sourcecore audit player <online-player> [amount]` are permission-gated by `sourcecore.audit`, inherited by `sourcecore.admin`.
- Current command hooks record module toggles, configuration reload and manual cleanup confirmations. This is an initial shared audit substrate, not yet universal coverage of every legacy moderation/economy/admin operation.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — audit journal integration

- Audit journal migration 26 now indexes actor/time, action/time and created_at for bounded recent queries and retention pruning.
- AuditService is initialized after SQLite opens, registered in the internal service registry, stopped before database close, and retains 90 days / at most 100,000 entries.
- Command and GUI coverage: module toggles (command and GUI), config reload (command and dashboard), cleanup confirmation, alert-history clearing, vault inspection/page unlock, and privileged economy balance-set.
- Audit command: `/sourcecore audit recent [amount]`; `/sourcecore audit player <online-player> [amount]`. Dashboard tile opens a searchable paginated read-only audit GUI. Permission `sourcecore.audit` is inherited by `sourcecore.admin`.
- Latest code is on the existing draft PR #21 branch. No builds/tests/simulations run; do not merge.

- Minion command and GUI actions now record create/pause/resume/collect/refuel/upgrade/remove outcomes in the shared audit journal; raw exception messages are not copied into audit details.

- Settings editor saves and failed writes are also captured in the shared audit journal with category/files/setting IDs; raw exception contents are excluded.

## Resume checkpoint — 2026-12-18 — minion journal and row quarantine

- Migration 27 adds `sourcecore_minions.health_state`, `last_error` and a due-work index.
- Minion row mapping now validates UUIDs, world UUID, type, level, interval, production amount, cycle counters, timestamps and storage bounds. Invalid rows are disabled and quarantined as MANUAL_REVIEW; they are not deleted.
- List/due queries isolate corrupt rows and continue with valid rows. Manual-review minions are excluded from summaries, scheduling and player modifications/removal.
- Production, purchase, upgrade, fuel and collection recovery validate journal payloads and quarantine malformed records independently. Retry paths do not replay MANUAL_REVIEW financial operations.

## Resume checkpoint — 2026-12-18 — latest minion data integrity

- Current branch head: `e94c533d8183c26c12d1a95eec486cb4a7075ef7`.
- Migration 27 is present and adds minion `health_state`, `last_error` and the bounded due-work index.
- `MinionService.map` validates persisted UUIDs, world UUID, type, level, interval, amount, enabled flag, cycle, timestamps, storage and fuel bounds. List and due queries quarantine invalid rows transactionally and continue processing valid rows.
- Quarantined minions are hidden from normal player lists/summaries, cannot be re-enabled, collected, upgraded, refueled or removed automatically. Manual review is required.
- Production, purchase, upgrade, fuel and collection journals have independent corruption quarantine and retry guards. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — cleanup audit and minion recovery

- Completed manual/scheduled cleanup runs are now recorded in the shared audit journal with actor/console and removal totals.
- Minion persistence uses migration 27 health-state quarantine; malformed production, purchase, upgrade, fuel and collection records are preserved for MANUAL_REVIEW. Player actions cannot mutate or delete quarantined minions.
- Programming remains in progress; QA is intentionally deferred until programming freeze.

## Resume checkpoint — 2026-12-18 — Warp homes foundation

- Migration 28 creates sourcecore_warp_homes; warps.yml is registered in ConfigManager.
- HomesModule is enabled by default and owns /home (alias /homes), /sethome, /delhome, /renamehome; /home favorite <name> toggles the default favorite. HomesMenu is searchable/paginated and available from the admin dashboard.
- Home teleport resolves the saved world UUID without force-loading worlds, loads the destination chunk asynchronously on Paper, refuses unloaded chunks on Spigot, then finds a safe feet/head/floor location only in already-loaded chunks. Only one home teleport may be pending per player.
- Home deletion requires confirmation. Home creation, deletion, rename, favorite changes and successful teleports are written to AuditService.
- No legacy Source-Warp database import has been implemented yet; do not claim full Warp parity. Remaining Warp features include costs/discounts, warmups/cooldowns, /back, TPA, RTP, spawn, server/player warps and portals.
- No tests/builds/simulations run; continue programming before final QA.

- Migration 29 stores one durable back location per player. HomesModule records previous locations for successful PlayerTeleportEvent transitions, and external teleports invalidate pending home/back requests so they cannot unexpectedly override a newer destination.

- Migration 30 adds per-world spawn storage. /setspawn is admin-gated; /spawn teleports within the current world using the shared async chunk-load/safe-location pipeline and audits the operation. Spawn records are validated before teleport.

## Resume checkpoint — 2026-12-18 — SourceWarp homes import

- Migration 31 adds sourcecore_legacy_imports with source fingerprint and import receipt fields.
- WarpLegacyImporter reads the configured SourceWarp SQLite file from the legacy plugin folder in read-only mode, validates paths and home data, then transactionally imports sw_homes. Existing homes are not overwritten; invalid rows remain untouched in the legacy database.
- The importer uses file/WAL SHA-256 fingerprints and does not automatically re-import a changed source file after a receipt exists. SourceWarp must be stopped for a stable migration snapshot.
- Legacy home world identifiers are Bukkit world names; HomeService resolves them by UUID first, then by world name. No other Source-Warp domains have been migrated by this importer yet.

- The legacy importer now includes sw_spawns (global, world and group entries) as well as homes. Migration 30 stores generic spawn_key rows. /spawn resolution order is configured permission group, current world UUID, legacy world name, global, then Bukkit's current-world spawn.

## Resume checkpoint — 2026-12-18 — TPA implementation

- TpaModule is enabled by default and depends on homes. It registers /tpa, /tpahere, /tpaccept, /tpdeny and /tpcancel.
- TpaService holds bounded in-memory requests: one outgoing per requester, one incoming per target, configurable expiry/cooldown/global cap, scheduled expiration, and disconnect cleanup.
- Accepted TPA and TPA-here use HomeService's safe async teleport pipeline; TPA uses sourcecore.warp.tpa.use, TPA-here teleporter uses sourcecore.warp.tpa.accept, and sourcecore.warp.tpa.ignore blocks incoming requests.
- Requests are intentionally ephemeral; restart clears them. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — reports module

- Added migration 32 for `sourcecore_reports`, including queue/target/reporter indexes.
- Added `ReportModule` and registered it in SourceCore. `reports: true` is enabled in modules.yml.
- Player command: `/report <player> <reason>`; includes self-report prevention, 60-second cooldown, 3-open-report cap and transactional duplicate detection.
- Staff commands: `/reports [limit]` and `/reports close <id> <resolution>`; separate `sourcecore.reports.manage` permission. Report actions are audited and no sanction is applied automatically.
- Latest implementation commits include report schema/module/registration/config/permissions and documentation. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — HelpOP module

- Added migration 33 for `sourcecore_helpop_tickets` and `sourcecore_helpop_messages`.
- Registered the `helpop` module, enabled by default. Commands: `/helpop <mensaje>`, `/helpop reply <id> <mensaje>`, `/helpop list [cantidad]`, `/helpop close <id>`.
- Creation cooldown: 30 seconds; transactional open-ticket cap: three per player. Players can reply only to their own open tickets; staff need `sourcecore.helpop.manage` to list/reply/close any ticket.
- Staff are notified of new tickets and player replies; ticket owners receive staff replies and closure notifications. All ticket actions are audit logged.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — suggestions module

- Added migration 34 for `sourcecore_suggestions` and `sourcecore_suggestion_votes`; composite primary key enforces one vote per player.
- Registered `suggestions` module, enabled by default. Commands: `/suggest <categoría> <idea>`, `/suggestions [cantidad]`, `/suggestions vote <id>`, staff-only `/suggestions status <id> <OPEN|PLANNED|IMPLEMENTED|DECLINED> [respuesta]`.
- Submissions have a 2-minute cooldown, maximum five open/planned suggestions per author, normalized duplicate prevention and 1,000-character cap. Votes are idempotent. Staff triage and submission are audit logged.
- Community modules now include reports, HelpOP and suggestions; no build/test/simulation run.

## Resume checkpoint — 2026-12-18 — maintenance mode

- Added `maintenance.yml` to ConfigManager and registered the `maintenance` module, enabled by default.
- `/maintenance on [seconds]`, `off`, `cancel`, `status`. Countdown max 3600 seconds, BossBar, broadcasts and sound cues. Persistent enabled state is saved atomically before activation.
- Non-bypass players are kicked on activation and denied on join; bypass uses `sourcecore.maintenance.bypass`, management uses `sourcecore.maintenance`.
- Audit entries cover countdown start/cancel and state toggles. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — chat module

- Added migration 35 for persistent ignore relationships.
- Registered `chat` module, enabled by default. Commands: `/msg` (`/tell`, `/whisper`), `/reply` (`/r`), `/ignore [player|list]`, `/staffchat <message>`.
- Private messages check the recipient's ignore list for both initial and reply messages, are length-bounded and rate-limited. Reply/cooldown memory is cleared on quit.
- Staff chat metadata is audited without logging private message contents.
- Remaining Source-Chat work includes channels, filters, formatting, mail and Discord transport. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — public server warps

- Added migration 36 for `sourcecore_warp_server_warps`.
- Registered `warps` module (depends on `homes`), enabled by default. Commands: `/warp <name>`, `/warps`, `/setwarp <name>`, `/delwarp <name>`.
- Uses world UUID and HomeService's safe asynchronous chunk-loading/landing checks via a dedicated public-warp permission path.
- Name tab completion reads a bounded async cache, not SQLite on the command thread.
- Remaining Source-Warp feature parity: player-owned warps, advanced visibility/categories/cost/ranking/favorites, portals and RTP.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — RTP module

- Added `rtp` module (depends on `homes`), enabled by default; config keys in warps.yml: enabled-worlds, min-radius, max-radius, max-attempts, cooldown-seconds.
- Commands: `/rtp [world]`, `/rtp cancel`. Samples a uniform-area ring around world spawn, uses async chunk loading, bounded attempts (hard cap 40) and 15-second timeout.
- Reuses HomeService safe-landing checks and shared teleport lock/pipeline. On Spigot, unloaded chunks are rejected rather than synchronously loaded.
- Added public `HomeService.teleportLocation` for shared module teleports and dedicated RTP permissions.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — player-owned warps

- Added migration 37 for `sourcecore_warp_player_warps`.
- Registered `player-warps` module (depends on homes), enabled by default. Commands: `/pwarp set <name>`, `/pwarp <name>`, `/pwarp list`, `/pwarp delete <name>`, `/pwarp public|private <name>`, `/pwarps`.
- Default limit 3; configurable name length and default visibility; permission tiers and unlimited bypass. Global name uniqueness and owner/admin delete rules.
- Visits increment transactionally; teleport uses shared safe path and dedicated permission/audit category.
- Pending parity: player warp fees/earnings, ratings, favorites, categories/ranking, suspension/moderation and GUI.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — async safety pass

- Captured player identity, permissions and location values before DB worker execution in reports, HelpOP, suggestions, chat and warp creation.
- Bukkit lookups in HelpOP/report async completion paths are marshalled to the server thread.
- Public warp tab cache is invalidated on module stop; RTP search timeout tasks are cancelled on every exit path.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — offline mail

- Added migration 38 for `sourcecore_chat_mail`.
- Registered `/mail send <player> <message>`, `/mail inbox`, `/mail read <id>`, `/mail delete <id>` under the existing chat module.
- Offline name resolution uses PlayerRepository; mail has 1,000-character message limit, 100 unread messages per recipient and enforces recipient ignore rules inside the same transaction.
- Login notification and online delivery notification are marshalled to the main thread. Mail content is not audit-logged.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — player notes

- Added migration 39 for `sourcecore_player_notes`.
- Registered `player-notes` module, enabled by default. Commands: `/note add <player> <note>`, `/note list <player>`, `/note delete <id>`.
- Requires `sourcecore.admin.notes`. Resolves offline players through PlayerRepository, caps note text at 1,000 chars and notes at 500 per target. Lists newest 50.
- Create/delete metadata is audit logged without storing note content in the audit log. No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — HelpOP transcript

- Added `/helpop view <id>`, returns up to 200 chronological messages.
- Access check is done in the database query: only the ticket owner or a staff sender with `sourcecore.helpop.manage` can view the transcript.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — community refinements

- Mail now caps each recipient at 100 unread and each sender at 100 outgoing messages per rolling 24h; ignore checks occur transactionally. Ignore list displays names from player_data when known.
- HelpOP transcript viewing is permission checked; reports notify reporters after resolution.
- Player notes are a separate private staff record; audit logs contain only note IDs and actions, not note text.
- No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — explicit chat channels

- Added `/channel [list|global|trade|help|staff]` and `/ch <message>` to the chat module.
- Channels: global, trade, help, staff. Channel selection is transient and removed on quit; staff access is permission-checked on selection and send.
- This uses explicit `/ch` messaging and does not replace/interfere with Bukkit's normal chat event pipeline.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — mail retention

- Chat module runs a daily lifecycle-managed cleanup for mail older than 90 days only when read or recipient-deleted. Unread mail is preserved.
- Cleanup is submitted through the database transaction executor; scheduled task is cancelled on module disable.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — audit privacy

- Audit records for reports, HelpOP and suggestions no longer contain user-submitted text; only record IDs, actions, outcomes and minimal category metadata are retained.
- Private PMs, offline mail and staff note bodies are never written to audit details.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — chat filters

- Added `chat.yml` and registered `chat-filters` module (depends on chat), enabled by default.
- Filters existing AsyncPlayerChatEvent for max length, configured blocked words, optional links, excessive caps, message cooldown and duplicate spam. It cancels rejected messages without replacing the normal chat event pipeline.
- Permission bypass is maintained in a main-thread cache refreshed every 60 seconds; no permission API call is made from the async event.
- Hard bounds: 500 blocked words, 512 chars max message setting, 10-second cooldown max, 30-second duplicate window max.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — shared chat filter API

- ChatFilterModule publishes an owned service via ServiceRegistry; SocialChatModule uses it for `/ch` and player-issued `/staffchat`.
- Normal chat and explicit public/staff channels share filter rules; PM/offline mail remain private and bypass public-channel filtering.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — output bounds

- Staff note list entries are truncated to 240 chars, HelpOP transcript messages to 300 chars, and suggestion catalog entries to 180 chars.
- Database records remain complete; bounds apply only to command output.

## Resume checkpoint — 2026-12-18 — sleeping gamerule

- ServerUtilitiesModule now registers `/sleepingpercentage [world] [0-100]`.
- Reads/sets native `GameRule.PLAYERS_SLEEPING_PERCENTAGE` independently per world; changes persist through world data and are audit logged.
- Spanish/English language keys and `sourcecore.world.gamerule` permission added.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — world gamerules

- ServerUtilitiesModule includes `/worldrule [world] <rule> [value]` for all native Bukkit GameRules per world, plus `/sleepingpercentage [world] [0-100]` for playersSleepingPercentage.
- Uses native World game-rule methods; invalid rule/value is rejected. World data persists settings. Added tab completion, audit events, bilingual keys and permission.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — teleport acceptance

- HomeService.teleportLocation now returns boolean for immediate acceptance/rejection.
- RTP only starts its cooldown after acceptance; rejected/busy teleports do not consume cooldown.
- No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — player snapshots

- Added migration 40 and `player-snapshots` module, enabled by default; permission `sourcecore.admin.snapshots`.
- Commands: `/snapshot create <player> [reason]`, `/snapshot list <player>`, `/snapshot restore <player> <id> confirm`.
- Snapshot captures storage/armor/offhand/ender chest with version-aware ItemStack bytes, max 8 MiB total and max 50 retained per target.
- Restore validates owner UUID and all item payloads before mutation; writes automatic rollback snapshot first. Inventory interactions are locked during the restore window (15s hard timeout); disconnect/disable aborts.
- Audit records snapshot IDs/actions only, not item contents. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — snapshot restore outcome

- PlayerSnapshotsModule restore returns success only after all item payloads decode and all containers are applied. Corrupt/incompatible data leaves the player's inventory unchanged, retains the pre-restore backup and does not produce a false SUCCESS audit entry.

## Resume checkpoint — 2026-12-18 — player freeze

- Added migration 41 and `player-freeze` module, enabled by default; permissions `sourcecore.admin.freeze` and `sourcecore.admin.freeze.bypass`.
- Commands: `/freeze <player> [reason]`, `/unfreeze <player>`, `/frozen`.
- Persists by UUID; offline target resolution uses PlayerRepository; active records load on enable and join.
- Frozen players can chat but cannot move, interact with blocks/inventories, use/drop/pick up items, fight, launch projectiles or fish. Teleport events remain allowed for staff intervention.
- This is a staff freeze utility, not a punishment-provider adapter or a replacement for external ban systems. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — freeze enforcement hardening

- Code head before this checkpoint: 30fc3e41e9b110db213374fca895d6be679beaba.
- PlayerFreezeModule now blocks positional movement down to sub-block precision (view rotation remains allowed), inventory opening and hotbar switching. Existing event-driven restrictions remain.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-18 — offline audit lookup

- Code head before this checkpoint: b10239e4c26fa373db8283da660df702b06685e9.
- /sourcecore audit player <name-or-uuid> [amount] supports online/offline actors via the persistent player directory or direct UUID. Lookup and history query are asynchronous; display remains bounded to 100 rows.
- Added bilingual not-found text. No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — unified cosmetics module

- Branch: integration/unified-platform-foundation; PR #21 remains open, Draft and unmerged.
- Added CosmeticsModule, CosmeticService, CosmeticsMenu and CosmeticLegacyImporter. Enabled by default and dependent on the shared economy module.
- Supported types: prefix, tag, namecolor, chatcolor, joinmsg, quitmsg, jointitle. Commands: /cosmetics, /cosmetics reload, /cosmetics grant <player-or-uuid> <type> <id>, /cosmetics revoke <player-or-uuid> <type> <id>.
- Migration 42 stores ownership/equipment; migration 43 stores one-time player-data import fingerprints. Catalog defaults and imported items are in cosmetics.yml.
- Purchases are stable-idempotent shared-ledger transfers followed by atomic ownership/equip persistence. Free items remain freely ownable. Permission restrictions are checked at display and action time.
- PlaceholderAPI exposes sourcecore_cosmetics_* values from cached profiles. Chat color is applied using bounded legacy codes; chat filter normalizes formatting before policy checks.
- Legacy importer reads SourceCosmetics and SourceChat catalogs/data within size/player/entry bounds, backs up cosmetics.yml, fingerprints catalog and player data, defers if supported owned IDs are missing, and never edits source files.
- Still pending for cosmetics: particles/animations, arrow trails, glow, loadouts, serial/circulation limits, full catalog editor, and final validation. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — cosmetics effects and importer safety

- Cosmetics types now include glow, particle and arrowtrail in addition to prefix/tag/namecolor/chatcolor/joinmsg/quitmsg/jointitle.
- Glow uses vanilla Player#setGlowing; cleanup only reverts glow SourceCore applied. Ambient particles and arrow/trident trails run through one bounded synchronous scheduler (max 24 particles/player update; max 4096 tracked projectiles, default 512) and never force-load chunks.
- PlaceholderAPI adds cosmetics_glow, cosmetics_particle and cosmetics_arrowtrail. Catalog defaults and bilingual GUI categories are present.
- Particle catalog values are restricted to Bukkit particle constants with no extra data; animation patterns are not implemented.
- Legacy cosmetics player-data import now defers when the old config indicates name-derived identity (including auto on offline-mode), when a supported owned item is missing from catalog, or when player/ownership caps would truncate records. No marker is written for deferred imports; original YAML remains untouched.
- No tests/builds/simulations run.

## Resume checkpoint — 2026-12-18 — cosmetics durable purchases

- Migration 44 adds sourcecore_cosmetics_purchases with recovery index and unique active-operation guard.
- Purchase flow now writes PREPARED before payment, transfers using cosmetic-buy:<purchaseId>, then atomically persists ownership/equipment and COMPLETED. Retry and startup recovery reuse the same operation ID; a payment interrupted before ownership commit cannot charge twice.
- FAILED insufficient-funds rows allow a new purchase attempt. Corrupt/unexpected rows become MANUAL_REVIEW; new purchase attempts for that item are blocked until reconciled.
- Startup recovery processes at most 100 PREPARED rows per pass; corrupt rows are quarantined. Pending recovery errors retain PREPARED state for retry.
- All purchase/equip/unequip/grant/revoke operations wait for legacy player-data reconciliation; unresolved identity/source/catalog/cap conditions block operations to avoid duplicate charges or lost ownership.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — public cosmetics API

- SourceCoreApi now exposes cosmetics(): CosmeticsService with equipped(Player,type), owns(UUID,type,id) and value(Player,type).
- SourceCoreApiImpl resolves the service dynamically; disabled/missing modules return empty/false/empty-string values. Equipped/value calls enforce item permissions.
- API exposes immutable CosmeticInfo only; no mutation methods bypass the GUI/economy purchase and staff grant/revoke paths.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — cosmetics purchase diagnostics

- Staff command /cosmetics status <player-or-uuid> <type> <id> reads the newest purchase journal record and reports state, amount/currency, operation ID and last error.
- The lookup is asynchronous and audit logged. It is diagnostic only; MANUAL_REVIEW rows remain blocked until a deliberate reconciliation procedure is implemented.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — audit hardening

- Branch head before this checkpoint: 1ba6d57e426b61e294dae0023a0f20f6bc50c303. Re-fetch the branch ref before the next edit.
- Shared AuditService is registered as a core-owned service, starts only after SQLite schema migration and stops before the database closes.
- Auction bid successes/failures and favorite changes now append audit events. Audit history survives malformed actor UUID values and uses deterministic timestamp/id ordering.
- No builds, tests, simulations or merges performed.

## Resume checkpoint — 2026-12-18 — full SourceWarp data import

- Code head before this checkpoint: 5cee092b1bfa7d5766c156d6bbc6afb14723a6b6.
- Expanded SourceWarp importer now handles homes, spawns, server warps, player warps, portals, server/player favorites, ratings, daily visit counters, player preferences, teleport ignores, activity, server-warp usage counters and back history.
- Migration 46 adds legacy-compatible warp metadata and portal/auxiliary tables; migration 47 adds per-player server-warp usage storage.
- The importer is read-only against SourceWarp, validates fields and row caps, and uses a versioned import marker. If a previous homes-only import marker exists and the source fingerprint has changed, the expanded import refuses to replay to avoid resurrecting deleted legacy records.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-18 — Warp import fail-closed

- Code head before this checkpoint: ffedb27d31d9452e8b24e7dfa12b085617434c6c (branch ref must be re-fetched; latest documentation commit follows).
- SourceWarp importer now propagates failures into SourceCore's startup guard. A failed or incomplete import disables SourceCore instead of allowing a partially migrated runtime.
- If an earlier homes-only import exists but its source fingerprint changed, the expanded migration refuses to replay and requires manual reconciliation.
- Current expanded migration includes warp metadata, favorites, ratings, daily visits, portal settings/commands, teleport preferences/ignores, activity, usage counters and back history.
- No build/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — server warp enforcement

- Code head before this checkpoint: 18c8d4de07ff02d6eda3ef2ac52f1d132747440f; completion-aware teleport API and docs commits follow.
- Server warp runtime now enforces imported visibility, custom permission, per-player cooldown and max-use rules. Usage/visit counts are reserved transactionally and rolled back if the safe landing/teleport fails.
- HomeService exposes a completion-aware safe teleport future; existing callers keep the original boolean "accepted" API.
- Paid server warps are denied fail-closed until the escrow payment workflow is implemented; they cannot be used for free.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — paid warp escrow lifecycle

- Code head before this checkpoint: 21dd40380e8a92a590ac691dde631f565830376a; docs commit follows.
- Paid server warps now use the shared economy escrow. Reserve before teleport; settle to treasury only after safe teleport success; refund on failed landing.
- Migration 48 adds sourcecore_warp_payment_operations. Recovery refunds PREPARED/RESERVED, settles TELEPORTED, and quarantines ambiguous TELEPORTING operations as MANUAL_REVIEW.
- Admin recovery command: /warppayments review, /warppayments settle <operation-id>, /warppayments refund <operation-id>; requires sourcecore.warp.payment.admin and records audit events.
- Currency defaults to coins in warps.yml and is validated against the active economy registry.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — paid player-warps

- Code head before this checkpoint: 3cc2f651655aba263643f0cbc2d897e36e2f78a0; docs commit follows.
- Paid player warps now reserve escrow from visitor and settle to owner account; own visits remain free. Failed teleports refund.
- Migrations 49-50 add beneficiary_account and stats_applied to the payment journal. Earnings and visit statistics are applied once after settlement, transactionally.
- Payment preparation revalidates that the warp still exists, is active, unsuspended, and belongs to the beneficiary. Deletion is blocked while payment operations or unapplied earnings are pending.
- Server warp beneficiary remains treasury; manual review settles to the operation's stored beneficiary.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — player-warp pricing controls

- Code head before this checkpoint: 3cc2f651655aba263643f0cbc2d897e36e2f78a0; subsequent player-warp pricing, deletion guard and docs commits follow.
- /pwarp price <name> <amount> lets owners set zero or paid prices using the configured warp currency and exact supported precision.
- Public catalog hides inactive/suspended player warps. Player-warp deletion is blocked until all related escrow operations are terminal and paid earnings statistics are applied.
- Payment journal preparation validates the player warp and beneficiary owner in the same transaction, preventing delete-vs-payment races.
- Migrations 48-50 are now the paid warp payment journal, beneficiary account, and exactly-once stats marker.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — shared warp payment service

- Code head before this checkpoint: 976105497895a539a19bc5765300539076a95f6e; docs commit follows.
- WarpPaymentCoordinator is now core-owned and registered once in ServiceRegistry. ServerWarpsModule and PlayerWarpsModule both consume the same instance.
- ModuleManager triggers payment recovery after reconcile/reload and when Economy is enabled directly. An AtomicBoolean prevents overlapping recovery scans.
- Paid player warps credit their owner; server warps credit treasury. Migrations 48-50 support durable beneficiary and stats accounting.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — independent warp payments module

- Code head before this checkpoint: a5759e84bf0991e2b196a2ab90dd10d40a034dba; docs commit follows.
- /warppayments is owned by WarpPaymentsModule, which depends on Economy rather than server warps. Player-warp payment recovery remains accessible when server warps are disabled.
- Module is enabled in modules.yml and registered by SourceCorePlugin. No duplicate command ownership remains in ServerWarpsModule.
- ModuleManager starts recovery when Economy is active, including direct enable and reconcile/reload paths.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — payment recovery concurrency

- Code head before this checkpoint: d941195c9dd576e6e62f3de01bd7701fbb91a03a; docs commit follows.
- Payment recovery scans only journal rows idle for at least five minutes and runs no overlapping scan. WarpPaymentsModule retries stale work every minute.
- A reserve operation that completes after its PREPARED journal row was recovered is immediately refunded, avoiding orphaned escrow.
- Enabling Economy now reconciles dependent modules so the independent WarpPaymentsModule starts and its periodic recovery task is active.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — warp privacy and quote validation

- Code head before this checkpoint: dae00734fa7df0c9c03c15cbcbe183d833715ab9; docs commit follows.
- Server warp list/tab completion filters by PUBLIC/RESTRICTED/PRIVATE visibility and custom permission.
- Server use reservations recheck price in the same transaction. Paid player-warp preparation rechecks price, owner, public visibility, active and suspension state.
- Player-warp price/visibility edits and deletion are blocked during an active visit. Unresolved payment journal entries block duplicate charges for the same payer/warp/beneficiary.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — player-warp accounting quarantine

- Code head before this checkpoint: a9db3367e03277d43e19fd36f4dce4b0bbfb06d6; docs commit follows.
- If a paid player warp is charged but the owner earnings/visit transaction fails, the operation moves to MANUAL_REVIEW instead of remaining in an invisible retry loop.
- The admin recovery command can retry settlement after the record is repaired; stats_applied guarantees earnings are never credited twice.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — currency-safe warp pricing

- Code head before this checkpoint: bbd968992eb29bababe2d8aebb36a8e882cb39fc; docs commit follows.
- Migration 51 adds currency identity to server warp cost and player warp price/earnings plus a normalized per-warp/per-currency earnings table.
- Legacy prices/earnings import with warps.yml economy.currency. Changing that config cannot silently reinterpret existing prices.
- /setwarp price and /pwarp price update amount and currency together. Payment preparation revalidates both.
- Player-warp earnings are credited by canonical warp ID and currency; legacy aggregate only updates when its stored currency matches.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — historical earnings currency backfill

- Code head before this checkpoint: c094fa90efb6c491bd0590a8500b4a472b195be5; docs commit follows.
- Migration 51 seeds sourcecore_warp_player_earnings from existing player-warp earnings before any new settlement, preserving historical totals.
- Legacy import writes price/earnings currency identities using warps.yml. Existing Core rows use the safe 'coins' default and paid access is denied if active config currency differs.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — warp price currency and lifetime usage

- Code head before this checkpoint: d249acda00dc6ccc7a24bf1a4ee7bb617fcd5db2; docs commit follows.
- Server/player warp prices carry explicit currency IDs. A config currency change cannot reinterpret a saved amount; paid access fails closed until the price is explicitly reset.
- /setwarp price and /pwarp price update amount and currency together.
- Migration 51 seeds the per-warp/per-currency earnings ledger from existing rows. Paid player-warp earnings are credited by canonical warp ID.
- Server warp usage counters continue accumulating for unlimited and bypassed users; failed teleports roll back the reservation.
- No tests/builds/simulations/merge performed.

## Resume checkpoint — 2026-12-18 — regional portals runtime

- Code head before this checkpoint: 01d442d986a494c5deff20a2b05059c9232b9272; docs commit follows.
- PortalsModule is registered and enabled by default. It loads imported region records, indexes them by world, triggers only on region entry, and applies cooldown/throttle/in-flight guards.
- Destinations supported: custom spawn rows, world spawn, explicit location, public server warp, and public active/unsuspended free player warp. Destination permissions are enforced; paid destinations are blocked to prevent payment bypass.
- Portal cost uses shared escrow target type PORTAL and settles to treasury. Failed teleport refunds; unresolved payment operations block portal edits/deletion.
- /portal gui/list/create/delete/enable/disable/destination/permission/cooldown/price is available to portal admins; the paginated GUI toggles portal activation.
- Imported commands/fill/insecure metadata are preserved but not executed/applied. Enter/arrival sounds and particles use validated Bukkit enums and a 64-particle cap; arbitrary commands and block fills remain disabled pending an allowlisted executor and reversible effect budget.
- Migration 52 adds portal cost currency and durable payment target_type.
- No tests/builds/simulations/merge performed.

## 2026-12-19 — Player-warp discovery and social ranking

- Added persistent /pwarp favorite <name> toggle and /pwarp favorites list, backed by the existing favorites table. Favorite counters are recomputed from source rows; migration 53 adds the reverse lookup index.
- Added /pwarp rate <name> <1-5> with one rating per player/warp, owner self-rating blocked, and aggregate rating sum/count recomputed transactionally.
- /pwarps [popular|rated|new] now provides stable catalog sorting and rating/favorite metrics.
- /pwarps gui opens a paginated public catalog with visit and favorite actions.
- Deleting a player warp now deletes its favorite and rating rows in the same SQLite transaction after payment reconciliation checks.
- No builds/tests/simulations run.

## 2026-12-19 — Player-warp catalog metadata

- Owners can now edit their player-warp description, category and catalog icon using /pwarp description, /pwarp category and /pwarp icon. Text and category values are length/control-character validated; icons must be valid non-air Bukkit item materials.
- The paginated catalog now renders the stored icon, owner, category, description, visits, favorites and aggregate rating.
- No builds/tests/simulations run.

## 2026-12-19 — Player-warp catalog search

- The paginated public player-warp GUI now supports in-menu text search across name, owner, category and description.
- /pwarps category <category> filters the public text catalog using a validated, bound SQL parameter; sort expressions remain fixed allowlisted values.
- No builds/tests/simulations run.

## 2026-12-19 — Server-warp discovery and favorites

- Added /warps favorite <name> and /warps favorites backed by the existing server-warp favorites table. Favorite insertion checks the current visibility/permission policy; listing re-filters access.
- Added /warps gui with a searchable paginated catalog. Left-click visits through the normal paid/cooldown/usage-safe /warp command; right-click toggles a favorite.
- Server-warp deletion now removes its favorite rows in the same transaction.
- No builds/tests/simulations run.

## 2026-12-19 — Warp GUI and validation hardening

- Portal admin GUI supports paginated search. Portal cache rejects malformed flags, oversized metadata, invalid destination types/prices and excessive region volumes; overlapping imported regions are preserved in SQLite but disabled at runtime to avoid ambiguous routing.
- Portal entry/arrival effects are bounded and enum-validated. Portal region height is checked against the loaded world when creating new regions.
- Server-warp favorites and player-warp rating/favorite operations capture UUIDs before asynchronous database work; server-warp permission checks are evaluated on the main thread.
- No builds/tests/simulations run.

## 2026-12-19 — Auction-house GUI

- Added /ah gui [category] [sort] as a searchable paginated catalog. Left-click opens the existing listing detail command; right-click toggles the persistent favorite.
- The GUI remains read/favorite-only; listing creation, buy-now, cancellation and expiry settlement remain disabled until durable item custody and delivery recovery are implemented.
- No builds/tests/simulations run.

## 2026-12-19 — Optional LuckPerms permission administration

- Added a permissions module with optional runtime LuckPerms detection. The adapter uses reflection and LuckPerms' own classloader, so SourceCore remains loadable when LuckPerms is absent; no LuckPerms classes are shaded or required at compile/runtime unless the plugin is installed.
- Added /permissions GUI, group create/delete, permission grant/deny/remove, user group add/remove/list commands, searchable group and permission menus, and localized GUI input prompts.
- Access is gated by sourcecore.admin.permissions (operator by default). The module degrades cleanly when LuckPerms is not installed.
- No builds/tests/simulations run; the reflection adapter still requires integration verification against the supported LuckPerms release during final QA.

## 2026-12-19 — Permission module admin integration

- Registered the permissions module in SourceCorePlugin and modules.yml, added operator-only sourcecore.admin.permissions, and exposed its icon in the admin module GUI.
- Added localized /permissions command help and group/permission input prompts in Spanish and English.
- LuckPerms remains an optional soft dependency; no API classes are bundled or linked into SourceCore. The reflection adapter uses LuckPerms' classloader and fails closed when the provider is absent.
- No builds/tests/simulations run.

## 2026-12-19 — Auction recovery queue hardening

- Auction bid recovery now isolates per-operation failures so one corrupt or temporarily unavailable escrow does not abort the entire recovery pass.
- Recovery pages use a stable (created_at, operation_id) keyset cursor, preventing unresolved older rows from causing infinite retry loops or starving later operations.
- Unresolved operations remain durable and block new operations for their auction; no funds or item state is silently discarded.
- No builds/tests/simulations run.

## 2026-12-19 — Minion lifecycle and economy bounds

- Minion removal now cleans terminal operation, upgrade, fuel, collection and purchase journal rows atomically after all unresolved/manual-review guards pass.
- Minion creation, upgrades and refueling now validate currency identifiers, exact currency precision and a bounded maximum total price before recording an economic operation.
- No builds/tests/simulations run.

## 2026-12-19 — Payment recovery pagination and quarantine

- Warp-payment recovery now scans stale journal rows using a stable operation-ID keyset cursor, isolates individual failures and continues past corrupt rows after quarantining them as MANUAL_REVIEW.
- Auction-bid recovery pages expose the source-row cursor separately from valid operations, so malformed journal rows are quarantined without starving later rows.
- No builds/tests/simulations run.

## 2026-12-19 — SQLite shutdown maintenance

- SQLite WAL databases now attempt a TRUNCATE checkpoint on orderly shutdown after the serialized work queue drains. Checkpoint failure is logged but never blocks connection closure; SQLite's WAL remains recoverable.
- No builds/tests/simulations run.

## 2026-12-19 — Server-warp favorites index

- Migration 54 adds a reverse index on server-warp favorites by warp name, keeping deletion and visibility cleanup bounded as the personal favorites table grows.
- No builds/tests/simulations run.

## 2026-12-19 — Auction manual-review visibility

- Added /ah review, gated by sourcecore.economy.auction.admin, to inspect quarantined bid operations and their durable error/state metadata. It is read-only; it does not guess whether funds should be settled or refunded.
- Added an operator-only permission and localized command help in Spanish and English.
- No builds/tests/simulations run.

## 2026-12-19 — Auction recovery indexes

- Migration 55 adds dedicated indexes for auction manual-review ordering and keyset recovery scans, avoiding full journal-table scans as operation history grows.
- No builds/tests/simulations run.

## 2026-12-19 — Portal-routed warp accounting

- Portal destinations that route through server/player warps now reject paid destinations and any destination with its own cooldown or max-use restriction; those policies cannot be bypassed by entering a portal.
- Successful routes increment the destination warp's visit statistics; server-warp per-player usage is recorded as well. Player-warp cooldown/max-use columns are checked before allowing the route.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — current working state

- Repository: Mine-Source/Source-Core. PR #21 remains open, Draft, unmerged. Branch: integration/unified-platform-foundation. Code head at checkpoint: 0d44e7de737101e3a5ae62555b64a993acdcb39d.
- Migrations are sequential through 55. Migrations 53-54 index player/server warp favorites; migration 55 indexes auction recovery/manual-review queues.
- Warp runtime now includes regional portals with world-indexed cache, hard-bounded throttle/cooldown/in-flight maps, strict row validation, overlap prevention, custom/world spawn fallback, location routes, free unlimited server/player warp routes, route usage accounting, portal escrow fees and staff recovery. Paid or limited/cooldown destinations are rejected. Imported arbitrary portal commands/fills remain disabled.
- Server/player warp catalogs include searchable paginated GUIs, favorites, player-warp ratings/metadata/category sorting, and cleanup of child favorite/usage rows.
- Auction house has browse/favorite GUI and staff manual-review visibility. Bid escrow operations use keyset recovery, corrupt-row quarantine, strict amount bounds and expanded compare-and-set validation. Listing creation, buy-now, cancellation and expiry settlement remain unimplemented.
- Added optional LuckPerms 5.x administration with reflection isolation (no compile-time or shaded API), group/rank GUI, permanent global permission-node editing, user group add/remove/list commands. Context-scoped and temporary nodes are deliberately left untouched.
- Minion purchase/upgrade/fuel prices are currency-precision bounded; settled child journals are cleaned atomically on removal. SQLite performs a best-effort WAL checkpoint on orderly shutdown.
- Do not run builds/tests/simulations until programming freeze, per user direction. No build/test/soak/compatibility QA has been run on this checkpoint.
- Still outstanding: full Source-Games and Source-Cosmetics parity, Discord transport, moderation/punishment provider adapters, full auction item custody/listing lifecycle, world-interactive minions, then final static/build/test/fuzz/performance/Paper+Spigot QA. Do not merge main without explicit approval.

## 2026-12-19 — Warp payment recovery index

- Migration 56 adds a composite index matching the stale warp-payment keyset recovery predicate and ordering, complementing the existing state/updated_at index.
- No builds/tests/simulations run.

## Latest checkpoint — 2026-12-19 00:25 EST

- Current code head: e845db860a12d58dd9d014a995934d11c2476125. PR #21 is still OPEN + DRAFT, mergeable according to GitHub, and unmerged. Main remains untouched.
- Migration sequence is continuous through 56. New indexes cover auction manual-review/recovery scans and warp payment recovery cursor scans.
- Portal validation now checks fee currency registration/precision, rejects invalid/overlapping active regions at runtime while preserving database rows, permits disabled overlapping regions, and blocks re-enabling an ambiguous region. Portal-routed warps are limited to public/free/unlimited/no-cooldown destinations and successful visits are counted.
- Searchable favorites GUIs now exist for player warps (/pwarps favorites, /pwarp favorites gui), server warps (/warps favorites gui) and auctions (/ah favorites gui); text listing commands remain.
- Auction staff can inspect quarantined operations via /ah review (operator permission sourcecore.economy.auction.admin); the view is read-only and deliberately does not guess settlement/refund decisions.
- Optional LuckPerms 5.x GUI administration is registered and enabled by default; without LuckPerms the module degrades without preventing SourceCore startup.
- No compile, test, simulation, soak, or Paper/Spigot QA has been run. Continue programming; defer all tests until programming freeze. Do not merge without explicit approval.

## Resume checkpoint — 2026-12-19 — persistent moderation

- SourceCore branch: integration/unified-platform-foundation; PR #21 remains Draft and unmerged.
- Migration 57 creates sourcecore_punishments and indexes by target/active, expiry and actor/time.
- PunishmentModule is registered and enabled by default. Commands: /punish ban, tempban, mute, tempmute, warn, kick, history, pardon, unban, unmute.
- Ban/mute records are UUID-based and enforced on join; mute cache is loaded before chat is allowed, and temp sanctions expire by persisted timestamps. Every staff action is audited.
- Native fallback is implemented; LiteBans/AdvancedBan/LibertyBans provider adapters are still pending. No build/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — public moderation API

- SourceCoreApi now exposes moderation().isMuted(UUID) and asynchronous history(UUID,limit), with immutable PunishmentInfo entries. The API returns neutral results when Punishments is disabled.
- PunishmentModule now refreshes overlapping mutes after expiry/revocation, fails closed during join-state loading, retries failed checks on a bounded sweep, and stops async enforcement after module shutdown.
- Migration 57 and PunishmentModule remain the native fallback. LiteBans/AdvancedBan/LibertyBans provider adapters are explicitly pending.
- PR #21 remains Draft/open/unmerged. No build/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — moderation history and idempotent sanctions

- Punishment history now includes issuing/revoking staff and revocation reason/time. Pardon is compare-and-set and detects concurrent changes.
- Ban and tempban share one active-sanction family; mute and tempmute share another. A transaction expires stale rows and rejects duplicate active sanctions before inserting a new one.
- SourceCoreApi moderation bridge is registered in the internal ServiceRegistry. Native punishments are UUID-backed and enabled by default.
- No build/tests/simulations/merge performed; external provider adapters remain pending.

## Latest checkpoint — 2026-12-19 — moderation and recovery hardening

- Current branch head: e687584304d725fda0b7cde066454e915b73ac1b. PR #21 remains OPEN + DRAFT, mergeable, unmerged; main remains untouched.
- Migrations are sequential through 58. Migration 57 creates the native punishment history store; migration 58 adds updated_at/last_error and a recovery index to minion operation journals.
- Native punishments module is registered/enabled: UUID-based ban/tempban/mute/tempmute/warn/kick, history, pardon/unban/unmute, expiry sweep and reconnect enforcement. Failed player-state reads keep chat fail-closed and retry. This is not yet synchronized with LiteBans/AdvancedBan/LibertyBans.
- Minion recovery queues now scan stale rows and defer failed collection/fuel/production/upgrade/purchase operations by updating retry metadata, preventing one failing row from starving later recovery. The new minion operations migration supports this backoff.
- LuckPerms permission GUI supports group creation, global permanent permission-node add/remove/allow/deny, and assign/remove group on online players. Contextual/temporary permission nodes remain untouched.
- Tests/builds/simulations/soak/compatibility QA remain intentionally deferred until programming freeze. No merge without explicit approval.

## Latest checkpoint — 2026-12-19 — moderation and integration refinements

- Current branch head: 336bef47edff4f6f0f2596998b65403a143af923. PR #21 remains OPEN + DRAFT, mergeable, and unmerged; main remains untouched.
- Migration chain is sequential through 58. Migration 58 supplies minion-operation retry timestamps/errors and an indexed stale-recovery path.
- Native punishment state loads retry every 5 seconds after storage failures while keeping chat blocked until the state is verified. Active bans are prioritized during join-state selection. Native punishments remain separate from third-party provider databases.
- Minion recovery queries now select stale journals only; failures update retry timestamps/error text so one broken collection, fuel, upgrade, purchase or delivery row cannot starve the rest of the queue.
- LuckPerms group GUI now supports create group, global permanent permission-node editing, and assigning/removing groups from online players. Removing a group membership removes all matching inheritance nodes; contextual/temporary permission nodes are preserved by the permission-node editor.
- No build/test/simulation/soak/Paper-Spigot QA has run. Continue implementation and defer QA until programming freeze. No merge without explicit approval.

## Resume checkpoint — 2026-12-19 — Treasury module

- Added TreasuryService and TreasuryModule, registered and enabled by default with Economy dependency.
- Treasury overview shows all currencies. Players can deposit via GUI or /treasury deposit <currency> <amount> [operationId].
- Admin can create/list budgets, issue payouts and inspect 24h direct treasury collections. Payout syntax supports an optional budget ID and trailing id:<operationId> for safe retries.
- EconomyLedger now exposes a package-private transferInTransaction hook so treasury ledger movement and budget spent update are atomic in one SQLite transaction.
- Existing migration 14 treasury budget schema is reused; no legacy data tables are rewritten.
- Pending Treasury parity: recurring subsidies, automated reward triggers, tax policy/wealth tax and community voting projects.
- No build/tests/simulations/merge performed.

## Latest checkpoint — 2026-12-19 — moderation GUI

- Current head: ad9f2a0d13b8d1e17d2fe76c7bc8951b97162f73. PR #21 remains open, Draft and unmerged; GitHub currently reports it mergeable. Main is untouched.
- Native PunishmentModule now includes /punish gui <player>, a searchable paginated read-only history view, localized title/help, and online-player tab completion. Its API exposes mute state and punishment history to other SourceCore modules/plugins.
- Migration chain remains sequential through 58. Minion recovery backoff, portal fee validation and warp-route accounting, auction manual-review GUI command, and LuckPerms group GUI changes remain on this branch.
- No build, test, simulation, soak or Paper/Spigot QA has been run. Defer all testing until programming freeze, per user direction.

## Resume checkpoint — 2026-12-19 — recurring Treasury subsidies

- TreasuryService now manages recurring PLAYER/COMPANY subsidies, with create/list/enable/disable operations and budget/currency validation.
- Migration 59 adds subsidy retry/backoff metadata and a due-work index.
- TreasuryModule runs a bounded asynchronous scheduler every minute (max 20 per pass, serialized). Ledger payment, optional budget spend and last_paid update are atomic with a deterministic operation ID per interval.
- Insufficient treasury/budget funds defer one hour; corrupt rows are disabled and preserved for manual repair. Failures are isolated per subsidy.
- GUI now includes subsidy list and pause/resume; admin command supports create/list/enable/disable.
- Treasury remaining parity includes rewards/triggers, wealth tax and voting projects. No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — Treasury automatic rewards

- Migration 61 adds indexes for reward trigger and player cooldown reads.
- TreasuryService supports JOIN, BLOCK_BREAK and MOB_KILL reward definitions, exact/wildcard keys, cooldowns, currency validation, and enable/disable.
- TreasuryModule connects player join, block break and mob death events. Reward config is immutable and asynchronously cached, so gameplay events do not query the full reward table.
- Each reward transfer and cooldown update are atomic. Concurrent duplicate reward transactions per player are suppressed; insufficient treasury balance does not consume cooldown.
- GUI and staff commands list/toggle/create rewards. Unknown currencies and corrupt records are excluded from the active cache.
- Treasury parity still pending: wealth tax and voting projects. No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — Treasury voting projects

- Migration 62 indexes project status/voting-end resolution and vote tallies.
- Players can create Treasury proposals (max 2 open each), vote yes/no with one mutable UUID vote, and inspect projects in GUI/command. Admins can approve/reject.
- Voting closes automatically; projects pass only with a yes majority and minimum one vote. Passed projects become APPROVED and are retried by the scheduler until Treasury funds are available.
- Funding uses treasury-project:<id> as an idempotent ledger operation and commits FUNDED state atomically. Corrupt payee/currency/cost records are preserved as MANUAL_REVIEW; failed vote outcomes become REJECTED.
- Scheduler now handles recurring subsidies and project resolution in one bounded asynchronous run each minute.
- Treasury remaining parity: wealth tax and external provider integrations; no builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — progressive tax and wealth tax

- Migration 63 adds durable wealth-tax last-assessed records keyed by player UUID/currency.
- TreasuryService supports progressive marginal brackets for SALES/INCOME/TRANSFER/WEALTH, exact-currency overrides plus wildcard fallback, UUID/global exemptions, tax previews and staff CRUD.
- WEALTH is assessed by the optional scheduled job, disabled by default in economy.yml. TRANSFER tax applies to direct player-to-player ledger transfers; INCOME tax applies to direct deposits into player accounts; SALES tax applies to server-market purchases.
- Wealth-tax transfer and assessment state commit atomically; due players are processed in bounded batches and cannot be charged twice in the same interval after restart. Income/transfer/sales tax and their ledger operations are atomic and respect UUID/global exemptions.
- /treasury tax commands manage brackets/exemptions and preview a player's tax. Other domain-specific transaction paths are not implicitly taxed.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — automatic player transfer tax

- EconomyLedger public transfer now applies progressive TRANSFER tax only when both endpoints are player accounts.
- Sender debit = transfer amount + tax; recipient receives full amount; Treasury receives tax atomically. Exemptions and wildcard brackets are applied.
- Idempotent replay checks the committed transfer before recalculating tax, so later bracket changes cannot change a retried operation.
- Wealth tax remains optional/disabled by default. SALES and INCOME tax application points and non-player transaction tax policies remain pending.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — server market purchases

- Migration 64 creates durable market purchase receipts with subtotal/tax/total fields.
- MarketService and MarketModule are registered; market is enabled by default and depends on Economy. Player GUI lists products; admins can create markets/products.
- Purchases validate product snapshot, market state/hours/days/permissions, stock/restock and per-player limits. SALES tax combines market tax_pct and progressive SALES brackets.
- Ledger charge, tax, stock decrement, per-player limit, purchase receipt and MailboxService item delivery are one SQLite transaction. Operation ID replay returns the prior receipt.
- Item data uses version-aware ItemStack bytes. Material products work; unsupported legacy Java-serialized custom items fail closed without charge.
- Pending market work: item sell-back, player-owned shop/commission payouts, rotation/categories, and safe migration of legacy custom item serialization.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — automatic income tax

- EconomyLedger direct deposits into player accounts now apply INCOME tax in the same SQLite transaction. The deposit amount is gross; the player receives net and Treasury receives the tax.
- Idempotent deposit retry compares gross = recorded net + tax before returning ALREADY_APPLIED, preserving the committed tax if brackets change later.
- Tax application points now: SALES on Market purchases; TRANSFER on player-to-player ledger transfers; INCOME on direct player-account deposits; WEALTH on the optional periodic assessment.
- Non-player deposits and other domain-specific flows are not automatically taxed unless they explicitly use the tax-aware hook.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — income withholding on Treasury/escrow payouts

- Non-player-to-player transfers into player accounts now apply INCOME withholding inside EconomyLedger.transferInTransaction. Treasury payouts, recurring subsidies, project funding and similar transfers credit net to the player while Treasury retains tax.
- Escrow settlement to player beneficiaries applies INCOME tax atomically; escrow refunds remain untaxed.
- Idempotent replay uses gross = recorded net + tax for income-withheld transfers, so bracket changes cannot alter a committed retry.
- Tax application points: TRANSFER on player-to-player transfers, INCOME on deposits and non-player payouts/escrow settlements, SALES on Market purchases, WEALTH on optional scheduled assessments.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — player-owned shop purchases

- Migration 65 adds durable player-shop purchase receipts with separate buyer SALES tax and seller INCOME tax fields.
- PShopService/PShopModule browse open imported player shops and sell existing stocked listings to players.
- Purchase is one atomic buyer-to-seller ledger transfer: buyer pays subtotal + SALES tax, seller receives subtotal - INCOME tax, Treasury receives both taxes. Stock/sold counters, receipt and mailbox delivery commit in the same transaction.
- No Treasury liquidity dependency. Legacy Java-serialized item payloads fail closed; version-aware ItemStack bytes and material fallback are supported.
- Pending player-shop parity: create shops/listings from inventory, shop editing/manager controls, and safe legacy custom-item migration.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — money-only traders

- Migration 66 adds trader operation receipts.
- TraderService/TraderModule provide GUI trader browsing, admin creation and money-only offers with max-use, cooldown and global-stock limits.
- Cost debit, reward payout (net of INCOME tax), stock/use updates and receipt are atomic. Operation IDs make retries idempotent.
- Item-based offers and command execution are rejected, including imported records with cost_item/cost_item2/res_item/command payloads. NPC binding and item trade journals remain pending.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — NPC trader bindings

- TraderService now exposes bindNpc/unbindNpc/traderForNpc over sourcecore_economy_trader_bindings.
- Staff commands bind/unbind stable external NPC keys. External NPC plugins can resolve the key to a trader ID without SourceCore depending on Citizens or another NPC provider.
- Live NPC provider adapters remain deferred; command-based trader access is available.

## Resume checkpoint — 2026-12-19 — expanded minion roles

- MinionService.Type now includes MINER/COBBLESTONE, FARMER/WHEAT, LUMBERJACK/OAK_LOG and FISHER/COD.
- Added lumberjack/fisher costs in minions.yml, GUI options, English/Spanish strings and /minion place tab completion.
- All types reuse the same virtual DB production, offline catch-up, storage and mailbox pipeline.
- No builds/tests/simulations/merge performed.

## Resume checkpoint — 2026-12-19 — public tax API

- SourceCoreApi now exposes TaxService.calculate(kind,currencyId,grossAmount,subjectUuid).
- SourceCoreApiImpl dynamically resolves TreasuryService; the returned future fails clearly when Treasury is disabled.
- Core registers the facade. External modules/plugins should use this for previews and use tax-aware transactional ledger operations for actual charges.
- No builds/tests/simulations/merge performed.

## Latest branch checkpoint — 2026-12-19

- Implementation head immediately before this continuity update: `21d4b7ddb7be1d7e200cd474585431b3966d6812`; this documentation checkpoint itself advances the branch.
- Migrations through 66: progressive/wealth tax, market purchase receipts, player-shop purchase receipts (including seller tax), trader operation receipts.
- Added server market purchasing, player-shop purchases, money-only traders and NPC-key binding API; all use durable operation IDs and transactional ledger/stock/receipt/mailbox updates.
- Tax application: TRANSFER on direct player-to-player transfers; INCOME on player deposits, non-player payouts and escrow settlements; SALES on market/player-shop purchases and WEALTH on optional periodic assessments. Public TaxService preview API added.
- Added LUMBERJACK/OAK_LOG and FISHER/COD virtual minions with config costs and localized GUI.
- SourceCore PR #21 remains open and unmerged. No builds, tests, simulations or final QA have been run; testing remains intentionally deferred until programming freeze.

## Resume checkpoint — 2026-12-19 — public NPC trader API

- SourceCoreApi exposes TraderIntegrationService.resolveNpc(npcKey), backed by TraderService.traderForNpc.
- The resolver is provider-neutral and returns Optional.empty when no binding exists or Traders is disabled.
- Registered as a core-owned service; third-party NPC providers can resolve traders without a Citizens dependency.

## Resume checkpoint — 2026-12-19 — minion storage conservation

- Branch: integration/unified-platform-foundation. Latest code change: preserve due production cycles when virtual storage is full.
- Minion cycle processing now reads current storage/capacity, only journals and advances a production cycle when the full cycle output fits. Full storage leaves the cycle due for retry after collection; no generated resources are silently truncated.
- QA remains deferred until programming freeze; no builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — player-shop owner controls

- Added /pshop edit <name> <description...> and /pshop open. /pshop close remains supported. Reopening a closed shop preserves its custom name and description; editing does not implicitly reopen a closed shop.
- Existing /pshop list <price> [currency] creates a listing from the held stack using the durable inventory token/journal flow. These commands are audited.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — permission audit coverage

- PermissionsModule now records LuckPerms group creation/deletion, user-group membership changes and permission node grant/deny/removal through AuditService, for both GUI and command operations.
- Minion production no longer consumes a cycle when virtual storage cannot fit the full output. Player-shop owner metadata editing/reopening is now exposed through /pshop edit and /pshop open, with existing names preserved on visibility-only changes.
- Latest code changes include permission audit coverage and player-shop owner controls; no QA/build/tests/simulations have been run.

## Resume checkpoint — 2026-12-19 — SourceChat ignore-list migration

- Migration 68 adds sourcecore_chat_imports fingerprint tracking.
- ChatLegacyImporter imports UUID-keyed ignored-player relationships from SourceChat/data.yml into sourcecore_chat_ignores. It refuses name-derived/ambiguous identity mode, symlinks, malformed/oversized files and excessive rows; the legacy YAML remains untouched.
- SocialChatModule queues the importer before registering chat commands. Repeated startup is idempotent; a changed legacy file is re-read additively and deduplicated by stable legacy IDs.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceChat text-mail migration

- ChatLegacyImporter now imports text-only messages from SourceChat/mail.yml to sourcecore_chat_mail, preserving UUIDs, sender/recipient names, timestamp, read state and sender-deleted state.
- Item attachments and unfinished attachment transactions are not imported because the core mailbox does not yet implement the legacy attachment claim protocol. Those rows remain intact in the original mail.yml and are counted in a warning.
- Mail migration has its own fingerprint marker in sourcecore_chat_imports and refuses name-derived identities, malformed/oversized files and source changes after import.
- No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin history migration

- Migration 69 adds sourcecore_admin_imports and edited_at/edited_by columns to sourcecore_player_notes.
- AdminLegacyImporter is invoked during SourceCore bootstrap. It reads SourceAdmin/sourceadmin.db read-only and imports punishments, player notes (including edit metadata) and audit_logs.
- Import uses one SQLite read snapshot, row caps, UUID validation, stable legacy IDs, and a logical SHA-256 fingerprint. SourceCore writes and import marker are atomic; source DB/WAL are not modified. Source changes after initial import require manual reconciliation.
- Remaining SourceAdmin migration domains: reports/comments, HelpOP tickets/messages, suggestions/votes/comments, preferences and inventory snapshots/staff state. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin community history migration

- Migrations 70–71 preserve notification flags/category metadata, add report/suggestion comment tables, and expand the admin import journal counts.
- AdminLegacyImporter now covers native punishments, player notes with edit metadata, audit_logs, reports/comments, HelpOP tickets/messages, suggestions/votes/comments.
- Parent rows are inserted first and mapped from legacy IDs to generated SourceCore IDs; all child relations are preserved. Status values are translated to SourceCore's lifecycle states; rejected/duplicate reports are retained as resolved with explicit legacy status in the resolution text.
- Import remains read-only against SourceAdmin's database and atomic in SourceCore. Invalid rows are skipped without changing legacy data.
- Remaining SourceAdmin parity/import: staff-mode recovery state and external-provider punishment history. No builds/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin community import finalized

- AdminLegacyImporter now covers SourceAdmin punishments, notes, audit, reports and comments, HelpOP tickets/messages, suggestions/votes/comments.
- It reads the actual configured SQLite filename from SourceAdmin/database.yml, constrained to a safe basename within the plugin folder. Source DB is opened read-only and queried from one stable transaction snapshot.
- Generated SourceCore IDs are mapped to legacy parent IDs before child records are inserted; notification flags and HelpOP category are preserved. Rejected/duplicate reports remain RESOLVED with legacy status in resolution text.
- Multiline freeform text is preserved with control-character filtering and bounded lengths. Original SourceAdmin database remains unchanged.
- Remaining SourceAdmin parity: staff-mode recovery state and external-provider punishment history. No QA/build/tests/simulations run.

## Control checkpoint — 2026-12-19 — existing pull request audit and resume policy

User instruction: before every continuation, inspect the newest checkpoint and current state of existing PRs. Do not create new PRs. Continue work on the existing branches/PRs; do not merge without explicit approval. Keep programming ahead of final QA unless the user changes that priority.

Open PR inventory audited across the Mine-Source ecosystem (22 open PRs):
- Source-Core: #21 unified core (primary ongoing implementation); #20 virtual mob stacking; #19 disposable-server QA bench; #16 concurrent preference persistence; #15 shared production assurance runner.
- Source-Economy: #34 assurance workflow; #33 SQLite JDBC isolation.
- Source-Warp: #11 assurance workflow.
- Source-Admin: #11 assurance workflow/integration validation.
- Source-Chat: #52 assurance workflow; #51 platform-neutral message contract; #50 SourceMail attachment GUI coverage; #49 moderation engine; #48 chatbot/Discord hardening; #47 moderation corpus capacity; #46 moderation coverage; #45 4.2.0 admin-boundary preproduction.
- Source-Cosmetics: #13 assurance workflow; #12 ecosystem integration audit.
- Source-Games: #6 assurance workflow; #4 integration/session hardening.
- MineSource-Universe: #4 universal assurance runner v3.

Latest observed checks at audit time (not a certification):
- Source-Core #21: build and simulated-player-load checks running on head 540d411d945a623e9f856023d52fcd2faa363bd4.
- Source-Core #20: build and Paper/Spigot/ARM smoke checks pass; simulated-player-load fails.
- Source-Core #19: build fails.
- Source-Core #16: build, smoke and concurrent preference persistence checks pass.
- Source-Core #15: build, validate-kit and platform smoke pass; aggregate CodeQL check fails although component analyses pass.
- Source-Economy #34: compile/validate and aggregate CodeQL fail; validate-kit and component analyses pass. #33 compile/validate fails.
- Source-Warp #11: build and aggregate CodeQL fail; validate-kit and component analyses pass.
- Source-Admin #11: Paper/Spigot/Purpur builds, runtime integrations, persistence soak and staging checks pass; aggregate CodeQL fails while component analyses pass.
- Source-Chat #52: build and validate-kit pass; aggregate CodeQL fails while component analyses pass. #51 Paper/Spigot/Purpur smoke and integration/load checks pass but remains draft and its platform-neutral migration is incomplete.
- Source-Chat #50 and #49: build/integration checks pass. #48 build fails. #47, #46 and #45 builds pass; these are stacked branches and must be reviewed/landed in dependency order, not independently reordered.
- Source-Cosmetics #13: build and validate-kit pass; aggregate CodeQL fails while component analyses pass. #12 build passes.
- Source-Games #6: build fails. #4 has merge conflicts (mergeable=false / dirty).
- MineSource-Universe #4: manifest/kit validation passes; aggregate CodeQL fails while component analyses pass; runner remains incomplete.

Primary continuation point: Source-Core PR #21, branch integration/unified-platform-foundation. The latest documented implementation checkpoint is SourceAdmin community-history import; remaining SourceAdmin parity includes staff-mode recovery state and external-provider punishment history. SourceChat ignore-list and text-mail migrations were added, with empty-file import safeguards just committed. Migrations currently extend through 71. No build/test/simulation certification is implied by these implementation checkpoints.

## Resume checkpoint — 2026-12-19 — SourceAdmin player preferences

- Migration 73 extends sourcecore_admin_imports with an imported preference count.
- AdminLegacyImporter reads player_preferences with an optional players join, imports UUID-keyed language/sound settings into SourceCore player_data, and preserves name/first_seen/last_seen metadata.
- Uses INSERT OR IGNORE so existing SourceCore player profiles/preferences are never overwritten. Language codes are bounded/validated; invalid records remain untouched in SourceAdmin. Preferences contribute to the source fingerprint.
- Remaining SourceAdmin parity/import: staff-mode recovery state and external-provider punishment history. No build/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin preference import

- AdminLegacyImporter also imports SourceAdmin player_preferences into player_data (language, sounds, first_join, last_seen) with INSERT OR IGNORE, preserving any existing SourceCore player rows.
- Migration 73 adds the preference count to the atomic SourceAdmin import journal. Remaining SourceAdmin data not migrated: staff-mode recovery state and external-provider punishment history.
- No build/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin inventory snapshots

- Migration 74 adds inventory_snapshots and snapshot_items counts to sourcecore_admin_imports.
- AdminLegacyImporter migrates un-restored inventory snapshots into SourceCore's normalized snapshot and snapshot-item tables. Legacy snapshots already marked restored remain consumed and are not made restorable again.
- Portable SourceAdmin YAML item payloads are converted to Bukkit version-aware bytes. Legacy Paper NBT is decoded reflectively on Paper; on Spigot, unsupported NBT aborts the whole migration before SourceCore writes and requires one conversion pass on Paper.
- Applies per-table/total-row and per-item/aggregate-byte caps; fingerprints raw payloads; writes imported rows and marker atomically. SourceAdmin DB remains read-only.
- Remaining SourceAdmin parity/import: staff-mode recovery state and external-provider punishment history. No build/tests/simulations run.

## Resume checkpoint — 2026-12-19 — SourceAdmin snapshot migration

- AdminLegacyImporter imports unrestored SourceAdmin inventory snapshots into sourcecore_player_snapshots and sourcecore_player_snapshot_items, converting portable SOURCEADMIN-ITEMS-V1 YAML items into Bukkit version-aware byte payloads.
- Storage/armor/offhand slots are mapped; legacy already-restored snapshots are skipped so they cannot become empty restorable snapshots.
- Remaining SourceAdmin data not migrated: staff-mode recovery state and external-provider punishment history. No build/tests/simulations run.

## Pull request failure triage — 2026-12-19

- Source-Core #21 is the only active implementation branch for the consolidation. Current-head CI is automatically running after commits; do not treat an in-progress check as a pass.
- Source-Core #20 simulated-player failure is a fixture mismatch: all command-spawned cows are marked persistent, so MobStacking correctly rejects all 267 (`eligibilityRejected=267`, reason `persistent`). Fix the synthetic scenario to create ordinary eligible mobs; do not weaken the production safety rule.
- Source-Core #19's 61 failed assertions are GUI crawler coverage gaps (`gui-button-fixture-required`) across SourceCore, Guide and Preferences. The Java test suite passed 63 tests; this is not a compiler failure.
- Source-Economy #34's 9 failures are GUI replay paths: bank slots 49–53 disappear on reopen; stocks/company/mailbox/vault root paths cannot be reopened. Its 35 Java tests passed.
- Source-Warp #11's 54 failures are GUI crawler path/identity stability and incomplete menu sweep across warp-main, warps and homes. Its 15 Java tests passed.
- Source-Games #6's 6 failures are GUI fixture identity mismatches: expected Note Block but runtime returned Gray Dye in six games-admin slots. Its 5 Java tests passed.
- Source-Chat #48 has actual Java compilation errors: `GLOBAL_COMMAND_ALIASES` unresolved twice in Filters.java and duplicate `rawPermission` local in ChatBotFlows.loadFlow. #49/#50 are stacked above this branch and must not be treated as a substitute for fixing/validating the dependency chain.
- Source-Economy #33, Source-Core #15, Source-Admin #11, Source-Chat #52, Source-Cosmetics #13 and MineSource-Universe #4 also show aggregate CodeQL failures despite their Java/JavaScript component analysis jobs passing. Inspect aggregate job logs before any merge decision.
- Source-Games #4 is dirty/has merge conflicts. Do not merge until reconciled.
- These findings are triage of existing runs; they are not final QA. Preserve all existing PRs and do not create replacement PRs.

## Follow-up — 2026-12-19 — SourceChat PR #48 compile blockers corrected

- On the existing Source-Chat PR #48 branch `feature/chatbots-discord-hardening`, replaced two stale `GLOBAL_COMMAND_ALIASES` references with the already-built `commandAliases` snapshot in Filters.java.
- Renamed the inner route permission local in ChatBotFlows.loadFlow to `rawRoutePermission`, removing the duplicate local declaration.
- No PR was created. New build check for head `9696c6c1a87959a1e1c786ad82fdbcf03dd4726f` was queued at audit time; do not treat it as passing until completed. PRs #49 and #50 are stacked above this branch.

## Follow-up — 2026-12-19 — SourceChat PR #48 test-failure fixes

- The first compile repair exposed three existing unit-test failures on PR #48: command-spy helper incorrectly inherited command-log exclusions when no explicit ignore set was supplied; webhook route validation rejected the test's bounded sample route; Retry-After accepted up to 900 seconds while the safety contract expects a 60-second cap.
- Updated the helper to apply only its configured ignored roots, retained exact official Discord host allowlisting while validating bounded webhook path segments, and capped numeric/date Retry-After values at 60 seconds.
- Existing branch only; no new PR. Current PR #48 build for head `761d9356ae4348202ab134ef7ef7ef94e381d62d` was queued/in progress at checkpoint time. The build result is still required before considering #48 ready.


## Resume checkpoint — 2026-12-19 — SourceWarp spawn/back/top slice

- Existing branch/PR only: `integration/unified-platform-foundation` / Source-Core #21. No PR created and no merge performed.
- Added `SpawnBackModule` (`spawn-back`) and registered it in `SourceCorePlugin` and `modules.yml`. Commands: `/spawn` (configured per-world spawn, falls back to Bukkit world spawn), `/setspawn`, `/back` (persists most recent teleport/death location), `/top` (current loaded chunk only, safe two-block clearance).
- Reuses the pre-existing `sourcecore_warp_spawns` and `sourcecore_warp_back` tables from migrations 30 and 29. Do not add duplicate tables. Legacy SourceWarp importer already migrates `sw_spawns` into `sourcecore_warp_spawns`; it also imports multi-entry back history separately.
- Async boundaries: Bukkit player/world access is captured before DB work and world resolution occurs on main thread. No tests/builds/simulations run.
- Audit correction: SourceCore `StaffModeModule` already persists sessions and recovers `ACTIVE`, `PENDING_ENABLE`, `RESTORING`, and `MANUAL_REVIEW` states on player join; it also has `/staffmode recover`. The earlier continuity note saying staff-mode recovery itself was missing was stale. Remaining Admin integration gaps include importing SourceAdmin's distinct `staff_mode` recovery rows safely (different portable serialization/schema) and integrating the three optional external punishment providers.
- Major not-yet-migrated domain: SourceGames. Existing SourceCore modules already cover substantial but partial Economy, Warp, Admin, Chat and Cosmetics. Continue domain-by-domain toward full parity; no final QA until all programming is complete.


## Resume checkpoint — 2026-12-19 — complete Source-Core PR inventory audit

- Exhaustive repository PR inventory from GitHub REST `pulls?state=all`, all pages: **21 PR total**; page 2 empty. Status: **5 open**, **10 closed+merged**, **6 closed without merge**. This inventory is Source-Core only; it does not include other Mine-Source repositories.
- Current baseline: `main` = `e4a313ae528613e6adeb2b6fd60b6d1720947fef`. Active integration branch = `integration/unified-platform-foundation`, current audited head = `07ad428e2e1821483d70ffb61e840d797e13554f`, PR **#21**. Keep working on this branch/PR. Do not create replacement/new PRs and do not merge without explicit approval.
- **Open PR #21** is the single ecosystem-consolidation implementation branch. It contains 111 changed files and the current SourceCore integration code. Its own description says full legacy feature parity is not complete. SourceGames has no feature-domain module in this PR; only the separate SourceGames active-session boundary guard is in `main` via PR #12.
- **Open PR #20 (MobStacking)** overlaps with code already present in #21. Compared the two branches: `MobStackingMenu.java`, `MobStackingRecoveryListener.java`, `EntityStackMergeEvent.java` and `limits.yml` are byte-identical; `MobStackingModule.java` differs by a one-line change; registration and command files differ because #21 has the wider core implementation. PR #20 also modifies `Settings.java` and has its own load-test workflow/fixture, while #21 routes the stacker subcommand through the existing `sourcecore.performance` permission and includes the main feature/menu. Do **not** merge #20 wholesale or recreate its module. Later inspect only the remaining settings/permission/config deltas and keep its test-only changes deferred.
- **Open PRs #15 and #19** are competing/overlapping QA implementations, not domain integrations. Both add the same paths `.github/actions/production-assurance/action.yml`, `assurance.mjs`, and `.github/qa/production-assurance.json`, but their contents differ. #15 is the larger runner implementation (66 files); #19 is the later five-file disposable-server action/profile with explicit safe probes and stricter GUI traversal. Do not integrate both versions. QA work remains deferred until programming freeze; decide on one coherent runner then.
- **Open PR #16** is test-only (concurrent preference persistence in the Mineflayer workflow). Leave it parked until the requested final testing phase.
- Closed without merge:
  - **#17**: its own description says superseded by a clean PR based on main; Adventure serializer fix is covered by merged **#18**. Its remaining files are the abandoned QA prototype; do not port.
  - **#14**: separate stress-bot harness. The merged **#13** already supplies the primary simulated-player load workflow; #14 is optional QA backlog, not product code.
  - **#9** and **#8**: duplicate pre-login retry fixes. The corresponding fix and release updates are in merged **#11**; do not reapply.
  - **#7**: old CI/deprecation-only branch. Its `DatabaseTest.java` file is byte-identical to current `main`; workflow changes were superseded by later merged workflow updates (#10/#11). Do not port the old branch.
  - **#6**: stale 573-commit preproduction branch, 10 commits beyond merged #4. The SourceGames active-session command guard is already present in `main` and was isolated/merged through #12. Its remaining distinct content is primarily `docs/ECOSYSTEM-COMPATIBILITY.md`, minor README changes and a regression-test file; do not merge/rebase the stale branch wholesale. The doc can be reviewed selectively if still useful; tests remain deferred.
- Closed and merged PRs already represented on `main`: **#1** entity limits/diagnostics/protection foundation; **#2** bounded scan/cleanup hardening; **#3/#4** preproduction hardening; **#5** release workflow; **#10** Paper/Spigot/Purpur compatibility CI updates; **#11** pre-login retry/persistence handling; **#12** SourceGames active-session utility guard; **#13** simulated-player load workflow; **#18** Paper 26.3 Adventure messaging fix. These are history, not tasks to repeat.
- Current integration gaps remain as documented in this PR: SourceGames domain not yet integrated; SourceAdmin staff-mode legacy-state import and external punishment-provider history remain; SourceChat item-attachment mail protocol remains; SourceEconomy auction completion/legacy item codec and some marketplace flows remain; the other domains still need parity review. Preserve existing implementations and port only missing deltas.
- This audit reviewed all 21 PR metadata/descriptions, changed-file inventories, and targeted branch-vs-branch/main comparisons. No PR was created, merged, closed, or modified; no tests, builds, simulations, or runtime checks were run. Continue from the latest #21 code checkpoint, not from old PRs or a fresh branch.


## Resume checkpoint — 2026-12-19 — cosmetics animations and economy analytics

- Resume only from existing PR #21 / branch integration/unified-platform-foundation. Audited branch head before this slice: 7313645bca89190506a6dcf7002ff2b03fc7e471. No new PR, merge or test run.
- The branch has advanced well beyond the older PR-inventory checkpoint: SourceGames runtime/minigames/stats import and shared-economy rewards are present; SourceAdmin community, preferences, inventory snapshots and staff-mode recovery imports are present; SourceChat ignore/mail import includes committed item attachments; SourceWarp spawn/back/top is present; MobStacking settings/permissions were ported.
- Added twelve legacy SourceCosmetics particle animation patterns to CosmeticService. Both particle and arrow-trail effects accept only recognized anim: identifiers or simple Bukkit particles. Per-player/projectile budgets are bounded; unloaded chunks are skipped, never force-loaded. cosmetics.yml contains sample animated cosmetics and animation controls.
- Added EconomyAnalyticsService and the economy-analytics module with /ecostats [currency]. It reuses existing analytics/alerts tables, writes exact-decimal periodic snapshots, computes circulation/inflation/velocity/concentration and raises deduplicated configured alerts. No migration was needed.
- Remaining Economy feature parity is still substantial: auction listing creation, buy-now, cancellation, expiry settlement and durable item delivery; player-to-player safe trade sessions; Bazaar order matching; company operations/payroll/products/dividends; stock exchange orders/index/history; configurable money sinks; showcase entities; and fuller analytics GUI/rankings. Do not mark these as complete because their legacy tables/import rows exist.
- Remaining Cosmetics parity includes limited-edition serial circulation, wardrobe/loadout presets, full legacy catalog administration/editor and any legacy effect types not safely mapped. Keep unsupported effect types disabled and ownership/data preserved.
- Remaining Admin integration includes provider-neutral LiteBans/AdvancedBan/LibertyBans punishment adapters and CoreProtect history integration; the native punishment module remains the current authority. Do not silently make external provider plugins authoritative without an explicit single-provider contract and fail-closed capability checks.
- Remaining Chat parity includes Discord integration/chatbots, richer moderation lexicon/actions, announcements, profile extras and chat/party games. Preserve platform boundaries and do not introduce hard dependencies on optional external services.
- Remaining Warp parity requires reviewing advanced player-warp management/ranking and portal effect/command metadata. Arbitrary legacy portal commands remain intentionally non-executable unless a constrained safe-action model is implemented.
- SourceGames has been ported into its own SourceCore module with legacy stats import, runtime config migration, arena/game/session services, menu/listeners, placeholders and shared-ledger reward routing. Continue checking remaining recovery/config/admin surfaces against Source-Games without importing its separate SQLite ownership into Core.
- No tests, builds, simulations, runtime checks or CI runs were initiated. Continue code-only until the user-requested programming freeze.


## Resume checkpoint — 2026-12-19 — CoreProtect integration slice

- Continue only on PR #21, branch integration/unified-platform-foundation. The latest source changes from this slice are recorded in WORK-LOG.md; no tests/builds/simulations/CI were run.
- SourceCosmetics: CosmeticService now supports the twelve named legacy animation patterns for particle cosmetics and arrow trails. Known anim: values are validated; per-player and projectile budgets are bounded; unloaded chunks are never force-loaded.
- SourceEconomy: economy-analytics module and /ecostats [currency] are registered. Periodic exact-decimal snapshots reuse existing analytics/alerts tables and calculate supply, player/bank/company/treasury/escrow totals, transaction volume, 24-hour supply movement, velocity and concentration alerts.
- SourceAdmin: optional CoreProtect v13+ read-only history adapter/module is registered. It uses reflection against the installed provider classloader, bounded asynchronous 30-day lookups, a paginated GUI and safe loaded-chunk-only navigation. CoreProtect is a soft dependency and does not become mandatory.
- Important code-only caveat: these additions have not been compiled or run, per explicit instruction. Do not claim verified/production-ready until the later requested test phase.
- Remaining Admin work: external punishment provider adapters (LiteBans, AdvancedBan, LibertyBans) still need a provider-neutral selection/capability contract and careful adaptation; native punishments remain the Core authority until that is implemented. Review any additional SourceAdmin integrations against source repository; do not introduce mandatory external dependencies.
- Remaining Economy work: durable auction listing creation/buy-now/cancel/expiry settlement/item delivery; player trade sessions; Bazaar order matching; company lifecycle/products/payroll/dividends; stock order book/index/history; configurable sinks; showcase entities; analytics GUI/rankings. Legacy DB rows/tables being imported does not mean these runtime features are integrated.
- Remaining Chat work: Discord bridge, chatbot provider, announcements, chat games/party games, richer profile/moderation surfaces and remaining legacy mail actions.
- Remaining Cosmetics work: wardrobe presets/loadouts, limited edition/serial circulation, admin catalog editor and any unsupported legacy cosmetic categories. Keep ownership intact when unsupported entries are disabled.
- Remaining Warp work: compare current player-warp ranking/management and portal effects against Source-Warp; portal command metadata remains preserved but not executed without a safe allowlisted action system.
- SourceGames runtime, legacy stats import, arena/game/session services, rewards through the shared Economy API and configuration recovery/migration are present; continue checking remaining administrative and recovery workflows without reintroducing separate DB ownership.
- The CoreProtect history command is /corehistory <player>; permission sourcecore.admin.coreprotect defaults to op. Module key is coreprotect and soft dependency is optional.


## Resume checkpoint — 2026-12-19 — SourceChat announcements slice

- Continue on the existing #21 branch only. Current branch includes the cosmetics animation, economy analytics, optional CoreProtect history and announcements work recorded in WORK-LOG.md.
- Added AnnouncementsModule with bounded independent YAML groups and chat/title/actionbar/sound/bossbar output. It respects notification preferences and world/player/permission filters, supports sequential or weighted-random selection, and cleans up timers/bossbars on reload and shutdown.
- Legacy SourceChat announcement YAML groups are copied once into SourceCore, with no source-file mutation, no overwrite of existing SourceCore files, bounded file count/size and a retry marker for partial failures. Configured arbitrary console commands are not executed; invalid permissions fail closed.
- New runtime entry point: /announcements reload, permission sourcecore.chat.announcements.manage (op). Module key announcements is enabled by default. Default resource: announcements/server.yml.
- Remaining Chat backlog: Discord bridge, chatbot provider, chat/party games, richer profile extras and remaining moderation/mail parity. Announcements are no longer a pending feature.
- No tests, builds, simulations, runtime checks or CI runs were started.


## Resume checkpoint — 2026-12-19 — SourceEconomy money sinks slice

- Continue from the existing PR #21 / integration/unified-platform-foundation branch; no replacement PR or merge.
- Added EconomySinksService and EconomySinksModule. It supports prorated open-player-shop upkeep, active player-company upkeep and optional offline inactivity decay. All three are disabled/zero by default; Treasury is the default destination and BURN is explicit.
- Charges route through the shared Economy API with deterministic idempotency keys. Shop upkeep failure closes the shop; inactivity excludes online UUIDs and is bounded by max-accounts-per-pass. Amounts, percentages and intervals are clamped.
- Module key economy-sinks is enabled but inert until economy.yml sinks.enabled=true and nonzero sink settings are configured. /sinks reload only reloads configuration and never charges immediately; permission sourcecore.economy.sinks.admin defaults to op.
- Remaining Economy runtime gaps are still auction lifecycle/item custody, trade sessions, Bazaar matching, company lifecycle/employee/payroll/products/dividends, stock exchange orders/history, showcase displays and a full analytics GUI/ranking surface. Legacy tables/imported rows alone do not satisfy runtime parity.
- No tests, builds, simulations, runtime checks or CI runs were initiated.


## Resume checkpoint — 2026-12-19 — SourceChat FAQ chatbot slice

- ChatbotsModule is now registered after ChatFilterModule and depends on chat-filters. It uses literal exact/starts-with/contains matching, not regex.
- Added private per-player FAQ responses, bounded cooldowns, trigger/response/file limits, permission validation and reload command. The module does not execute configured commands, speak publicly, or call external AI services.
- SourceChat chat-bots.yml is imported once to SourceCore without source-file mutation or overwriting an existing Core config. Default resource chat-bots.yml is included. Command: /chatbots reload; permission sourcecore.chatbots.manage defaults to op.
- Announcements and FAQ chatbots are now integrated; remaining Chat parity includes Discord bridge, chat/party games, richer profiles, and remaining moderation/mail behaviors.
- No tests, builds, simulations, runtime checks or CI runs were started.


## Resume checkpoint — 2026-12-19 — latest code-only state

- Latest audited branch head: 0fa969598f03d1f0e88be520c597c5c391d78992 on integration/unified-platform-foundation; existing PR #21 remains open/draft, 179 changed files. No additional PR was created.
- Latest code slices on this same branch: Cosmetics named animations; Economy analytics and optional money sinks; Admin optional CoreProtect history GUI; Chat announcement groups and literal FAQ chatbots with one-time legacy config import.
- Money sinks are disabled by default. Their reload command now reloads economy.yml from disk and reschedules only; it does not perform an immediate charge.
- CoreProtect history GUI returns to the existing Tools menu. Chatbot cooldown cache is bounded and cooldown spam does not extend the active cooldown.
- Continue from this head and the existing module registrations. Do not restart the integration or duplicate any of the above.
- No tests, builds, simulations, runtime checks or GitHub Actions were run.


## 2026-12-20 — Company product inventory custody and restocking

- Added a real restocking flow for physical company products. Authorized company members can select “Reponer inventario” in the product GUI, hold the exact catalog item, and specify an amount.
- Inventory is removed through ItemCustodyService's tagged, durable reservation. Product stock increment and the custody COMMITTED row are written in the same SQLite transaction; failed domain writes refund the reservation through the shared durable mailbox, and successful writes clear the marker only after commit.
- Stock is bounded to 1,000,000 per product; restock quantity is bounded to 100,000. The existing rule that products start at zero stock remains, so stock cannot be fabricated during product creation.
- No builds, tests, simulations, server runs or GitHub Actions were executed. This is source-only implementation, not validation.


## 2026-12-20 — SourceChat configurable death announcements

- Migrated SourceChat's configurable death-message behavior into the independent SourceCore `death-messages` module, including player/mob/projectile killers, weapon labels, damage-cause categories, random message variants, hidden messages and disabled-world filters.
- Added dedicated `deaths.yml` defaults and included the file in ConfigManager's safe load/reload/backup set. The module is enabled by default and depends on the core chat module.
- Uses Bukkit's string death-message API and legacy color translation to retain Spigot-compatible source-level behavior; it does not depend on Paper-only Adventure death-message overloads.
- No compilation, build, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat join/quit profile migration

- Added the independent `join-quit` chat module with priority-ordered permission profiles, first-join variants, randomized join/quit messages and per-player overrides.
- Added `joinquit.yml` defaults, included the file in ConfigManager's safe config lifecycle, registered the module and enabled it by default. Supported placeholders are `%player%`, `%displayname%` and `%online%`; legacy ampersand colors are translated through Bukkit's API.
- No build, compilation, tests, simulations, server runs or GitHub Actions were executed.

- Added a bounded, non-destructive import of `SourceChat/config.yml` → `joinquit.profiles` into `joinquit.yml`. Existing SourceCore profiles are preserved; the bundled default profile is replaced only if it is still pristine. The legacy file is never modified, and a source fingerprint is recorded in the shared chat import journal.


## 2026-12-20 — Independent durable item mailbox service

- Extracted MailboxService lifecycle from EconomyModule into a standalone `mailbox` module, enabled by default. Item delivery is now available through SourceCore API even when the Economy UI/account module is disabled.
- EconomyModule retains ItemCustodyService and economy commands but no longer owns the mailbox listener/registration. Mailbox delivery remains SQLite-backed, idempotent and reconciled on join; other modules can enqueue item rewards without depending on Economy being enabled.
- Updated SourceCore API availability documentation and Games fallback documentation. Legacy pending-rewards YAML remains available for old pending rewards and as a fallback if the Mailbox module is deliberately disabled.
- No builds, compilation, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat nickname and filter parity increment

- Added the nicknames module with /nick, /nickname and /realname, persisted in the shared SQLite schema (migration 80). Nicknames are unique case-insensitively, bounded to 3–16 letters/numbers/spaces/underscores, and applied to display name and tab name.
- Nickname lifecycle restores the display/list names that were present before SourceCore applied the nickname, avoiding clobbering another plugin's name decoration when the module is disabled or the nickname is removed. Nickname storage is independent from cosmetic ownership and economy.
- Added Spanish and English messages, permissions and module registration. The SourceChat data.yml importer now includes UUID-keyed nicknames, alongside ignore lists, using separate fingerprint markers so previously imported ignore data does not suppress the nickname pass. Existing SourceCore nickname ownership wins; name-derived legacy identities are deliberately skipped rather than guessed.
- Strengthened the existing chat word filter with NFKD accent folding and bounded leet/punctuation normalization, so literal blocked-word entries also match common obfuscations such as b.a.d, b@d and b4d. Similarity spam now compares normalized text.
- No build, compilation, tests, simulations, server runs or GitHub Actions were executed.

- Follow-up: SourceChat UUID-keyed nicknames are now imported from data.yml through the existing bounded, read-only importer. A dedicated nickname fingerprint prevents an earlier ignore-list import from skipping the new nickname records; legacy files remain untouched and name-derived identities are not guessed.


## 2026-12-20 — SourceChat mentions

- Added the independent chat-mentions module. It recognizes explicit @player mentions, supports an opt-in @everyone broadcast requiring both configuration and permission, and respects each recipient's persisted SourceCore notification/sound preferences.
- Async chat events only capture bounded text and sender identity; recipient lookup, permission checks, messages and sounds are handled on the main server thread. Added Spanish and English localization and the chat.yml mentions controls.
- No builds, compilation, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — Independent mention preference and legacy import

- Added a dedicated persisted `mentions` preference to PlayerData and SQLite schema migration 81; it is independent from general notifications and sound settings.
- Added the mentions toggle to the Preferences GUI, localized in Spanish and English. ChatMentionsModule now respects that dedicated preference while retaining the separate sound preference.
- SourceChat UUID-keyed data.yml profiles with mentions disabled are imported through a separate fingerprinted marker. Existing SourceCore player rows are preserved (`INSERT OR IGNORE`); only missing rows receive the legacy disabled preference. The old file remains untouched.
- No build, compilation, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — Complete SourceChat core player chat preferences

- Extended persistent PlayerData and SQLite migrations 81–82 with independent mention, public-chat and incoming-private-message preferences; the existing sounds preference remains part of the same persisted profile.
- Added Preferences GUI toggles for mentions, public chat and private messages. Public chat is enforced in the standard Bukkit chat event and SourceCore channel/staff chat commands; incoming private messages are blocked in both /msg and /reply. Mention notifications honor the dedicated mention toggle and the sounds toggle.
- Expanded the bounded UUID-only SourceChat data.yml importer to bring over disabled mentions, sounds, public chat and private messages as a single fingerprinted preference batch. Existing SourceCore player rows take precedence; name-derived legacy profiles are not guessed. Nicknames and ignore relationships retain their own import markers.
- Added ChatPreferencesModule registration and Spanish/English labels and notices. No builds, compilation, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat permission/world chat formatting

- Added ChatFormatModule with bounded, permission-prioritized and world-scoped chat format profiles. Admins configure `format.default` and `format.profiles` in chat.yml; patterns use `{player}` and `{message}` and legacy color codes. Literal percent signs are escaped before Bukkit's two chat format placeholders are introduced.
- Registered the module and enabled it by default. Existing ChatFilter and per-player chat privacy checks remain separate, so formatting does not bypass filtering or preference enforcement.
- No build, compilation, tests, simulations, server runs or GitHub Actions were executed.

- Follow-up: the SourceChat format importer now also reads bounded, non-symlink YAML profiles from the legacy formats/ directory, preserving permission, priority and world filters. Config-list formats retain their original priority/order relative to the external format files. ChatFormatModule accepts both legacy ampersand formats and MiniMessage visual formatting; Bukkit's legacy chat-format API cannot retain hover/click events, so those interactive components remain a known parity gap.


## 2026-12-20 — SourceChat private MOTD profiles

- Added the independent MOTD module and motd.yml lifecycle. It selects profiles by priority/permission and sends private welcome messages, titles/subtitles, action bars, boss bars and sounds with player/display-name/online/world placeholders.
- The read-only legacy importer copies SourceChat motd.profiles into motd.yml without overwriting existing SourceCore profiles. It intentionally does not execute imported console commands or recreate legacy image/toast payloads; these remain outstanding parity items.
- Added Bukkit boss-bar overlay mapping for legacy PROGRESS/NOTCHED variants. No build, compilation, tests, simulations, server runs or GitHub Actions were executed.

- Follow-up: MOTD now supports SourceChat-style {phase} animations for titles, action bars and boss bars with bounded task lifecycles and cancellation on quit/disable. Legacy MOTD player commands are imported but remain disabled by default; when explicitly enabled, they run only as the joining player and pass a strict single-line command allowlist (never as console). The legacy fx.animation-seconds setting is preserved.


## 2026-12-20 — SourceChat arena-free party games

- Added `chat-party-games` with the two original group games: Hot Potato and Musical Chairs. It provides `/chatgame party <hotpotato|chairs>`, `/chatgame join`, `/chatgame pass <player>`, `/chatgame sit` and `/chatgame stop`, clickable join/sit/pass actions, disconnect handling, bounded timers and localized Spanish/English messages.
- Winner rewards use SourceCore's shared Economy API with a stable per-game operation ID; the module does not add modes to Source-Games or depend on its eight arena modes. Players in an active SourceGames session cannot join the chat party game.
- Added party-games.yml, module registration, permissions and localized command help. No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat custom commands and MOTD toast parity

- Added `custom-commands` with YAML-defined commands, aliases, descriptions, permissions, cooldowns, MiniMessage/legacy placeholders, messages, action bars, titles, sounds, books and bounded command actions. Dynamic commands are registered through SourceCore's command registry and synchronized on reload.
- Added a non-destructive importer for `SourceChat/commands/*.yml`; duplicate names keep the first definition. Legacy console actions and override requests are deliberately not imported. Console execution remains disabled by default and requires an explicit global opt-in plus a permission on the custom command; dangerous administrative roots and command separators are blocked.
- Added bounded temporary advancement toasts for MOTD profiles with a safe actionbar fallback, and imported toast icon/frame/title/description. MOTD images remain an outstanding legacy presentation feature; player commands are imported but disabled by default and only run as the joining player when explicitly enabled.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat public chat history

- Added the versioned SQLite `sourcecore_chat_history` table and indexes, plus `chat-history` module and staff `/chatlog <player> [page]` lookup.
- Only public chat messages that survive the chat pipeline are recorded. Direct messages, mail and commands are excluded. Retention defaults to seven days and the per-player history is bounded to 200 entries; both are configurable. Stored messages are rendered as plain text in staff history to prevent MiniMessage injection.
- Added Spanish/English messages, command help and the `sourcecore.chat.history.view` permission. No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceCosmetics catalog pack and chat-style integration

- Restored the generated SourceCosmetics starter pack as a versioned in-memory catalog with stable IDs: 300 tags, 250 name-color styles, 250 chat-color styles, 80 join messages, 60 quit messages, 60 join titles, 12 particle animations and 6 arrow trails (1,018 entries total).
- `catalog.default-pack.enabled` controls the pack. Explicit `cosmetics.yml` entries override matching generated IDs; the defaults are not written over the operator's configuration. The existing paged catalog GUI can browse the expanded categories and now renders safe previews for gradients, messages, titles and animation names.
- Added MiniMessage hex/gradient/rainbow color rendering for chat and names, plus equipped PREFIX/TAG/NAMECOLOR integration in chat formats. Public chat history strips the resulting formatting codes before persistence.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat filter administration

- Added `/chatfilter reload|add|remove|list|status` with bounded 64-character terms, normalized duplicate detection, the configured 6,000-entry maximum, live reload and safe YAML persistence. The command is protected from custom-command shadowing and requires `sourcecore.chat.filter.manage`.
- The existing filter continues to normalize accents, leetspeak and separators, and checks length, links, blocked words, caps, rate and duplicate spam. Its normalization method was repaired after a malformed character literal was found during static source inspection.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceGames durable reward recovery migration

- SourceGames now declares the independent `mailbox` service as a module dependency, so game sessions cannot start without durable item delivery.
- `RewardService` imports legacy `data/pending-rewards.yml` item rewards into the shared idempotent mailbox and legacy command rewards into the SQLite pending-command journal. Stable per-owner/per-index operation IDs make interrupted imports safe to retry; the original YAML is archived as `.migrated` only after all durable writes succeed.
- Recovery readiness waits for both block-journal recovery and the legacy reward import. Invalid UUIDs/items/commands, oversized owner/item/command collections, unsupported execution modes or mailbox failures leave the original YAML in place and keep games in recovery-blocked state for manual review.
- Reward stack amounts are validated and bounded, and fallback inventory delivery splits oversized quantities into legal stacks rather than silently truncating them.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceAdmin external provider command routing

- Wired the existing optional LiteBans/AdvancedBan/LibertyBans command router into the native punishment module. `/punish ban|tempban|mute|tempmute|kick|warn` and `/punish unban|unmute` route to provider-namespaced commands when an external provider is selected; native SQLite punishment history remains the authority only in `SOURCECORE` mode.
- Provider discovery now requires both the expected API class surface and explicit acceptance of the exact installed plugin version in `config.yml` (`admin.punishments.provider-acceptance.*-version`). Any provider update invalidates acceptance and routing fails closed.
- External actions are audited as `SUBMITTED`, not falsely recorded as confirmed. ID-based pardon and SourceCore-rendered external history are explicitly refused because this command bridge does not yet expose provider history/revocation metadata APIs. The provider remains authoritative for final enforcement and confirmation.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceEconomy stock-market surveillance

- Restored the legacy manipulation surveillance system as `StockSurveillanceService`, using SourceCore's unified stock-trade and alert tables. It detects two-account wash-trading patterns and unusually large price movements where one participant dominates trade volume.
- The scan is read-only over trades, bounded to a 20,000-row window, uses exact decimal price calculations, rejects invalid/non-positive trade rows, and deduplicates alerts for six hours. Alert thresholds and scan cadence are configurable under `economy.yml -> analytics.manipulation`.
- `EconomyAnalyticsModule` schedules surveillance independently from circulation snapshots and cancels both tasks on module shutdown.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceChat moderation dictionary and filter safety

- SourceCore now imports the legacy SourceChat offense dictionary and selected language packs from `plugins/SourceChat/filters/` into `chat.yml` additively, bounded to 6,000 terms. Existing SourceCore entries are preserved, exact legacy whitelist entries are excluded, malformed/unsafe files are skipped, and legacy files are never modified.
- Blocked-word matching now uses accent/leet/punctuation normalization with token boundaries, preventing a short term from automatically rejecting a harmless larger word while still catching common obfuscations such as `b.a.d` and `b@d`.
- `/chatfilter` provides live reload, bounded add/remove, paginated list and status operations behind `sourcecore.chat.filter.manage`.
- This is a functional subset of the legacy moderation engine; the advanced regex rule actions, command policy groups, infraction points/decay/escalation, content filtering for books/signs/anvils and privacy-aware SocialSpy still require full migration. No QA or runtime claims are made.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.


## 2026-12-20 — SourceEconomy Auction House lifecycle completion

- Confirmed the unified Auction House already has durable listing creation through `ItemCustodyService`, bid escrow through `AuctionBidCoordinator`, buy-now, seller/admin cancellation, expiry settlement, seller item return, buyer mailbox delivery, commission settlement, favorites and manual-review journal visibility. Corrected stale class documentation and added `/ah sell`, `/ah bin`, `/ah buy` and `/ah cancel` tab completions.
- Recovery now reports unresolved/quarantined bid operations as a failed recovery gate. Automatic expiry is held until recovery completes cleanly; it will not settle listings while a pending operation may still affect their escrow. Expiry now treats null and blank bidder values consistently as no-bid returns.
- No compilation, builds, tests, simulations, server runs or GitHub Actions were executed.
