# Shouter State-Core Candidate — Qualification Evidence

Status: **QUALIFICATION EVIDENCE ONLY**. This candidate is not wired into the application and is not a production task.

## Owner contract represented

- Master Shouter ON/OFF. Master OFF suppresses observation-driven actions, notifications, composer insertion and Auto Follow.
- Auto Follow has an independent ON/OFF preference. Master OFF overrides it.
- Commands use the literal // prefix immediately before the command name.
- Shouter inspects the conversation-content snapshot it receives directly; there is no separate author/source classification layer (Owner clarification, 2026-12-17).
- A command must occupy a complete standalone line at column zero anywhere in the conversation-content snapshot. Other conversation text may appear before or after it (Owner decision: Option B, 2026-12-17).
- //Shouter-NotifyButContinue (text) requests a notification containing exactly the parenthesized payload and leaves master ON.
- //Shouter-NotifyOwner (text) requests the payload notification first, then turns master OFF.
- //Shouter-ImDeactivating requests insertion of exactly "Wake up and read".
- No response-completion or generation-finality prerequisite.
- No inferred Send, draft replacement or focus behavior.

## Candidate grammar

The parser recognizes exactly one command line in a conversation-content snapshot. The command must occupy the complete line at column zero, with no leading or trailing non-command text on that line; other conversation text may precede or follow it. Inline mentions embedded in prose are not commands. Multiple command lines in one message are rejected as ambiguous.

A notification payload must be nonblank and enclosed in one balanced outer pair of parentheses. Inner parentheses are preserved as payload text and must balance; unmatched closing/opening delimiters, multiple top-level parenthesized groups and trailing text after a closed payload are rejected. Unknown or malformed //Shouter- lines are rejected. No response-completion or generation-finality signal is required.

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
2. Recognize command lines with assistant text both before and after the command.
3. Preserve nested parentheses in payload text.
4. Ordinary text, quoted inline mentions and indented command-like lines do not execute.
5. Multiple command lines in one message are rejected as ambiguous.
6. Missing/blank/malformed payload and unknown prefixed commands are rejected.
7. NotifyButContinue notifies and leaves master ON.
8. NotifyOwner notification effect precedes master OFF.
9. Master OFF suppresses all three command actions.
10. Auto Follow can be disabled independently; master OFF overrides it; manual master ON restores the stored Auto Follow preference.
11. ImDeactivating inserts the exact string and follows the composer only when Auto Follow is active.

## Boundaries and verification

- Pure Kotlin model and JVM tests only.
- No Android/Chrome adapter, notification transport, composer mutation, permissions, device install, live application interaction, submission, CI configuration change, merge or release.
- This candidate does not alter the accepted T-002 implementation.
- Exact-head CI is required to establish compilation and deterministic JVM test results. Such CI does not establish platform integration or product acceptance.
- Promotion, task assignment/acknowledgement and explicit task-start remain separate HEI gates.

CI note: the fast core workflow runs on pushes and pull requests targeting main or hei-pilot-002/**. The separate Android integration workflow always provides an android-integration check on those events and runs emulator instrumentation for Android-affecting paths or manual dispatch. See qualification/CI_SPLIT.md for the path boundary, trigger matrix, branch-protection requirement and base-branch bootstrap limitation.
