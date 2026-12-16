# SHOUTER-T-002 implementation traceability — corrected command-driven core

## Product contract

Shouter is a lightweight command-driven reactivation and notification mechanism.

- At the end of each relevant AI UI response, the AI emits its designated finish command.
- Shouter recognises the exact configured command and maps it to a predefined action.
- The reactivation action uses the fixed message `Wake up and read`.
- Explicit AI commands can request Owner attention or report a broken/repetitive loop; Shouter relays the command and does not diagnose a loop.
- Shouter does not require a retained response/identity ledger, ledger tombstones, ledger migrations, ledger-based deduplication, or a request-queue ceiling.

The authoritative Shouter project discussion now defines these command semantics: `Shouter-ImDeactivating` produces the exact response payload `Wake up and read` and carries no inferred lifecycle effect; `Shouter-NotifyOwner` notifies the Owner and pauses subsequent Shouter command actions until explicit Owner-controlled clearance; `Shouter-NotifyButContinue` notifies the Owner and continues processing subsequent valid commands. No timeout or silence-based resumption is allowed. The exact Owner-controlled clearance mechanism is not yet defined. The current parser commit predates these clarifications and does not implement them.

## Implementation branch and baseline

- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- Corrective branch: `hei-pilot-002/shouter-command-core`
- Parent baseline: `e296f5d10d32b56444223796ff771d11f9ee75a0`
- Purpose: replace the superseded ledger-heavy implementation with a minimal, configurable command parser.
- The previous PR #6 implementation remains preserved on its existing branch/PR as historical review evidence. This branch is a corrective replacement candidate, not a merge or release.

## Current implementation

- `ShouterCommandParser.kt`: pure parser; maps exactly one configured end-of-response token to one of three actions: `REACTIVATE`, `NOTIFY_OWNER_ATTENTION`, `NOTIFY_OWNER_BROKEN_LOOP`.
- `CommandDefinition`: exact token-to-action configuration supplied by a future authoritative platform integration.
- Parser rejects duplicate token configuration, blank/whitespace-padded tokens, ambiguous overlapping matches, and command tokens attached to body text without a separator.
- Ordinary responses and command-like text not at response end produce `NoCommand`.
- Trailing whitespace after a terminal command is ignored.
- Parser has no database, response history, retained identity set, request queue, network, notification, accessibility, composer, submission or delivery behavior.
- `MainActivity` is a synthetic parser harness. Its `[[TEST_...]]` fixture tokens are explicitly test-only and are not production command syntax.
- The exact fixed reactivation text remains a product requirement; actual insertion/submission is not implemented here. The exact Owner command behavior described above is not implemented in this commit.

## Removed superseded implementation

This corrective branch removes the previous:
- SQLite `ShouterLedger` and schema/migration logic;
- normalized response/command event model and platform adapter contracts that were coupled to the ledger workflow;
- 10,000-entry retained identity capacity and 256 active-request ceiling;
- response/command reservations, tombstones, audit history, recovery/reconciliation machinery;
- ledger-specific fake adapter evidence and 40 ledger-oriented tests;
- old in-memory `ActivationRepeater` response-ID set, replaced by direct explicit-command parsing.

No general response ledger or equivalent request-limit subsystem is retained.

## Focused parser test vectors

The new `ShouterCommandParserTest` uses synthetic fixture tokens only. These tests validate parser mechanics, not the unknown production marker syntax.

| Test | Expected behavior |
|---|---|
| Configured terminal reactivation token | Recognized as REACTIVATE; body preserved |
| Configured Owner-attention token | Recognized as NOTIFY_OWNER_ATTENTION |
| Configured broken-loop token | Recognized as NOTIFY_OWNER_BROKEN_LOOP |
| Ordinary response | NoCommand |
| Command-like text before trailing body text | NoCommand |
| Terminal token followed by whitespace | Recognized |
| Token attached directly to body text | Rejected |
| Overlapping configured tokens | Rejected as ambiguous |
| Duplicate token configuration | Constructor rejects |
| Blank token configuration | Constructor rejects |
| Empty/whitespace response | NoCommand |
| Empty command configuration | Constructor rejects |

Exact test execution and CI evidence must be appended after the corrective branch workflow completes. These tests were executed by exact-head CI run `49843191814`; they verify parser mechanics only, not the Owner-defined command behavior.

## Unresolved dependencies and boundaries

1. **Owner command behavior:** NOT IMPLEMENTED in this commit. Add the three Owner-defined commands and deterministic tests. `Shouter-ImDeactivating` must return `Wake up and read`; `Shouter-NotifyOwner` must notify then pause; `Shouter-NotifyButContinue` must notify then continue. Do not infer extra lifecycle effects.
2. **Owner-controlled clearance:** UNRESOLVED. The project requires explicit Owner-controlled clearance after `Shouter-NotifyOwner`; no timeout, silence-based resumption or invented resume token. The precise control mechanism needs an Owner-defined interface.
3. **GPT Web Chrome extension:** NOT IMPLEMENTED.
4. **ChatGPT Android UI/Accessibility producer:** NOT IMPLEMENTED.
5. **Background/split-screen Android runtime:** NOT IMPLEMENTED / NOT VERIFIED; separately qualified candidate, not part of this task.
6. **Owner notification delivery:** NOT IMPLEMENTED.
7. **Insertion of `Wake up and read`, submission and delivery confirmation:** NOT IMPLEMENTED.
8. **Owner-selected Concept C launcher/adaptive icon:** NOT IMPLEMENTED; approved source SVG remains unavailable. No substitute artwork is invented.
9. **Android device instrumentation:** NOT RUN.
10. **Merge/release/deployment:** NOT AUTHORIZED / NOT PERFORMED.

## Verification boundary

The prior CI success on PR #6 verified the previous ledger-heavy implementation and is not evidence for this corrective branch. Exact-head workflow run `49843191814` completed successfully for commit `04e0c4ff243f898912c7831ce2261c0c0db70050`; this does not establish product acceptance or device/runtime behavior.


## Owner-command implementation update — 2026-12-16

The implementation now maps the three exact command strings supplied in the Shouter project discussion. This update supersedes earlier statements in this document that said the command behavior was not implemented.

- `Shouter-ImDeactivating` maps to `REACTIVATE` and returns the exact payload `Wake up and read`. It does not change listener or lifecycle state.
- `Shouter-NotifyOwner` maps to `NOTIFY_OWNER_PAUSE`, returns an Owner-notification request with `pauseSubsequentCommands=true`, and latches command processing in the paused state.
- `Shouter-NotifyButContinue` maps to `NOTIFY_OWNER_CONTINUE`, returns an Owner-notification request with `pauseSubsequentCommands=false`, and does not create or clear a pause.
- While paused, subsequent valid commands are suppressed. A pause is released only when the injected `OwnerClearanceGate` consumes an explicit Owner-clearance decision. The decision is one-shot; no timeout, silence, inferred clearance or invented resume token exists.
- The parser treats each exact Owner command string as a terminal command token. It requires the token at response end (trailing whitespace permitted) and a whitespace boundary from preceding body text. No wrapper or extra marker syntax has been invented.
- Malformed, attached, ambiguous or non-terminal command-like text does not trigger an action.
- `OwnerNotificationRequested` is a local typed request only. External notification delivery is still excluded and NOT IMPLEMENTED. The production Owner-clearance provider is an interface only and remains NOT IMPLEMENTED / UNVERIFIED.
- Pause state is currently in-memory in this bounded core; process-death persistence and Android runtime behavior are NOT VERIFIED.

### New deterministic tests

`ShouterCommandProcessorTest` covers:
1. Exact `Wake up and read` payload and no lifecycle side effect.
2. `Shouter-NotifyOwner` notification request and pause.
3. `Shouter-NotifyButContinue` notification request without pause.
4. Continue command cannot bypass an existing pause.
5. Pause persists without explicit clearance.
6. Explicit clearance releases the pause.
7. Clearance is consumed once and cannot release a later pause.
8. Ordinary, non-terminal and malformed text fail closed.

The processor and tests were added on the corrective branch. Exact-head CI for the final commit is pending; do not treat the earlier parser-only CI run as verification of this update.


## Current-state correction — supersedes stale interim statements (2026-12-16)

This section is the current implementation and verification summary. Earlier sections above are retained as historical handoff snapshots; where they say that Owner command semantics are unimplemented, that exact-head CI is pending, or that the parser only maps the earlier generic action names, those statements are superseded by this correction.

### Current command implementation at prior code head

The current command processor maps the exact Owner-defined terminal strings:

- `Shouter-ImDeactivating` returns the exact response payload `Wake up and read`; it causes no inferred shutdown, listener deactivation, or pause.
- `Shouter-NotifyOwner` requests Owner notification and pauses all subsequent Shouter command actions.
- `Shouter-NotifyButContinue` requests Owner notification and does not create or clear a pause.
- While paused, subsequent recognised commands are suppressed unless the injected `OwnerClearanceGate` consumes a one-shot explicit Owner-clearance decision. No timeout, silence-based, or inferred resumption exists.
- The production Owner-clearance provider is not implemented or verified. The pause state is in-memory only.
- Notification is represented as a typed local request; external notification delivery is not implemented.
- Exact terminal-token recognition and fail-closed parser behavior are covered by deterministic unit tests. The synthetic `[[TEST_...]]` harness strings are fixtures only, not product syntax.

### Exact-head verification

Commit `4e8834b3f3c917fe45eec0ec31840f994adc7c26` passed exact-head push workflow run [49848270921](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49848270921). CI executed `testDebugUnitTest` and `assembleDebug` successfully and uploaded debug APK artifact [17024003155](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49848270921/artifacts/17024003155), SHA-256 `a8d3dd1807c00e8f1e7d8ec8c04d402731c8a77cc97a1d7333713854140f543f`. This is build and unit-test evidence only, not product acceptance or device/runtime verification.

### Outstanding acceptance and scope boundaries

- Owner-selected Concept C launcher/adaptive icon: not present in the repository or manifest. The approved source artwork has not been located in the Shouter project materials available for this check; no substitute artwork is being invented.
- Chrome/GPT Web and ChatGPT Android command producers: not implemented.
- Android background/split-screen runtime and real-device instrumentation: not implemented or verified; separately qualified.
- Composer insertion/submission and delivery verification: not implemented.
- Production notification delivery and production Owner-clearance control: not implemented.
- Merge, release, and deployment: not performed or authorised.

The Owner's correction that Shouter does not require a retained ledger, tombstones, migrations, ledger-based deduplication, or a request limit remains controlling. No such subsystem is part of this command-core implementation.
