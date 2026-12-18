# Android command recognition and focused composer insertion

## Current implementation

Shouter recognizes explicit commands from ChatGPT Android (com.openai.chatgpt) and Chrome (com.android.chrome).

- It listens for TYPE_WINDOW_CONTENT_CHANGED with the text-change flag and TYPE_VIEW_TEXT_CHANGED.
- For each eligible event, it reads the text of that event's source node. If source text is unavailable, it parses each text item supplied by that same event independently.
- It does not inspect editable state during command recognition. It does not traverse child nodes or siblings, join event text items, combine separate events, reconstruct conversations, or capture screenshots.
- Event text is parser input only and is discarded after processing. Diagnostic history stores event metadata and parser outcomes, never message text.
- The parser requires a complete active command line at column zero in one source-node value or one event text item. Items are never joined. If one event contains multiple different recognized commands, that event is rejected as ambiguous.
- A process-local 50 ms rate limiter bounds parser work. It may drop events during bursts; it does not guarantee delivery of every command. Android notificationTimeout is also 50 ms; Android may still batch or omit events.
- Master and current Accessibility disclosure consent must both be enabled. Fresh-install defaults remain OFF. The Owner manually enables the Accessibility service in Android Settings.

## ImDeactivating insertion

Only a recognized Shouter-ImDeactivating command requests a composer effect.

- Android's active window root is used only to locate the focused input with findFocus(FOCUS_INPUT); there is no child/sibling traversal.
- The root and focused input must belong to the same app package that emitted the command.
- The focused input must be editable, focused, and have a readable text length of exactly zero. Shouter reads the length only; it does not convert, log, or retain the existing composer text.
- Shouter requests ACTION_SET_TEXT with exactly: Wake up and read.
- A non-empty, unreadable, unfocused, non-editable, or wrong-app target is rejected. Existing drafts are never overwritten.
- There is no Send click, Enter key, submit, or form action. An accepted Accessibility action is evidence that the platform accepted the insertion request, not proof that the text was visibly rendered.
- NotifyOwner and NotifyButContinue remain recognition-only. Notifications and Auto Follow are not connected.

## Diagnostics

The latest 100 event observations are retained in process memory. Each entry contains app package, event type, content-change flags, timestamp, and parser/effect outcome. Message text is never retained in diagnostic history, written to disk, or transmitted.

Copy diagnostics exports metadata and outcomes only. Clear history erases observations and counters.

## Automated coverage

The android_emulator GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

    gradle connectedDebugAndroidTest

Instrumentation and JVM tests cover:

- AccessibilityService registration, event subscriptions, package allowlist, and Owner controls.
- Master/disclosure gating, fresh-install OFF defaults, and invalidation of older disclosure consent.
- Independent event-text-item parsing, including multiple items without joining, plus empty and unsupported-event rejection.
- Exact command parsing, package/event filtering, and command-origin propagation.
- Focused composer eligibility: same originating package, editable, focused, empty, and readable input only.
- Effect-coordinator routing of the exact activation text, with no send/submit operation.
- Bounded text-free diagnostics and clear-history behavior.

Synthetic tests do not prove how a live ChatGPT app exposes its focused composer or whether its Accessibility implementation accepts ACTION_SET_TEXT.

## Manual service check

Only on the dedicated test tablet, after the Owner reviews and accepts the updated disclosure:

1. Install the new Shouter Pilot APK (package org.hei.shouter.pilot).
2. Review Accessibility disclosure version 8. Accept it only if comfortable with the expanded focused-input scope.
3. Turn Master ON and manually ensure the Accessibility service is enabled in Android Settings.
4. Open ChatGPT Android and ensure its composer is focused and empty.
5. Send the exact command line: //Shouter-ImDeactivating
6. Check whether Wake up and read appears in the composer. It must not be sent.
7. Copy diagnostics and check for COMPOSER_INSERTION: ACCEPTED, REJECTED, or FAILED.
8. Repeat with a non-empty draft to confirm Shouter refuses to overwrite it.

Do not enable Accessibility on any device without the Owner's explicit choice.

## What this does not prove

- It does not prove insertion works in every ChatGPT or Chrome app version or layout.
- It does not prove that ACTION_SET_TEXT acceptance always means visible rendered text.
- It does not prove physical-device, split-screen, or background-process behavior.
- It does not connect notification delivery or Auto Follow.
