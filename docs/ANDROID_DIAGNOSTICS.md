# Android command observation and emulator verification

## Current implementation

The diagnostic AccessibilityService is deliberately narrow:

- It is package-filtered to `com.openai.chatgpt`.
- It subscribes only to `TYPE_VIEW_TEXT_CHANGED`.
- It reads only the single text value attached to an eligible event.
- The value is bounded to 100,000 characters and passed directly to the shared `ShouterCommandParser`.
- The parser recognises the current reserved command syntax and rejects malformed or ambiguous commands.
- The service does not call `getRootInActiveWindow()`, inspect `event.source`, obtain `AccessibilityNodeInfo`, walk a view tree, combine text across events, or persist/transmit text.
- The service records only process-local counts by recognized command type. Payload and response text are not retained.

Master Shouter and affirmative Accessibility disclosure consent must both be enabled before the service inspects event metadata or text. Fresh-install master and consent defaults remain OFF. The service is never enabled automatically; the Owner must manually enable it in Android Accessibility Settings.

This is a minimal event-text integration, not proof that ChatGPT emits a suitable complete text value for assistant messages. If the command is split across events, absent from the event payload, or exposed through another event type, this implementation will not recognize it. It intentionally does not reconstruct the conversation or inspect the UI tree to compensate.

## Automated coverage

The `android_emulator` GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

```bash
gradle connectedDebugAndroidTest
```

The instrumentation suite verifies:

- AccessibilityService registration behind `android.permission.BIND_ACCESSIBILITY_SERVICE`.
- Event subscription is exactly `TYPE_VIEW_TEXT_CHANGED`.
- `canRetrieveWindowContent=false` and `canRequestFilterKeyEvents=false`.
- The package filter is exactly `com.openai.chatgpt`.
- The Owner controls Activity launches in the emulator.
- Fresh-install master and disclosure consent are OFF; Auto Follow is unconfigured.
- Master cannot be enabled before consent; revoking consent turns master OFF.
- Auto Follow requires an explicit ON/OFF choice and persists both values.

JVM tests verify the text-only event bridge, package/event filtering, master/consent gating, single-value and size bounds, exact parser behavior, and no-action cases. They use synthetic text values, not the live ChatGPT app.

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
adb shell am start -n org.hei.shouter/.MainActivity
adb logcat -d -s AndroidRuntime ActivityTaskManager
```

Never add event text, node text, window titles, screenshots, or notification payloads to Logcat or CI artifacts.

## Manual service check

Only on a dedicated test emulator/device, and only with the Owner's explicit choice:

1. Install the debug APK.
2. Launch Shouter and read the updated disclosure.
3. Keep master OFF and verify that matching text events are ignored.
4. Accept the disclosure and enable master.
5. Manually enable the service in Android Accessibility Settings.
6. Open ChatGPT and observe whether text-change events carry a single complete command-bearing text value.
7. Verify that only command-type counters change; no notification or composer action is connected.
8. Turn master OFF and verify that further event text is ignored.
9. Disable the service in Android Settings after the test.

Do not enable the service on a personal device as part of unattended CI.

## What this does not prove

- It does not prove ChatGPT emits assistant-message text through `TYPE_VIEW_TEXT_CHANGED`.
- It does not prove that an event's text value is complete rather than a fragment.
- It does not identify author/message boundaries or reconstruct content across events.
- It does not establish duplicate-event behavior on a real ChatGPT build.
- It does not connect real notification delivery, composer insertion, or Auto Follow.
- It does not prove physical-device, split-screen, or background-process acceptance.

The next validation question is deliberately small: does the ChatGPT Android app expose the command line in one text-change event value? If not, stop and reassess the narrowest source; do not silently broaden to whole-window traversal.
