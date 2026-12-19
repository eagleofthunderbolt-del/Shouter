# GPT Web Profile in Android Chrome

Target: ChatGPT website opened in Google Chrome on Android, package `com.android.chrome`.

This is an Android Accessibility profile, not a Chrome extension. It runs inside the same Shouter Accessibility Service as the native ChatGPT profile.

Initial behavior:
- Read accessible text exposed by Chrome's active window.
- Parse visible Shouter command lines.
- Locate the ChatGPT webpage composer.
- Set its text to `Wake up and read`.
- Locate and activate the webpage Send control.

The current profile uses generic accessibility-tree matching. Chrome may expose webpage content and controls differently from the native ChatGPT app. This profile is not yet verified and must be tested on the target tablet.

A command found in Chrome must be acted on in Chrome, never in the native ChatGPT app.
