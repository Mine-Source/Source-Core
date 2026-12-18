# SourceCore economy and ledger contract

## Current implementation

SourceCore now has a shared exact-decimal account ledger and an initial internal Economy/Bank feature set. This is a functional foundation, not a claim that every Source-Economy feature has been migrated.

Implemented in this branch:
- Canonical currency registry with configured currency precision, symbols, names, default selection, transferability, start balances and display color.
- Asynchronous balance reads and exact `BigDecimal` writes.
- Atomic transfers, deposits and withdrawals with insufficient-funds handling and idempotency keys.
- Player account initialization on join, including one-time configured start balances.
- Player-to-player payments with configured transfer fees and progressive transfer-tax brackets, tax exemptions, treasury settlement and journaled fee/tax amounts.
- Administrative give/take/set operations with audit entries.
- Administrative `/eco history <player> [currency]` command backed by the shared transaction journal, with localized transaction type, amount, source, destination and reason.
- Exact-decimal `/baltop` ordering using fixed-width sort keys rather than floating-point sorting.
- Offline player lookup and multi-currency balance reads.
- Internal bank module: personal/shared accounts, member roles, deposits, withdrawals, bank/player transfers, statements, closure settlement and scheduled idempotent interest.
- GUI workflows and localized messages for the bank module.
- Durable mailbox delivery service for pending items, with idempotent receipts, per-player delivery claims, inventory PDC markers, playerdata saves, bounded batches, recovery reconciliation and quarantine on ambiguous claims. The service is lifecycle-registered for other internal modules.

## Account and currency identifiers

- Account IDs are stable namespaced identifiers such as `player:<uuid>`, `bank:<id>`, `company:<id>`, `treasury:<id>`, `escrow:<id>`, and `system:mint-burn`.
- Currency IDs are lowercase stable registry keys.
- Balances and journal amounts are stored as decimal text and read/written using `BigDecimal`; no floating-point conversion is used.
- New player currency accounts are initialized once. Existing imported balances are not silently overwritten.

## Transaction behavior

- Every write runs in SourceCore's serialized SQLite transaction executor and commits or rolls back atomically.
- A transfer debits and credits in one transaction; insufficient funds return `INSUFFICIENT_FUNDS` without changing either balance.
- Deposit and withdrawal are explicit mint/burn operations. The internal system account cannot be used as an endpoint of the public transfer method.
- Each mutation requires an idempotency key. Replaying the same operation returns `ALREADY_APPLIED`; reusing the key with different transaction details fails closed.
- Amounts are exact decimals, up to eight fractional places and 24 integral digits, then constrained by the selected currency's configured decimal precision.
- Player payment fees and taxes are settled atomically with the payment. Tax exemption is permission-gated and progressive tax brackets are read from the imported namespaced tax tables.
- Reads and writes are asynchronous. Callers must not block the Minecraft main thread waiting for futures. The player-payment entry point snapshots Bukkit permissions on the server thread before queuing the database transaction.

## Legacy data preservation

SQLite migrations 3-15 add isolated `sourcecore_economy_*` schemas. The legacy Source-Economy database is opened read-only. The importer fingerprints the source, validates its known schema, imports currency/player/account/journal/tax/pending-delivery/analytics data and copies all known legacy domain tables (banks, markets, auctions, bazaar, traders, treasury, companies, stocks, player shops, vaults and showcases) into namespaced SourceCore tables. It does not rename, alter or delete the legacy database. If the source changes after import, the fingerprint check prevents silently using stale imported state.

Copying legacy domain data is not the same as completing each domain's runtime behavior.

## Remaining programming

The following feature implementations still need to be migrated and wired into the shared API/GUI/lifecycle: auction house, markets and shops, bazaar order book, traders/NPC offers, treasury budgets/projects/rewards/subsidies, companies/payroll/products, stock exchange/dividends, player shops, showcases, vault pages/items, and escrow/item-removal recovery workflows. Pending mailbox delivery itself is now implemented; safe item-removal reservations for listings/trades are still pending. Vault and PlaceholderAPI integrations also remain to be completed. These domains must use the shared ledger, storage, GUI, localization and permission services rather than creating parallel infrastructure.

## Final assurance

Per the user's implementation-first instruction, comprehensive tests, simulations, load/soak testing and production certification are deferred until all programming and migrations are complete. Existing workflows remain enabled and are not weakened. No production certification is claimed.

## Shared item-delivery API

The public `SourceCoreApi.itemDelivery()` contract exposes the same durable mailbox to internal modules and external ecosystem plugins:
- `isAvailable()` reflects whether the Economy module currently owns the service.
- `enqueue(owner, item, amount, source, operationId)` stores an idempotent pending delivery. Replaying an identical operation is safe; reusing the key with different owner/payload/amount/source fails closed.
- `pendingCount(owner)` asynchronously returns the number of pending item units.
- If Economy is disabled, calls fail with an explicit unavailable-service exception rather than silently discarding an item.

The player-facing `/mailbox` command reports pending item units and starts delivery. Administrators can inspect the newest ten journal entries for an offline or online player's account with `/eco history <player> [currency]`. Automatic delivery also starts on join. The API is intentionally separate from the money ledger: item delivery does not create or alter currency balances.

## Personal vault

The initial personal-vault runtime is now implemented on the shared Economy ledger and the existing namespaced vault tables:
- One free page by default and up to eight configurable pages.
- Configurable currency and per-page prices. Unlock debits use a stable per-owner/page operation key; a retry after a crash between debit and page-row insertion replays the same ledger operation instead of charging twice.
- Inventory GUI with page navigation, one active editor per owner's vault, shift-click/drag handling, item blacklist and optional shulker-box restriction.
- Item stacks are stored using Bukkit's version-aware byte serialization, preserving metadata and stack amounts. Unreadable legacy entries are represented by a marked placeholder so the raw payload remains recoverable rather than being silently discarded.
- Vault page changes persist transactionally. Failed database saves retain the captured snapshot for bounded retries; the prior stored page is not deleted unless the replacement transaction commits.
- Admins can inspect another player's vault and unlock a page without charging the target.

This is the first runtime slice of the broader Economy migration. Auctions, markets, bazaar, traders, treasury projects, companies, stock exchange, player shops and showcases remain pending.

## Auction bid escrow workflow

Auction bids use a dedicated escrow per bid, never the legacy shared `escrow:AH` account. A bid first persists a `PREPARED` operation intent, then reserves the bidder's funds with a stable escrow ID. The auction row, bid-history row and `APPLIED` journal transition are committed in one SQLite transaction using the expected bid count and current escrow pointer as compare-and-set guards. Only after that commit is the previous bidder's escrow refunded. The journal's `APPLIED` state remains recoverable until that refund is confirmed.

On startup, unfinished bid operations are replayed in bounded batches. Uncommitted reservations are refunded; applied bids complete the previous-bid refund. If an escrow is missing, settled unexpectedly, or does not match the bidder recorded in auction history, recovery fails closed and leaves the operation for manual review.

Imported auctions with an existing bidder but no per-bid escrow reference cannot accept further bids until the legacy shared escrow is reconciled. The new workflow does not guess ownership or split the old shared balance. Buy-now, listing creation, cancellation, expiry settlement and item movement are not enabled by the bid implementation.

## Mailbox delivery idempotency

Mailbox enqueue operations are idempotent by operation ID, owner, serialized item payload hash and amount. The source string is provenance metadata and is not part of the idempotency identity; a recovery worker may use a different source label without creating a second delivery or conflicting with an already accepted operation. The original receipt source remains unchanged.

Player delivery uses a claim-token handshake: the claim and inventory baseline are persisted before inventory mutation, inventory tokens are reconciled before pending rows are acknowledged, and ambiguous claims are quarantined rather than reissued. This avoids blindly duplicating items after an interrupted delivery.
