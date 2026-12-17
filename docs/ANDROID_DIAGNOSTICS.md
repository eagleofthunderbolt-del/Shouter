# Android command observation and emulator verification

## Current implementation

The diagnostic AccessibilityService uses a narrow, single-node text path:

- It is package-filtered to exactly `com.openai.chatgpt` and `com.android.chrome`.
- It subscribes to `TYPE_WINDOW_CONTENT_CHANGED` and `TYPE_VIEW_TEXT_CHANGED` events.
- For `TYPE_WINDOW_CONTENT_CHANGED`, it proceeds only when `CONTENT_CHANGE_TYPE_TEXT` is present.
- After master and disclosure gates pass, it first reads only `event.source.text`. If that source is available, confirmed non-editable, and has null text on either supported event type, it may use exactly one item from that same event's `text` list. A missing source is always rejected.
- Multiple event text items are treated as ambiguous and rejected; Shouter never joins fragments. This avoids reading composer/input text from editable fields.
- For command recognition it does not inspect sibling or child nodes, walk a hierarchy, inspect window titles, or combine text across events. The `ImDeactivating` effect separately obtains the active window root only to locate the currently focused input with `findFocus(FOCUS_INPUT)`; it does not traverse children or siblings.
- Source-node handles are released immediately after reading.
- A process-local monotonic rate limiter permits at most one eligible event every 50 ms (up to 20 per second), checked before `event.source` is obtained. Events inside the interval are dropped and counted; this remains a possible source of missed commands during bursts.
- Android's `notificationTimeout` is set to 50 ms to reduce platform-side batching. The application limiter is a separate hard cap, not a guarantee that Android will deliver one event per interval.
- Source text is bounded to 100,000 characters and passed directly to the shared `ShouterCommandParser`.
- Recognized `ImDeactivating` commands are passed with their `CommandOrigin` to the effect coordinator. The Android composer adapter targets only the focused input in the same package as the command event.
- The adapter requires the target to be editable, focused, and empty. It reads only `target.text.length` to avoid overwriting an existing draft; it never converts, logs, or retains the existing input text. A null/unreadable text value is rejected.
- For an empty target it requests `ACTION_SET_TEXT` with exactly `Wake up and read`. This is a text insertion request only; it never invokes a send/submit action. If no eligible focused input exists, the insertion is rejected.
- The latest 100 eligible observations are retained in a process-local in-memory ring buffer.
- Each observation includes app package, event type, content-change flags, timestamp, observed event/source text (first 100,000 characters maximum), whether that text was truncated, and parser outcome (`NO_COMMAND`, `REJECTED`, `RECOGNIZED`, or a source/rate-limit status).
- Rate-limited events are recorded with an explicit skipped status; their source text is not read.
- Copy diagnostics includes the observed text. It can therefore contain private page or conversation content and should be shared carefully.
- Clear history erases both observations and counters. The log is not written to disk or transmitted.

Master Shouter and affirmative Accessibility disclosure consent must both be enabled before the service inspects event metadata or obtains a source node. Fresh-install master and consent defaults remain OFF. The accessibility disclosure is versioned; acceptance of older disclosures is invalidated whenever the observation or composer-access scope changes. On upgrade, Master becomes effectively OFF until the Owner accepts the revised disclosure and separately turns Master ON. Accepting the revised disclosure itself always writes Master OFF. The service is never enabled automatically; the Owner must manually enable it in Android Accessibility Settings.

The diagnostic report is now an observation record, not merely a counter dump. Each retained entry says what app/event was received, what text was exposed by that one source node, and what the parser concluded. Entries are bounded to the most recent 100, with source text capped at 100,000 characters each. A truncated entry is explicitly marked. Events skipped by the rate limiter show that source text was not read. Copying diagnostics deliberately exports the observed text to the clipboard, so the report may contain private page or conversation content. Clear history removes all entries and counters.

The Android platform distinguishes `TYPE_VIEW_TEXT_CHANGED` from `TYPE_WINDOW_CONTENT_CHANGED`. Shouter supports both but remains single-event: source-node text is preferred; when source text is unavailable on either supported event type, and only after confirming the source node is non-editable, the service may read exactly one event text item. It does not read a subtree or concatenate multiple event items.

A command is recognized only if its complete `//Shouter-...` command line appears at column zero in the text of that one changed node. If the ChatGPT app emits a fragment, no source text, or a command split across nodes/events, Shouter will not reconstruct it. This is intentional.

## Automated coverage

The `android_emulator` GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

```bash
gradle connectedDebugAndroidTest
```

The instrumentation suite verifies:

- AccessibilityService registration behind `android.permission.BIND_ACCESSIBILITY_SERVICE`.
- Event subscription includes `TYPE_WINDOW_CONTENT_CHANGED` and `TYPE_VIEW_TEXT_CHANGED`.
- `canRetrieveWindowContent=true` is required only to read the event's single source node.
- `canRequestFilterKeyEvents=false`.
- The package allowlist contains exactly `com.openai.chatgpt` and `com.android.chrome`.
- The Owner controls Activity launches in the emulator.
- The service manifest allowlist contains exactly ChatGPT and Chrome.
- The Clear history control resets all process-local diagnostic counters and observation entries.
- Observation logging retains the latest 100 event/source text records, truncates text at 100,000 characters, and copies observed text into the diagnostics clipboard report.
- Fresh-install master and disclosure consent are OFF; Auto Follow is unconfigured.
- Master cannot be enabled before current-version consent; revoking consent turns master OFF.
- Old counters-only consent is invalidated; accepting the revised disclosure does not reactivate Master.
- Auto Follow requires an explicit ON/OFF choice and persists both values.

JVM tests verify the single-source-text bridge, package/event/content-change filtering, master/consent gating, the additional view-text event type, missing and oversized source text, exact parser behavior, origin propagation, origin-aware composer dispatch, and fail-closed composer eligibility for app identity, focus, editability, and empty text. They use synthetic text values, not the live ChatGPT app.

## Run locally

Install Android Studio and the Android SDK, create an API 35 x86_64 emulator, start it, and verify that ADB sees it:

```bash
adb devices -l
```

From the repository root:

```bash
gradle testDebugUnitTest assembleDebug
gradle connectedDebugAndroidTest
```

For service lifecycle diagnostics without printing conversation content:

```bash
adb logcat -c
adb shell am start -n org.hei.shouter.pilot/org.hei.shouter.MainActivity
adb logcat -d -s AndroidRuntime ActivityTaskManager
```

Never add event text, node text, window titles, screenshots, or notification payloads to Logcat or CI artifacts.

## Manual service check

Only on a dedicated test emulator/device, and only with the Owner's explicit choice:

1. Install the uniquely named Shouter Pilot APK. Debug builds use the isolated application ID `org.hei.shouter.pilot` and a CI-cached debug signing key so later pilot builds can update the same installation.
2. Launch Shouter and read the single-node disclosure.
3. Keep master OFF and verify that matching text-change events are ignored.
4. Accept the disclosure and enable master.
5. Manually enable the service in Android Accessibility Settings.
6. Open ChatGPT and observe whether text-change events expose a complete command line in one source node.
7. Copy diagnostics and inspect the actual source-node text and parser result. On a dedicated test device, verify that `ImDeactivating` inserts `Wake up and read` only into an empty, focused input in the same app; verify a non-empty draft is left untouched and no send occurs.
8. Turn master OFF and verify that further source/event text is not read.
9. Disable the service in Android Settings after the test.

Do not enable the service on a personal device as part of unattended CI.

## What this does not prove

- It does not prove the ChatGPT Android app emits a complete assistant message as the text of one changed accessibility node.
- It does not prove message rendering triggers `CONTENT_CHANGE_TYPE_TEXT` rather than subtree-only changes.
- It does not identify author/message boundaries or reconstruct content across nodes/events.
- It does not establish duplicate-event behavior or event timing on a real ChatGPT build. The 50 ms application cap can still drop a command-bearing event if it arrives inside the previous event's interval.
- It does not connect real notification delivery or Auto Follow. Composer insertion is implemented but has not yet been validated against the live ChatGPT or Chrome apps.
- It does not prove physical-device, split-screen, or background-process acceptance.

The next validation questions are deliberately small: does ChatGPT expose the complete column-zero `//Shouter-...` command line as the text of one changed source node, and does its focused composer expose a usable empty editable input? If not, stop and reassess; do not silently broaden command recognition to whole-window traversal.
