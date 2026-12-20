# GPT Android Profile

Target: native ChatGPT Android app, package `com.openai.chatgpt`.

The profile runs inside Shouter's single Android Accessibility Service.

Initial behavior:
- Read accessible text from the active window.
- Parse visible Shouter command lines.
- Locate an editable composer.
- Set its text to `Wake up and read`.
- Locate a clickable Send/Submit control and activate it.

The current implementation uses generic accessibility-tree matching. It is not yet validated against the current ChatGPT Android interface. In particular, the composer and Send control selectors need real-device testing.

A command found in this profile must be acted on through this same profile.
