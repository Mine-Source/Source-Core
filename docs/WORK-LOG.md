## 2026-12-18 — vault safety and localization follow-up

- Corrected the personal-vault page snapshot record to clone its item array once rather than twice.
- Localized the vault page tabs, locked-page price labels, close control and preserved-corrupt-item marker in both bundled Spanish and English languages.
- Reworked failed page-snapshot persistence: the newest snapshot is versioned, stale retries are discarded, and the latest failed snapshot is retained for retry with capped exponential backoff while the plugin remains enabled. This avoids a bounded ten-attempt retry silently abandoning the newest in-memory snapshot.
- Closed an authorization/data-integrity gap: staff opening another player's vault can inspect and navigate pages but cannot move items, drag items, or cause a write-back of the target's page.
- Implementation-only change. No builds, tests, simulations or load tests were run, per the requested sequencing. The PR remains open and unmerged.
- Latest implementation commit: 27fbf62a462b2386815b27d2cf045dd4d605a0de.

## 2026-12-17 Panama / 2026-12-18 UTC — MobStacking behavioral coverage review

- Reviewed the full MobStacking merge path, recovery listener, and current Mineflayer load fixture on PR #20 head d404d401e8de530d095ac36b443ebf354bb1b417.
- Confirmed the current fixture proves two nearby cows can merge and reports merge/member counters. It does not yet prove max-stack splitting, merge-event cancellation, reward conservation (drops and XP), third-party drop mutation, module disable/re-enable recovery, or chunk-unload behavior.
- The recovery listener snapshots the death event's drop list after listener dispatch by scheduling reward creation for the next tick, and caps generated XP at 1,000,000 per stack death. These are code-path observations, not behavioral proof.
- No speculative patch was applied. Next required work is to add isolated behavioral assertions for those edge cases and rerun the exact PR #20 head; its currently observed build is green but does not close these coverage gaps.

## 2026-12-17 — Adaptive performance budget and QA runner correction

- Implemented PerformanceBudget in PR #21: NORMAL/DEGRADED/CRITICAL tiers, configurable thresholds, sustained-sample transitions, minimum tier duration and per-signal recovery hysteresis. It scales only SourceCore-owned background work; it does not alter gameplay or delete entities.
- Wired the budget into the entity tracker scan/population time budgets, item-stacking queue batches and cleanup execution batches; critical mode defers non-critical hotspot ranking. Added the current tier/reason/work percentage to the performance GUI and Spanish/English alert and GUI strings.
- Hardened cleanup previews with a 100,000-entity scan ceiling as well as the existing 20,000-candidate ceiling. Exceeding either ceiling prevents confirmation/execution; it does not silently clean a partial scan.
- Fixed a real shared-runner bug in PR #15: /list player-count validation used an over-escaped digit regex. The runtime had connected all 10 configured bots, but the assertion rejected the valid numeric player count. Fix commit: 681be8b96cef5799703a462fa11a7a18a006a699.
- PR #21 current head: 6891a7f3d8bd7b6e63bab7fd37ba486188488831. Earlier head 8dc1a69d4bdfa94cdaeaf6c39b6d695516eea13 passed Build and Release (build, Spigot smoke, Paper 1.26.3 smoke, ARM64 smoke; release correctly skipped) and simulated-player load. The new hysteresis change is awaiting fresh build/load runs (load run 50207068678 queued at checkpoint).
- PR #15 current head: 681be8b96cef5799703a462fa11a7a18a006a699. Assurance-kit validation passed; build and security analysis were still running at checkpoint (runs 50206946759 and 50206946787). Do not claim the runner fix passed until the build/runtime assertion completes.
- PR #52 (Source-Chat) remains open; its latest build and security/assurance-kit validation passed at head 4c421a4e1a1d7e71b275df060b3d4ad355f339d0. This is not full cross-plugin certification.
- No PR was merged and no main branch was changed.
- Next: verify the two in-progress workflows; then resume Phase 1 triage for Economy/Warp/Cosmetics/Games GUI replay/config diagnostics and continue the six-project command/permission/storage/integration inventory.

# SourceCore — Work Log

## 2026-12-17 Panama / 2026-12-18 UTC — refreshed compatibility audit

- Pinned six legacy repository main commit SHAs and exact pom.xml blob SHAs in docs/audits/PHASE-1-INITIAL-REPOSITORY-AUDIT.md.
- Confirmed from Maven profile blocks: Warp, Chat, Cosmetics and Games declare Paper API directly without profiles; Admin declares Spigot and Purpur profiles; Economy declares Paper and Spigot profiles. This is a POM-level finding only; source-level API scan remains open.
- Current SourceCore PR #21 remains open and Draft; no legacy repo or main branch was modified.

## 2026-12-17 Panama / 2026-12-18 UTC — Quantitative load artifact review

- Inspected artifact `sourcecore-load-test-50207153114.zip` for exact PR #21 head `e07cc57216c0276c04273e3c9ff90dd1aa6b396e`.
- Confirmed 35 distinct synthetic clients (`LoadBot00`–`LoadBot34`) and approximately 12 minutes of sustained workload. Paper periodically reported 20.0 TPS; final one-minute average tick time was 3.8 ms with a 127.2 ms maximum spike.
- Twenty process samples averaged 48.66% CPU (34.8–80.3%) and 17.14% memory (16.8–17.2%); mean RSS was approximately 2.63 GiB.
- No server error/severe/fatal markers or Java exceptions in the primary log. Shutdown was clean; restart against the existing database succeeded, SourceCore reported 13/14 modules active, and workflow SQLite/persisted-player checks passed.
- This is a bounded CI workload, not soak testing or full production certification.

## 2026-12-17 Panama / 2026-12-18 UTC — Resume verification

- Re-fetched PR metadata and exact-head GitHub Actions runs rather than relying on the prior conversation checkpoint.
- PR #21 head `e07cc57216c0276c04273e3c9ff90dd1aa6b396e`: Build and Release succeeded (build, Paper 1.26.3 smoke, Spigot smoke, ARM64 smoke); release skipped because this is an unmerged PR. Simulated Player Load Test succeeded through sustained workload, clean shutdown, SQLite integrity, persisted player records, restart against the existing database and post-restart integrity. Runs: [50207153187](https://github.com/Mine-Source/Source-Core/actions/runs/50207153187), [50207153114](https://github.com/Mine-Source/Source-Core/actions/runs/50207153114).
- PR #15 head `681be8b96cef5799703a462fa11a7a18a006a699`: build, assurance-kit validation and security analysis succeeded (runs 50206946759, 50206946758, 50206946787).
- PR #20 MobStacking head `d404d401e8de530d095ac36b443ebf354bb1b417`: build succeeded (run 50189069078); no exact-head behavioral merge/recovery load evidence was found in the queried run list.
- Source-Chat PR #52 head `4c421a4e1a1d7e71b275df060b3d4ad355f339d0`: build, assurance-kit validation and security analysis succeeded (runs 50187412108, 50187412009, 50187412169).
- Re-read `ServiceRegistry`, `ModuleManager`, `PerformanceBudget` and `PerformanceModule`; no speculative runtime patch was made from static inspection alone.
- Updated `docs/PROJECT-CONTINUITY.md` with exact current heads, CI evidence, limitations and next actions. No PR merged; no `main` branch modified.
- **Next:** inspect the quantitative load-test artifact, then continue the commit-pinned legacy inventory and MobStacking behavioral validation.


## 2026-12-17 — Runtime service registry and dependency-aware modules

- Source-Core PR #21 now includes runtime code, not only documentation: owner-scoped typed ServiceRegistry; Module.dependencies() defaulting to no dependencies; ModuleManager topological startup; cycle/missing-dependency blocking; reverse-order dependent shutdown; module-owned service cleanup; and core service publication before module startup.
- Core services published internally: ConfigManager, Database, Localization, Messenger, PlayerService, AlertRepository, AlertService, CommandRegistry, MenuManager, EntityTracker, ModuleManager and SourceCoreApi.
- Existing modules retain empty dependencies for backward compatibility. No legacy plugin module has been migrated yet; actual dependency declarations will be added only after auditing each service contract.
- PR #21 current head: fbd0fe5c1f11f82f3bdfc8a2cbfe08dc84a936a9. Build and simulated-player validation are pending on the latest head (runs 50187134740 and 50187134743). Several earlier runs were cancelled by subsequent commits; only checks for the latest head count.
- Shared QA runner PR #15 head: bde6739ecad0b23f04f38dac46c16b22f2827bf4. Assurance-kit validation and security analysis passed; build/runtime checks were still running at checkpoint.
- Source-Cosmetics PR #13 completed a 160-check run with no failed assertions after style-fragment and boolean-mode fixes. The report still showed no action buttons executed because Mineflayer exposed rich component objects as labels; runner PR #15 now decodes nested chat components and records raw label evidence. Rerun all plugin manifests against this runner before interpreting GUI coverage.
- Source-Games PR #6 completed a 139-check run, also with limited GUI action coverage for the same label-decoding issue. Do not treat these passes as complete certification.
- Source-Core MobStacking PR #20 adds a GUI editor, Spanish/English localization, explicit empty spawn-reason support, and a real Paper load-test probe that summons two zombies, runs a manual loaded-chunk scan, and asserts a merge. Its isolated load-test workflow was rebuilt from the clean main workflow after a malformed duplicate suffix was found; latest workflow rerun is pending.
- PR #15, #20, #21 and legacy QA PRs remain unmerged. No main branch was modified. No project is certified production-ready yet.
## 2026-12-17 — GUI assurance isolation and MobStacking administration

- Source-Core PR #15 shared runner now avoids executing un-fixtured non-navigation GUI controls during discovery, prefers custom item names over vanilla display names, and includes custom labels in GUI fingerprints. This addresses a real test-harness defect: prior sweeps could toggle preferences/modules and contaminate later GUI checks.
- Source-Chat PR #52 manifest expands GUI traversal limits to 30 menus / 250 button actions. The previous report exposed unstable replay paths, an item-identity mismatch, and mail replay failures after the sweep changed module state.
- Latest Source-Core PR #15 head: 62a0ca38f0fa34e7f43c18f3e7b94b2db9c40c77; security analysis and assurance-kit validation passed, build/runtime assurance was still in progress at checkpoint (run 50184521713).
- Latest Source-Chat PR #52 head: 1e83f787d77ece29bcbb924b0c1202894a25b636; security analysis and kit validation passed, build/runtime assurance was still in progress at checkpoint (run 50184460343).
- Source-Core PR #20 MobStacking now includes a dedicated GUI editor for merge radius, stack cap, batch size, reward multipliers, spawn reasons, excluded entity types and worlds. Added Spanish/English strings and exposed the editor from ToolsMenu.
- MobStacking configuration now distinguishes an explicitly empty allowed-spawn-reasons list (disable automatic merging) from a missing setting (use defaults).
- Latest MobStacking branch head: 8e0f9d4aaa78eb5d6ebfc17c1f57a7edb87c4e41; build and simulated-player checks were queued/in progress (run 50184837098 and 50184837084). Earlier runs were cancelled by subsequent commits; only the final head's checks count.
- PR #15, #20, #21 and Source-Chat PR #52 remain unmerged. No main branch was modified. No project is certified production-ready yet; destructive/domain-specific GUI fixtures and full feature coverage remain open work.

## 2026-12-17 — Current QA branch checkpoint

- Source-Core assurance branch head: `da5ac5ad61b011fbebd18a83d671ccadfd315f93`; PR #15 remains open (draft=false).
- Source-Chat assurance manifest branch head: `d4c293887342d3b8f03d88318f41f303f8155f58`; PR #52 remains open (draft=false).
- Continuity/architecture branch head: `623909f5d1804b4ac8acbc6d26b5086a72ec2cb9`; PR #21 remains open (draft=true).
- Shared runner now isolates scenarios from GUI mutations, verifies all GUI roots before button sweeps, and recognizes manifest-listed dynamic command aliases.
- Chat manifest declares 10 programmatic aliases and records PM last-message context as transient/non-persistent.
- Latest workflow observations on these exact branch heads: Source-Core [{"id":50182111141,"name":"Analyze Universal Runner Security","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111141"},{"id":50182111111,"name":"Build and Release","status":"in_progress","conclusion":null,"url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111111"},{"id":50182111107,"name":"MineSource Assurance Kit Validation","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Core/actions/runs/50182111107"}]; Source-Chat [{"id":50182126769,"name":"Build & Release","status":"in_progress","conclusion":null,"url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126769"},{"id":50182126748,"name":"Analyze Universal Runner Security","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126748"},{"id":50182126628,"name":"MineSource Assurance Kit Validation","status":"completed","conclusion":"success","url":"https://github.com/Mine-Source/Source-Chat/actions/runs/50182126628"}].
- **Next:** verify CI outcomes and investigate remaining GUI coverage/replay and cosmetics diagnostics before making further changes.


## 2026-12-17 — Cosmetics diagnostics source trace

- Inspected Source-Cosmetics `Doctor`, `Cosmetics`, `CatalogPack`, `Styler` and `CType`.
- Confirmed `NAMECOLOR`/`CHATCOLOR` palette specifications are transformed by `Styler.spec` and `QuickSetup.build` before being written as MiniMessage values. The 81 runtime diagnostics remain unresolved until exact generated YAML entries are extracted from the QA artifact; no speculative code change made.


## 2026-12-17 — QA runner scenario isolation patch

- Inspected shared assurance runner execution order and confirmed GUI crawling clicks controls before scenarios. This can persist settings and contaminate later scenario preconditions (e.g. private-message preferences).
- Updated Source-Core PR #15 branch `qa/universal-production-assurance` at commit `eacb32a91948d122ed40181e95cbe33a5af5e4cb` so scenarios execute before feature probes and GUI sweeps.
- PR #15 CI runs 50181810402, 50181810394 and 50181810316 were queued at checkpoint time; pending verification.
- This does not weaken GUI coverage or remove assertions. Other failures remain independently tracked.


## 2026-12-17 — Detailed shared-assurance failure triage

- Retrieved full GitHub Actions job logs for the five failed assurance runs.
- Economy: 12 assertions; configured GUI traversal limits were reached with remaining states, and transfer message expectation mismatched actual output.
- Warp: 9 assertions; GUI path replay/identity instability and 20/40 menus reached at 1000 button interactions.
- Chat: 21 assertions; missing scenario cleanup, 10 command inventory omissions, GUI replay issues, `/mail` GUI probe mismatch, and disabled private-message preference in target fixture.
- Cosmetics: 2 assertions; GUI traversal budget reached with 102 states remaining and diagnostics reported 81 invalid configuration values.
- Games: 3 assertions; three GUI admin paths could not be reopened.
- Root causes are now categorized but not yet resolved. No test thresholds were weakened and no product files were modified.
- **Next:** inspect the specific source commands, descriptors, GUI definitions, diagnostics/config generation and runner replay logic; fix real issues and test-fixture mismatches separately.


## 2026-12-17 — Phase 1 initial structural audit

- Pinned recursive main-tree SHAs and structural counts for Source-Core, Economy, Warp, Admin, Chat, Cosmetics, Games and MineSource-Universe; all returned trees were complete (not truncated).
- Added `docs/audits/PHASE-1-INITIAL-REPOSITORY-AUDIT.md` with module/domain inventory, platform/POM findings, open PR snapshot, CI status, risks and next actions.
- Identified Paper-only Maven API declarations without Spigot profiles in Source-Warp, Source-Chat, Source-Cosmetics and Source-Games. This is a migration blocker to address in SourceCore adapters; no legacy repo was edited.
- Observed shared synthetic assurance build failures in Economy, Warp, Chat, Cosmetics and Games. Failure is isolated to the named assurance step; root cause remains unknown from available job summaries and must be investigated from logs.
- Confirmed Universe main has a reusable manifest/schema workflow but empty default manifest scenarios and no Java runtime runner in the inspected tree; PR #4 remains Draft.
- Updated continuity checkpoint. No runtime code changes, no source main changes and no merges.
- **Next:** retrieve detailed failed-step logs/scenario evidence, then continue command/permission/descriptor/storage and Paper-only API inventory.


Append-only session record. Newest entries go at the top. Keep entries factual and link commits, PRs, workflow runs and evidence.

## 2026-12-17 — Continuity system established

- Confirmed `Mine-Source/Source-Core` default branch is `main`.
- Confirmed working branch `integration/unified-platform-foundation` at initial checkpoint SHA `2ca0c4caa460d5adb8ae5f17f514d74615216689`.
- Confirmed [PR #21](https://github.com/Mine-Source/Source-Core/pull/21) is open, Draft, not merged. Its original contribution is documentation-only.
- Confirmed [PR #20](https://github.com/Mine-Source/Source-Core/pull/20) is open and Draft at observed head `67b1cc8a972a0999af7e7854c9db88eb08249d5c`; current checks must be revalidated.
- Confirmed [MineSource-Universe PR #4](https://github.com/Mine-Source/MineSource-Universe/pull/4) is open and Draft at observed head `ad73184cd4b8525f0358d7411136346f90c72908`; it is not treated as complete certification.
- Added a durable recovery protocol, six-phase roadmap, current status and immediate next actions in `PROJECT-CONTINUITY.md`.
- Added this append-only log and the decision register.
- Corrected the platform scope in the unified architecture: Paper primary, Spigot mandatory; Purpur/other forks deferred; Folia unsupported.
- No runtime code changed and no PR was merged as part of this checkpoint.
- **Next action:** refresh all relevant GitHub state and continue the commit-pinned audit (Phase 1).

## 2026-12-18 — Implementation-first execution order

- User requested that all SourceCore programming be completed before the comprehensive test campaign.
- Updated the canonical continuity plan and decision register. Full runtime/load-test triage is deferred unless a failure blocks safe coding or exposes an immediate data-loss/security issue. Existing workflows remain enabled and are not weakened.
- Refreshed PR state: PR #21 remains open Draft at `4a0eafbd59a64b185917703fc56f5ef5ef0fc5eb`; PR #20 remains open Draft with MobStacking diagnostics added and its CI runs `50225893223` / `50225893276` still running at the last check.
- Scope remains large: PR #21 is shared architecture foundation, not six completed migrations. Economy, Warp, Admin, Chat, Cosmetics and Games still require actual feature migrations; SourceCore-native protection/limiter/minion systems also remain incomplete.
- Next coding focus: complete shared contracts required by the first financial domain migration, then migrate Economy end-to-end without replacing its existing persistence or deleting the legacy repo. After Economy, proceed Warp, Admin, Chat, Cosmetics and Games.
- No PRs merged; `main` unchanged.
 
## 2026-12-18 — Shared permission bridge

- Added `SourceCoreApi.PermissionService` and a provider-neutral Bukkit permission implementation on PR #21.
- The bridge supports single/any/all permission checks and operator status. It intentionally does not claim to create or manage groups; provider-specific rank administration belongs to Source-Admin migration.
- Commit: `dbad8c108cc0811df9cc106b304d7f313d75f22e`.
- Current PR #21 checks are pending on this exact head. Comprehensive test work remains deferred until implementation is complete.


## 2026-12-18 — shared economy ledger foundation

- Added `EconomyLedger` as a real asynchronous SQLite-backed account transaction engine, using the existing bounded serialized database executor.
- Added public `SourceCoreApi.EconomyService` operations for balance, transfer, deposit, and withdrawal, plus explicit outcomes (`APPLIED`, `ALREADY_APPLIED`, `INSUFFICIENT_FUNDS`).
- Added idempotency-key verification against the complete operation identity and exact decimal amount storage; system mint/burn account is not exposed through direct transfers.
- Added schema migration 3 with separate SourceCore-prefixed account and transaction tables; legacy data remains untouched.
- Added `docs/ECONOMY-LEDGER-CONTRACT.md` to define guarantees and clearly enumerate the incomplete migration scope.
- No comprehensive runtime test campaign was run, per the implementation-first sequencing instruction. Existing workflows remain enabled.
- PR #21 remains open Draft. No PRs merged; `main` unchanged.

## 2026-12-18 — economy migration and bank module

- Expanded the public economy service with offline player lookup, multi-currency balances, idempotent player account initialization, atomic audited balance setting and exact-decimal leaderboard queries.
- Added player payment settlement using configured transfer fees and progressive tax brackets; fee/tax values are journaled, and the tax-exemption permission is checked on the server thread before the asynchronous transaction.
- Added exact 32-character decimal balance sort keys and a currency/leaderboard index; imported balances and ledger writes maintain the sort key without floating-point ordering.
- Extended SQLite migrations through version 15. Namespaced schemas now cover pending item delivery, mailbox receipts, item operation recovery, analytics, alerts, notifications and the full known set of legacy bank/market/auction/bazaar/trader/treasury/company/stock/pshop/vault/showcase tables.
- Expanded `EconomyLegacyImporter` to copy all those known domain tables generically using source column metadata, preserving IDs and values. It validates/fingerprints the source, opens it read-only and leaves the legacy database untouched.
- Added `BankService` and `BankModule`: personal/shared accounts, membership roles, deposit/withdraw/transfer, transaction statements, close settlement, configurable creation fee, and scheduled idempotent interest. Added GUI menus, localized prompts/messages, configurable menu slots and a typed lifecycle-managed service registration.
- Added `/baltop`, offline balance lookup, offline `/pay` targets and offline administrative give/take/set flows. The initial Economy migration is still incomplete: auctions, markets, bazaar, traders, treasury, companies, stock exchange, player shops, showcases, vault and remaining mailbox workflows still need runtime behavior.
- No comprehensive tests or simulations were run, per the implementation-first instruction. Existing workflows remain enabled. No PRs merged; `main` unchanged.

## 2026-12-18 — durable mailbox delivery

- Implemented `MailboxService` with bounded item serialization, idempotent delivery receipts, pending-item persistence, claim tokens, inventory PDC markers, playerdata save-before-acknowledgement and join-time recovery reconciliation.
- Added exact handling for partial inventory capacity, retry on storage/playerdata errors, orphan marker cleanup and quarantine when marker counts cannot be reconciled safely. No ambiguous delivery is automatically reissued.
- Registered the mailbox service with the Economy module lifecycle so internal domains can deliver refunds/items through one shared service.
- Durable item-removal reservations and escrow workflows remain pending for auction, bazaar, market and trader migrations.
- No tests or simulations were run per the implementation-first instruction; existing CI remains enabled.

## 2026-12-18 — public item-delivery API and mailbox command

- Added `SourceCoreApi.ItemDeliveryService` with availability, idempotent enqueue and pending-count operations, plus the public `itemDelivery()` accessor.
- Implemented the API facade as a dynamic lookup of the lifecycle-owned Economy mailbox service, so modules can be disabled/re-enabled without stale service references.
- Registered the facade in the internal typed service registry.
- Added `/mailbox` for players, permission metadata and English/Spanish localization. The command reports pending item units and invokes the existing safe delivery/reconciliation pipeline.
- Replaced direct mailbox retry scheduler calls with shutdown-safe scheduling.
- No tests or simulations run; comprehensive QA deferred to the final phase as requested.

## 2026-12-18 — personal vault module

- Added `VaultService` using the existing namespaced vault-page and vault-item tables.
- Added a lifecycle-managed `vault` module depending on `economy`, registered in SourceCore and enabled by default.
- Implemented `/vault` page navigation, administrative lookup of another player's vault, paid page unlocks and free admin unlocks.
- Paid unlocks use the shared economy transfer API and a stable owner/page idempotency key. If the process stops after debit and before the unlock row is inserted, retry completes the row without a second debit.
- Added 45-slot storage GUI, page header, per-owner editing lock, click/drag/shift-click support, blacklisted-item and shulker-box restrictions, version-aware Bukkit item serialization, and preservation placeholders for undecodable stored payloads.
- Vault snapshots are replaced in a single SQLite transaction; failed writes retain the captured snapshot for bounded retries. Added English/Spanish messages and permission declarations.
- Comprehensive tests and simulations not run; they remain for the final phase.


## 2026-12-18 — shared transactional economy escrow

- Extended the public `SourceCoreApi.EconomyService` contract with durable escrow reservation, settlement, refund and lookup operations, plus an immutable escrow snapshot record.
- Added SQLite migration 16 for `sourcecore_economy_escrows`, including owner/state and state/update indexes. Earlier migrations remain unchanged.
- Implemented escrow reserve/settle/refund in `EconomyLedger`, with the ledger movement and escrow state transition performed in the same serialized SQLite transaction.
- Reservation uses a dedicated `escrow:<id>` account and stable operation IDs. Replaying an identical reservation, settlement or refund is idempotent; conflicting escrow-ID reuse, settlement redirection, settlement-after-refund and refund-after-settlement fail closed.
- Direct transfer, deposit, withdrawal, balance-set and nested escrow routing are blocked for managed escrow accounts so callers cannot bypass the lifecycle. Escrow reads expose state and timestamps without exposing mutable storage.
- This is the shared financial primitive for future auction bids, market purchases, bazaar orders, trader transactions and player-shop checkout. Those user-facing domains are not yet migrated or complete.
- No build, tests, simulations or load tests were run. Comprehensive QA remains deferred until implementation freeze; workflows were not disabled or weakened.
- PR #21 remains open Draft and unmerged; `main` unchanged.


## 2026-12-18 — auction-house read-side migration slice

- Audited the legacy Source-Economy auction service/module and confirmed the imported namespaced schema already contains listings, bid history and favorites. The read-side implementation uses those existing tables; no duplicate auction schema was introduced.
- Added `AuctionService` with bounded listing queries, category validation, listing lookup and transactional favorite toggling/listing. Queries run through SourceCore's serialized SQLite executor.
- Added the lifecycle-managed `auction-house` module, dependent on `economy`, with `/ah list`, `/ah view <id>`, `/ah favorite <id>` and `/ah favorites`.
- Registered the module, enabled it in `modules.yml`, and declared `sourcecore.economy.auction.use`.
- **Safety boundary:** listing, bidding, buy-now, cancellation, settlement and item movement are intentionally not enabled yet. They require a crash-recoverable multi-step saga coordinating escrow, auction state and mailbox delivery. Exposing those mutations before recovery is implemented could duplicate or lose currency/items.
- No build, tests or simulations were run. Final QA remains deferred until implementation freeze; no workflows were disabled or weakened and `main` was not changed.


## 2026-12-18 — Auction crash-recovery foundation (implementation; QA deferred)

- Added schema migration 17 for durable auction operation recovery: per-auction current escrow pointer, per-bid escrow reference, operation journal, recovery/listing indexes, and a partial unique index preventing concurrent non-terminal operations for one auction.
- Added `AuctionOperationJournal` with idempotent intent insertion, conflicting operation-ID rejection, compare-and-set state transitions, bounded oldest-first recovery reads, and explicit terminal/manual-review states.
- This is deliberately infrastructure only. Auction bid/buy-now/cancel/expiry/item-delivery mutations remain disabled until the orchestrator coordinates journal + escrow + auction row + mailbox, including startup recovery and legacy bid escrow reconciliation.
- No tests, builds, simulations or server runs were started, per instruction to defer QA until implementation is complete.
- PR #21 remains open, Draft and unmerged. Latest implementation commits: `6f4e3572da424da200857d23e5da7178f519ec4d`, `fca9c7397f743d6bd26024850f39f5c08b3b9611`, `f2b70ca789dc82a1211af97231ff0f81371f5fa3`.


## 2026-12-18 — Auction bid workflow (implementation; QA deferred)

- Added `AuctionBidCoordinator` and exposed `/ah bid <id> <amount>`.
- Bid path: durable PREPARED intent -> idempotent economy escrow reserve -> FUNDS_RESERVED -> one SQLite transaction CAS-updating the auction, recording the bid escrow ID, and advancing the journal to APPLIED -> refunding the previous bidder escrow -> COMPLETED.
- Concurrency is guarded by expected bid count/current escrow pointer and the migration's one-pending-operation-per-auction partial unique index. Failed CAS attempts refund the newly reserved escrow. Startup recovery replays PREPARED/FUNDS_RESERVED/REFUND_PENDING rollbacks and APPLIED previous-bid refunds.
- Legacy auctions with a current bidder but no per-bid escrow pointer fail closed; old shared `escrow:AH` balances are not guessed or moved. Buy-now, listing creation, cancellation, expiry settlement and item delivery remain disabled pending equivalent journaled item/funds recovery and safe legacy item decoding.
- Added configurable minimum bid increment and anti-sniping policy in `economy.yml`.
- No tests/builds/simulations run; QA remains deferred.


## 2026-12-18 — Auction bidding hardening and configuration

- Exposed `/ah bid <id> <amount>` through the Auction House module and wired startup recovery.
- Added validation for active AUCTION listings, seller self-bids, bid/current escrow consistency, inherited bids without per-bid escrow, currency precision, minimum increment and buy-now threshold. Bids at/above buy-now are rejected while buy-now itself remains disabled.
- Prior bidder escrow refunds now verify the escrow owner against the bidder recorded in `sourcecore_economy_auction_bids` before releasing funds.
- Recovery drains unfinished BID operations in bounded batches of 250. Other future operation kinds are excluded from this bid-only recovery pass.
- Added configurable minimum increment and anti-sniping settings; module reload refreshes policy. Documented the settings and the escrow/recovery contract.
- Remaining auction scope: listing creation, buy-now, cancel, expiry settlement, item-delivery saga and safe conversion of legacy serialized item payloads. These remain disabled rather than risking item/fund loss.
- No build/test/simulation was run; QA deferred as requested.


## 2026-12-18 — Virtual minion engine implementation (QA deferred)

- Added migrations 18-19 for persistent virtual minions and their per-cycle idempotency journal, including a unique world-coordinate anchor index.
- Added `MinionService`: database-backed anchors (no spawned entities, chunk tickets or forced world loads), bounded offline elapsed-cycle simulation, per-player limits, miner/farmer outputs, pause/resume timing, ownership-scoped removal, and durable mailbox deliveries using stable `minion:<id>:<cycle>` operation keys.
- Added recovery for PREPARED production deliveries, a single-flight tick guard, bounded batch size and bounded cycles per scheduler pass. All ItemStack construction and mailbox enqueue calls are marshalled to the server thread.
- Added `/minion place <miner|farmer>`, `list`, `pause`, `resume`, `remove`; registered the module with an Economy dependency and enabled it by default. Added `minions.yml` and registered it with ConfigManager.
- Production is virtual: it does not claim to mine blocks or harvest crops in-world. It generates configured resource outputs without ticking entities or loading chunks. GUI, upgrades, block-interaction simulation, and richer production recipes remain future implementation scope.
- No builds/tests/simulations run; QA deferred until programming freeze.


## 2026-12-18 — Minion economy and purchase recovery hardening

- Added migration 20 with a durable minion purchase journal and recovery index.
- Minions now require configured purchase costs (defaults: miner 1000 coins, farmer 1500 coins). Purchase uses a dedicated economy escrow; the minion row and CREATED purchase state are inserted atomically, then escrow settles to the treasury.
- Failed creation refunds held funds. Startup/tick recovery rolls back stale PREPARED/RESERVED purchases, completes CREATED purchases, recognizes already-settled escrow, and marks unexpected escrow states for manual review. Recovery ignores operations younger than five minutes to avoid racing an active purchase.
- No test/build run; programming continues before final QA.


## 2026-12-18 — Minion tiers and management GUI

- Added a six-row minion management GUI. Players can create miner/farmer workers, pause/resume, remove, and upgrade from the inventory interface; command equivalents remain available.
- Added `/minion upgrade <id>` with stable ledger operation IDs per minion/target level. The transfer to treasury is idempotent, and the DB level update can be safely retried if persistence fails after charging.
- Upgrade policy is configurable: maximum level, base price and cost multiplier. Each level increases output per cycle (capped at 64) and reduces the cycle interval by 15 seconds (floor 30 seconds).
- No build/tests run; continue implementation before QA.

## 2026-12-18 — Minion storage, collection and recovery hardening

- Added migrations 22–24: persisted next-cycle scheduling, durable upgrade journal with storage-capacity snapshots, virtual stored-resource counters/capacities, and crash-safe collection journal.
- Replaced elapsed-time-from-creation production math with a persisted next_cycle_at schedule. Pause/resume now resets the next due time without generating resources during the paused interval. Due minions are queried directly by due timestamp instead of scanning non-due rows first.
- Production now accumulates in a bounded per-minion virtual store. Capacity defaults to 576 units and each upgrade adds 288 (both configurable). Full storage stops additional accumulation while production cycles continue advancing; it cannot create unbounded backlog.
- Added /minion collect <id>. Collection moves the stored amount into the shared mailbox through a durable PREPARED/COMPLETED journal and stable idempotency key. Recovery safely retries interrupted collections without duplicating delivery.
- Upgrades now persist their complete target state and payment details before charging. A recovery worker replays the stable economy operation and applies the level/output/interval/storage change transactionally; concurrent upgrades cannot charge twice or apply stale levels.
- Hardened recovery isolation so one failed purchase, upgrade, or delivery does not block unrelated journal entries. Production remains independent of mailbox availability; mailbox recovery pauses safely when the shared delivery service is unavailable.
- Player limits now count paused as well as active minions. Repeating /minion resume on an already active minion no longer resets its production schedule.
- Added English/Spanish messages for minion actions and GUI labels. Updated configuration documentation.
- Minions remain virtual resource generators (miner=cobblestone, farmer=wheat); they do not interact with or modify world blocks/crops. This boundary is explicit and no chunk/entity work is introduced.
- No builds, tests, or simulations run; programming remains in progress and QA is deferred until programming freeze.

## 2026-12-18 — Native-first automatic cleanup option

- Added an opt-in automatic cleanup scheduler to the existing cleanup module. It is disabled by default and can be configured by interval, countdown, loaded-world scope, item cleanup and selected mob categories.
- Automatic runs use the existing bounded preview (100,000 inspected entities / 20,000 candidates), valuable-item and player-proximity protections, revalidation immediately before removal, and adaptive batch sizing. If the preview hits its safety cap, the run is skipped rather than cleaning a partial set.
- Added countdown announcements to players (respecting notification preferences) and console, with localized English/Spanish messages. Manual cleanup still requires explicit preview and confirmation.
- Reload cancels/replaces the scheduler without accumulating task references; disable cancels both scheduler and countdown.
- Default policy is unchanged for existing servers: automatic cleanup remains off until explicitly enabled.
- No build/test/simulation run; continue programming before final QA.

## 2026-12-18 — MobStacking integrated into SourceCore

- Ported the bounded virtual mob stack engine, public EntityStackMergeEvent and permanent reward-recovery listener into the unified SourceCore branch.
- Registered module lifecycle, persistent death-reward recovery, module toggle, diagnostics and manual loaded-chunk scan. Added /sourcecore stacker stats|scan and tab completion.
- Added a GUI editor from Tools and the module manager for merge radius, max stack, batch size, reward multipliers, spawn reasons, excluded entities and worlds.
- Config remains opt-in by default because stacking changes gameplay. Defaults permit NATURAL and SPAWNER reasons, with conservative entity exclusions and max stack 64 (hard cap 256).
- Spawn processing is queued/bounded; manual existing-mob scan is opt-in, capped at 8,192 loaded chunks and never force-loads chunks. The recovery listener remains registered when the merge module is disabled so existing stacks keep their reward conservation.
- Added English/Spanish command and GUI translations and configuration documentation.
- No build/tests/simulations run. The code was ported from the separate MobStacking work branch into the single-JAR SourceCore integration branch; final integration/QA remains pending.

## 2026-12-18 — Cleanup GUI and MobStacking administration polish

- Added an administrator GUI toggle for automatic cleanup. Saving the toggle reloads only the active CleanupModule scheduler; interval, countdown and world scope remain configurable in performance.yml.
- Hardened automatic cleanup task failure handling so a preview/countdown exception cannot leave a stale task reference or accidentally execute a partially prepared cleanup.
- Added the MobStacking editor to the Tools menu and the Modules manager right-click action; corrected English/Spanish labels for both locations and the module card.
- Kept MobStacking disabled by default and retained the separate permanent reward listener for already-persisted stacks.
- No build/tests/simulations run; programming continues before final QA.

## 2026-12-18 — Optional economy-backed minion fuel

- Added migration 25 for persisted fuel expiry and a durable per-minion fuel purchase journal.
- Added configurable virtual fuel time, paid through the shared economy ledger. It is disabled by default; when enabled, owners use /minion refuel <id> <hours>, with a configurable currency, hourly price and maximum purchase duration.
- Fuel purchases journal the exact expiry, duration, currency and cost before transfer. Stable operation IDs make retries idempotent; interrupted purchases recover immediately after restart. Minion removal is blocked while fuel, upgrade, purchase or collection operations remain pending.
- Production cycles are compared with the persisted fuel expiry. Cycles covered by fuel produce into bounded storage; cycles without fuel are recorded as NO_FUEL and advance the schedule without generating resources or accumulating offline backlog.
- GUI displays unlimited, remaining or empty fuel state. Added English/Spanish messages and configuration documentation.
- This is economy-backed virtual fuel, not coal/item consumption. It is opt-in and does not alter existing minion behavior unless enabled.
- No build/tests/simulations run; final QA remains deferred.

## 2026-12-18 — Minion fuel concurrency and management visibility

- Serialized concurrent refuel requests per minion. The purchase journal checks the fuel snapshot and blocks a second pending purchase, preventing two simultaneous commands from charging against the same starting expiry and losing purchased time.
- Fuel recovery can run immediately after restart because transfer IDs and journal state are idempotent; a recovery attempt racing the original command cannot double-charge.
- Minion removal now refuses to delete a minion while purchase, upgrade, fuel or collection journals are pending, avoiding paid-but-unapplied operations.
- Added anchor coordinates to the GUI so virtual minions remain locatable without spawning entities or loading chunks.
- No build/tests/simulations run.

## 2026-12-18 — Minion production transaction batching

- Consolidated each minion's bounded catch-up cycles into a single SQLite transaction instead of one transaction per cycle. The transaction writes each idempotent cycle journal row, applies stored output (or NO_FUEL), advances the monotonic cycle counter and next-cycle timestamp atomically.
- Retains per-cycle fuel-expiry checks, capacity clamping and rollback if any cycle's compare-and-set update fails.
- Reduces database executor/transaction churn during catch-up without changing the configured per-pass cycle cap.
- No build/tests/simulations run.

## 2026-12-18 — Minion fuel UX and final scheduling refinements

- Minion creation now explicitly tells owners when fuel is enabled and the new minion needs a first refuel before production.
- Added anchor coordinates and fuel state to the paginated GUI; localized command usage includes collection and refueling.
- Minion catch-up writes all cycles for a minion in one SQLite transaction, preserving atomicity and reducing database churn.
- Fuel purchase races are blocked by snapshot validation and a single pending purchase per minion. Recovery retries the same ledger idempotency key.
- No build/tests/simulations run.

## 2026-12-18 — Minion service registry integration

- Published the active MinionService instance through SourceCore's owner-scoped typed ServiceRegistry under the minions module ID.
- Other internal SourceCore modules can now discover the service through the shared registry; ModuleManager removes the provider when minions stop or fail.
- No tests/builds/simulations run.

## 2026-12-18 — Minion stale-snapshot protection and bounded journals

- Production batches now re-read and compare the minion's amount, interval, fuel expiry, last cycle and next due timestamp inside the write transaction. If an upgrade, refuel, pause or resume changed the snapshot, the batch aborts cleanly and is retried from fresh state.
- Each minion retains at most its latest 1,000 terminal cycle journal entries; older STORED/NO_FUEL/DELIVERED rows are pruned in the same transaction. PREPARED legacy deliveries are never pruned.
- Removing a minion deletes its terminal cycle journal rows after verifying no pending operation remains.
- Fixed the displayed initial storage capacity to use the same hard clamp as the persisted capacity.
- No build/tests/simulations run.

## 2026-12-18 — Mailbox idempotency and collection retry hardening

- Corrected mailbox receipt identity: operation ID + owner + serialized payload hash + amount determine idempotency; source remains immutable provenance metadata. Recovery workers may use a different label without causing a false conflict or duplicate delivery.
- Minion collection and collection recovery now use the same source label and stable collection ID.
- Re-running /minion collect retries an existing PREPARED collection before inspecting the now-empty virtual store, so a temporarily unavailable mailbox does not make a pending collection appear lost.
- Corrupt collection/fuel journal rows are isolated and quarantined as MANUAL_REVIEW instead of blocking all recovery or logging on every tick. Minion removal is blocked while a manual-review journal still references it.
- No build/tests/simulations run.

## 2026-12-18 — Mailbox receipt recovery semantics

- Audited the shared mailbox claim/receipt flow used by Minions. Receipt reconciliation already uses persistent inventory claim tokens and quarantines ambiguous deliveries rather than reissuing items.
- Fixed source-label mismatch between initial minion collection and recovery; both now use the same provenance label.
- Source labels no longer participate in mailbox idempotency identity. The original source remains stored in the receipt, while retries validate operation ID, owner, payload hash and amount.
- Pending collection retry reuses the journaled collection ID. Corrupt collection/fuel entries are quarantined once as MANUAL_REVIEW, and removal remains blocked while unresolved journals reference a minion.
- No tests/builds/simulations run.

## 2026-12-18 — PlaceholderAPI minion metrics

- Extended the optional PlaceholderAPI bridge with minion count, enabled-minion count and stored-resource total placeholders.
- MinionService publishes a grouped owner summary through an immutable UUID-keyed cache refreshed asynchronously at most every 30 seconds. PAPI requests never query SQLite or block on the main thread.
- The cache is exposed only while the Minions module is active; disabled modules return no placeholder value. Failed refreshes are throttled rather than retried/logged every tick.
- Documented all available PAPI placeholders and thread-safety behavior.
- No build/tests/simulations run.

## 2026-12-18 — Minion summary cache lifecycle hardening

- Added generation invalidation to the asynchronous minion summary cache. Results from a previous module lifetime cannot repopulate the cache after disable/re-enable.
- Failed grouped-summary queries are throttled to one retry window rather than retried on every tick.
- PAPI minion metrics remain snapshot-only and perform no database access from placeholder request threads.
- No build/tests/simulations run.

## 2026-12-18 — Shared administrative audit journal

- Added migration 26 for an append-only SQLite audit journal with actor/time and action/time indexes.
- Added AuditService with asynchronous writes/queries, input bounds, outcome validation, 90-day retention and a 100,000-row cap.
- Added `/sourcecore audit recent [amount]` and `/sourcecore audit player <online-player> [amount]`; results are capped at 100 and queried off the server thread.
- Added `sourcecore.audit` permission and granted it to `sourcecore.admin`; English/Spanish messages and help text added.
- Module enable/disable, configuration reload and manual cleanup confirmation now write audit entries.
- No builds/tests/simulations run.

## 2026-12-18 — Audit GUI integration

- Added a searchable, paginated read-only audit journal GUI backed by the bounded async query API.
- Added an Audit Journal tile to the main SourceCore administration dashboard; it is permission-gated and localized in Spanish/English.
- Dashboard-triggered configuration reloads are now included in the audit journal as well as command-triggered reloads.
- No builds/tests/simulations run.

## 2026-12-18 — Economy administration audit bridge

- Privileged economy balance-set operations now mirror their result, actor label, account, currency, target, reason and idempotency operation ID into the shared administrative audit journal.
- The existing immutable economy transaction/audit tables remain authoritative for ledger reconciliation; the shared journal adds a unified admin-facing view.

## 2026-12-18 — Vault audit coverage

- Added shared audit entries for privileged inspection of another player's vault and page-unlock attempts, including success/failure, target UUID, page and paid/free mode.
- Failure records store only exception class, not raw exception messages or potentially sensitive database details.
- Added chronological index to the audit journal for recent-history queries and retention pruning.

- Extended audit coverage to minion create/pause/resume/collect/refuel/upgrade/remove actions from both commands and GUI, including outcome and bounded non-sensitive context.

- Added audit entries for settings editor saves and failed writes, including category, affected files, setting IDs and outcome.

- Extended audit coverage to confirmed optimization changes and manual MobStacking loaded-chunk scans.

- Hardened minion upgrade/refuel retries so MANUAL_REVIEW journals cannot be replayed as new paid operations; new refuels are blocked while any prior manual-review fuel operation exists.
- Minion collection now reports a quarantined MANUAL_REVIEW record explicitly instead of presenting an empty store as if nothing were pending.

- Purchase recovery now validates the journal UUID, escrow namespace/identity and lifecycle state before touching escrow; corrupt rows are quarantined as MANUAL_REVIEW instead of being retried indefinitely.
- Upgrade recovery now validates owner/currency/cost/target level and bounded output/storage parameters; corrupt entries are quarantined independently while valid rows continue.

- Production-cycle recovery now validates operation/minion UUIDs, stable operation identity, cycle number, type, output amount and interval. Corrupt or orphaned journal rows are quarantined as MANUAL_REVIEW, and affected minions cannot be deleted while those rows remain unresolved.

- Added minion health-state quarantine (migration 27). Invalid persisted UUIDs, types, timing, production amounts or storage bounds are isolated as MANUAL_REVIEW, disabled without deleting their rows, excluded from normal summaries/scheduling, and protected from player-side modification/removal.

- Completed cleanup executions (manual or scheduled) now emit a shared audit record with actor/console, removed item count and mob count; the existing operational alert remains in place.

## 2026-12-18 — Warp foundation: personal homes

- Added migration 28 and namespaced sourcecore_warp_homes persistence with unique per-owner name keys, favorites, world UUID/location, icon and description fields.
- Added warps.yml, independent homes module, and commands /home (alias /homes), /sethome, /delhome, /renamehome, plus /home favorite <name>.
- Added searchable paginated homes GUI and dashboard entry. Destructive deletion requires a GUI confirmation; favorite, create, delete, rename and successful teleport operations are audited.
- Added a shared reflective async chunk-load capability. Paper uses its async chunk API; Spigot refuses an unloaded destination rather than synchronously loading a chunk. Safe-location checks run on the server thread and only inspect already-loaded chunks.
- Added per-player in-flight teleport protection, safe floor/head/feet validation, denied-world settings, cross-world toggle and bounded safe-search radius.
- This is the first Warp migration slice. Legacy Source-Warp homes import, costs/discounts, warmups/cooldowns, /back, TPA, RTP, spawn, warps, portals and player warps remain pending.
- No builds/tests/simulations run.

- Completed the homes GUI workflow with name-prompt creation, right-click favorite toggling, safe teleport on left-click, search/pagination, and a confirmation dialog before deletion. Tab completion uses an asynchronously refreshed name cache and does not block SQLite on the main thread.

- Added migration 29 and persistent /back history. The HomesModule observes successful player teleport events, stores the previous location, and cancels a pending home destination if another plugin teleports the player before it completes.

- Back history also captures player death locations, so /back can return to the death point as well as locations before plugin/server teleports.

- Added migration 30 and per-world spawn storage with /setspawn (admin) and /spawn (player), reusing the safe async chunk-load and safe-location teleport pipeline. Stored spawn coordinates are validated before use.

## 2026-12-18 — Read-only SourceWarp home migration

- Added migration 31 for one-time legacy import receipts and SHA-256 fingerprints.
- Added WarpLegacyImporter to locate plugins/SourceWarp/database/<database.sqlite-file> from the legacy SourceWarp config, validate the path (no traversal/symlinks), open SQLite read-only, and import sw_homes with validated UUIDs/coordinates/names/icons/favorites.
- Imports are transactional and idempotent. Existing SourceCore homes are preserved via INSERT OR IGNORE. The legacy database is never modified; corrupt rows remain in the source and are logged. Changed legacy files after import are not silently re-imported.
- SourceWarp stores world names, not UUIDs; HomeService now resolves UUIDs first and falls back to Bukkit world-name lookup so imported homes remain usable.
- Import failure is isolated and does not disable SourceCore.

- Extended the read-only importer to include legacy sw_spawns records (global, per-world and permission-group keys). Migration 30 now supports generic spawn keys; /spawn resolves configured group priority, UUID/world-name spawn, then global, with the world's native spawn as fallback.

- Pending home/back/spawn chunk loads are now cancelled if the player moves or another plugin teleports them before the destination is ready; this prevents delayed teleports from overriding a newer player action.

## 2026-12-18 — Warp TPA request system

- Added independent TpaModule (depends on homes) with /tpa, /tpahere, /tpaccept, /tpdeny and /tpcancel.
- Requests are bounded, one outgoing request per requester and one incoming request per target, with configurable expiry, cooldown and global pending cap. Requests expire automatically and are cleaned up when either player disconnects.
- Accepted requests use the same async chunk-loading, safe-location, movement-cancellation and back-history pipeline as homes. TPA and TPA-here enforce separate use/accept permissions; target ignore permission is supported.
- Added Spanish/English messages with clickable accept/deny commands, audit records for accepted requests and configurable warps.yml values.
- Requests are intentionally ephemeral and are not persisted across server restarts.
- No builds/tests/simulations run.

- Transient back-location cache and pending home teleport state are now cleared on player disconnect; the durable back row remains in SQLite and is loaded lazily on the next /back.

## 2026-12-18 — Unified player reporting foundation

- Added the namespaced `sourcecore_reports` schema with indexed staff queue, target history and reporter/status lookups. Existing Source-Admin tables are not modified or reused implicitly.
- Added the Reports module with `/report <player> <reason>`, a 60-second per-reporter cooldown, self-report prevention, a transactional three-open-report cap and transactional duplicate prevention.
- Added `/reports [limit]` for staff review and `/reports close <id> <resolution>` for explicit resolution. Reports never trigger automatic punishments.
- Staff with `sourcecore.reports.manage` receive new-report notifications. Create/resolve actions are written to the shared audit journal.
- Enabled the module by default and declared separate player/staff permissions.
- No build, test or simulation run; programming continues before final QA.

## 2026-12-18 — Unified HelpOP support tickets

- Added migration 33 for namespaced HelpOP tickets and threaded messages, with staff queue, player/status and conversation timeline indexes.
- Added `/helpop <mensaje>`, `/helpop reply <id> <mensaje>`, `/helpop list [cantidad]` and `/helpop close <id>`.
- Ticket creation enforces a 30-second per-player cooldown and a transactional maximum of three open tickets. Replies are permission-gated: players can only reply to their own tickets; staff can reply to any open ticket.
- Staff queue prioritizes urgent/high tickets when those priorities are present; default tickets remain NORMAL. New requests and player replies notify staff; staff replies/closure notify the ticket owner.
- Ticket creation, replies and closure write to the shared audit journal. No automatic sanctions.
- No build/tests/simulations run; programming remains ahead of final QA.

## 2026-12-18 — Community suggestions and voting

- Added migration 34 for namespaced suggestions and votes, with status/author indexes and a composite primary key preventing duplicate votes by the same player.
- Added `/suggest <categoría> <idea>` with 2-minute cooldown, five-open/planned suggestion cap, normalized duplicate detection and a 1,000-character bound.
- Added `/suggestions [cantidad]`, `/suggestions vote <id>` and staff-only `/suggestions status <id> <OPEN|PLANNED|IMPLEMENTED|DECLINED> [respuesta]`.
- Suggestions never grant rewards automatically. Submission/status changes are audit logged; voting is idempotent and one vote per player per suggestion.
- No builds/tests/simulations run.

## 2026-12-18 — Maintenance mode and countdown

- Added a dedicated `maintenance.yml` registered with ConfigManager; state is persisted with the existing atomic config-save/backup path before it becomes active.
- Added `/maintenance on [segundos]`, `/maintenance off`, `/maintenance cancel` and `/maintenance status`.
- Countdown is bounded to one hour, cancellable, displays a BossBar and periodic broadcast/sound cues, and applies maintenance only after the durable state write succeeds.
- Active maintenance kicks online non-bypass players and rejects non-bypass joins. `sourcecore.maintenance.bypass` is separate from the management permission.
- Start, cancel and toggle operations are written to the shared audit journal. Module is enabled by default.
- No build/tests/simulations run.

## 2026-12-18 — Shared social chat foundation

- Added migration 35 for persistent player ignore relationships, with a composite key and self-ignore constraint.
- Added `/msg` (aliases `/tell`, `/whisper`), `/reply` (alias `/r`), `/ignore [jugador|list]` and `/staffchat <mensaje>`.
- Private messages are rate-limited, length-bounded and check the recipient's persistent ignore list before delivery, including reply paths. Reply targets and cooldown state are transient and cleared on disconnect/module shutdown.
- Staff chat is permission-gated and is not written to the audit log with message contents; only a metadata event is recorded.
- This is the first shared chat slice; channels, filters, chat formatting, mail and Discord transport remain to be migrated.
- No builds/tests/simulations run.

## 2026-12-18 — Public server warps

- Added migration 36 for namespaced public server warp records and indexed creation order.
- Added `/warp <nombre>`, `/warps`, `/setwarp <nombre>`, `/delwarp <nombre>` under the `warps` module, dependent on the shared Homes teleport engine.
- Public warps store world UUIDs and precise location/orientation; teleport reuses the shared asynchronous chunk-load and safe-landing validation rather than introducing a second teleport engine.
- Added asynchronous warp-name cache for tab completion; it never queries SQLite synchronously from the command completion path.
- Permissions separate player use from staff create/delete. Create/delete are audited.
- Current slice is public server warp CRUD; player-owned warps, categories/visibility, cost, usage limits, ratings/favorites and portals/RTP remain to be ported.
- No builds/tests/simulations run.

## 2026-12-18 — Bounded random teleport

- Added `rtp` module and configurable world allowlist, min/max radius, attempt cap and cooldown in warps.yml.
- `/rtp [mundo]` searches a uniformly sampled ring around the world spawn; `/rtp cancel` stops an active search.
- Each attempt uses the platform async chunk adapter. Unloaded chunks are never synchronously forced on Spigot; Paper can load them asynchronously. Search attempts are hard-capped at 40 and each search has a 15-second timeout.
- Candidate landing validation reuses HomeService's bounded safe-location rules, and final movement uses the shared teleport lock/pipeline.
- RTP has independent use/bypass permissions and no economy charge is applied. No builds/tests/simulations run.

## 2026-12-18 — Player-owned warp foundation

- Added migration 37 for globally unique player warp names, owner/public indexes, visit counters and world UUID/location data.
- Added `player-warps` module: `/pwarp set <nombre>`, `/pwarp <nombre>`, `/pwarp list`, `/pwarp delete <nombre>`, `/pwarp public|private <nombre>`, and `/pwarps`.
- Enforces owner limits (default 3, permission tiers/unlimited), name validation, global duplicate prevention and owner/admin deletion checks. Visibility is public by default and owner-controlled.
- Player warp travel reuses the shared safe teleport pipeline with its own permission and audit action. Visit counters are incremented transactionally.
- Advanced Source-Warp features still pending: paid entry, ratings, favorites, categories/ranking, moderation/suspension, and richer GUI catalog.
- No builds/tests/simulations run.

## 2026-12-18 — Community/chat/warp async-safety review

- Hardened new module DB boundaries: player UUID/name, permission decisions, world identifiers and destination coordinates are captured on the server thread before SQLite worker operations.
- HelpOP owner notifications and report resolution notifications now perform Bukkit player lookups only after returning to the server thread.
- Public warp tab-completion cache is invalidated on module shutdown and ignores stale asynchronous refreshes.
- Player warp visits read the row before issuing the counter update, avoiding overlapping result-set mutation on the same SQLite connection.
- RTP timeout cleanup cancels scheduled tasks on quit, cancellation and module disable.
- Static review only. No compile/build/tests/simulations run.

## 2026-12-18 — Offline player mail

- Added migration 38 for namespaced player mail with recipient/sender indexes, read state and recipient deletion state.
- Added `/mail send <jugador> <mensaje>`, `/mail inbox`, `/mail read <id>`, and `/mail delete <id>`.
- Offline recipient resolution uses the shared persisted PlayerRepository rather than a blocking profile lookup. Unknown names fail closed.
- Mail is capped at 1,000 characters and 100 unread messages per recipient. The recipient's ignore list is enforced transactionally before insertion.
- On join, players with unread mail receive a notification. Online recipients are notified after the insert completes on the server thread.
- Mail content is private and is not copied into the audit journal.
- No builds/tests/simulations run.

## 2026-12-18 — Private player investigation notes

- Added migration 39 for UUID-bound staff notes with target and author indexes.
- Added `/note add <jugador> <nota>`, `/note list <jugador>` and `/note delete <id>`.
- Offline player lookup uses the shared PlayerRepository. Notes are private behind `sourcecore.admin.notes`, capped at 1,000 characters and 500 per target; lists return the 50 newest entries.
- Note create/delete metadata is audit logged without copying private note contents into the audit trail.
- No builds/tests/simulations run.

## 2026-12-18 — HelpOP transcript review

- Added `/helpop view <id>` to display the bounded 200-message ticket transcript.
- Transcript access is restricted to staff with `sourcecore.helpop.manage` or the ticket owner; unrelated players are denied.
- No build/tests/simulations run.

## 2026-12-18 — Mail and community workflow refinements

- Offline mail now enforces both 100 unread messages per recipient and 100 sent messages per sender per rolling 24 hours, in addition to recipient ignore rules.
- Ignore list joins the shared player directory to display known names rather than raw UUIDs.
- HelpOP transcript viewing and report resolution notifications were added; player notes are persisted separately from audit metadata.
- No build/tests/simulations run.

## 2026-12-18 — Explicit chat channels

- Added `/channel [list|global|trade|help|staff]` and `/ch <mensaje>`.
- Channel selection is transient per player and cleared on quit/module disable. Staff channel membership is permission-checked both when joining and sending; recipients are filtered by channel permissions.
- Public channels are global, trade and help. This is an explicit `/ch` workflow and does not override the server's normal chat event pipeline.
- No builds/tests/simulations run.

## 2026-12-18 — Offline mail retention

- Added a lifecycle-managed daily cleanup task that prunes only read or recipient-deleted mail older than 90 days.
- Unread messages are never removed by retention. Cleanup runs through the SQLite transaction executor and is cancelled when the chat module stops.
- No builds/tests/simulations run.

## 2026-12-18 — Audit privacy boundaries

- Removed report reasons, HelpOP message bodies and suggestion text from audit details. The audit journal now records action, target/record ID, outcome and minimal metadata only.
- Private messages, offline mail and staff notes remain excluded from audit content.
- No builds/tests/simulations run.

## 2026-12-18 — Configurable normal-chat filters

- Added `chat-filters` module dependent on the shared chat module, with chat.yml settings for maximum message length, blocked words, link blocking, caps threshold, rate limit and duplicate-message window.
- Filters run on the existing `AsyncPlayerChatEvent` pipeline and cancel only rejected messages; they do not replace formatting, recipients or other plugins' normal chat handling.
- Bypass permissions are cached/updated on join and refreshed on a bounded 60-second task so Bukkit permission checks are not performed from the asynchronous chat event.
- Filter state and bypass cache are cleared on module shutdown/player quit. Blocked-word list is capped at 500 entries; message length/caps/rate settings are clamped.
- No builds/tests/simulations run.

## 2026-12-18 — Shared filter service for chat commands

- Published ChatFilterModule as an owned service and exposed a shared accept check.
- Explicit `/ch` channel messages and player-issued `/staffchat` now pass through the same configured blocked-word/link/caps/rate/duplicate checks as normal chat.
- Private messages and offline mail intentionally remain separate private channels and are not subjected to public-channel word filtering.

## 2026-12-18 — Bounded administrative output

- Player note lists truncate each displayed body to 240 characters; HelpOP transcript lines to 300; suggestion catalog entries to 180.
- Stored source records remain unchanged; only command output is bounded to prevent staff command flooding.

## 2026-12-18 — Per-world sleeping gamerule

- Added `/sleepingpercentage [world] [0-100]` to ServerUtilitiesModule.
- Reads the current world's native `GameRule.PLAYERS_SLEEPING_PERCENTAGE` when no value is supplied; accepts a numeric value for the sender's world or a world name plus value.
- Uses Bukkit's native gamerule storage, so the setting persists with each world and remains independent per world. Changes are permission-gated and audit logged.
- Added Spanish and English messages and `sourcecore.world.gamerule`.
- No builds/tests/simulations run.

## 2026-12-18 — Generic per-world gamerule editor

- Added `/worldrule [world] <rule> [value]` to query or set any native Bukkit GameRule independently for each loaded world.
- Values are validated by Bukkit's native `World#setGameRuleValue`; invalid rules/values fail without mutation. Native world data persists the values.
- Added tab completion for loaded worlds and available gamerules, audit records for changes, bilingual messages and shared `sourcecore.world.gamerule` permission.
- `/sleepingpercentage` remains as a focused convenience command for the previously missing `playersSleepingPercentage` rule.
- No builds/tests/simulations run.

## 2026-12-18 — Teleport acceptance result

- Shared HomeService.teleportLocation now returns whether the safe teleport pipeline accepted a request (permission/world/lock checks).
- RTP starts its cooldown only after the shared teleport pipeline accepts the request; a busy/pending teleport no longer consumes the player's RTP cooldown.
- No build/tests/simulations run.

## 2026-12-18 — Safe player inventory snapshots

- Added migration 40 for snapshot metadata and per-container item payloads.
- Added `/snapshot create <jugador> [motivo]`, `/snapshot list <jugador>`, and `/snapshot restore <jugador> <id> confirm`.
- Captures storage, armor, offhand and ender chest using Bukkit version-aware `ItemStack.serializeAsBytes`; no Java object deserialization is used. Per-item and total payloads are bounded, and the newest 50 snapshots per target are retained.
- Restore verifies the snapshot belongs to the target UUID, decodes all items before mutating any inventory, and first saves a rollback snapshot. Inventory interactions are temporarily locked during restore with a 15-second timeout; disconnect/module shutdown aborts the operation.
- Audit records contain snapshot IDs and actions, not inventory contents.
- No builds/tests/simulations run.

## 2026-12-18 — Snapshot restore outcome correctness

- Snapshot restore now reports/audits success only when every payload is decoded and the inventory application completes. Corrupt/incompatible snapshots retain the pre-restore backup and report failure instead of recording a false success.

## 2026-12-18 — Persistent staff freeze

- Added migration 41 and `player-freeze` module with `/freeze <jugador> [motivo]`, `/unfreeze <jugador>` and `/frozen`.
- Supports online and previously seen offline players through PlayerRepository. Freeze state persists across restarts and is restored on join.
- Frozen players can still chat, but movement, inventory changes, block interaction, item use/drop/pickup, combat, projectiles and fishing are blocked. Staff can bypass via `sourcecore.admin.freeze.bypass`.
- Create/remove operations are audit logged without storing the moderation reason in audit details.
- This is a SourceCore moderation freeze, not a replacement for LiteBans/AdvancedBan/LibertyBans punishment history.
- No builds/tests/simulations run.

## 2026-12-18 — Persistent freeze enforcement hardening

- Freeze now blocks positional movement at sub-block precision while still allowing players to rotate their view.
- Frozen players cannot open new inventories or switch hotbar slots, in addition to the existing click/drag/drop/pickup/use restrictions.
- All enforcement remains event-driven; no per-player polling tasks are introduced.
- No build/tests/simulations run.

## 2026-12-18 — Offline administrative audit lookup

- /sourcecore audit player now accepts an online player, an offline player name from the persistent player directory, or a UUID.
- Name resolution and audit retrieval remain asynchronous; results are delivered on the server thread and bounded to 100 entries.
- Added dedicated Spanish/English not-found messages and updated the administration guide.
- No build/tests/simulations run.

## 2026-12-18 — Unified cosmetics module foundation

- Added migration 42 for UUID-keyed cosmetic ownership/equipment and migration 43 for fingerprinted legacy-import receipts.
- Added the configurable catalog in cosmetics.yml, the GUI category/pagination flow, purchase/equip/unequip, and staff grant/revoke/reload commands.
- Purchases use the shared economy transfer with stable operation IDs; ownership and auto-equip are committed in one SQLite transaction after payment. Zero-price cosmetics are treated as freely ownable.
- Added prefix/tag/name/chat-color, join/quit message and join-title support, plus cached PlaceholderAPI values. Permission-gated catalog entries are hidden and checked again on purchase/equip.
- Added read-only catalog and UUID ownership import from SourceCosmetics/SourceChat. Catalog and player data are fingerprinted; imports are idempotent, bounded, backed up, and never modify legacy files. Missing catalog entries defer player-data import rather than dropping ownership.
- Added bilingual messages, config/module/permission registration and documentation. Chat filtering now strips formatting before length/word/link/caps/duplicate checks.
- Not yet migrated: particle animations, arrow trails, glow, loadouts, limited-circulation serials, and full legacy catalog administration. No builds/tests/simulations run.

## 2026-12-18 — Cosmetics visual effects and migration safety

- Added vanilla glow with ownership-aware cleanup: SourceCore only disables glow it originally applied, and clears only its own state on disable.
- Added ambient player particles and arrow/trident trails using one shared synchronous effect task. Particle counts and tracked projectiles are bounded; no per-player/per-projectile tasks or forced chunk loads are used.
- Added particle, arrowtrail and glow catalog types, defaults, GUI categories, PlaceholderAPI values and config controls.
- Unsupported particle data types and named animation patterns are rejected rather than sold as nonfunctional effects.
- Legacy player-data migration now detects name-derived identity mode and defers import instead of trusting UUID-shaped derived keys. Oversized player/ownership lists also defer the whole import; no partial import marker is written.
- No build/tests/simulations run.

## 2026-12-18 — Cosmetics purchase journal and crash recovery

- Added migration 44 with a durable purchase journal and a partial unique index preventing concurrent PREPARED/MANUAL_REVIEW purchases for the same owner/item.
- Purchases now persist a unique purchase ID and fixed currency/amount before transferring funds. The economy operation ID is derived from that purchase ID, not merely the cosmetic ID.
- Ownership/equipment and purchase COMPLETED state commit atomically after payment. If the process stops after debit, retry/startup recovery repeats the same idempotent transfer and completes ownership without a second charge.
- Insufficient-funds attempts are marked FAILED and may be retried with a new purchase ID. Unexpected/corrupt operations are quarantined as MANUAL_REVIEW and block duplicate charges.
- Buy/equip/grant/revoke are gated on successful legacy reconciliation; name-derived identity, unreadable/changed sources, missing catalog entries and safety-cap overflow fail closed.
- No build/tests/simulations run.

## 2026-12-18 — Public cosmetics API

- Extended SourceCoreApi with an optional CosmeticsService bridge for permitted equipped cosmetic metadata/value and durable ownership checks.
- SourceCoreApiImpl resolves CosmeticService dynamically through the shared ServiceRegistry and returns neutral values while the module is disabled.
- The public bridge does not expose mutable config/catalog state or bypass purchases and staff permissions.
- No build/tests/simulations run.

## 2026-12-18 — Cosmetics purchase diagnostics

- Added staff-only /cosmetics status <player-or-uuid> <type> <id> to inspect the latest durable purchase state, amount/currency, operation ID and last error.
- Status lookups are asynchronous and audit logged; they do not mutate or resolve MANUAL_REVIEW rows.
- No build/tests/simulations run.

## 2026-12-18 — Shared audit coverage and resilience

- Confirmed the append-only administrative audit journal is started after SQLite migrations and stopped during plugin shutdown; it is also published as a core-owned typed service.
- Added audit entries for successful and failed auction bids and favorite changes, complementing existing records for reports, moderation tools, snapshots, freeze, maintenance, cosmetics, warp administration and core settings.
- Hardened audit history reads against malformed actor UUIDs so one corrupt row no longer hides an entire result page; ordering is deterministic when timestamps collide.
- No build/tests/simulations run.

## 2026-12-18 — Expanded SourceWarp migration

- Added a forward-only schema migration for legacy server-warp and player-warp metadata (display, descriptions, icons, categories, price/cost, visibility, permissions, limits, visit counts, active/suspended state, ratings and favorites), plus normalized destination tables for portal and auxiliary Warp data.
- Expanded the read-only importer to validate and import server warps and player warps alongside homes/spawns, retaining legacy metadata and using stable legacy IDs.
- Added a new importer marker version so installations that already imported homes can receive the newly supported warp records. If the source DB fingerprint differs from the previous import, the expanded pass is skipped to avoid restoring changed/deleted legacy state.
- Invalid rows are isolated and left untouched in the legacy database; names support Unicode letters and digits.
- No builds/tests/simulations run.

## 2026-12-18 — SourceWarp auxiliary data migration

- Extended the one-time read-only SourceWarp import to preserve server-warp favorites, player-warp favorites, player ratings, daily visit counts, player teleport preferences, ignored-player relationships, activity history, per-player server-warp usage counters and back/teleport history.
- Added validated portal migration preserving destination mode/location, region bounds, access settings, cost, fill blocks, particles, sounds, commands and insecure-destination setting.
- Added a durable table for server-warp usage counters and normalized destination tables for all imported auxiliary records.
- All auxiliary table scans are capped; malformed records are skipped with a warning and remain untouched in the source database.
- No builds/tests/simulations run.

## 2026-12-18 — Warp import fail-closed policy

- The expanded SourceWarp importer now propagates migration failures to the plugin startup guard. If the legacy warp database cannot be read or its import transaction fails, SourceCore disables itself instead of starting with an incomplete warp dataset.
- Existing homes-only import fingerprints are checked before the expanded pass. If the legacy source changed since that prior import, startup fails with a reconciliation message rather than re-importing and potentially restoring records intentionally removed from SourceCore.
- SourceWarp itself remains opened read-only; all normalized imports are transactionally committed with the versioned import marker.
- No builds/tests/simulations run.

## 2026-12-18 — Server warp access enforcement

- Server warp use now respects imported visibility modes (PUBLIC/RESTRICTED/PRIVATE), custom permissions, per-player cooldowns and per-player maximum-use counters.
- Usage reservations are transactional and rolled back when the safe teleport cannot complete. HomeService.teleportLocationAsync now reports the actual landing/teleport result rather than only whether a task was queued.
- Paid legacy warps fail closed instead of becoming free while the escrow-backed warp-payment workflow is unfinished. The player is told that no free access will be granted.
- Added the explicit sourcecore.warp.bypass.limit permission for staff bypass of per-player usage caps.
- No builds/tests/simulations run.

## 2026-12-18 — Escrow-backed paid server warps

- Implemented a durable paid-warp coordinator: PREPARED → RESERVED → TELEPORTING → TELEPORTED → SETTLED, with refund transitions for failed pre-arrival teleports.
- Payments reserve funds before teleport, settle to the shared treasury only after the completion-aware safe teleport confirms success, and refund when landing fails. Currency and precision are validated against the shared economy registry.
- Recovery refunds PREPARED/RESERVED operations, settles TELEPORTED operations, and moves ambiguous TELEPORTING crash windows to MANUAL_REVIEW rather than guessing whether the player arrived.
- Added /warppayments review, /warppayments settle <operation-id>, and /warppayments refund <operation-id> behind sourcecore.warp.payment.admin. Manual decisions are audited and require staff to verify the player's actual destination.
- Added migration 48 for the durable payment journal and warps.yml economy.currency (default coins).
- No builds/tests/simulations run.

## 2026-12-18 — Paid player-warps and owner earnings

- Generalized the paid-warp journal to persist an explicit beneficiary account. Server warps settle to treasury; player warps settle to the owning player's canonical economy account.
- Player-warps now validate active/suspended/public/owner state, charge the configured warp currency through escrow, and refund failed safe teleports. Owners can visit their own warp without paying.
- Successful paid player-warp settlement credits the owner and applies earnings/visit statistics exactly once in the same SQLite transaction using migration 50's stats_applied marker. Free visits increment visits only after successful teleport.
- Payment preparation rechecks the target warp and beneficiary ownership inside the same SQLite transaction. Warp deletion is blocked while unresolved payments or unapplied earnings remain, preventing races that could orphan a payment.
- Manual recovery now settles to the journaled beneficiary, not always the server treasury.
- No builds/tests/simulations run.

## 2026-12-18 — Player-warp price administration and deletion safety

- Added owner command /pwarp price <nombre> <cantidad>, with currency existence/precision validation, zero-price support and audit records.
- Public player-warp listings now exclude inactive or suspended entries.
- Player-warp deletion checks the durable payment journal and is blocked while any payment is unresolved or earnings accounting remains unapplied.
- Payment preparation rechecks warp existence, active/suspended state and owner identity inside its own transaction, closing the race between lookup and deletion.
- No builds/tests/simulations run.

## 2026-12-18 — Shared warp-payment service lifecycle

- Moved WarpPaymentCoordinator ownership to SourceCore's core ServiceRegistry so server and player warp modules share one journal/recovery implementation without depending on each other.
- ModuleManager now triggers bounded payment recovery after reconciliation/reload and whenever Economy is enabled directly. The coordinator prevents overlapping recovery scans.
- This also permits PlayerWarps to remain independently enabled while using the same escrow service when Economy is active.
- No builds/tests/simulations run.

## 2026-12-18 — Independent paid-warp recovery module

- Moved /warppayments into a dedicated WarpPaymentsModule that depends on Economy, not on the server-warps module. Player-warp escrow recovery and manual review remain available even if server warps are disabled.
- Registered warp-payments in modules.yml and SourceCorePlugin; command ownership now has a single module lifecycle and cannot collide with server-warps.
- ModuleManager recovers the shared journal whenever Economy becomes active.
- No builds/tests/simulations run.

## 2026-12-18 — Paid-warp recovery concurrency hardening

- Payment recovery now processes only journal rows whose last state transition is at least five minutes old, avoiding races with active reserve/teleport/settle work.
- If a reserve call returns after its PREPARED operation was already recovered, the late reservation is immediately refunded instead of being orphaned.
- Recovery scans are serialized with an AtomicBoolean. WarpPaymentsModule retries stale operations on a bounded one-minute schedule; the five-minute age gate prevents touching current requests.
- Enabling Economy now reconciles dependent modules so WarpPaymentsModule and its recovery task become active.
- No builds/tests/simulations run.

## 2026-12-18 — Warp privacy and payment quote race protection

- Server-warp listings and tab completion now filter PUBLIC/RESTRICTED/PRIVATE visibility and custom permissions, preventing private names from leaking.
- Server-warp use reservation rechecks the stored price inside its transaction, so a stale zero-price quote cannot bypass a newly configured charge.
- Player-warp paid preparation rechecks that the warp is still public, active, unsuspended and owned by the beneficiary. Owner price/visibility edits and deletion are blocked while a visit is in progress.
- Unresolved payment journals block a second charge for the same payer, warp and beneficiary.
- No builds/tests/simulations run.

## 2026-12-18 — Player-warp settlement accounting quarantine

- If a player-warp payment reaches the ledger but its owner earnings/visit update cannot be applied, the journal transitions to MANUAL_REVIEW rather than retrying invisibly forever.
- Staff can inspect the journal and retry the explicit settle/refund decision after correcting the underlying player-warp record. The exactly-once stats marker prevents duplicate earnings if the accounting transaction committed before an interrupted response.
- No builds/tests/simulations run.

## 2026-12-18 — Currency-safe warp pricing and earnings

- Added migration 51: server warp cost_currency, player warp price_currency/earnings_currency, and a normalized per-warp/per-currency owner earnings table.
- Legacy warp prices and earnings are imported with the configured warps.yml currency identity. Changing the configured currency no longer silently reinterprets old prices or mixes different currencies in owner earnings.
- /setwarp price and /pwarp price set both amount and currency after validating the economy registry's supported precision.
- Paid server/player warp preparation revalidates both price and currency in the transaction before reserving funds.
- Player-warp owner earnings are accumulated in sourcecore_warp_player_earnings by canonical warp ID and currency; the legacy aggregate is updated only when its recorded currency matches.
- No builds/tests/simulations run.

## 2026-12-18 — Existing player-warp earnings backfill

- Migration 51 now seeds the normalized per-currency earnings table from all existing player-warp rows before new payments are applied. Existing historical totals are not lost when upgrading.
- Imported legacy records receive the configured warp currency identity; existing Core records without explicit currency metadata receive the safe default and remain blocked from paid use if the active configured currency differs.
- No builds/tests/simulations run.

## 2026-12-18 — Warp currency identity and usage counter corrections

- Added currency identity to server warp costs and player warp prices; paid use is denied if the configured currency differs from the stored price currency until an administrator/owner explicitly reprices it.
- Added /setwarp price and /pwarp price to set amount and currency atomically.
- Existing player-warp earnings are backfilled into the normalized per-currency ledger by migration 51; new paid earnings are credited by canonical warp ID.
- Server warp lifetime usage counters now continue accumulating even when max_uses=0 or the user has bypass permission. The limit check is bypassed, but usage history is retained and failed teleports roll back the reservation.
- No builds/tests/simulations run.

## 2026-12-18 — Regional portals runtime

- Added PortalsModule with world-indexed region lookup, block-entry detection, per-player/per-portal cooldowns, duplicate-trigger suppression, bounded portal count and overlap rejection.
- Supports world spawn, imported custom spawn keys, explicit locations, public free server-warps and public active/unsuspended free player-warps as destinations. Destination custom permissions are enforced.
- Paid portals use the shared durable escrow journal with target_type=PORTAL and settle to treasury; failed safe teleports refund. Portal deletion/edits are blocked while payments or teleports are unresolved.
- Added /portal create/list/delete/enable/disable/destination/permission/cooldown/price administration.
- Imported command, fill, particle, sound and insecure metadata remains preserved but is not executed/applied. Arbitrary portal commands are deliberately disabled until a separate allowlisted executor and effect budget exist. Paid destinations are rejected to prevent bypassing destination warp prices.
- Added migration 52 for portal currency and payment target type.
- No builds/tests/simulations run.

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

## 2026-12-19 — Auction bid concurrency guard

- Bid reservation now accepts only explicit APPLIED/ALREADY_APPLIED escrow results; unknown outcomes stay recoverable rather than applying an unfunded bid.
- Auction-row compare-and-set now revalidates listing type, current bid, start price, buy-now price, currency, bid count, end time and current escrow in the same transaction that inserts the bid and advances the journal.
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

## 2026-12-19 — Server-warp deletion cleanup

- Deleting a server warp now removes its per-player usage counters alongside favorites in the same SQLite transaction. Payment journal history is retained for audit/reconciliation.
- No builds/tests/simulations run.

## 2026-12-19 — Auction price bounds

- Auction bid validation now rejects corrupt start/current/buy-now prices and submitted bids above the bounded monetary ceiling before any escrow is reserved.
- No builds/tests/simulations run.

## 2026-12-19 — Auction manual-review visibility

- Added /ah review, gated by sourcecore.economy.auction.admin, to inspect quarantined bid operations and their durable error/state metadata. It is read-only; it does not guess whether funds should be settled or refunded.
- Added an operator-only permission and localized command help in Spanish and English.
- No builds/tests/simulations run.

## 2026-12-19 — Auction recovery indexes

- Migration 55 adds dedicated indexes for auction manual-review ordering and keyset recovery scans, avoiding full journal-table scans as operation history grows.
- No builds/tests/simulations run.

## 2026-12-19 — Portal runtime cache bounds

- Portal per-player throttle, per-player/per-portal cooldown and in-flight trigger maps now have hard entry ceilings in addition to expiry cleanup. At capacity, new keys fail closed rather than allowing unbounded memory growth.
- No builds/tests/simulations run.

## 2026-12-19 — Portal-routed warp accounting

- Portal destinations that route through server/player warps now reject paid destinations and any destination with its own cooldown or max-use restriction; those policies cannot be bypassed by entering a portal.
- Successful routes increment the destination warp's visit statistics; server-warp per-player usage is recorded as well. Player-warp cooldown/max-use columns are checked before allowing the route.
- No builds/tests/simulations run.

## 2026-12-19 — Warp payment recovery index

- Migration 56 adds a composite index matching the stale warp-payment keyset recovery predicate and ordering, complementing the existing state/updated_at index.
- No builds/tests/simulations run.

## 2026-12-19 — Player-warp favorites GUI

- Added /pwarps favorites to open a searchable, paginated catalog limited to the player's public, active and unsuspended favorites. Existing text favorite listing remains available through /pwarp favorites.
- No builds/tests/simulations run.

## 2026-12-19 — Server-warp favorites GUI

- Added /warps favorites gui as a searchable paginated catalog of the player's currently visible favorites; /warps favorites remains available as a text listing.
- No builds/tests/simulations run.

## 2026-12-19 — Auction favorites GUI

- Added /ah favorites gui to open the searchable paginated auction menu filtered to the player's saved favorites; the text listing remains available.
- No builds/tests/simulations run.

## 2026-12-19 — Permission GUI group membership

- Group detail GUI now supports assigning/removing the selected LuckPerms group from an online player. Player names are resolved locally and provider calls remain asynchronous; the GUI does not perform network profile lookups.
- No builds/tests/simulations run.

## 2026-12-19 — Minion recovery backoff

- Minion purchase, upgrade, fuel, production-delivery and collection recovery now scans only stale journal rows. Failed operations update their retry timestamp/error and are deferred for a bounded backoff window, preventing one broken row from starving later recovery work.
- Journal rows remain durable; repeated failures are not silently deleted or marked complete.
- No builds/tests/simulations run.

## 2026-12-19 — Native moderation and persistent punishments

- Added migration 57 for UUID-based punishment records, revocation metadata and indexed active/expiry/history lookups.
- Added PunishmentModule with /punish ban, tempban, mute, tempmute, warn, kick, history, pardon, unban and unmute.
- Ban and mute enforcement is persisted by UUID and restored on join; temporary sanctions use absolute expiry timestamps and a bounded asynchronous expiry sweep.
- Chat is held while a player's punishment state is being loaded, avoiding a reconnect window where an active mute could be bypassed. Mutes are enforced through Spigot-compatible AsyncPlayerChatEvent; kicks use the Bukkit/Spigot kickPlayer API.
- All staff actions are audited. Warn/kick entries remain in history but are not active enforcement records. Provider-specific LiteBans/AdvancedBan/LibertyBans adapters remain a separate integration task; this module is the native fallback.
- No build/tests/simulations run.

## 2026-12-19 — Public moderation API and lifecycle hardening

- Added SourceCoreApi.moderation() with UUID-based isMuted and asynchronous bounded punishment history. API calls return neutral results while the module is disabled.
- Hardened module shutdown so asynchronous join checks cannot enforce sanctions after the module is disabled.
- Join/chat checks fail closed while the punishment state is loading; failed loads remain blocked and are retried on the bounded minute sweep. Expired overlapping mutes trigger a reload before chat resumes.
- Switched kick enforcement to the Bukkit/Spigot-compatible kickPlayer API and strips all control characters from stored reasons.
- LiteBans/AdvancedBan/LibertyBans are explicitly documented as not yet connected to SourceCore's native fallback.
- No builds/tests/simulations run.

## 2026-12-19 — Native moderation recovery hardening

- Existing native punishment module now retries failed persisted punishment loads while keeping chat fail-closed until the player's active moderation state can be verified.
- The root admin permission now includes sourcecore.admin.punishments. Native ban/tempban, mute/tempmute, warn, kick, history, pardon, unban and unmute remain independent of third-party punishment providers.
- No builds/tests/simulations run.

## 2026-12-19 — Moderation history and duplicate-sanction safety

- Punishment history now includes the issuing staff member and revocation actor/reason/timestamp, preserving an auditable chain for each sanction.
- Pardon uses a compare-and-set update and reports concurrent revocation instead of claiming success when another action already changed the row.
- Creating a new BAN/TEMPBAN or MUTE/TEMPMUTE expires stale records inside the same transaction and rejects a second effective sanction of that family. Repeated staff clicks cannot create duplicate active punishments.
- No builds/tests/simulations run.

## 2026-12-19 — Punishment history GUI

- Added /punish gui <player>, a searchable paginated read-only view of persistent moderation cases, with case IDs and revoke command guidance for active records. Existing command history remains available.
- Added Spanish/English command help and localized GUI title.
- No builds/tests/simulations run.

## 2026-12-19 — Treasury service and budget-backed payouts

- Added TreasuryService over the existing namespaced treasury budget schema and shared economy ledger.
- Added a package-scoped atomic EconomyLedger transfer hook so budget spending and the corresponding treasury payout commit or roll back in the same SQLite transaction.
- Treasury supports multi-currency balance overview, player deposits, admin payouts, budgets, and 24-hour direct collection totals. Budget payouts enforce currency identity and remaining allocation; treasury balance remains the final funds constraint.
- Added GUI currency overview/deposit flow and budget listing/creation, plus /treasury payout, /treasury budget create, /treasury budgets and /treasury collected.
- Deposit/payout commands accept operation IDs for safe retry; payout responses show the ledger operation ID. Staff operations are audited.
- Treasury module is registered, depends on Economy, enabled by default, and has separate player/admin permissions.
- Legacy subsidies, automated rewards, tax policy, and voting projects are still pending; this is not full Treasury parity yet.
- No build/tests/simulations run.

## 2026-12-19 — Recurring treasury subsidies

- Added migration 59 with retry scheduling and last-error fields for legacy treasury subsidies.
- TreasuryService now creates, lists, pauses/resumes and processes recurring PLAYER/COMPANY subsidies with validated UUID/company account IDs, currency precision, 60-minute to 30-day intervals and optional budget caps.
- Scheduled execution processes a bounded batch of 20 due subsidies sequentially. Each payment, budget spend and last-paid update share one SQLite transaction and a deterministic per-period ledger operation ID.
- Insufficient treasury funds or budget allocation defers the next attempt for one hour with a stored error; corrupt subsidy rows are disabled and preserved for manual repair. Per-row failures do not stop the rest of the batch.
- TreasuryModule runs the scheduler asynchronously once per minute with overlap protection and provides GUI/commands to create, list, pause and resume subsidies.
- No builds/tests/simulations run.

## 2026-12-19 — Event-driven Treasury rewards

- Added migration 61 indexes for reward trigger and per-player cooldown lookups.
- TreasuryService now supports reward definitions for JOIN, BLOCK_BREAK and MOB_KILL with wildcard or exact trigger keys, currency precision validation, amount bounds, cooldowns and enable/disable controls.
- Player join, block break and mob kill events feed the reward engine. Each payout is a treasury-to-player ledger transfer and the cooldown update commits in the same SQLite transaction.
- Trigger definitions are loaded into an immutable cache; gameplay events do not scan reward tables. The cache refreshes asynchronously and is awaited when stale. Concurrent duplicate events for the same reward/player are suppressed.
- Rewards with insufficient treasury funds do not consume cooldown. Unknown-currency and corrupt rows are excluded from the cache; successful payouts are audited.
- Added reward listing/toggle GUI and staff commands to create, list, enable and disable reward definitions.
- No builds/tests/simulations run.

## 2026-12-19 — Community Treasury projects and voting

- Added migration 62 indexes for project resolution and vote tallies.
- TreasuryService supports player proposals, one mutable vote per UUID, vote tally reconciliation, expiry resolution, staff approve/reject and automatic funding.
- A passed proposal moves to APPROVED and remains recoverable if treasury funds are temporarily insufficient. Funding uses stable operation ID treasury-project:<id>; ledger transfer and FUNDED state commit atomically.
- Failed vote thresholds become REJECTED. Invalid payee/currency/cost data moves the project to MANUAL_REVIEW without deleting its record or retrying indefinitely.
- TreasuryModule adds proposal creation, project listing, yes/no voting and staff decisions, plus a GUI to review and vote. Project access is visible to all players.
- Automatic resolution is included in the bounded once-per-minute Treasury scheduler.
- No builds/tests/simulations run.

## 2026-12-19 — Progressive tax engine and optional wealth tax

- Added migration 63 for durable per-player/currency wealth-tax assessment timestamps and an indexed due-work cursor.
- TreasuryService now manages marginal progressive tax brackets for SALES, INCOME, TRANSFER and WEALTH, exact-currency overrides with wildcard fallback, UUID/global exemptions, tax previews and staff CRUD.
- Added optional wealth tax processing against player account balances. Each assessment calculates progressive tax on the configured currency, then commits the ledger transfer and last-assessed record in one SQLite transaction.
- Wealth-tax work is UUID-based, bounded to a configurable batch per minute, interval-gated per player/currency and audited. The scheduler can resume after restart without charging the same interval twice.
- Added disabled-by-default economy.yml settings: currency, interval-hours, minimum-balance and batch-size. Added /treasury tax commands for brackets, exemptions and preview.
- WEALTH is assessed by the scheduled job; TRANSFER applies to direct player-to-player ledger transfers, INCOME applies to direct deposits into player accounts (net credited after tax), and SALES applies to server-market purchases. Other domain-specific transaction paths are not implicitly taxed.
- No builds/tests/simulations run.

## 2026-12-19 — Automatic progressive tax on player transfers

- EconomyLedger now computes TRANSFER tax inside the same SQLite transaction for direct player-to-player transfers.
- Sender is charged transfer amount plus tax; recipient receives the full requested amount; Treasury receives the tax. UUID and global exemptions are honored.
- Transfer idempotency checks the original transaction before recomputing tax, so a retry after bracket/exemption changes replays the committed result instead of recalculating a different tax.
- Bank, market, shop and other domain-specific flows are not implicitly taxed by this rule; SALES/INCOME application points remain pending.
- No builds/tests/simulations run.

## 2026-12-19 — Server market purchasing

- Added migration 64 for durable market purchase receipts, including player/product/quantity/subtotal/tax/total/currency and operation ID.
- Added MarketService and GUI-first MarketModule. Admins can create markets and material-based products; players can browse markets and buy products.
- Purchase flow validates enabled market, open hours/days, market/product permissions, product snapshot, stock/restock, per-player limits, discounts and price precision.
- Sales tax combines market tax_pct and progressive SALES brackets/exemptions. The sender's ledger debit, tax credit, stock decrement, purchase receipt and mailbox delivery all commit in one SQLite transaction.
- Purchases use idempotency operation IDs; retrying the same operation returns the prior receipt without a second charge or delivery. Items are serialized with version-aware ItemStack bytes and delivered through the shared mailbox.
- Unsupported legacy Java-serialized custom item payloads fail closed without charging; material-based products are supported.
- Remaining market parity: selling items to market, player-owned shop payouts/commission, rotations/categories and safe migration of custom legacy item data.
- No builds/tests/simulations run.

## 2026-12-19 — Automatic progressive INCOME tax

- EconomyLedger deposits into player accounts now calculate INCOME tax inside the same SQLite transaction. The requested deposit is gross; the player receives gross minus tax and Treasury receives the tax.
- Non-player deposits remain untaxed by this path. UUID/global exemptions apply.
- Deposit idempotency validates the original gross amount as net+tax before returning ALREADY_APPLIED, so changing brackets after the first commit cannot alter a retry.
- SALES is applied by Market purchases, TRANSFER by direct player-to-player transfers, and WEALTH by the optional scheduled assessment.
- No builds/tests/simulations run.

## 2026-12-19 — Income withholding on treasury and escrow payouts

- Extended the shared transaction transfer hook so non-player-to-player payouts into player accounts apply INCOME withholding. Treasury payouts, recurring subsidies, community project funding and other non-player transfers now credit net to the player and retain tax in Treasury.
- Escrow settlement to a player now applies INCOME tax in the same transaction; escrow refunds remain untaxed.
- Idempotent transfer replay compares the original gross amount (recorded net plus tax) for income-withheld transfers, preserving committed outcomes across bracket changes.
- Direct player-to-player transfers continue to use TRANSFER tax; market purchases use SALES tax; wealth tax remains periodic and configurable.
- No builds/tests/simulations run.

## 2026-12-19 — Player-owned shop purchases

- Added migration 65 for durable player-shop purchase receipts, including buyer tax and seller income-tax withholding.
- Added PShopService/PShopModule to browse open imported shops and purchase existing stocked listings.
- Purchases atomically debit the buyer, credit the seller net of INCOME tax, credit Treasury with SALES plus seller INCOME tax, decrement stock/increment sold, create the purchase receipt and enqueue version-aware items in the shared mailbox.
- Player-shop purchase uses a single direct buyer-to-seller ledger transfer with combined tax, avoiding a Treasury liquidity dependency. Buyer and seller taxes are stored separately.
- Legacy Java-serialized custom item payloads are not deserialized; unsupported rows fail closed without charge. Material-based and version-aware byte payloads are supported.
- Shop/listing creation, inventory-backed listing management, manager controls and player-shop editing GUI remain pending.
- No builds/tests/simulations run.

## 2026-12-19 — Money-only trader offers

- Added migration 66 for durable trader operation receipts.
- Added TraderService/TraderModule with trader browsing, GUI offer confirmation, admin trader creation, money-only offer creation and enable/disable controls.
- Money trades validate currency, amount, per-player max uses, cooldown and global stock. Cost debit, reward payout (with INCOME withholding), stock decrement, usage counters and operation receipt commit atomically.
- Idempotency receipts prevent repeated cost/reward settlement after reconnect or lost responses.
- Offers containing item costs/results or console commands are explicitly blocked; no item inventory or arbitrary command execution is attempted without a durable inventory journal/allowlist.
- No builds/tests/simulations run.

## 2026-12-19 — External NPC trader bindings

- Added TraderService bind/unbind/lookup methods over the existing trader_bindings table.
- Added staff commands `/trader bind <npcKey> <traderId>` and `/trader unbind <npcKey>`.
- External NPC plugins can resolve a stable NPC key to a trader ID and invoke the trader command/service without a hard dependency on a specific NPC plugin.
- No NPC provider adapter or live NPC interaction was added.

## 2026-12-19 — Expanded virtual minion roles

- Added LUMBERJACK (OAK_LOG) and FISHER (COD) virtual production types alongside MINER and FARMER.
- Added independent purchase prices in minions.yml, GUI creation entries and English/Spanish localization.
- Updated /minion place completion/help and invalid-type messages.
- Production continues through the same bounded offline-cycle/storage/mailbox pipeline; no entities or chunk tickets are introduced.
- No builds/tests/simulations run.

## 2026-12-19 — Public progressive tax API

- Added `SourceCoreApi.TaxService` with asynchronous `calculate(kind,currency,grossAmount,subjectUuid)`.
- SourceCoreApiImpl resolves Treasury dynamically through ServiceRegistry; calls fail with a clear failed future while Treasury is disabled.
- Registered the facade as a core-owned service and documented that calculation previews do not replace tax-aware transactional ledger operations.
- No builds/tests/simulations run.

## 2026-12-19 — Public NPC trader resolver API

- Added `SourceCoreApi.TraderIntegrationService` with asynchronous `resolveNpc(npcKey)`.
- SourceCoreApiImpl dynamically resolves TraderService through the core service registry; unavailable Traders module returns an empty Optional.
- Registered the facade as a core-owned service and documented provider-neutral integration without Citizens coupling.

## 2026-12-19 — Minion storage conservation

- Fixed virtual production at full storage. Previously the cycle journal advanced while SQL clamped stored output to capacity, silently discarding resources.
- Production now verifies available capacity before consuming a cycle. If the complete output cannot fit, that cycle remains due and is retried after collection; it is not marked STORED or skipped.
- No build/tests/simulations run.

## 2026-12-19 — Player-shop owner management

- Exposed owner listing creation already backed by a persistent inventory-token journal through /pshop list <price> [currency].
- Added /pshop edit <name> <description...> and /pshop open. Visibility-only updates preserve existing custom name/description; closing remains available through /pshop close.
- Shop metadata writes target only the owner's most recent shop and validate bounded text. Open/close/edit/listing creation are audited.
- No builds/tests/simulations run.

## 2026-12-19 — Audit coverage for permission administration

- Added shared audit entries for LuckPerms group create/delete, user-group add/remove, and group permission grant/deny/remove operations.
- Instrumented both GUI callbacks and command paths, recording actor UUID/name, target group or player, operation, success/failure and bounded details.
- No build/tests/simulations run.

## 2026-12-19 — SourceChat ignore-list migration

- Added migration 68 for a fingerprinted one-time chat import marker.
- Added a read-only importer for SourceChat/data.yml that migrates UUID-keyed ignored-player relationships into sourcecore_chat_ignores.
- Import rejects symlinks, oversized/invalid YAML, oversized collections and ambiguous/name-derived identity modes. The original data.yml is never changed.
- The importer is queued before SocialChat commands register, so subsequent ignore-list database operations follow it on the serialized SQLite executor. Re-import is idempotent; source changes after import require manual reconciliation rather than restoring stale state.
- No builds/tests/simulations run.

## 2026-12-19 — SourceChat text-mail migration

- Extended the UUID-only legacy chat importer to migrate text-only messages from SourceChat/mail.yml into sourcecore_chat_mail, preserving sender/recipient identity, message timestamps, read state and sender-deleted state.
- Messages with item attachments or incomplete attachment transactions are deliberately skipped and reported; the original mail.yml is never changed, so attachments remain recoverable from the legacy plugin.
- Import uses a separate SHA-256 marker in sourcecore_chat_imports, strict file/row bounds and the same name-identity refusal as profile ignore migration.
- No builds/tests/simulations run.

## 2026-12-19 — SourceAdmin moderation history migration

- Migration 69 adds the SourceAdmin import marker and preserves legacy note edit metadata.
- Added a read-only importer for SourceAdmin/sourceadmin.db. It imports native punishments, player notes and audit history into SourceCore's namespaced tables.
- Source SQLite is opened read-only with query_only enabled; the importer uses one consistent read snapshot, bounded row counts, UUID validation, stable prefixed IDs and a logical SHA-256 fingerprint.
- All imported rows and the marker commit in one SourceCore transaction. If the source changes after import, automatic replay is refused for manual reconciliation. The legacy database and its WAL are never modified.
- Reports, HelpOP tickets/comments and suggestions/votes remain to be migrated in a later pass.
- No builds/tests/simulations run.

## 2026-12-19 — SourceAdmin community history migration

- Extended migration 70 with report notification state, HelpOP category/message notification state, suggestion notification state, and namespaced report/suggestion comment tables. Migration 71 expands the SourceAdmin import marker with per-domain counts.
- AdminLegacyImporter now imports reports and comments, HelpOP tickets and messages, suggestions, votes and comments in addition to punishments, player notes and audit history.
- Legacy parent IDs are mapped to new SourceCore-generated IDs inside the same transaction; child records are attached through those mappings. Statuses are normalized to the SourceCore lifecycle while preserving legacy rejected/duplicate outcomes in resolution text.
- All imported records and the logical source fingerprint marker commit atomically. Unsupported/malformed rows are skipped and remain untouched in the source database.
- Still pending from SourceAdmin: staff-mode recovery state and external-provider punishment history.
- No builds/tests/simulations run.

## 2026-12-19 — SourceAdmin importer completeness and text preservation

- Completed the read-side mappings for reports/comments, HelpOP tickets/messages and suggestions/votes/comments. Source IDs are mapped to generated SourceCore IDs before importing child rows, preserving all relationships.
- Added schema fields for legacy notification flags, HelpOP categories and report/suggestion discussion history.
- The importer reads the configured SourceAdmin SQLite filename from database.yml, but accepts only a safe basename inside the SourceAdmin data folder.
- Multiline notes, report descriptions/resolutions, comments and HelpOP messages are preserved within bounded text limits; malformed rows remain in the legacy DB.
- No build/tests/simulations run.

## 2026-12-19 — SourceAdmin player preference migration

- Migration 73 adds a preference count to the SourceAdmin import journal.
- AdminLegacyImporter now imports UUID-keyed player language and sound preferences into SourceCore player_data, retaining first/last-seen timestamps and names where available.
- Existing SourceCore player_data rows win via INSERT OR IGNORE; import never overwrites newer local preferences.
- Language codes are bounded and validated; malformed preference rows are skipped and remain in the legacy database. Preferences are included in the stable source fingerprint and one-time import marker.
- No build/tests/simulations run.

## 2026-12-19 — SourceAdmin player preference import

- Added SourceAdmin player_preferences migration into SourceCore player_data for UUID-matched players, including language, sounds preference, first-join and last-seen timestamps.
- Uses INSERT OR IGNORE so existing SourceCore player profiles and preferences are never overwritten.
- Migration 73 records the imported preference count in the same atomic SourceAdmin import marker.
- No build/tests/simulations run.

## 2026-12-19 — SourceAdmin inventory snapshot migration

- Migration 74 adds inventory snapshot/item counts to the SourceAdmin import journal.
- AdminLegacyImporter migrates only un-restored inventory snapshots into SourceCore's normalized snapshot/item tables. Already-restored legacy snapshots remain consumed and are not re-exposed as restorable.
- Portable SourceAdmin YAML inventory payloads are converted to version-aware Bukkit item bytes; legacy Paper NBT is converted through Paper's decoder when available. On Spigot, unsupported legacy NBT aborts the import before any writes and instructs operators to convert once on Paper.
- Enforces row, blob, per-item and total-byte caps; hashes raw payloads into the source fingerprint; writes parent/items/import marker in one SourceCore transaction. Original SourceAdmin DB is read-only and untouched.
- No build/tests/simulations run.

## 2026-12-19 — SourceAdmin inventory snapshot migration

- The SourceAdmin importer also migrates unrestored inventory snapshots from the portable SOURCEADMIN-ITEMS-V1 YAML codec into SourceCore's version-aware per-slot byte format.
- Storage, armor and offhand slots are mapped explicitly; restored legacy snapshots remain consumed and are not imported as empty snapshots.
- Legacy Paper NBT blobs are decoded only where the running server API supports the legacy decoder. The source database remains read-only and unchanged.
- No build/tests/simulations run.


## 2026-12-19 — SourceWarp spawn/back/top feature slice

- Added the existing `spawn-back` module to SourceCore for per-world `/spawn`, `/setspawn`, persistent `/back`, and `/top` to a safe surface.
- Reused the established `sourcecore_warp_spawns` and `sourcecore_warp_back` tables from migrations 30 and 29 respectively; no duplicate schema or new migration was retained. This preserves compatibility with the existing SourceWarp importer and database contract.
- Back locations are recorded on successful teleport and death, persisted asynchronously, and Bukkit world/player access is resolved on the server thread. Top checks the current chunk only and does not force-load terrain.
- No tests, builds, simulations or runtime checks were run, per instruction.


## 2026-12-19 — SourceCosmetics animated particle patterns

- Restored the twelve deterministic legacy animation patterns (aurora, orbit, spiral, halo, wings, runes, inferno, frost, galaxy, hearts, volt, totem) in the unified cosmetics effect loop.
- Particle and arrow-trail catalog validation now accepts only known anim: patterns or Bukkit Particle enum values. Unknown values remain disabled without deleting ownership.
- Arrow trails retain the selected effect string so animated trails can be rendered in-flight and on impact. Animation work is capped per player/projectile and skips unloaded chunks; it never force-loads terrain.
- Added default catalog examples and explicit animation enable/budget settings in cosmetics.yml.
- No tests, builds, simulations or runtime checks were run.

## 2026-12-19 — SourceEconomy circulation analytics

- Added the modular economy-analytics domain and /ecostats [currency] read command, dependent on the shared economy module.
- Reuses the existing sourcecore_economy_analytics and sourcecore_economy_alerts tables; no duplicate migration or legacy database was introduced.
- Periodic snapshots aggregate exact-decimal account balances by canonical account namespace, transaction count/volume, monetary supply, player concentration and treasury balance. Retention is bounded to 90 days.
- Added configurable supply-growth, low-treasury and concentration alerts with a six-hour deduplication window. Analytics reads use the shared database executor and do not run SQL in command/event callbacks.
- No tests, builds, simulations or runtime checks were run.


## 2026-12-19 — SourceAdmin CoreProtect history integration

- Added an optional CoreProtect v13+ public API adapter using reflection and the installed provider classloader; SourceCore does not bundle or link CoreProtect classes.
- Added a module and /corehistory <player> command that resolve known player identities through the shared economy player directory and display read-only activity in a paginated GUI.
- Queries cover block, entity, container and item history for a bounded 30-day window, cap per-category results and total menu rows, and run asynchronously.
- Shift-click navigation refuses to force-load unloaded chunks. No rollback, purge, or other destructive CoreProtect API is exposed.
- Registered CoreProtect as an optional soft dependency and added an independently configurable module and op-only permission.
- No tests, builds, simulations or runtime checks were run.


## 2026-12-19 — SourceChat announcement groups

- Added the announcements module with independently scheduled YAML groups, sequential/weighted-random selection, player-count/world/permission/exclusion filters, chat/title/actionbar/sound/bossbar delivery and a reload command.
- Migrates legacy SourceChat announcements/*.yml files once into SourceCore without modifying the originals or overwriting existing SourceCore configuration. Import is bounded by file count/size and retries after partial copy failures.
- Configured legacy console commands are retained as metadata but never executed. Invalid permission expressions disable the affected group/message; invalid sounds are discarded at load time. Player notification preferences are respected.
- Bossbars and scheduled tasks are removed on reload/disable. No tests, builds, simulations or runtime checks were run.


## 2026-12-19 — SourceEconomy optional money sinks

- Added the economy-sinks module and EconomySinksService for prorated player-shop upkeep, player-company upkeep and optional inactivity decay.
- All sinks are disabled by default; each configured amount defaults to zero. Destination is explicitly Treasury or system burn. The admin command only reloads settings; it never triggers a manual charge.
- Charges use the shared economy ledger and stable idempotency operation IDs per interval bucket. Shop upkeep failure closes the affected shop; company and inactivity operations fail without direct balance edits.
- Online players are excluded from inactivity decay. Inactivity processing is bounded per pass, and all configured percentages/amounts/intervals are clamped. No separate sink ledger or migration was added.
- No tests, builds, simulations or runtime checks were run.


## 2026-12-19 — SourceChat literal FAQ chatbots

- Added the chatbots module with exact, starts-with and contains literal matching; bounded triggers, matches, responses, text sizes and per-player cooldowns.
- Responses are private to the matching player and use the SourceCore localization/MiniMessage pipeline. Cooldown state is concurrency-safe and cleared on quit/disable.
- Legacy SourceChat chat-bots.yml is copied once without changing the source file or overwriting SourceCore configuration. No regular expressions, console commands, public bot speech or external AI calls are used.
- Invalid permissions/triggers are ignored; malformed response formatting falls back to literal text. The module depends on chat-filters and is independently configurable.
- No tests, builds, simulations or runtime checks were run.

## 2026-12-19 — Company product management GUI

- Extended the company product menu with a dedicated product detail screen.
- Added GUI workflows to update a product's price and stock, alongside the existing purchase and product-creation flows.
- Both changes use the transactional CompanyService methods, which re-check company membership and the PRODUCTS permission inside the database transaction; the GUI does not grant authority by itself.
- No builds, tests, simulations, or runtime checks were run.

## 2026-12-19 — Company catalogue safety and management

- Added a product detail GUI with a permission-checked price-edit workflow and paginated catalogue navigation.
- Static review found that the prior stock setter changed database quantities without proving inventory custody. Removed that setter and its GUI action rather than allowing stock to be created without corresponding items. Stock replenishment remains pending until it uses a durable inventory-removal journal.
- No builds, tests, simulations, or runtime checks were run.


## 2026-12-19 — Bazaar liquidity calculation correction

- Corrected market-order liquidity discovery to sum each resting order's unfilled quantity (`amount - filled`) rather than its already-filled quantity.
- This prevents market orders from calculating a false executable limit price and incorrectly reporting available liquidity when orders are partially filled.
- No builds, tests, simulations or runtime checks were run.


## 2026-12-19 — SourceEconomy Bazaar and stock-market parity

- Corrected Bazaar market-order liquidity discovery to sum remaining order quantity (`amount - filled`) rather than filled quantity, preventing incorrect executable-limit estimates for partially filled orders.
- Restored periodic stock price discovery from open buy/sell interest using bounded configuration values, decimal arithmetic, listed-company scope, price floors/ceilings and best bid/ask guards.
- Scheduled stock price discovery independently from the history/index snapshot task and tied both tasks to the Stocks module lifecycle.
- No builds, tests, simulations or runtime checks were run.

- Follow-up static review aligned the stock price-order helper with both ascending ask and descending bid lookups; all existing cheapest-ask queries retain ascending order.

- Exposed bounded Bazaar commission/order limits, stock snapshot/price-discovery controls, and trade distance/expiry/confirmation settings in `economy.yml` with conservative defaults.



## 2026-12-19 — Player-selected SourceGames mode catalogue

- Selectively recovered the functional portion of closed-unmerged Source-Games PR #5 without importing its test additions or workflow changes.
- Added a public catalogue entry to the main Games menu, configurable per-mode icons, Spanish and English labels, `/games play <mode>`, and tab completion.
- EventManager only starts the selected mode when recovery is ready, no other event is active, the mode is enabled, and at least one arena is available and ready.
- No tests, builds, simulations, server runs or GitHub Actions were executed.

## 2026-12-19 — SQLite driver isolation

- Reviewed Source-Economy PR #33 and applied the relevant runtime fix to SourceCore: Shade relocates the bundled Xerial SQLite package into `dev.sourcecore.lib.sqlite`.
- Updated the shared database loader to load the relocated JDBC class explicitly. The Shade services transformer remains enabled so JDBC service metadata is preserved.
- Did not copy the PR's GUI audit bot, staging server scripts, test additions or workflow changes. No validation was run.

## 2026-12-19 — Company inventory custody guard

- New company products must start at zero stock. CompanyService now rejects nonzero initial stock and the GUI no longer permits typing arbitrary initial stock.
- This closes the stock-minting path while a durable inventory-removal journal is being implemented. It is a safety restriction, not completion of restocking parity.
- No tests, builds, simulations or runtime checks were run.


## 2026-12-19 — SQLite relocation completion for legacy imports

- Refreshed the existing SourceCore PR #21 and continued on `integration/unified-platform-foundation`; no branch or PR was created.
- Corrected the remaining legacy SQLite driver class references in SourceGames statistics import, SourceEconomy import, SourceAdmin import and SourceWarp import to use the shaded class `dev.sourcecore.lib.sqlite.JDBC`. The shared `Database` loader already uses that relocated class.
- This prevents legacy read-only imports from attempting to load the pre-shading `org.sqlite.JDBC` class from the SourceCore classloader after relocation.
- No build, compilation, tests, simulations, server runs or GitHub Actions were executed. This is a source-only correction and is not a certification claim.
- SourceCore migration remains in progress; continue feature parity work across Economy, Warp, Admin, Chat, Cosmetics and Games before requesting the final QA phase.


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


## 2026-12-20 — SourceAdmin optional punishment-provider routing hardening

- External punishment routing now requires the selected provider's expected public API classes to be present in that provider's classloader; an enabled plugin name alone is insufficient. AUTO selects only a provider whose API is available.
- Added optional load-order declarations for LiteBans, AdvancedBan and LibertyBans.
- Player-issued punishment commands are dispatched as the original player rather than as console, preserving provider permission checks. The router now checks the actual SourceCore moderation permission node.
- Corrected LibertyBans' nested root-command form while retaining namespaced LiteBans/AdvancedBan verbs. Routing remains opt-in; SOURCECORE remains the default.
- No builds, tests, simulations, server runs or GitHub Actions were executed. External-provider history remains a separate outstanding parity item.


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
