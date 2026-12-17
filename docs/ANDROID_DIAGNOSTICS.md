# Android diagnostics and emulator validation

## Automated coverage

The `android_emulator` GitHub Actions job boots an API 35 x86_64 Android Emulator and runs:

```bash
gradle connectedDebugAndroidTest
```

The instrumentation suite verifies:

- The diagnostic AccessibilityService is declared in the installed APK.
- The service is protected by `android.permission.BIND_ACCESSIBILITY_SERVICE`.
- Its metadata XML restricts events to `typeWindowStateChanged`.
- Its package filter is exactly `com.openai.chatgpt`.
- `canRetrieveWindowContent` and `canRequestFilterKeyEvents` are both false.
- The Owner controls Activity can launch in the emulator.
- The bounded capture adapter can read a synthetic Android accessibility node supplied directly by a test.
- The adapter releases its owned node idempotently; bounded traversal and child ownership remain covered by platform-neutral unit tests.
- The master switch cannot enable observation before consent is accepted.
- Revoking consent disables the master switch.
- Auto Follow remains unconfigured until an explicit ON or OFF selection, and both choices persist.

The adapter tests use only synthetic views created inside the Shouter test process. They do not inspect another app's UI or any real conversation. The tests do not enable the AccessibilityService or change Android settings. The adapter is not connected to the diagnostic service.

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

To inspect app process and service lifecycle diagnostics without collecting UI content:

```bash
adb logcat -c
adb shell am start -n org.hei.shouter/.MainActivity
adb logcat -d -s AndroidRuntime ActivityTaskManager
```

The current application intentionally does not emit conversation content to Logcat. Do not add event text, node text, window titles, or screenshots to diagnostic logs or CI artifacts.

## Manual service check (separate from automated tests)

Only on a dedicated test emulator/device, and only with the Owner's explicit choice:

1. Install the debug APK.
2. Launch Shouter and inspect the disclosure and master controls.
3. Keep the master OFF and verify that the service does not count matching events.
4. If testing the metadata observer, explicitly accept the disclosure, enable the master, and manually enable the service in Android Accessibility Settings.
5. Open ChatGPT and verify only the process-local matching-event counter changes.
6. Turn the master OFF, return to Shouter, and verify observation is gated again.
7. Disable the service in Android Settings after the test.

Never enable the service on a personal device as part of unattended CI. No automated test should toggle this protected system setting.

## What this does not prove

- It does not validate the AccessibilityService on a physical device or OEM-modified Android build.
- It does not prove that ChatGPT emits a useful or stable event stream.
- It does not inspect or identify the ChatGPT conversation subtree. The Android node adapter is tested only with synthetic in-process views and has no target-app selector.
- It does not establish message boundaries, event deduplication, or command provenance.
- It does not enable conversation capture, command parsing, notifications, or composer interaction.

Those capabilities remain disconnected until a controlled, explicitly authorized test establishes the actual accessibility-tree behavior and safe message-boundary strategy.
