# Android command recognition and emulator verification

## Current implementation

Shouter is a command recognizer, not a conversation reader or UI automation agent.

- Accessibility events are limited to ChatGPT (com.openai.chatgpt) and Chrome (com.android.chrome).
- It listens for TYPE_WINDOW_CONTENT_CHANGED with the text-change flag and TYPE_VIEW_TEXT_CHANGED.
- For each eligible event, it reads the text of that event's source node. If source text is unavailable, it parses each text item supplied by that same event independently.
- There is no editable-state check. Shouter does not inspect, read, or modify the composer.
- It does not traverse child nodes or siblings, inspect a window tree, join event text items, combine separate events, or capture screenshots.
- The event text is passed directly to the shared command parser in memory and then discarded. Diagnostic history stores event metadata and parser outcomes only, never message text.
- The parser requires a complete active command line at column zero in one source-node value or one event text item. Event text items are parsed independently and never joined. If one event contains multiple different recognized commands, that event is rejected as ambiguous.
- A process-local 50 ms rate limiter bounds parser work. It can still drop an event during a burst; it is not a guarantee that every command is delivered.
- Android's notificationTimeout is 50 ms. Android may still batch or omit events.
- Master Shouter and current Accessibility disclosure consent must both be enabled. Fresh-install defaults remain OFF. The Owner must manually enable the Accessibility service in Android Settings.
- This build recognizes commands only. Notifications, composer interaction, message submission, and Auto Follow are not connected.

## Diagnostics

The latest 100 event observations are retained in process memory. Each entry contains the app package, event type, content-change flags, timestamp, and parser outcome. Message text is never retained in diagnostic history, written to disk, or transmitted.

Copy diagnostics exports event metadata and parser outcomes, not the observed message content. Clear history erases observations and counters.

## Automated coverage

The android_emulator GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

    gradle connectedDebugAndroidTest

Instrumentation and JVM tests cover:

- AccessibilityService registration, event subscriptions, package allowlist, and Owner controls.
- Master and disclosure gating, including fresh-install OFF defaults and invalidation of older disclosure consent.
- Independent event-text-item parsing for both supported event types, including multiple items without joining, plus empty and unsupported-event rejection.
- Exact command parsing, package/event filtering, and command-origin propagation.
- Bounded diagnostics, parser-result reporting, and the guarantee that message text is not retained.
- Clear-history behavior and pilot package identity.

Synthetic tests do not prove how a live ChatGPT app exposes its rendered assistant response.

## Manual service check

Only on a dedicated test emulator/device, and only with the Owner's explicit choice:

1. Install the uniquely named Shouter Pilot APK (org.hei.shouter.pilot).
2. Launch Shouter and review the current Accessibility disclosure.
3. Accept the disclosure and enable Master.
4. Manually enable the service in Android Accessibility Settings.
5. Open ChatGPT and display a response containing one complete command line at column zero.
6. Copy diagnostics and check whether the event was observed and whether the parser recognized the command. The report will not include message text.
7. Turn Master OFF and disable the service in Android Settings after the test.

Do not enable the service on a personal device as part of unattended CI.

## What this does not prove

- It does not prove the ChatGPT Android app emits a complete assistant response or command line in one source node or one event text item.
- It does not prove every rendered response triggers one of the subscribed event types.
- It does not identify author/message boundaries or reconstruct content across nodes/events.
- It does not establish duplicate-event behavior or event timing on a real ChatGPT build.
- It does not prove physical-device, split-screen, or background-process behavior.
