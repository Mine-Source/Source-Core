# Mine-Source shared QA test bench

This repository currently hosts the first version of the reusable Mine-Source disposable-server QA action:

`.github/actions/production-assurance`

The action is designed to be consumed by the other plugin repositories after they build their candidate JAR:

```yaml
- name: Mine-Source disposable-server QA
  uses: Mine-Source/Source-Core/.github/actions/production-assurance@main
  with:
    manifest: .github/qa/production-assurance.json
```

Each plugin keeps its own `.github/qa/production-assurance.json` profile. The profile declares the plugin descriptor, build artifact, commands, permission policy, GUI roots, feature probes, safe command probes, state-changing scenarios, cleanup, and isolated runtime settings.

## Safety and test validity

- The server is local to the GitHub runner, offline-mode, bound to loopback, disposable, and never exposed as a public server.
- Command discovery is automatic, but execution is opt-in via `safeProbe: true`. Unknown or state-changing commands are recorded but never dispatched just because they exist.
- Effective default permissions include Bukkit permission inheritance through parent `children` nodes. A child node's own `default: op` is not treated as a denial if an allowed parent grants it.
- GUI actions that can change data, grant rewards, punish players, or alter configuration require explicit fixtures and observable postconditions plus cleanup. Label guessing is not proof that a button is safe.
- Load evidence includes connected synthetic clients and process resource samples. It is not a substitute for measuring TPS/MSPT, tick stalls, packet latency, or production network behavior.
- Restart checks currently verify plugin enablement and data-file continuity. Domain-specific stores must add semantic read-back assertions, migration tests, and crash-recovery scenarios.
- A green run proves only the exact commit, artifact, server version, and scenarios executed. It does not prove the absence of all defects or certify every feature.

## Adoption across Mine-Source

For every plugin, first inventory its actual build system, supported server platforms, descriptor, runtime dependencies, commands, permissions, configuration, persistent stores, external providers, and user-visible features. Then add a plugin-specific profile and run the common action after producing the exact release artifact.

The common baseline must not flatten domain behavior:

- Economy: ledger invariants, precision, concurrent transfers, double-spend, mailbox idempotency, migration and crash recovery.
- Administration: role boundaries, punishment lifecycle, provider integration, audit records and inventory recovery.
- Chat: filtering, rate limiting, privacy boundaries, channels, direct messages and moderation workflows.
- Warp: safe destination search, cross-world behavior, pending requests, cooldowns and cancellation.
- Games: arena lifecycle, player joins/leaves, disconnect recovery, rewards and cleanup.
- Cosmetics: ownership, equip/unequip, persistence, optional dependencies and purchase/refund paths.
- Anticheat: benign trace corpus, false-positive checks, packet fuzzing, replay determinism and latency variance.
- Core: module behavior, per-world settings, GUI workflows, limits, protections, async storage and recovery.

Do not mark a plugin production-ready from compilation or a smoke test alone. Report the tested surface, untested surface, false positives, unresolved failures, and evidence for each release.
