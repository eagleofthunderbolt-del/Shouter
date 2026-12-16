# SHOUTER-T-002 implementation traceability

## Current authoritative status — 2026-12-16

This section is the sole current-state summary. Historical snapshots are retained below for auditability and are explicitly marked **SUPERSEDED / HISTORICAL**. They are not current requirements or implementation status.

### Product contract

Shouter is a minimal, command-driven reactivation and Owner-notification mechanism.

- The AI appends one designated Shouter command at the end of its response.
- Shouter recognises only a valid terminal command and performs its defined action.
- `Shouter-ImDeactivating` returns the exact response payload `Wake up and read`. The name does not imply shutdown, listener deactivation, or any other lifecycle effect.
- `Shouter-NotifyOwner` notifies the Owner and pauses all subsequent Shouter command actions until explicit Owner-controlled clearance.
- `Shouter-NotifyButContinue` notifies the Owner and continues processing subsequent valid commands. It does not enter or clear the pause state.
- Only `Shouter-NotifyOwner` has the pause-and-clear behavior.
- No timeout, silence-based, or inferred resumption is allowed. No resume token or wrapper syntax is invented.
- Malformed, ambiguous, attached, or non-terminal command-like text fails closed.
- Shouter does not require a retained response/identity ledger, 10,000-entry ledger, tombstones, migrations, ledger-based deduplication, or a 256-active-request limit or equivalent queue ceiling.

### Repository and current head

- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- PR: [#7](https://github.com/eagleofthunderbolt-del/Shouter/pull/7)
- Branch: `hei-pilot-002/shouter-command-core`
- Current head at this document revision: `9a226dba66f75704dc16496db75b90299df95b4e`
- Base: `hei-pilot-002/shouter-r1-core`, base SHA `8cfceffe5e78dc172b1aa859d4ef34a488d0d227`
- PR #7 remains OPEN / DRAFT / UNMERGED. No merge, release, or deployment is claimed or authorised.

### Implemented bounded core

- `ShouterCommandParser.kt` parses exact configured terminal tokens, preserves preceding response body, permits trailing whitespace, and rejects malformed/ambiguous/non-terminal command-like text.
- `ShouterCommandProcessor.kt` maps the three exact Owner-defined command strings to their distinct semantics above.
- `Shouter-ImDeactivating` produces the exact `Wake up and read` payload without lifecycle side effects.
- `Shouter-NotifyOwner` creates a typed local Owner-notification request and latches command processing in a paused state.
- `Shouter-NotifyButContinue` creates a typed local Owner-notification request without creating or clearing pause.
- While paused, subsequent valid commands are suppressed. An injected `OwnerClearanceGate` must consume a one-shot explicit Owner-clearance decision to release the pause. There is no timeout, silence-based resumption, inferred clearance, or invented token.
- `OwnerNotificationRequested` is a typed local request only, not delivered external notification.
- The production Owner-clearance provider is not implemented or verified. Pause state is in-memory only.
- `MainActivity` is a synthetic parser harness. Its `[[TEST_...]]` fixture tokens are test-only and are not product syntax.
- The superseded ledger/database, ledger schema and migrations, response history, tombstones, request ceiling, ledger deduplication, and related ledger test/fake infrastructure are not part of this implementation.

### Tests and exact-head CI

Focused deterministic tests cover:
- exact `Wake up and read` payload and absence of inferred lifecycle effect;
- `Shouter-NotifyOwner` notification request and pause;
- `Shouter-NotifyButContinue` notification request without pause;
- continue cannot bypass an existing pause;
- pause remains until explicit clearance;
- one-shot explicit clearance and inability to reuse it;
- ordinary, malformed, attached, ambiguous, and non-terminal text failing closed;
- parser configuration validation and response-body preservation.

Exact-head push workflow [49851775323](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49851775323) for commit `9a226dba66f75704dc16496db75b90299df95b4e` completed SUCCESS, including `:app:testDebugUnitTest`, `:app:assembleDebug`, and APK upload. Artifact [17027005516](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49851775323/artifacts/17027005516), SHA-256 `d9dfaa4a529478bf6a59b015a989acf6cfde1b93c80159c98633489f0883a9b4`. This is build and unit-test evidence only; it is not product acceptance or Android device/runtime verification. Earlier workflow results are retained in the audit history.

### Outstanding blockers and unverified integrations

1. **Owner-selected Concept C / Handoff Gate app logo and launcher-adaptive icon: NOT IMPLEMENTED.** The Owner has now explicitly confirmed Concept C as two opposing charcoal gates framing a central diamond and supplied an SVG redraw as the vector implementation reference in the Task Record discussion. The implementation handoff must use that supplied reference, preserve a canonical vector source, add adaptive and density-specific Android icon resources, set `android:icon` and `android:roundIcon`, and include a rendered preview plus resource/build validation. The current PR head still contains no logo, drawable, mipmap, or adaptive-icon resources, and the manifest still has no icon attributes. The source attachment has not yet been ingested into the repository because the current connector view exposes the comment's attachment count but not a retrievable file reference; do not claim the icon is implemented or invent a substitute.
2. **External Owner notification delivery: NOT IMPLEMENTED.** Only a typed local request exists.
3. **Production Owner-clearance control: NOT IMPLEMENTED / NOT VERIFIED.** Only the injected interface and test fake exist.
4. **Pause persistence across process death: NOT IMPLEMENTED / NOT VERIFIED.** Current pause state is in-memory.
5. **GPT Web / Chrome extension command producer: NOT IMPLEMENTED.**
6. **ChatGPT Android command producer: NOT IMPLEMENTED.**
7. **Android background / split-screen runtime: NOT IMPLEMENTED / NOT VERIFIED.** This remains a separate candidate and is not proven by this bounded core or CI.
8. **Composer insertion/submission of `Wake up and read` and delivery confirmation: NOT IMPLEMENTED.**
9. **Real-device instrumentation: NOT RUN.**
10. **Merge/release/deployment: NOT AUTHORIZED / NOT PERFORMED.**

### Review state

AI B's latest independent reassessment (comment dated 2026-12-16 16:54:05) reviewed commit `9a226dba66f75704dc16496db75b90299df95b4e`. AI B credited the command core, removal of ledger/request-limit machinery, and historical snapshot labelling, but retained **NOT ACCEPTED** because the Concept C launcher/adaptive icon and accurate current-head metadata were outstanding; exact-head CI was still running at review time. Exact-head CI run `49851775323` subsequently completed SUCCESS. The Owner then confirmed the Concept C / Handoff Gate design and supplied an SVG redraw reference in a later Task Record comment. The icon is still not implemented in the repository. No acceptance or merge is implied.

---

## HISTORICAL SNAPSHOTS — SUPERSEDED; RETAINED FOR AUDIT ONLY

The following records are retained to preserve the implementation history and prior handoff claims. They are not current requirements or current status. In particular, any historical statement that Owner command semantics are unimplemented, that exact-head CI is pending, or that generic parser fixture actions are the final command contract is superseded by the authoritative current-state section above.

### Original parser-only corrective branch snapshot

- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- Corrective branch: `hei-pilot-002/shouter-command-core`
- Parent baseline at that time: `e296f5d10d32b56444223796ff771d11f9ee75a0`
- The initial corrective branch introduced a pure configurable parser and removed the ledger-heavy approach.
- Initial parser actions were named `REACTIVATE`, `NOTIFY_OWNER_ATTENTION`, and `NOTIFY_OWNER_BROKEN_LOOP`. Those generic fixture action names were subsequently replaced by the Owner-defined processor mappings.
- The initial parser-only CI run and its test vectors are historical evidence only. They are not the current-head verification.

### Original parser test vectors — historical

The initial `ShouterCommandParserTest` exercised parser mechanics using synthetic fixture tokens, not product syntax: terminal configured token recognition, body preservation, ordinary response, non-terminal command-like text, trailing whitespace, missing separator, overlapping/duplicate/blank configuration, empty response, and empty configuration.

### Original unresolved-dependency snapshot — superseded

The earlier list stating that Owner command behavior was not implemented, that the Owner-defined command processor still needed to be added, and that exact-head CI was pending predates the subsequent processor implementation and successful current-head CI. Those statements are retained as history only. The actual remaining production/platform gaps are listed in the authoritative current-state section.

### Removed superseded implementation — historical

The corrective branch removed the previous SQLite `ShouterLedger`, schema/migration logic, normalized event model and platform adapter contracts coupled to that ledger workflow, 10,000-entry retained identity capacity, 256 active-request ceiling, reservations, tombstones, audit history, recovery/reconciliation machinery, ledger-specific fake adapter evidence and tests, and the old in-memory response-ID set. None of those are current Shouter requirements.
