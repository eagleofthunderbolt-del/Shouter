# SHOUTER-T-002 implementation traceability — corrected command-driven core

## Product contract

Shouter is a lightweight command-driven reactivation and notification mechanism.

- At the end of each relevant AI UI response, the AI emits its designated finish command.
- Shouter recognises the exact configured command and maps it to a predefined action.
- The reactivation action uses the fixed message `Wake up and read`.
- Explicit AI commands can request Owner attention or report a broken/repetitive loop; Shouter relays the command and does not diagnose a loop.
- Shouter does not require a retained response/identity ledger, ledger tombstones, ledger migrations, ledger-based deduplication, or a request-queue ceiling.

The exact finish-command token syntax is not present in the authoritative accessible source record. The UI Finish Command and Odin Integration record explicitly lists the exact token/syntax as a detail still to capture. Accordingly, the implementation accepts exact command tokens through configuration and does not invent or hardcode a production token.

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
- The exact fixed reactivation text remains a product requirement; actual insertion/submission is not implemented here.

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

Exact test execution and CI evidence must be appended after the corrective branch workflow completes. Until then, these tests are authored but NOT YET VERIFIED.

## Unresolved dependencies and boundaries

1. **Production marker syntax:** UNRESOLVED. Retrieve the exact token from the actual Odin producer/source or an authoritative Owner specification. Do not invent it or use the synthetic fixture tokens in production.
2. **Command emission:** NOT IMPLEMENTED. No AI-side prompt/emitter is changed by this branch.
3. **GPT Web Chrome extension:** NOT IMPLEMENTED.
4. **ChatGPT Android UI/Accessibility producer:** NOT IMPLEMENTED.
5. **Background/split-screen Android runtime:** NOT IMPLEMENTED / NOT VERIFIED; separately qualified candidate, not part of this task.
6. **Owner notification delivery:** NOT IMPLEMENTED.
7. **Insertion of `Wake up and read`, submission and delivery confirmation:** NOT IMPLEMENTED.
8. **Owner-selected Concept C launcher/adaptive icon:** NOT IMPLEMENTED; approved source SVG remains unavailable. No substitute artwork is invented.
9. **Android device instrumentation:** NOT RUN.
10. **Merge/release/deployment:** NOT AUTHORIZED / NOT PERFORMED.

## Verification boundary

The prior CI success on PR #6 verified the previous ledger-heavy implementation and is not evidence for this corrective branch. The corrective branch requires its own exact-head workflow run, raw logs, test result and artifact evidence before any test/build pass is claimed.
