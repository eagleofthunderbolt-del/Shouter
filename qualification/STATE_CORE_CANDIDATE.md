# Shouter State-Core Candidate — Qualification Evidence

Status: **QUALIFICATION EVIDENCE ONLY**. This candidate is not wired into the application and is not a production task.

## Owner contract represented

- Fresh installation defaults master Shouter OFF. No observation or effects begin before manual activation.
- Master OFF short-circuits before the observation port is read and suppresses notifications, composer insertion and Auto Follow.
- Auto Follow has an independent ON/OFF preference. The Owner has not selected a fresh-install Auto Follow default; the state constructor requires an explicit Auto Follow value, and app-shell initialization must supply a persisted preference or deliberate explicit value. No implicit ON default is permitted. Master OFF overrides it.
- Commands require the mandatory column-zero introducer `> //Shouter-` immediately before the command name. A plain `//Shouter-` line is not a command.
- Shouter inspects the supplied conversation-content snapshot directly; there is no author/source classification layer.
- A command occupies one complete standalone line at column zero anywhere in the snapshot, and must begin with the mandatory `> //Shouter-` introducer. Other conversation text may appear before or after it.
- A plain `//Shouter-` line is not a command. The exact `> ` prefix is reserved as the command introducer only when immediately followed by `//Shouter-`.
- Fenced-code contents and nested blockquotes are ignored. The exact reserved single-prefix `> //Shouter-` line is active even after ordinary quoted text.
- Inline mentions and indented lines are ignored.
- Multiple active command lines in one snapshot are rejected as ambiguous.
- Notification payloads are validated, nonblank, parenthesized and balanced.
- //Shouter-NotifyButContinue (text) requests a notification containing exactly the parenthesized payload and leaves master ON.
- //Shouter-NotifyOwner (text) attempts the payload notification, then turns master OFF after POSTED, DENIED or FAILED. Local post outcome is not proof of receipt or reading.
- //Shouter-ImDeactivating requests insertion of exactly "Wake up and read".
- No response-completion or generation-finality prerequisite. No inferred Send, draft replacement or focus behavior.

## Legacy migration

The one-time legacy pause migration maps:
- ABSENT -> OFF
- PAUSED -> OFF
- ACTIVE / not paused -> ON
- CLEARED / RESUMED -> ON
- CORRUPT / UNREADABLE -> OFF

Migration is idempotent when a new-format master state already exists. The new state must be persisted and verified before migration completes. A failed persistence/verification leaves the candidate master state OFF and migration incomplete.

## State/effect contract

- Auto Follow active iff masterEnabled && autoFollowEnabled.
- Turning master OFF preserves the Auto Follow preference but disables its effect.
- Turning master ON restores the saved Auto Follow preference.
- NotifyButContinue emits only NotifyOwner(payload) and leaves state unchanged.
- NotifyOwner emits NotifyOwner(payload) before MasterStateChanged(false), with shutdown required regardless of local post result.
- ImDeactivating emits InsertComposerText("Wake up and read"), then FollowComposerAfterInsertion only when Auto Follow is active.
- When master is OFF, the shell does not read a conversation snapshot; the pure state machine also yields no command effects.

## Deterministic acceptance vectors

1. Fresh runtime state defaults master OFF when initialized with an explicit Auto Follow value. The state model has no zero-argument construction and does not choose an Auto Follow default.
2. Master OFF produces zero observation reads and zero notification/composer/Auto Follow effects.
3. All five legacy migration states map exactly as above.
4. Migration is idempotent and only completes after persistence verification.
5. The explicit `> //Shouter-NotifyOwner (txt)` form parses as a command. The exact reserved single-prefix form remains active even after ordinary quoted text. Nested blockquotes and fenced-code command examples remain ignored. A fence-like line with trailing non-whitespace text does not close an open fence; a valid matching closer (same marker, at least opener length, optional trailing whitespace only) does.
6. Parse all three exact examples only with the mandatory `> //` introducer; verify otherwise-identical plain `//` lines are ignored.
7. Recognize command lines with other conversation text before and after the command.
8. Preserve nested parentheses in payload text.
9. Inline mentions and indented command-like lines do not execute.
10. Multiple active command lines are rejected as ambiguous.
11. Missing/blank/malformed payload and unknown prefixed commands are rejected.
12. NotifyButContinue notifies and leaves master ON.
13. NotifyOwner shuts master OFF after POSTED, DENIED and FAILED attempts.
14. Auto Follow can be disabled independently; master OFF overrides it; manual master ON restores the stored Auto Follow preference.
15. ImDeactivating inserts the exact string and follows the composer only when Auto Follow is active.
16. Auto Follow preference is required explicitly at state initialization; no implicit ON default or zero-argument state construction exists.

## Boundaries and verification

- Pure Kotlin model and JVM tests only.
- No Android/Chrome adapter, notification transport, composer mutation, permissions, device install, live application interaction, submission, CI configuration change, merge or release.
- This candidate does not alter the accepted T-002 implementation.
- Exact-head CI is required to establish compilation and deterministic JVM test results. Such CI does not establish platform integration or product acceptance.
- Promotion, task assignment/acknowledgement and explicit task-start remain separate HEI gates.


## Parser alignment activity

The qualification parser delegates to the production-core `ShouterCommandParser` so the qualification harness shares the exact reserved single-prefix rule and cannot drift independently. The reserved `> //Shouter-` line is active even after ordinary quoted text; nested blockquotes and fenced code remain inactive. This branch is qualification-only and does not authorize TC-010 implementation.
