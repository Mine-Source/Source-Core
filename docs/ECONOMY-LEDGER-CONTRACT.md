# SourceCore economy ledger contract

## Scope

The shared ledger is the transaction primitive for the future Economy module and other SourceCore domains that need to move value between player, bank, company, treasury, escrow, or system accounts. It is not yet the full Source-Economy migration: currencies, fees, taxes, auctions, markets, banks, companies, stock exchange, GUI, commands, Vault/PAPI bridges, and legacy import are still pending.

## Account and currency identifiers

- Account IDs are stable, namespaced identifiers such as `player:<uuid>`, `bank:<id>`, `company:<id>`, `treasury:<id>`, or `escrow:<id>`.
- Currency IDs are lowercase stable identifiers. Currency metadata, precision per configured currency, and default-currency selection will be supplied by the migrated Economy domain.
- Balances are stored as decimal text and read/written using `BigDecimal`; no floating-point conversion is used.
- New accounts begin at zero. Legacy balances are not silently seeded or discarded by this ledger.

## Transaction behavior

- Every write runs in SourceCore's serialized SQLite transaction executor and commits or rolls back atomically.
- A transfer debits and credits in one transaction; insufficient funds return `INSUFFICIENT_FUNDS` without changing either balance.
- Deposit and withdrawal are explicit mint/burn operations. The internal system account cannot be used as an endpoint of the public transfer method.
- Each write requires a stable idempotency key. Repeating the exact operation returns `ALREADY_APPLIED`; reusing the key with different transaction details fails rather than applying a second operation.
- Amounts must be positive, exact decimals, up to eight fractional places and 24 integral digits. Currency-specific decimal enforcement belongs to the currency registry and is still pending.
- Reads and writes are asynchronous. Callers must not block the Minecraft main thread waiting for their futures.

## Persistence

Schema migration 3 adds namespaced `sourcecore_economy_accounts` and `sourcecore_economy_transactions` tables. It does not rename, alter, or delete any legacy Source-Economy tables or files. The importer will be designed only after the legacy schema, currencies, account types, and outstanding escrow/journal workflows have been mapped end-to-end.

## Not yet complete

This contract is a shared foundation, not a claim that Source-Economy has been migrated. Remaining programming includes currency registry and validation, balance initialization/import, transaction history/audit queries, fees and tax routing, account ownership/authorization, Vault and PlaceholderAPI adapters, commands, GUIs, module configuration, localization, scheduled bank/company/treasury jobs, escrow/recovery workflows, and integration of every legacy feature.
