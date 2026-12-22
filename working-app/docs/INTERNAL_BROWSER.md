# Shouter Internal Browser

## Product behavior

- The browser workspace starts with zero profiles.
- The user creates profiles explicitly with **+ Add browser**.
- There is no artificial maximum number of saved profiles or expanded panels. Android may still reclaim WebView renderer memory under system pressure.
- Every profile can open any HTTP or HTTPS website.
- Multiple profiles can sign into the same website with different accounts.
- Profile labels and the last visited URL are stored in Shouter preferences.
- Website cookies, local storage, and other supported WebView profile data are stored by AndroidX WebKit's named multi-profile API.
- Removing a profile removes its named WebKit profile data; it does not affect other profiles.

## Isolation requirement

Each WebView is assigned a unique named androidx.webkit.Profile before it is configured or navigated. Shouter checks WebViewFeature.MULTI_PROFILE at runtime. If the installed Android System WebView does not support this feature, the browser manager refuses to create/open profiles. It must never silently fall back to the shared default WebView profile because that would mix logins.

The WebView provider owns persistence of profile cookies and web storage. Shouter separately saves the last URL and profile label. Website session expiry or a site's own reauthentication policy can still require the user to sign in again.

## Native page interpretation

BrowserAutomationEngine reads the current document through WebView.evaluateJavascript and converts it into a bounded BrowserPageModel containing page title, URL, visible text, and visible interactive controls. Each control includes semantic labels and a CSS selector.

The workspace exposes the interpreted page as native Shouter content: visible page text plus a native **Click** or **Fill** action for each detected control. The engine can inspect, click, enter text, and scroll using DOM operations. It does not register an Android accessibility service, does not use Android accessibility nodes for internal WebViews, and does not expose a JavaScript-to-native interface to website JavaScript.

InternalBrowserCommandMonitor polls the local page model for Shouter command lines, parses them with the existing CommandParser, and deduplicates UUIDs across internal browser profiles. Activation is fail-closed: it types only when exactly one labelled composer is identified and clicks Send only when exactly one explicitly labelled Send control is identified. UUIDs are reserved while an action is in progress and marked handled only after the Send click is dispatched. Failed attempts can retry. If text was inserted but Send could not be identified, the pending command resumes Send detection without repeatedly overwriting the composer. Pending reservations expire after 30 seconds if the process dies, and owner notifications are deduplicated separately.

## Current limitations

- Multi-profile support depends on the installed Android System WebView provider. Unsupported providers are blocked rather than sharing cookies.
- Website-specific composer labels and Send controls vary. The automation deliberately does not guess when it cannot identify a unique target.
- DOM inspection cannot see content rendered only into canvas, browser chrome, or inaccessible cross-origin frame internals.
- The page model is local to the device; it is not uploaded to a remote service.
- Device testing is required on the Galaxy Tab SM-T505N, including same-site multi-account isolation, login persistence after force-stop/relaunch, and command handling on supported AI sites.

## Workspace and lifecycle behavior

- Expanded panels are arranged in a two-column grid. On the target tablet, the panel height is sized so four panels can fit in a 2×2 view after the workspace top bar is collapsed; additional profiles continue below in the same grid. Physical-device confirmation is still required.
- Each panel uses the available card height for its WebView instead of a fixed-height browser viewport. Touch gestures inside a WebView are kept within that browser so the workspace scroll container does not steal page scrolling.
- The workspace heading and profile-management top bar can be collapsed independently. The address field and browser navigation controls remain inside each panel.
- Back, forward, refresh, and page-understanding controls are icon-only, with accessibility descriptions for screen readers.
- There is no software maximum for saved profiles or expanded panels. Each expanded panel owns a WebView, so device memory remains the practical constraint.
- Collapsing a panel saves its current URL, stops its command monitor, and destroys the WebView. Cleanup deliberately avoids calling `WebViewCompat.getProfile()`: AndroidX documents that `ProfileStore.deleteProfile()` rejects profiles explicitly loaded through `getProfile()` or `getOrCreateProfile()`. WebView profile storage remains provider-managed.
- Opening **Manage** first collapses every expanded panel. This releases WebViews before the manager attempts to delete a named profile.
- If Android reports that a WebView renderer has exited, Shouter discards that WebView without querying or pausing the dead renderer. The last URL saved during navigation remains available when the user reopens the panel.
- The workspace starts command monitoring when a panel expands, including panels added while the workspace is already resumed. Activity resume also restarts monitors idempotently.

The current page snapshot is intentionally bounded: up to 120 visible controls and 16,000 characters of visible page text. This is a practical limit on each inspection, not a limit on the number of browser profiles or panels.
