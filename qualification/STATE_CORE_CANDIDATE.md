# Shouter State-Core Candidate — Qualification Evidence

Status: **QUALIFICATION EVIDENCE ONLY**. This candidate is not wired into the application and is not a production task.

## Owner contract represented

- Master Shouter ON/OFF. Master OFF suppresses observation-driven actions, notifications, composer insertion and Auto Follow.
- Auto Follow has an independent ON/OFF preference. Master OFF overrides it.
- Commands use the literal // prefix immediately before the command name.
- //Shouter-NotifyButContinue (text) requests a notification containing exactly the parenthesized payload and leaves master ON.
- //Shouter-NotifyOwner (text) requests the payload notification first, then turns master OFF.
- //Shouter-ImDeactivating requests insertion of exactly "Wake up and read".
- No response-completion or generation-finality prerequisite.
- No inferred Send, draft replacement or focus behavior.

## Candidate grammar under review

The parser candidate currently accepts a command on its own final nonblank line. This is a provisional conservative placement rule, not a confirmed Owner requirement. A notification payload must be nonblank and enclosed in one balanced outer pair of parentheses. Inner parentheses are preserved as payload text and must balance; unmatched closing/opening delimiters and trailing text after a closed payload are rejected. Unknown or malformed //Shouter- lines are rejected; ordinary text and non-final command-like lines produce no command.

**Open Owner decision: command placement.** The Owner specified that commands begin with literal // immediately before the command name and gave examples, but did not explicitly specify the allowed position within the designated assistant message. These are the concrete alternatives submitted for decision:
- **A — Standalone final line (current provisional parser):** command must occupy the final nonblank line of the assistant message; preceding explanatory text is allowed.
- **B — Standalone line anywhere:** command must occupy a complete line, but may be followed by additional assistant text.
- **C — Inline occurrence:** command may be recognized anywhere in the designated assistant-message text when the literal // directly precedes the command name, including within a line.

Until the Owner selects a rule, retain A only as an unapproved conservative qualification assumption. Do not silently promote it to product grammar. No response-completion or generation-finality signal is required.

## State/effect contract

- Auto Follow active iff masterEnabled && autoFollowEnabled.
- Turning master OFF preserves the Auto Follow preference but disables its effect.
- Turning master ON restores the saved Auto Follow preference.
- NotifyButContinue emits only NotifyOwner(payload) and leaves state unchanged.
- NotifyOwner emits NotifyOwner(payload) before MasterStateChanged(false).
- ImDeactivating emits InsertComposerText("Wake up and read"), then FollowComposerAfterInsertion only when Auto Follow is active.
- When master is OFF, every command yields no effects and is marked suppressed.

## Deterministic acceptance vectors

1. Parse all three exact examples and extract exact notification bodies.
2. Preserve nested parentheses in payload text.
3. Ordinary text, quoted inline mentions and non-final command-like lines do not execute.
4. Missing/blank/malformed payload and unknown prefixed commands are rejected.
5. NotifyButContinue notifies and leaves master ON.
6. NotifyOwner notification effect precedes master OFF.
7. Master OFF suppresses all three command actions.
8. Auto Follow can be disabled independently; master OFF overrides it; manual master ON restores the stored Auto Follow preference.
9. ImDeactivating inserts the exact string and follows the composer only when Auto Follow is active.

## Boundaries and verification

- Pure Kotlin model and JVM tests only.
- No Android/Chrome adapter, notification transport, composer mutation, permissions, device install, live application interaction, submission, CI configuration change, merge or release.
- This candidate does not alter the accepted T-002 implementation.
- Exact-head CI is required to establish compilation and deterministic JVM test results. Such CI does not establish platform integration or product acceptance.
- Promotion, task assignment/acknowledgement and explicit task-start remain separate HEI gates.

CI note: this qualification branch is included in the repository's existing hei-pilot-002 push workflow filter.
