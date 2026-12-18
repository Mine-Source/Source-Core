# Mine Source Production Assurance Standard

## Purpose

All Mine Source plugins use one fail-closed runner stored in `.github/actions/production-assurance`. It starts a disposable Paper server on a GitHub-hosted runner. No physical server, public IP, or human players are required.

Each plugin repository owns a checked-in `.github/qa/production-assurance.json` manifest that declares its descriptor, build artifact, data directory, feature inventory, GUI entrypoints, and synthetic load profile.

## Common test layers

1. **Source and packaged-artifact contract:** parse the Bukkit descriptor, compare the descriptor inside the final JAR with source, check the main class, every command, every permission, and parse all YAML resources.
2. **Command coverage:** enumerate every command declared in `plugin.yml` automatically; dispatch it through the plugin namespace as an operator. Commands with declared permission nodes are also invoked as a non-operator and checked against the declared default.
3. **Permission contract:** require a default and description for each permission, validate child references, reject inheritance cycles, and compare packaged/source permission tables.
4. **Feature and GUI entrypoints:** every manifest feature must link to an executable probe. GUI probes must open a non-empty inventory. The runner only clicks clearly labelled safe navigation controls; it never blindly clicks purchase, deletion, punishment, claim, or other destructive buttons.
5. **Disposable runtime:** download a stable Paper version, verify its SHA-256, install the exact candidate JAR, start it, and inspect enablement/runtime logs.
6. **Synthetic players and sustained load:** connect operator, non-operator, and additional offline-mode Mineflayer clients; hold the configured population online; collect CPU/RSS samples.
7. **Persistence and restart:** save and stop the disposable server, restart against the same plugin data directory, and verify that data remains present and the plugin still enables.
8. **Evidence:** emit `production-assurance-report.json`; preserve server logs and the JFR profile as an Actions artifact.

## Fail-closed requirements

- A new declared command is automatically included; no separate allowlist can silently omit it.
- A new documented feature must be added to the feature inventory and linked to an executable probe.
- Malformed YAML, a source/JAR descriptor mismatch, unknown command, missing GUI, failed permission expectation, runtime exception, disconnected load client, or failed restart blocks the action.
- Destructive/state-changing GUI actions require an executable fixture with a disposable precondition and observable message/window/postcondition; an unconfigured dangerous button fails the gate. Cancellation and duplicate-click fixtures must be added for actions where they matter.
- A green result is evidence for the exact commit, JAR, server version, and scenarios executed. It is not a mathematical proof that arbitrary code has no defects.

## Required plugin-specific extensions

The shared runner is a common baseline, not a substitute for domain tests. Every repository must extend its feature probes with real workflows:
- economy: balances, BigDecimal rounding, double-spend, concurrent transfers, escrows, mailbox idempotency, ledger reconciliation, crash recovery, backups and migrations;
- administration/moderation: role boundaries, punishment lifecycle, evidence, provider fallbacks, inventory recovery, and audit records;
- chat: private messages, channels, filters, rate limits, ignore, moderation appeals, attachment handling, and privacy boundaries;
- warp: safe destination search, blocked destinations, pending TPA state, cooldown cancellation, portal regions and cross-world behavior;
- games: arena readiness, player limits, join/leave, round lifecycle, disconnects, rewards and cleanup;
- cosmetics: ownership, purchases/refunds, equipped state, placeholder output, optional provider absence and persistence;
- anticheat: benign movement traces, false-positive corpus, malicious packet fuzzing, replay determinism, latency/ping variance and punishment thresholds;
- core: every module, GUI action, per-world settings, async storage, limits, protection, and recovery behavior.

A plugin is not production-certified merely because the common action passes. Full production readiness requires all feature/action fixtures, domain-specific fault injection, coverage evidence, and no unresolved critical failures.


## GUI button fixture schema

Attach `buttonFixtures` to a GUI-root probe. Each entry must provide a stable `id` and a `labelPattern` that matches the visible button label. Optional `preCommands` and `postCommands` are executed through the isolated server's RCON console. Set at least one observable expectation: `expectedMessagePattern`, `expectedWindowPattern`, `expectedWindowClosed: true`, or `expectedPostCommandPattern`. Set `waitMs` only when the operation has a known asynchronous completion window. The actor is the `actor` selected by the GUI-root probe, not an online production user.

Each report includes:
- menu roots and unique menu states visited;
- number of visible buttons clicked;
- navigation clicks used to replay submenus;
- per-button label, slot, path, resulting window and captured player messages;
- fixture pre/post command output and assertion results;
- failures for an unconfigured destructive control, slot identity drift, missing submenu, click exception, or false postcondition.

The runner is deliberately bounded by `guiCoverage.maxDepth`, `maxMenus`, and `maxButtons`; if a bound is hit before the queued menus are exhausted, the GUI sweep fails rather than being described as complete.
