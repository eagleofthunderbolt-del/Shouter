# Android command recognition, send, and notifications

## Current implementation

Shouter recognizes explicit commands from ChatGPT Android (com.openai.chatgpt) and Chrome (com.android.chrome).

- It listens for all TYPE_WINDOW_CONTENT_CHANGED subtypes and TYPE_VIEW_TEXT_CHANGED. Posted chat messages may be announced as subtree or other content changes rather than the text-change subtype alone.
- For each eligible event, it reads the text of that event's source node only when the source is non-editable. Editable composer sources are ignored so a command is not executed while the Owner is still typing it. If the source is unavailable on TYPE_VIEW_TEXT_CHANGED, event text-item fallback is skipped because it cannot distinguish live composer text from posted content. For TYPE_WINDOW_CONTENT_CHANGED events, fallback text items are parsed independently when the source is unavailable.
- It checks only the changed source node's editable flag to prevent commands from being executed while they are being typed. It does not manually walk child/sibling nodes, join event text items, combine separate events, reconstruct conversations, or capture screenshots. For context-window recovery only, it performs two targeted text lookups in the active window for the exact labels "Context window full" and "New chat".
- For this development stage, the source-node text and each individual event text item are also retained in process memory with their observation. Each item is capped at 100,000 characters and marked if truncated. This is temporary diagnostic capture, not persistent storage.
- The parser requires a complete active command line at column zero in one source-node value or one event text item. Items are never joined. If one event contains multiple different recognized commands, that event is rejected as ambiguous.
- A process-local 50 ms rate limiter bounds parser work. It may drop events during bursts; it does not guarantee delivery of every command. Android notificationTimeout is also 50 ms; Android may still batch or omit events.
- Only the Master switch gates observation. Fresh-install Master defaults to OFF. The Owner manually enables the Accessibility service in Android Settings; Android's system permission remains mandatory.

## ImDeactivating: insert, then send

Only a recognized Shouter-ImDeactivating command requests a composer action.

- Android's active window root is used only to locate the focused input with findFocus(FOCUS_INPUT); there is no child/sibling traversal.
- The root and focused input must belong to the same app package that emitted the command.
- The focused input must be editable, focused, and have a readable text length of exactly zero. Shouter reads the length only; it does not convert, log, or retain the existing composer text.
- Shouter requests ACTION_SET_TEXT with exactly: Wake up and read.
- Only if ACTION_SET_TEXT reports success does Shouter invoke ACTION_IME_ENTER on that same focused input. This requests the app's IME editor action, normally Send for chat composers.
- It does not click arbitrary controls, synthesize key events, traverse the view tree, or target another app.
- A non-empty, unreadable, unfocused, non-editable, or wrong-app target is rejected and is never sent. Existing drafts are never overwritten.
- ACTION_IME_ENTER may be unsupported or handled differently by an app. Diagnostics distinguish SENT, SEND_FAILED, REJECTED, and FAILED. SENT means Android accepted the IME action request, not proof the remote service received or processed the message.
- On Android versions below API 30, the text can be inserted but automatic IME submission is reported as SEND_FAILED. The supported physical test device runs Android 12 (API 31).

## Context window full recovery

When an eligible ChatGPT Android or Chrome window exposes the exact visible text "Context window full", Shouter looks for the exact "New chat" label in that same event window. It clicks only when exactly one matching New chat node is itself clickable. It does not use screen coordinates, guess a button, or click when the target is missing or ambiguous. A successful click is attempted only once while that notice remains visible; the latch resets after the notice disappears. Diagnostics record every inspection outcome, including ROOT_UNAVAILABLE, WRONG_WINDOW, NOT_VISIBLE, BUTTON_NOT_UNIQUE, RETRY_DELAY, NEW_CHAT_CLICKED, CLICK_REJECTED, and FAILED.

Shouter uses Android's interactive-window access only to select the window that emitted the triggering event, including the correct app in split-screen. This is a targeted accessibility lookup for two labels, not conversation capture or general page reading. Master can be enabled directly in Shouter. Android still requires the Owner to enable the Accessibility service in system settings.

## Notifications

- NotifyOwner posts an Android notification using the validated parenthesized command payload, then turns Master OFF after every terminal notification outcome (posted, denied, failed, or exception). If notification permission is missing, the outcome is DENIED but Master still turns OFF.
- NotifyButContinue posts an Android notification using its validated payload and leaves Master ON.
- Notifications use the Shouter commands notification channel. The payload is capped at 2,000 characters for display.
- Android 13 and later require POST_NOTIFICATIONS permission. Shouter does not request this permission from its Accessibility service. The Owner can use the Enable notifications button in Shouter to grant it through Android's permission prompt or open app notification settings.
- A POSTED result means Android accepted the local notification request, not proof the Owner saw or read it.

## Diagnostics

The latest 1,000 event observations are retained in process memory. Each entry contains app package, event type, content-change flags, timestamp, parser/effect outcome, and any source text or event text items that were read. Each text item is capped at 100,000 characters. This can include private messages, page contents, or personal information. Copy diagnostics includes captured text, so inspect it carefully before sharing. Shouter does not write this diagnostic history to disk or transmit it. Clear history erases observations and counters; closing the process also clears the in-memory history.

## Automated coverage

The android_emulator GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

    gradle connectedDebugAndroidTest

Instrumentation and JVM tests cover:

- AccessibilityService registration, event subscriptions, package allowlist, and Owner controls.
- Master gating and fresh-install OFF defaults, with no in-app Accessibility consent gate.
- Independent event-text-item parsing, including multiple items without joining, plus empty and unsupported-event rejection.
- Exact command parsing across window-content-change subtypes, package/event filtering, and command-origin propagation.
- Focused composer eligibility: same originating package, editable, focused, empty, and readable input only.
- Effect-coordinator routing of the exact activation text and the SENT outcome.
- NotifyOwner disabling Master after posted, denied, failed, or thrown notification attempts.
- NotifyButContinue notification delivery without disabling Master.
- Bounded 1,000-entry diagnostic history, temporary captured-text retention, and clear-history behavior.

Synthetic tests do not prove how live ChatGPT or Chrome versions expose their focused composer, whether their IME action maps to Send, or whether a notification is visible on the physical device.

## Manual service check

Only on the dedicated test tablet:

1. Install the new Shouter Pilot APK (package org.hei.shouter.pilot).
2. Turn Master ON in Shouter and manually ensure the Accessibility service is enabled in Android Settings.
3. Use Enable notifications in Shouter and grant Android notification permission if prompted.
4. In ChatGPT Android, focus its empty composer and send the exact command line: //Shouter-ImDeactivating
5. Verify that Wake up and read is inserted and automatically submitted. Check the conversation to confirm whether the app accepted the send action.
6. Repeat in Chrome with a supported focused chat input.
7. Test NotifyButContinue and confirm a notification appears while Master stays ON.
8. Test NotifyOwner and confirm a notification attempt occurs and Master turns OFF.
9. Repeat ImDeactivating with a non-empty draft. Shouter must reject it and must not send anything.
10. In ChatGPT Android, show the Context window full state. Verify Shouter clicks the matching New chat control in that app window and diagnostics record CONTEXT_WINDOW_FULL: NEW_CHAT_CLICKED.
11. Repeat in Chrome. In split-screen, verify the app window that raised the event is the one reset; Shouter must not click the other pane's New chat control.
12. With the context-full notice absent, or with more than one matching clickable New chat control, verify Shouter does not click anything.

Do not enable Accessibility or notification permissions on any device without the Owner's explicit choice.

## What this does not prove

- It does not prove insertion and send work in every ChatGPT or Chrome app version or layout.
- It does not prove that Android accepting ACTION_IME_ENTER means a remote message was delivered.
- It does not prove physical-device, split-screen, or background-process behavior.
- It does not prove that every ChatGPT or Chrome layout exposes the context-full notice and New chat control as separate clickable accessibility nodes.
- It does not connect Auto Follow.
