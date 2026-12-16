# Shouter for ChatGPT Web (development build)

This Manifest V3 extension is an opt-in, read-only observer for `https://chatgpt.com`.

## Load locally

1. Open `chrome://extensions`.
2. Enable Developer mode.
3. Choose **Load unpacked**.
4. Select this `chrome-extension` directory.
5. Open or reload `https://chatgpt.com`.
6. Open the Shouter extension popup and choose **Start**.

Choose **Stop** to disconnect the page observer.

## Current behavior and limits

- Runs only on the ChatGPT web origin.
- Observes visible assistant message DOM nodes using the current `data-message-author-role="assistant"` attribute.
- Debounces DOM changes and caps each transient capture at 20,000 characters.
- The extension worker discards response text and retains only a capture length and observation timestamp in memory.
- Every observation is explicitly marked `responseCompletion=AMBIGUOUS` and `terminalFinality=AMBIGUOUS`.
- It does not execute Shouter commands, insert into the composer, submit messages, or connect to Android/native ingress.
- DOM structure is not a stable public API. Selector changes may stop observation and require maintenance.
- The extension is a development observer, not a qualified GPT Web adapter or accepted product release.

A browser mutation, quiet period, disappearance of a Stop control, or visible final-looking text is not proof of response completion or terminal-command finality. The extension therefore fails closed.
