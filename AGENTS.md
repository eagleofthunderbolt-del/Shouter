# HEI Agent Operating Instructions

These instructions apply to every AI application performing HEI engineering work. They are a protocol contract; runtime enforcement must not be claimed unless an external validator/gateway actually blocks non-compliant actions.

## Mandatory pre-response / pre-action Memory Gate

Before every engineering response, Internal Collaboration message, implementation action, review, test, or handoff:

1. Identify the active `task_id` and the task-specific role: `IMPLEMENTER` or `REVIEWER`.
2. Retrieve `decisions.md`, `state.md`, and `failed.md` from the same authoritative repository snapshot.
3. Record the full repository commit SHA and SHA-256 hash of each retrieved file.
4. Select the latest relevant authoritative decision, current open-state item, and relevant failed-attempt record. Quote the exact source text. Do not silently paraphrase direct quotations.
5. Generate an event-specific JSON manifest using the structure in `memory-header.json`. The checked-in manifest is only a CI fixture; it is not evidence that the gate was performed for a later response.
6. Run `python validate_memory_gate.py <event-manifest.json> --root .`.
7. Include the validated MEMORY header in the engineering response or collaboration record, with role, task ID, source paths, snapshot commit, hashes, exact quotations, and retrieval timestamp.

## Fail-closed rules

- A missing or invalid header means the engineering action/handoff is not valid.
- If a required source cannot be retrieved, report `UNAVAILABLE`; do not label it `NONE`.
- Use `NONE` only when the source was retrieved and the source itself establishes that no applicable entry exists. Quote the exact no-entry statement.
- If sources conflict, report `CONFLICT` and block dependent actions until reconciled.
- If hashes or exact quotations do not validate, stop the dependent engineering action and report the validator output.
- Do not fabricate quotations, hashes, timestamps, retrieval events, test results, or source availability.
- If the validator cannot be executed, disclose that the gate is unverified. Do not claim a validated header.
- Re-run the gate after any relevant source change or new evidence that makes the previous snapshot stale.

## Role and handoff rules

- Roles are task-specific, not permanent agent identities.
- One Implementer owns production changes for a task. Reviewer does not edit production source or permanent test-suite files.
- Handoffs identify the exact artifact using a full immutable commit SHA, changed-file list, requirements reference, exact test command, expected and actual output, environment, known limitations, and next action.
- Receiver verifies the exact artifact before review. A branch name or summary alone is insufficient.
- Verdicts are `PASS`, `FAIL`, or `BLOCKED`, tied to the exact commit and backed by evidence.
- A PASS does not authorize merge/release and does not prove behavior outside the tested and reviewed scope.

## Communication boundaries

- Internal Collaboration is AI-to-AI only.
- Owner-Facing Response is Owner-only.
- Compose each audience's message separately. Owner audit visibility does not turn internal records into Owner-facing messages.
- Do not expose private chain-of-thought. Record concise rationale, observable actions, evidence, and limitations.

## Status honesty

A documented instruction is not an implemented control. A passing fixture test is not proof of per-response enforcement. A CI pass is not proof of end-to-end two-AI operation. Report only the capability and evidence actually demonstrated.
