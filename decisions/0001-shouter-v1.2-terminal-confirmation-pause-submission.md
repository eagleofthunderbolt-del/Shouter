# Decision 0001: Shouter terminal confirmation, pause, and submission policy

- **Status:** Accepted by Owner
- **Date:** 2026-12-19
- **Protocol:** Shouter Shared Contract v1.2
- **Scope:** Protocol decision only; implementation and APK conformance are not implied.

## Context

The previous contract prohibited heuristic completion confirmation and automatic submission. The Owner approved a revised completion policy, durable pause semantics, and an explicit submission control. The decision preserves the three command tokens, their syntax, and their command effects while defining the evidence required before a producer can authorize an action.

## Decisions

### 1. Completion confirmation: Option A

A producer may set both `responseCompletion` and `terminalFinality` to `CONFIRMED` only if all four conditions hold:

1. The assistant-message snapshot is complete; no node, text, or stale-node limit was hit.
2. The command is the final non-blank line.
3. The Stop-generation control is positively observed absent in a complete snapshot. Undetermined visibility does not satisfy this condition.
4. The same complete assistant-message text remains unchanged for at least **5 seconds**. Any text change resets the timer. The timer begins only after a complete snapshot. Text change, incomplete snapshot, or loss of observation invalidates the attempt.

If a condition fails, the dispositions remain `NOT_CONFIRMED` or `AMBIGUOUS` as appropriate and no command action occurs. A producer may not manufacture confirmation by another route.

### 2. Accepted heuristic risk

The Owner accepts that the five-second stability heuristic can occasionally act early. The Owner acknowledges that the risk is greater for `Shouter-ImDeactivating` than for notification commands.

### 3. Persistent pause and Owner clearance

- `Shouter-NotifyOwner` enters pause; `Shouter-NotifyButContinue` neither enters nor clears it.
- Pause persists independently of Master and survives Master OFF/ON, service restart, and device restart.
- Commands, notifications, waiting, and unrelated events cannot clear pause.
- Only an explicit Owner-controlled action performed inside the Shouter application may clear pause.
- While pause is active, all command actions are suppressed.

### 4. Submission switch

- The send switch is **OFF by default**.
- It controls submission only, not insertion.
- With pause inactive, a confirmed `Shouter-ImDeactivating` inserts the exact text `Wake up and read` whether the switch is ON or OFF.
- With the switch OFF, the text is not submitted.
- Enabling submission requires an explicit Owner action inside Shouter.
- No command may enable submission or clear pause.

### 5. At-most-once dispatch per occurrence

A confirmed command occurrence can cause at most one send-dispatch attempt. Once dispatch is attempted, that occurrence is consumed even if the outcome is uncertain. No automatic retry is allowed. A new attempt requires a newly observed assistant response.

### 6. Parser result for trailing prose (V09)

A confirmed response containing a command token followed by trailing prose returns `REJECTED`. This intentionally changes v1.1's `NO_COMMAND` expectation: the input is malformed command-like content, not an ordinary response.

### 7. V10 attached-command result

A confirmed command attached directly to body text without the required whitespace separation returns `REJECTED`. It is malformed command-like content, not an ordinary response. This is explicit and consistent with the V09 result.

### 8. V24 pause precondition

V24 applies only while pause is inactive. If pause is active, V11 takes precedence and all command actions are suppressed.

### 9. Historical contract preservation

v1.0 and v1.1 remain unchanged as historical documents. v1.2 is a new revision and records the decisions above.

## Consequences and implementation requirements

- Producers need complete-snapshot tracking, positive Stop-control absence evidence, and a resettable five-second stability timer.
- The implementation must persist pause separately from Master and expose an explicit in-app Owner clearance control.
- The send switch must be explicit, persistent as appropriate to the app's settings model, and default OFF.
- Insertion and submission must be separate operations.
- Dispatch-attempt consumption must prevent automatic resend after uncertain outcomes.
- V09, V10, and V17-V28 require regression tests. Platform-specific tests must verify the observation evidence; JVM tests alone cannot establish Android or GPT Web conformance.
- This decision record and v1.2 define protocol intent only. They do not assert that the current branch, PR #46, or any APK implements these requirements.
