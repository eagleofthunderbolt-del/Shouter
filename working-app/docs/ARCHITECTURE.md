# Shouter Architecture

Keep it small: one Android Accessibility Service, two app profiles, and shared command logic.

```text
ChatGPT Android ─┐
                 ├─> One Accessibility Service
ChatGPT in Chrome┘             |
                               v
                       App profile selected
                               |
                               v
                      Shared command logic
                               |
                               v
                    Action through same profile
                               |
                               v
                    Same app that sent command
```

## What each part does

- **Accessibility Service:** observes supported app windows and reads their accessible UI trees.
- **App profile:** recognizes its target app, finds commands, and enters and sends text in that app.
- **Shared command logic:** parses commands, handles UUIDs, sends notifications, and chooses the required action.

The profile that finds a command is also used to perform the action. A command found in ChatGPT Web must be answered in ChatGPT Web, not in the native ChatGPT app. The originating window ID is retained for the action.

## Targets

- GPT Android: `com.openai.chatgpt`
- GPT Web in Android Chrome: `com.android.chrome`

Both targets use the same Android Accessibility Service. No Chrome extension is used. The service inspects available accessibility windows rather than relying only on the focused window, so it can observe both apps during split-screen when Android exposes both windows.

## Command behavior

| Command | Behavior |
| --- | --- |
| `//Shouter-ImDeactivating` | Insert and send `Wake up and read` in the originating app. |
| `//Shouter-NotifyButContinue (message)` | Notify the user, then insert and send `Wake up and read` in the originating app. Keep Shouter enabled. |
| `//Shouter-NotifyOwner (message)` | Notify the user, then disable Shouter. |

Each separate command has a fresh UUID v4. Repeated observations of the same ID are ignored. Different IDs are handled separately, even if the command text is otherwise identical.

## Execution rule

A command UUID is attempted once per Accessibility Service session. Shouter records whether the action was accepted or failed. It does not automatically retry, open a new chat, or run delayed recovery logic. This keeps command execution predictable and prevents repeated scans from sending the same command again.

## Current limits

This is an initial implementation. The generic accessibility reader and composer/sender routine have not been verified against either ChatGPT interface. Chrome may expose webpage content and controls differently from the native app. The first device test should be the native ChatGPT Android app; Chrome should be tested afterward.
