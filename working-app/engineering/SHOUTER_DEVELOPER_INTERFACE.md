# Shouter Native Developer Diagnostics and Autonomous Tests

## Purpose

Provide a repeatable, native-only command interface so Shouter can test and report its own supported capabilities through Android instrumentation and CI. The interface must not depend on a human copying diagnostic prompts into a chat, and it must not use a target app's composer or Send button as a result transport.

## Security and execution boundary

- Developer commands are supplied through Android instrumentation arguments (`am instrument`) or the CI test runner.
- Production page polling does not parse `//Shouter-Dev` markers. WebView text is untrusted input and cannot authorize native diagnostics.
- No developer command inserts text into a target composer, clicks Send, clicks browser controls, changes settings, or performs general-purpose shell/file operations.
- The diagnostics provider is read-only. Results return through the instrumentation status bundle as `shouter_result` JSON.
- This command runner is test-only and is not packaged into the release APK.
- The existing user-facing Shouter command parser and its three commands remain separate and unchanged.

## Command syntax

```sh
adb shell am instrument -w \
  -e shouter_command run_self_test \
  -e request_id 90e60ee9-a943-445d-ac33-9f9aaa02f0d4 \
  com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
```

Supported `shouter_command` values:

| Command | Permission | Evidence returned |
| --- | --- | --- |
| `run_self_test` | TEST | Local package, preferences, diagnostics store, browser-profile repository, accessibility settings, memory probe, and page-snapshot schema checks |
| `full_status` | READ | Package/version, monitoring state, accessibility state, scan counters, browser identity, page readiness |
| `inspect_browser` | READ | Browser profile metadata and supplied snapshot metadata; no raw DOM export |
| `inspect_accessibility` | READ | Accessibility service setting and local service counters |
| `inspect_composer` | READ | Count and classification of editable controls in the supplied snapshot |
| `inspect_send` | READ | Count and classification of Send/Stop controls; never clicks Send |
| `inspect_memory` | READ | System memory pressure and app Java heap metrics |
| `inspect_logs` | READ | Bounded timestamps/stage names only; no chat content or diagnostic detail payloads |

`request_id` must be a canonical UUIDv4. Invalid or absent IDs are replaced by a newly generated UUIDv4 in the instrumentation harness. `browser_id` is optional and limited to 64 safe identifier characters.

To run a particular command, replace `run_self_test` in the example. For example:

```sh
adb shell am instrument -w -e shouter_command inspect_memory \
  com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e shouter_command inspect_logs \
  com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e shouter_command inspect_accessibility \
  com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
```

## Result contract

Every command returns the same canonical bounded JSON envelope from `ShouterDeveloperProtocol.responseJson(...)`, containing `schema_version`, `request_id`, `command`, `captured_at`, `status`, `evidence_source`, and `data`. The instrumentation runner and JVM tests call this same serializer; the maximum serialized response is 6,000 characters, and truncation preserves the required envelope fields while forcing status to `UNKNOWN`.

- `OK`: the diagnostic probe ran and returned the evidence required by that command. It does NOT mean the inspected subsystem is healthy or ready. For example, accessibility may be disabled while its setting is successfully inspected.
- `FAIL`: a required self-test check failed.
- `UNKNOWN`: evidence is missing, stale, ambiguous, or cannot establish the requested state. An absent composer or Send control in a fixture is expected to remain UNKNOWN, not FAIL or OK.
- Responses are bounded; oversized output is reduced to an `UNKNOWN` truncation envelope.
- No command returns chat message text, credentials, cookies, tokens, or arbitrary page content.

A fixture-based `inspect_composer` or `inspect_send` result is expected to be `UNKNOWN` when no real controls are supplied. It must not pretend that a live composer or Send control was tested.

## Automated test coverage

The instrumentation suite must:

1. Invoke `ShouterDeveloperDiagnostics.inspect(...)`, the production diagnostics provider, rather than maintaining a second implementation of its checks.
2. Exercise every declared command.
3. Verify that an empty fixture reports composer and Send evidence as `UNKNOWN` / `NOT_FOUND`.
4. Verify UUID validation, command allowlisting, JSON escaping, response bounds, and fail-closed truncation.
5. Run on the Android emulator CI job and upload test reports and logcat even when tests fail.

Emulator tests do not establish Samsung One UI behaviour or physical-device compatibility. Report those as outstanding until tested on the actual device.

## Current implementation boundary (PR #91)

The finding model above is the agreed target contract, not a claim that the current provider has implemented it.

Current implementation status:
- The eight native diagnostic commands return command-level `OK`, `FAIL`, or `UNKNOWN` plus command-specific key/value evidence.
- `full_status` currently reports a collection of raw local state values; it does not yet emit structured per-subsystem findings.
- `required_pipeline_health`: `NOT_IMPLEMENTED` (there is no provider-side aggregation yet).
- `coverage_completeness`: `NOT_IMPLEMENTED` (there is no provider-side coverage aggregation yet).
- A command-level `OK` means only that the command's defined probe returned its expected evidence. It does not mean the whole Shouter pipeline is healthy.

PR #91 acceptance boundary: preserve the read-only diagnostics entry point, command-specific evidence, exact instrumentation expectations, and truthful fixture/evidence limitations. Keep structured finding objects and the two aggregate summaries as a documented follow-on implementation, rather than adding a second result model and aggregation engine to this PR. The full pipeline diagnostic must not label either summary PASS until that implementation exists.

The shell workflow currently treats instrumentation assertion failures and process exit as the CI gate. Independent shell-side parsing of every emitted `shouter_result` envelope is defense-in-depth work and remains NOT_IMPLEMENTED; do not describe it as present.

## Diagnostic finding semantics and overall report

The command-envelope status and a subsystem finding's health status are different concepts. A command may execute successfully while reporting that accessibility is disabled or that no composer was observed. Do not treat command execution success as pipeline health.

When findings are added, use these statuses:
- `PASS`: the probe ran and direct evidence supports the stated condition.
- `FAIL`: the probe ran and direct evidence violates a stated required condition.
- `WARNING`: evidence is sufficient and shows a degraded, risky, or non-blocking condition.
- `UNKNOWN`: the probe ran, but evidence is insufficient, stale, or conflicting.
- `NOT_TESTED`: the probe did not run; include the reason.

Each finding should separately record `required_for_overall_health`, `evidence_source`, `observed_at`, `freshness_or_fixture_scope`, `observed_facts`, `inference`, and `next_action`. These fields must not be collapsed into the status value.

The full report should expose two independent summaries:
1. `required_pipeline_health`: FAIL if any required finding is FAIL; otherwise UNKNOWN if any required finding is UNKNOWN; otherwise WARNING if any required finding is WARNING or NOT_TESTED; otherwise PASS when all required findings ran and passed; NOT_TESTED if no required finding ran.
2. `coverage_completeness`: report how many planned checks ran, were skipped, or lacked usable evidence. Optional findings remain visible and may affect coverage, but must not silently change required pipeline health.

A report must never say the pipeline is healthy merely because diagnostic commands executed successfully. In particular, fixture-only browser/composer/Send evidence cannot certify live UI readiness, delivery, or context recovery.

## Self-test interpretation

`run_self_test` reports only local probes it actually executes. A `PASS` does not certify accessibility event delivery, live target-app DOM inspection, composer readiness, Send behaviour, context recovery, process recreation, or physical-device compatibility. Those require separate end-to-end fixtures or device tests.

## Future command additions

New commands must be read-only by default, typed, bounded, and backed by the production provider. A command that changes settings or performs UI actions requires a separately approved operation and a dedicated test boundary; do not add a generic `MODIFY` or arbitrary action command.

## Acceptance reporting

Every CI run must identify commit SHA, package/version, emulator profile, build outcome, passed/failed/skipped tests, diagnostic artifacts, crash/ANR evidence, regression comparison, and one final result: `PASS`, `FAIL`, or `INCOMPLETE`. Compilation alone is never a PASS.