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
- Collects visible assistant-role DOM text using the current `data-message-author-role="assistant"` attribute.
- Debounces DOM changes and caps each transient aggregate capture at 20,000 characters.
- The current candidate aggregates multiple assistant message nodes; it does not yet isolate one designated assistant message or prove that its text snapshot is fully captured.
- The extension worker discards response text and retains only a capture length and observation timestamp in memory.
- The candidate is not connected to the amended T-002 command ingress and does not execute Shouter commands, insert into the composer, submit messages, or connect to Android/native ingress.
- DOM structure is not a stable public API. Selector changes may stop observation and require maintenance.
- The extension is a development observer, not a qualified GPT Web adapter or accepted product release.

**Command recognition does not require proof that ChatGPT generation or the whole response has completed.** The future producer must instead establish the intended ChatGPT surface, one designated assistant-authored message, and whether the current message-text snapshot was fully captured or clipped/truncated/ambiguous. A mutation debounce is only an observation scheduling detail; it is not a generation-completion signal or a command-recognition gate.

This candidate does not yet provide the required per-message scope/capture evidence and must remain disconnected from command execution until TC-005 is separately qualified, promoted, assigned and started under HEI.
