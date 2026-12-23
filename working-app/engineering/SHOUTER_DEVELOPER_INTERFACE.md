# Shouter Developer Interface and Automated Testing

## Implementation status

- Work branch: `feat/developer-interface-automated-tests`
- Baseline: `fix/chatgpt-composer-and-continuation-navigation` at `f3fa1d25082240852a633356ee7b0703fbb3cc6f`
- Android package: `com.shouter.app`
- Release configuration: version name/code default to `1.1.4` / `1000014`; release signing is supplied through the existing permanent-keystore CI secrets.
- Existing CI workflow: `.github/workflows/plugin-app-android.yml`; it runs backbone tests and Android unit tests and builds/verifies a signed release APK. It does not currently run Android emulator instrumentation tests.
- The native-side developer channel is implemented in `InternalBrowserCommandMonitor.kt`; it parses a separate marker, collects read-only diagnostics, inserts a bounded JSON response, and uses the existing Send-verification path. The channel does not add a JavaScript bridge to arbitrary websites.

## Internal-browser constraint

The development assistant is being used inside Shouter's internal browser. The browser workspace enables JavaScript for website operation, but the existing native automation surface is deliberately based on `WebView.evaluateJavascript` and does **not** register an `addJavascriptInterface` bridge. Keep that boundary: do not expose a generic native interface to arbitrary website JavaScript.

The implemented bridge is native-side polling of the already-inspected AI page, using a distinct developer-command marker and parser. It is separate from the existing three user commands. Responses are correlated by UUID and returned to the same AI conversation using a bounded composer/send operation with the existing submission-verification path. Command recognition is restricted to the supported AI host allowlist and unrelated pages are ignored. The production monitor/parser path is implemented, but its end-to-end live WebView request/response behavior is not yet covered by the emulator instrumentation suite. Physical-device verification is also outstanding.

## Developer request protocol

Proposed marker (one request per line):

```text
//Shouter-Dev id=<UUIDv4> command=<command_name>
```

Supported read commands:

- `full_status`
- `inspect_browser`
- `inspect_accessibility`
- `inspect_composer`
- `inspect_send`
- `inspect_memory`
- `inspect_logs`

Controlled test command:

- `run_self_test`

The response must be structured JSON containing at least `request_id`, `command`, `status` (`OK`, `FAIL`, or `UNKNOWN`), `captured_at`, and `data`. Unknown evidence remains `UNKNOWN`, never optimistic success. Bound response size and diagnostic history. Do not include chat message text, credentials, cookies, tokens, or arbitrary page content.

Developer request UUIDs must have a separate deduplication ledger and must never be passed to the existing user-command parser. A repeated UUID is logged and ignored; it must not repeat an action. The current implementation does not yet send a cached duplicate response.

## Permission model

- **Read:** inspect state and bounded diagnostic summaries.
- **Test:** run deterministic, non-destructive self-tests and fixtures.
- **Modify:** change runtime settings or perform real UI actions. Requires a separate explicit owner approval for each operation; no general-purpose shell, file, or accessibility-control endpoint.

## Automated testing target

Add emulator instrumentation tests and a CI job that:

1. Builds and installs the exact app package.
2. Launches Shouter and checks startup.
3. Exercises developer request parsing, UUID deduplication, and separation from user commands.
4. Verifies diagnostic output bounds and redaction.
5. The current instrumentation diagnostic harness reads app preferences, persisted accessibility snapshots, and bounded logs. It does not yet drive the live WebView request/response path or click Send against a fixture.
6. The current emulator suite covers package identity, app launch, and the read-only instrumentation diagnostic commands. Rotation, background/foreground, process recreation, and split-screen coverage remain outstanding.
7. Capture logcat and test artifacts on failure.

Use an Android 12 / API 31 tablet-like emulator profile approximating the SM-T505N. Report emulator limitations explicitly; emulator success is not a claim of exact Samsung One UI behavior or physical-device verification.

## Non-regression constraints

- Do not change the existing three user commands or their parser semantics.
- Do not modify verified Agogo Browser behavior.
- Do not change `applicationId`, permanent signing key, or release identity.
- Do not add root requirements.
- Keep the implementation isolated and avoid new production dependencies unless a concrete requirement cannot be met otherwise.
- Do not change a working integration without reproducible evidence and owner authorization.

## Acceptance reporting

Every run must identify commit SHA, package/version, emulator profile, build outcome, passed/failed/skipped tests, diagnostic artifacts, crash/ANR evidence, regression comparison, and one final result: `PASS`, `FAIL`, or `INCOMPLETE`. Compilation alone is never a PASS.
