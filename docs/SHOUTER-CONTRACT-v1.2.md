# Shouter Shared Contract v1.2

**Status:** Owner-approved final protocol revision.
**Compatibility:** Preserves the three command tokens, their syntax, and their effects from v1.1. Changes how completion is confirmed and adds an Owner-controlled send switch.
**Historical contracts:** v1.0 and v1.1 remain unchanged as historical records.
**Scope:** Protocol definition only. This document does not claim that any implementation complies or that any APK is ready for use.

## 1. Command syntax

A command is one of these standalone, column-zero lines in an assistant message:

- `//Shouter-ImDeactivating`
- `//Shouter-NotifyOwner (payload)`
- `//Shouter-NotifyButContinue (payload)`

The activation command takes no payload. Notification commands require one non-empty, balanced parenthesized payload. Nested parentheses and escaped characters are permitted. Inline-code wrappers, fences, alternate spellings, and trailing prose are not valid.

## 2. Completion and finality

A producer may set `responseCompletion` and `terminalFinality` to `CONFIRMED` only when **all** of the following hold:

1. **Complete snapshot.** The snapshot of the assistant message was obtained without any node, text, or stale-node limit being hit.
2. **Command is final.** The command line is the final non-blank line of the assistant message.
3. **Stop control positively absent.** The Stop-generation control has been positively observed as absent in a complete snapshot. If its visibility cannot be determined, this condition is not satisfied.
4. **Stable text for 5 seconds.** The producer observes the same complete assistant-message text continuously for at least 5 seconds. Any change to that text resets the timer. The timer starts only after a complete snapshot has been obtained. A change, an incomplete snapshot, or loss of observation during the interval invalidates the current confirmation attempt.

If any condition fails, both dispositions are `NOT_CONFIRMED` or `AMBIGUOUS` as appropriate, and no command action occurs.

**Owner-accepted risk.** The Owner accepts that this heuristic may occasionally act early. The risk is higher for `Shouter-ImDeactivating` than for the notify commands.

A producer must never manufacture `CONFIRMED` for any reason other than these four conditions.

## 3. Pause

- `Shouter-NotifyOwner` enters pause. `Shouter-NotifyButContinue` does not enter or clear pause.
- Pause is persisted independently of the Master switch.
- Turning Master OFF or ON, restarting the service, restarting the device, receiving another command, or waiting does not clear pause.
- Only an explicit Owner-controlled clearance action may clear pause.
- An Owner-controlled clearance action means a control performed inside the Shouter application itself. No assistant response, command, or notification may clear pause.
- While paused, all command actions are suppressed.

## 4. Automatic submission

- When pause is inactive and `Shouter-ImDeactivating` is confirmed, Shouter inserts the exact text `Wake up and read`, whether or not submission is enabled.
- The send switch controls submission only, not insertion. With the switch OFF, Shouter may insert the text but must not submit it.
- The send switch is OFF by default.
- Enabling submission requires an explicit Owner action within Shouter's own controls.
- Each confirmed command occurrence may cause at most one send-dispatch attempt.
- Once dispatch has been attempted, the occurrence is consumed, even if the outcome is uncertain. Shouter must not automatically retry that occurrence.
- A new occurrence requires a newly observed assistant response.
- No command, including `Shouter-ImDeactivating`, may enable submission or clear pause.

## 5. Owner notification

Notification requests are distinct from delivery. A request, a transport acceptance, and a user-visible delivery are separate outcomes. If delivery cannot be observed, the outcome is `UNCERTAIN` and must not be blindly retried.

## 6. Deterministic test vectors

Vectors V01-V16 are retained from v1.1, subject to the explicit V09 change below. V14-V16 remain platform acceptance vectors and are not claims of implementation.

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
| V09 | Confirmed response with a command token followed by trailing prose | `REJECTED`; malformed command-like content, no action (changed from v1.1) |
| V10 | Confirmed command attached directly to body without required whitespace separation | `REJECTED`; malformed command-like content, no action |
| V11 | Owner pause active; no explicit clearance; any command arrives | `SUPPRESSED_WHILE_PAUSED`; pause remains active |
| V12 | Owner pause active; `NotifyButContinue` arrives without explicit clearance | Suppressed; it neither enters nor clears pause |
| V13 | Explicit Owner clearance is consumed | Pause exits once; next confirmed command may execute |
| V14 | Notification requested but transport result unavailable | `UNCERTAIN`; never claim delivered or blindly resend |
| V15 | Composer insertion succeeds | Insertion outcome only; no submission or delivery claim |
| V16 | Owner scrolls upward during auto-follow | Auto-follow suspends immediately; no scroll override or submission |
| V17 | Command present; text changes within 5 seconds | Stability timer resets; no action until 5 seconds of unchanged text |
| V18 | Command present; a late token is appended after the command | Command not final; no action |
| V19 | Stop-generation control visible | No action |
| V20 | Stop-generation control visibility undetermined | Condition not satisfied; no action |
| V21 | Snapshot incomplete during stability window | Confirmation invalidated; no action |
| V22 | Pause active; Master turned OFF then ON | Pause remains; commands still suppressed |
| V23 | Pause active; service restarted | Pause remains |
| V24 | Pause inactive; send switch OFF; `Shouter-ImDeactivating` confirmed | Exact text inserted; not submitted |
| V25 | Send switch ON; occurrence dispatched; outcome uncertain | One dispatch attempt; no retry |
| V26 | Any command arrives while send switch OFF | Switch remains OFF |
| V27 | Command reply mentions `Shouter-ImDeactivating` inside prose | No command action |
| V28 | Pause cleared by explicit Owner action inside Shouter | Pause exits once; next confirmed command may execute |

## 7. Conformance and evidence

A platform adapter must preserve the observation fields and must never manufacture `CONFIRMED` outside the four conditions in Section 2. Each platform has an independent compatibility verdict. Synthetic fixtures and JVM tests establish core behavior only; they do not establish GPT Web, ChatGPT Android, notification delivery, composer interaction, background reliability, or device acceptance.

Changes to command strings, command semantics, terminal protocol, pause rules, or side-effect boundaries require a versioned compatibility review. v1.0 and v1.1 are retained unchanged as historical contract documents.
