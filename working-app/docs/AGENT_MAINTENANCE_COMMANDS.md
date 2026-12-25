# Agent maintenance commands

These commands are recognized only by Shouter's internal-browser monitor on ChatGPT hosts. They are intentionally fixed verbs: no arbitrary URL, shell command, or caller-supplied payload is accepted.

## Enablement

Open Shouter's main screen and enable **Allow agent maintenance commands**. It is off by default. The setting is stored locally. Disable it when the agent testing session is over.

## Commands

Use a fresh UUIDv4 for every command:

- `//Shouter-Diagnostics id=<UUIDv4>`
- `//Shouter-UpdateCheck id=<UUIDv4>`
- `//Shouter-UpdateStage id=<UUIDv4>`

The monitor inserts the bounded result into the current ChatGPT conversation and uses the existing verified composer and Send-submission path. If the result cannot be verified as sent, an update installer is not opened.

## Diagnostics payload

Schema version 1 includes app ID, version name/code, source commit, Android SDK/release, accessibility/service state, global monitoring state, scan/command counters, a one-way profile fingerprint, and counts of allowlisted internal-browser event stages.

It deliberately excludes page text, message contents, URLs, credentials, cookies, screenshots, and the free-form Shouter diagnostic history. Event details are discarded before aggregation.

## Update flow

- `UpdateCheck` reads the official GitHub latest-release metadata and requires the fixed `Shouter.apk` asset plus GitHub's SHA-256 asset digest.
- Release tags must use the exact format `v<versionName>+<versionCode>`, for example `v1.1.6+1000016`. The tag's version name and code must exactly match the APK manifest; both must be strictly newer than the installed app.
- `UpdateStage` disables automatic redirects and manually follows at most five HTTPS redirects, allowing only `github.com`, `release-assets.githubusercontent.com`, and `objects.githubusercontent.com`. It rejects downgrade, user-info, unexpected ports, unknown hosts, and redirect overflow.
- The downloaded bytes must match the release asset's SHA-256 digest before APK parsing or staging. Package name, exact version name/code, and signing-certificate continuity are checked against the installed app.
- Immediately before opening Android's installer, Shouter re-hashes the staged file and re-checks its package name, version name/code, and signer continuity. Any mismatch fails closed.
- Only after the result is verified as sent and the staged APK passes this second verification does Shouter open Android's package installer flow. Android/device-owner confirmation remains required; this command does not silently install or bypass Android security controls.

## Scope and limitations

Maintenance commands encountered by the external-app accessibility monitor are rejected. The command surface is restricted to ChatGPT hostnames and requires the local owner toggle. This is a tester capability, not a production release process. Real-device validation is still required.
