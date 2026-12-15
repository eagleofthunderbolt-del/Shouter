# HEI Minimum Viable Product

**Implementation contract:** this MVP demonstrates one reproducible engineering cycle. It deliberately excludes advanced features until the cycle passes end-to-end.

## First operational loop

1. Memory Gate retrieves `decisions.md`, `state.md`, and `failed.md` from one immutable repository snapshot.
2. Every engineering event declares `task_id` and `role` (`IMPLEMENTER` or `REVIEWER`).
3. Implementer commits the artifact and sends a handoff containing full commit SHA, changed files, exact test command, expected output, actual output, environment, requirements reference, and limitations.
4. Receiver fetches and verifies the exact commit before review.
5. Reviewer independently inspects the exact artifact and records findings.
6. Independent executor runs the agreed test command against that exact commit and preserves raw output.
7. Reviewer returns `PASS`, `FAIL`, or `BLOCKED`, tied to the exact commit.
8. ChatGPT independently investigates diagnostics from accessible records; no engineering role controls diagnostic initiation or suppression.

## Memory Gate contract

`AGENTS.md` defines the mandatory per-response/per-action preflight contract. `memory-header.json` is a CI fixture, not evidence that the gate was performed for a later response. Each real engineering event must generate its own manifest from the retrieved source snapshot.

`validate_memory_gate.py` verifies role, task ID, timezone-aware timestamp, required sources, SHA-256 snapshots, exact quotations, and repository-contained paths. Missing, stale, fabricated, malformed, or path-traversing evidence blocks the validator.

The validator verifies the committed source snapshot. It does not, by itself, prove an AI read the files before composing the manifest; that requires application-level retrieval provenance and entry-point integration. This distinction must remain explicit.

## Handoff and verdict contracts

`hei_contracts.py` provides structural validators for the minimum Implementer-to-Reviewer handoff packet and PASS/FAIL/BLOCKED verdict records. These validators check packet shape and consistency; they do not prove repository access, test execution, or reviewer independence.

## Test executor

GitHub Actions is currently the demonstrated executor for the HEI repository's own Memory Gate and unit-test suite. It has passed the 14-test suite. This is not a generic executor for arbitrary project repositories.

The connected Odin repositories are Android bridge applications: `oden-bridge-diagnostic` is a device-side bridge/diagnostic app and `odin-chat-bridge` is a user-controlled text-transfer app. Neither is established as a generic code-test executor. The separate Odin/HERMES agent-runtime repository was not available in the connected repository list. Do not claim Odin executes HEI tests unless that capability is separately implemented and verified.

## Scope boundary

HEI is separate from Shouter. No Hooker architecture is reused. The transport is an external dependency with a defined interface, not an HEI subsystem.

## Completion condition

The MVP is not complete until one real two-AI cycle passes all acceptance checks in the target environment. Unit tests for the Memory Gate and record contracts are necessary but insufficient.
