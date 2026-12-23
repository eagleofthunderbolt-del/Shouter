# Shouter Target Capability Audit: ChatGPT Android + ChatGPT Web in Chrome

**Date:** 2026-12-17  
**Disposition:** Research finding only. Suggestion remains unadopted. No implementation or testing authorization.

## Scope

The two intended surfaces are:
1. Official ChatGPT Android app: Android package identifier `com.openai.chatgpt`.
2. ChatGPT web at `https://chatgpt.com`, opened in Chrome on Android.

This audit distinguishes publicly documented capabilities from device-specific behavior that has not been tested on the user's tablet.

## Findings

### A. ChatGPT Android app

**Confirmed from public sources**
- The official Google Play listing identifies the app as ChatGPT by OpenAI and uses package ID `com.openai.chatgpt`.
- OpenAI documents mobile push notifications for scheduled tasks created in a supported ChatGPT mobile app, after notification permission is granted.
- This documents a notification path for supported scheduled-task events. It does not document a general notification for every ordinary chat response completion, nor a public third-party command/reply API.

Sources:
- https://play.google.com/store/apps/details?id=com.openai.chatgpt
- https://help.openai.com/en/articles/10291617-scheduled-tasks-in-chatgpt

**Not established**
- Whether the installed ChatGPT Android app currently posts a notification when a normal response completes.
- Whether such a notification exposes a reply action, RemoteInput, or any actionable PendingIntent that Shouter could invoke.
- Whether the notification content is sufficient to distinguish a completed response from a task notification, an error, or another event.
- Whether notification behavior varies by app version, account, notification settings, Android version, or device vendor.

**Audit conclusion:** NotificationListenerService is a plausible observation mechanism, but target-specific event availability and actionable controls are unverified. Do not design around an assumed reply action or a guaranteed completion notification.

### B. ChatGPT web in Chrome on Android

**Confirmed from public sources**
- Chrome on Android supports website notification permissions and can display notifications from sites that request permission and are allowed.
- Chrome can revoke notification permissions for sites that have not been visited for a while.
- OpenAI's scheduled-task documentation distinguishes browser notifications from mobile push: it describes browser permission prompts separately and says mobile push notifications require creating the task in a supported ChatGPT mobile app.

Sources:
- https://support.google.com/chrome/answer/3220216
- https://help.openai.com/en/articles/10291617-scheduled-tasks-in-chatgpt

**Not established**
- Whether ChatGPT web currently requests or uses web push notifications on Chrome for Android.
- Whether ordinary response completion triggers a browser notification on Android Chrome.
- Whether a notification contains a supported reply action or a stable command payload.
- Whether ChatGPT web exposes any supported URL scheme, intent, or public third-party API for submitting prompts or reading completion state.

**Audit conclusion:** Chrome's general website-notification capability is not evidence that ChatGPT web uses it for response-completion events. No reliable ChatGPT-web completion notification or command endpoint is established by the public documentation reviewed.

### C. UI automation as a fallback

If neither surface exposes a usable notification or documented command endpoint, Shouter may be able to interact with the foreground UI through Android Accessibility, subject to user-granted permission and actual node availability.

However:
- A successful gesture dispatch proves only that Android dispatched a gesture.
- A successful text insertion does not prove that the correct conversation received it.
- A tap on Send does not prove the message was accepted by the service.
- A visible answer does not by itself prove it belongs to the most recent Shouter command.

The two surfaces need separate selectors and independent evidence checks. Web DOM/accessibility structure can change independently of the native app UI. A target app update, responsive layout, keyboard, loading overlay, or browser tab change can invalidate selectors.

### D. Target-specific capability matrix

| Capability | ChatGPT Android | ChatGPT web in Chrome Android |
|---|---|---|
| Stable app/surface identity | Package ID publicly identifiable | Domain identifiable; Chrome package/device installation not verified |
| Publicly documented mobile completion push | Scheduled-task notifications only | Not established; OpenAI says mobile push requires supported mobile app |
| Ordinary chat completion notification | Not established | Not established |
| Notification reply action | Not established | Not established |
| Public third-party prompt-submit API | Not established | Not established |
| Foreground UI automation candidate | Android Accessibility | Android Accessibility against Chrome's rendered page |
| Submission proof from dispatch alone | No | No |
| Completion proof from dispatch alone | No | No |

"Not established" means no sufficient public evidence was found; it does not prove the capability is technically impossible.

## On-device verification required

Public documentation cannot reveal the notification actions or accessibility tree of the user's installed app versions. These checks require the actual Android tablet and current versions.

### Test 1 — Native app notifications
1. Enable ChatGPT notifications in Android settings.
2. Open the ChatGPT Android app and send a harmless test prompt.
3. Let the response finish with the app foregrounded, then repeat with the app backgrounded.
4. Inspect the resulting notification: package, title/text, category/channel, actions, PendingIntent presence, and RemoteInput availability.
5. Repeat with a scheduled-task notification only if the feature is available, and keep it separate from ordinary chat completion.

Record whether each event exists. Do not assume that task notifications and ordinary response notifications are interchangeable.

### Test 2 — Chrome web notifications
1. Open `https://chatgpt.com` in Chrome Android.
2. Inspect Site controls → Permissions → Notifications.
3. If ChatGPT itself requests notification permission, record whether permission is granted. Do not infer support merely because Chrome permits website notifications.
4. Send a harmless test prompt and wait for completion with the tab foregrounded, then backgrounded.
5. Observe whether a Chrome-originated notification appears and whether it is attributable to that exact response.

No notification after a test means only that the tested configuration did not produce one; repeat under controlled settings before making a general claim.

### Test 3 — Accessibility surface
For each target separately, capture a privacy-filtered accessibility hierarchy while:
- idle at the composer;
- text is entered but not submitted;
- generation is active;
- generation has completed;
- an error or confirmation is visible.

Record package/window identity, stable labels or resource identifiers, editable-node availability, Send control state, Stop control state, and response-region boundaries. Do not store raw conversation text in ordinary diagnostics.

### Test 4 — End-to-end evidence
Use a unique harmless test token in each prompt. Verify in order:
1. Correct target surface is foregrounded.
2. Correct composer receives the token.
3. Send action is invoked.
4. The submitted user message containing that token becomes visible in the correct conversation.
5. A new response appears after submission.
6. The response is no longer actively generating.

If any transition cannot be observed, mark the result UNKNOWN. Never treat a dispatched tap as proof of submission or completion.

## Engineering recommendation for a later authorized experiment

Use a dual-adapter design only if the on-device audit confirms that both surfaces can be distinguished and controlled:
- Native adapter: ChatGPT package identity + Accessibility, with NotificationListenerService as an optional observation source, not a required completion signal.
- Chrome adapter: Chrome package/window + verified ChatGPT origin and foreground page accessibility, with website notifications treated as optional and unverified.
- Shared minimal event journal: stable command ID, target surface, state transitions, timestamps, attempt count, and evidence references. Avoid retaining conversation text by default.
- Shared status vocabulary: `OBSERVED`, `DISPATCH_ATTEMPTED`, `SUBMISSION_VERIFIED`, `RESPONSE_OBSERVED`, `UNKNOWN`, `FAILED`, `EXPIRED`.
- Separate selectors, state detection and verification per surface. Never reuse native-app selectors for the web page.
- No automatic resend after ambiguous submission. Mark UNKNOWN, inspect the target, and require controlled recovery.

Do not build a generic AI task manager. This experiment is only about detecting, activating, and verifying two known ChatGPT surfaces.

## Final disposition

The public audit identifies the Android package and confirms that ChatGPT mobile scheduled-task notifications exist. It does **not** establish ordinary response-completion notifications, actionable reply notifications, or public prompt-submission APIs for either surface. Chrome's general website notification support does not fill that gap.

The next meaningful evidence is on-device observation of the exact app versions and Android/Chrome configuration. Until then, both targets should be treated as Accessibility/UI-automation candidates with unverified notification support.

**Suggestion-only status unchanged. No code, product scope, task status, command contract, or authorization changed.**
