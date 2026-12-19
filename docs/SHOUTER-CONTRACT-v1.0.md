# Shouter Shared Contract v1.1

Status: Owner-authorized protocol revision for local core and adapter qualification.
Compatibility: v1.1 formalizes the existing structured payload syntax; preserves the three Owner-defined command tokens and their effects.
Scope: deterministic, side-effect-free command ingress. This document does not claim a production platform adapter or device acceptance.

## 1. Terminal observation

A producer submits a `TerminalCommandObservation` containing:
- `source`: `GPT_WEB`, `CHATGPT_ANDROID`, or `TEST`;
- `responseText`: the observed response text;
- `responseCompletion`: `CONFIRMED`, `NOT_CONFIRMED`, or `AMBIGUOUS`;
- `terminalFinality`: `CONFIRMED`, `NOT_CONFIRMED`, or `AMBIGUOUS`.

The exact protocol is one of these standalone, column-zero command lines at the end of a completed AI response:\n- `//Shouter-ImDeactivating`\n- `//Shouter-NotifyOwner (payload)`\n- `//Shouter-NotifyButContinue (payload)`\n\nThe activation command accepts no payload. Notification commands require exactly one non-empty, balanced parenthesized payload; nested parentheses and escaped characters are permitted. The command must be separated from preceding response text by a newline or other whitespace. Trailing whitespace is ignored. No alternate spelling, inline-code wrapper, Markdown fence, trailing prose, resume token, or extra wire marker is permitted.

A producer may set both dispositions to `CONFIRMED` only when it has independently established that generation is complete and that the observed command is the final designated token of that response. A visible Stop-generation control, UI quiet period, partial accessibility tree, or elapsed timeout alone is not proof. If either disposition is `NOT_CONFIRMED` or `AMBIGUOUS`, ingress takes no command action. Ambiguity is reported ahead of an incomplete/not-confirmed state.

## 2. Exact command semantics

| Exact terminal command | Core result | Pause semantics |
|---|---|---|
| `Shouter-ImDeactivating` | Request exact text `Wake up and read` | No pause, shutdown, or listener lifecycle effect |
| `Shouter-NotifyOwner` | Request Owner notification | Enter pause; suppress subsequent command actions until explicit Owner-controlled clearance |
| `Shouter-NotifyButContinue` | Request Owner notification | Do not enter pause and do not itself clear pause |

Malformed, attached, ambiguous, ordinary-text, or non-terminal command-like text causes no action. While paused, all command actions are suppressed unless an explicit Owner-clearance decision is available. Only that explicit clearance releases pause. Silence, timeout, unrelated responses, repeated commands, and invented tokens never release it.

## 3. Shared interfaces and outcome boundaries

- `ShouterCommandIngress.accept(observation)` is the single platform-neutral ingress. It accepts a command only when both producer dispositions are `CONFIRMED` and the parser recognizes one exact terminal command.
- `OwnerNotificationPort` is a delivery boundary. `REQUESTED`, transport `ACCEPTED`, and `DELIVERED` are distinct. A local request or API call is not proof of user-visible delivery. Unobservable outcomes are `UNCERTAIN`; do not blindly retry them.
- `OwnerClearancePort` represents an explicit Owner-controlled decision. Its UI and authority proof are not defined by this contract and must not be guessed.
- `CommandPauseState` is entered only by `Shouter-NotifyOwner` and exited only by explicit Owner clearance. Persistence and crash-consistency implementation remain separately qualified.
- `ComposerInsertionPort` inserts exactly `Wake up and read`. Insertion, submission, and verified delivery are separate capabilities and outcomes. Automatic submission is disabled.
- `ViewportFollowController` controls viewport position only. It follows streaming output and the terminal command, follows the composer after insertion, yields immediately to manual upward scrolling, and resumes only when the Owner returns to the bottom. It never submits or sends.

This v1.1 contract does not add a response ledger, identity ledger, tombstones, migrations, ledger-based deduplication, or request ceiling.

## 4. Deterministic test vectors

Vectors V01-V13 have executable JVM counterparts in `ShouterCommandIngressTest.kt`. V14-V16 are platform acceptance vectors for the future notification, composer, and viewport adapters; they are not claimed as implemented or executable in the current core.

| ID | Observation / state | Expected result |
|---|---|---|
| V01 | Completed + final; exact `Shouter-ImDeactivating` | `REACTIVATION_TEXT`, exact payload `Wake up and read`; no pause |
| V02 | Completed + final; exact `Shouter-NotifyOwner` | `OWNER_NOTIFY_AND_PAUSE`; pause entered |
| V03 | Completed + final; exact `Shouter-NotifyButContinue` | `OWNER_NOTIFY_AND_CONTINUE`; no pause |
| V04 | Completion `NOT_CONFIRMED`; terminal text resembles a command | `NOT_CONFIRMED`; no action |
| V05 | Finality `NOT_CONFIRMED`; command appears in partial output | `NOT_CONFIRMED`; no action |
| V06 | Completion disposition `AMBIGUOUS` | `AMBIGUOUS`; no action |
| V07 | Terminal-finality disposition `AMBIGUOUS` | `AMBIGUOUS`; no action |
| V08 | Confirmed ordinary response text | `NO_COMMAND` |
| V09 | Confirmed response with command-like text followed by prose | `NO_COMMAND` |
| V10 | Confirmed command attached directly to body without whitespace | `NO_COMMAND` / parser rejection; no action |
| V11 | Owner pause active; no explicit clearance; any command arrives | `SUPPRESSED_WHILE_PAUSED`; pause remains active |
| V12 | Owner pause active; `NotifyButContinue` arrives without explicit clearance | Suppressed; it neither enters nor clears pause |
| V13 | Explicit Owner clearance is consumed | Pause exits once; next confirmed command may execute |
| V14 | Notification requested but transport result unavailable | `UNCERTAIN`; never claim delivered or blindly resend |
| V15 | Composer insertion succeeds | Insertion outcome only; no submission or delivery claim |
| V16 | Owner scrolls upward during auto-follow | Auto-follow suspends immediately; no scroll override or submission |

## 5. Conformance and evidence

A platform adapter must preserve the observation fields and must never manufacture `CONFIRMED` from a heuristic. Each platform has an independent compatibility verdict. Synthetic fixtures and JVM tests establish core behavior only; they do not establish GPT Web, ChatGPT Android, notification delivery, composer interaction, background reliability, or device acceptance.

Changes to command strings, command semantics, terminal protocol, pause rules, or side-effect boundaries require a versioned compatibility review. The Owner explicitly selected the structured payload grammar for v1.1. Platform-specific evidence may refine how confirmation is established, but may not redefine the contract.
