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

- `UpdateCheck` reads the official GitHub latest-release metadata and looks for the fixed `Shouter.apk` asset.
- `UpdateStage` downloads that asset over HTTPS, caps its size, verifies the APK package name, requires a strictly newer Android version code, and checks signing-certificate continuity against the installed app.
- The result reports the staged APK SHA-256. The APK is staged in the app cache.
- Only after the result is verified as sent does Shouter open Android's package installer flow. Android/device-owner confirmation remains required; this command does not silently install or bypass Android security controls.

## Scope and limitations

Maintenance commands encountered by the external-app accessibility monitor are rejected. The command surface is restricted to ChatGPT hostnames and requires the local owner toggle. This is a tester capability, not a production release process. Real-device validation is still required.
