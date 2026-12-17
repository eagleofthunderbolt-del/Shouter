# Shouter CI split — trigger and required-check contract

Status: implemented on the state-core qualification branch for independent review. This changes CI orchestration only; it does not change application behavior or qualify Android integration.

## Workflows and stable checks

- `.github/workflows/android.yml` is the fast core workflow. Its `verify` job runs `testDebugUnitTest assembleDebug`.
- `.github/workflows/android-integration.yml` is the Android integration workflow. Its `android-integration` job is created for every supported push and pull request. It detects Android-affecting changes inside the job, then runs `connectedDebugAndroidTest` when required.
- Neither workflow uses workflow-level `paths` filters. The Android integration job is never skipped because of a path filter: when no Android-affecting paths changed, a successful classification step records why emulator execution was not needed. If changed paths cannot be calculated, the detector fails closed and runs Android instrumentation.
- Both workflows support `main` and `hei-pilot-002/**` as push branches and pull-request base/target branches. The latter is essential: GitHub's `pull_request.branches` filter matches the PR base branch, not its source branch.
- Concurrency groups are deliberately distinct: `shouter-core-${{ github.ref }}` and `shouter-android-integration-${{ github.ref }}`. A run in one workflow cannot cancel a run in the other.

## Android-affecting path boundary

The integration detector runs Android instrumentation when a change touches any of these paths:

- `app/src/**`: every app source set is conservatively Android-affecting, including `main`, `androidTest`, `test`, build types (`debug`, `release`), product flavors (for example `free`), combined variants, manifests, resources, assets, JNI/native libraries and other packaging inputs. This intentionally runs emulator verification for JVM-only `app/src/test/**` changes too; the safe trade-off is preferable to silently missing an Android source set.
- This includes paths such as `app/src/debug/java/**`, `app/src/free/kotlin/**`, `app/src/debug/assets/**`, and `app/src/main/jniLibs/**`, not only the conventional `main` and `androidTest` trees.
- App build configuration and Android rules: `app/*.gradle*`, `app/proguard-rules.pro`, `app/consumer-rules.pro`.
- Root build configuration: `build.gradle*`, `settings.gradle*`, `gradle.properties`, `gradle/**`, `gradlew*`, `buildSrc/**`, and `build-logic/**`.
- CI automation: `.github/workflows/**` and `.github/actions/**`.

The detector compares the push's before/head commits or the PR's base/head commits. A new branch, missing SHA, or failed diff calculation triggers instrumentation rather than silently skipping it. Manual `workflow_dispatch` always runs instrumentation.

## Trigger matrix

| Event | Branch/base target | Changed paths | Core `verify` | Android `android-integration` check | Emulator |
| --- | --- | --- | --- | --- | --- |
| push | `main` or `hei-pilot-002/**` | state-core Kotlin/tests/docs only (outside `app/src/**`) | Runs | Always present | No |
| pull_request | base `main` or `hei-pilot-002/**` | state-core Kotlin/tests/docs only | Runs | Always present | No |
| push | `main` or `hei-pilot-002/**` | any `app/src/**` path (including debug/free/combined source sets, assets and JNI), Gradle/build/workflow paths | Runs | Always present | Yes |
| pull_request | base `main` or `hei-pilot-002/**` | any Android-affecting path above | Runs | Always present | Yes |
| push or pull_request | supported branch/base | `app/src/debug/java/**` or `app/src/debug/kotlin/**` | Runs | Always present | Yes |
| push or pull_request | supported branch/base | `app/src/free/java/**` or `app/src/free/kotlin/**` | Runs | Always present | Yes |
| push or pull_request | supported branch/base | `app/src/debug/assets/**` or `app/src/main/jniLibs/**` | Runs | Always present | Yes |
| push or pull_request | supported branch/base | `app/src/test/**` (conservative false positive) | Runs | Always present | Yes |
| workflow_dispatch | selected ref | any | Runs core workflow when manually dispatched | Always present | Yes |

For path examples outside `app/src/**` and the other listed Android build inputs, the core check still runs and the Android check completes its explicit no-emulator classification. All app source-set paths are inside the conservative boundary. Any uncertainty in path detection runs the emulator suite.

## Required-check and branch bootstrap

Configure the repository's protected target branches to require both stable job checks:

1. `verify` (Shouter Core CI)
2. `android-integration` (Shouter Android Integration CI)

The Android check must remain a required check even for platform-neutral PRs; its job is present and green after explicit path classification. For Android-affecting PRs, the same required job includes the instrumentation step, so a failed or missing instrumentation result fails the required check. Do not configure branch protection to require only a workflow-level check that may disappear.

Observed bootstrap behavior (verified on 2026-12-17): PR #16 targets `hei-pilot-002/durable-owner-pause`, where `.github/workflows/android-integration.yml` was absent, yet GitHub created and ran Android Integration CI run #6 for this pull request. The workflow definition in the PR head was therefore sufficient to create this observed `pull_request` run; the earlier claim that the workflow must first exist on the base branch was incorrect and is withdrawn. This observation establishes workflow execution for this PR, not universal GitHub bootstrap semantics or branch-protection enforcement. Keep both stable job checks configured as required on protected target branches, and do not claim enforcement until repository settings are actually inspected and verified.

## Test preservation and exclusions

- Keep both existing tests in `OwnerNotificationDeliveryTest.kt` in the Android instrumentation suite.
- Keep the two legacy pause/one-shot-clearance tests untouched by this CI change. They are not evidence of the current Owner product contract; retirement or replacement requires a separate reviewed source/test change.
- Android instrumentation remains required evidence for Android-specific integration and real-device qualification. This workflow does not claim that an emulator run proves real-device split-screen/background behavior.

## Current-run preservation

The existing run #222 (`50013902221`) was not cancelled, rerun or modified as part of this change. Its Android instrumentation failure remains a separate result with root cause undetermined.

## Exact-head Android instrumentation failure and correction (2026-12-17)

PR Android Integration run #17 (`50020934181`), head `5e5c4023f0031d78daf828cc9fdd6c33d35a01b8`, reached the emulator and attempted to install the debug APK. Installation failed with `INSTALL_FAILED_VERIFICATION_FAILURE`: `Integrity verification timed out` for the temporary package file. The generated Android test XML reports zero tests. Gradle ended with `BUILD FAILED` for `:app:connectedDebugAndroidTest`. The package-verification timeout's underlying cause is undetermined; this is not an application test assertion failure.

The workflow nevertheless reported the instrumentation step and job as successful. The cause was its emulator script using `set -o pipefail` without `errexit` or explicit pipeline-status propagation. The shell continued after the nonzero Gradle/`tee` pipeline and returned success. This is a CI false-green defect, independent of the emulator's package-verification timeout.

Correction committed at `2b6a8d488ad17af05d75c5ecaa7571e8257c4033`: the emulator script now starts with `set -euo pipefail` before the Gradle pipeline. A nonzero Gradle or pipeline result therefore fails the instrumentation step, while the existing `always()` diagnostics and artifact-upload steps remain in place. A fresh exact-head Android run is required to verify failure propagation and, separately, a successful run with tests actually executed and passed.

Artifact `shouter-android-integration-diagnostics` (ID `17102165831`) was downloaded and inspected. It preserves the Gradle log, test XML and UTP output. The emulator diagnostic collectors ran after runner cleanup; `adb devices -l` showed no attached device, emulator `getprop` and activity dumpsys failed, and logcat timed out. These post-cleanup diagnostics do not identify why package integrity verification timed out. Do not describe run #17 as an instrumentation pass.