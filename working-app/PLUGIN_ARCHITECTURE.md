# Plugin architecture

This Android application is an isolated copy of the working Shouter baseline.

## Gradle modules

- `app`: Android UI, accessibility service, and plugin registry.
- `core`: shared command parsing, UUID handling, notifications/diagnostics, auto-follow, and context-window recovery.
- `plugin-gpt-android`: ChatGPT Android app profile.
- `plugin-gpt-web`: ChatGPT in Chrome profile.

The two target plugins are compiled into the APK as independent Gradle library modules. The registry enables or disables each plugin separately at runtime. Disabling a plugin prevents the accessibility service from processing its package.

To physically exclude a plugin from a future APK, remove its module from `settings.gradle.kts`, remove its app dependency, and remove its registry entry. That is a source/build change and requires a new APK.

## Preserved behavior

The code moved into `core` was copied from the working Shouter baseline. The app-specific profile implementations remain based on the original profile logic. The context-window-full recovery flow remains in shared core code, including the New Chat action, three-second wait, continuation-banner check, bounded polling, and guarded retry.

A successful CI build verifies compilation and automated tests. It does not replace testing the actual accessibility interactions on the Samsung tablet.
