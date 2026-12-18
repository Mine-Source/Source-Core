# SourceCore — Decision Register

Record durable project decisions here. Do not silently reverse a decision; add a dated superseding entry with rationale.

## 2026-12-17 — Supported server platforms

- Paper is the primary development and optimization platform.
- Spigot is the mandatory compatibility platform.
- Purpur and other forks are deferred until explicitly reconsidered.
- Folia is unsupported.
- Keep platform-specific functionality behind guarded adapters/capability checks so a Paper-only feature cannot prevent SourceCore from loading on Spigot.

## 2026-12-17 — Unified artifact

- Final distribution is one `SourceCore.jar`.
- Source-Economy, Source-Warp, Source-Admin, Source-Chat, Source-Cosmetics and Source-Games become internal feature modules.
- Preserve original repositories as migration references until parity and data migration are verified.

## 2026-12-17 — Parallel work

- Use up to three parallel workstreams only when they do not edit the same contracts/files or depend on unfinished outputs.
- Integration and shared-file changes are serialized through reviewed PRs.

## 2026-12-17 — Continuity and evidence

- GitHub documents are the durable source of truth for project state.
- Every work session records exact branch/head SHA, PR links, CI evidence, completed work, blockers and a single next action.
- A successful build or isolated smoke test is not full production certification.
- Never claim completion without evidence tied to an exact commit SHA.
 
## 2026-12-18 — Implementation before comprehensive testing

- Complete the agreed programming scope before spending the main effort on full QA, load simulations and certification.
- Existing automated workflows may continue to execute, and basic compilation/static feedback remains useful, but runtime failures are triaged in the final assurance phase unless they block safe implementation or reveal an immediate data-loss/security defect.
- Do not disable, weaken or delete tests/workflows to enforce this order.
- Feature-complete means actual end-to-end behavior and preservation of legacy functionality/data, not just API interfaces or GUI shells.
