# HEI Failed Attempts and Known Failure Record

This file records attempted HEI MVP implementation actions that failed, their evidence, and recovery. Do not erase failed approaches; append a correction or mark an entry superseded.

## HEI-MVP-BOOTSTRAP-001 — Initial CI memory gate failed on stale state snapshot hash
- **Date:** 2026-12-15
- **Task:** HEI-MVP-BOOTSTRAP
- **Attempt:** Initial GitHub Actions run of `HEI MVP validation` on commit `d55a6a16314adebcf0121e850a17f7a56b87357b`.
- **Expected:** Memory Gate validates the committed decisions, state, and failed-attempt snapshots.
- **Observed:** `MEMORY_GATE: BLOCKED: state: source snapshot hash mismatch; memory is stale`.
- **Evidence:** GitHub Actions run `49517942323`, job `152449465302`.
- **Cause:** The `state.md` content committed through the GitHub API differed from the local source used to calculate the manifest SHA-256. The committed version contained an additional word ("shared"), so the pinned hash was incorrect.
- **Recovery:** Updated `memory-header.json` with the SHA-256 calculated from the committed `state.md` content in commit `14c66f6568b5098a8ce98e7dff70efd335daf310`.
- **Recovery status:** Local equivalent validation passes. GitHub CI rerun for the corrected head has not yet been observed.
- **Disposition:** Corrected; retain this record because it documents a real failure and recovery.

## Recording format
For each failure, record:
- Date and task ID.
- Exact attempted command/action and target version.
- Expected result and observed result.
- Error output or evidence reference.
- Root cause status: confirmed, probable, possible, or unknown.
- Recovery attempted and result.
- Remaining risk and whether a repeat test is required.
