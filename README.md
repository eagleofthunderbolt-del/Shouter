# HEI Technical Foundation

This branch contains a Python reference implementation for selected HEI engineering controls. It is an isolated implementation branch, not a production deployment.

## Components

- `hei_core.event_store`: SQLite event history, compare-and-swap task transitions, idempotent event append, and one active Implementer plus one active Reviewer claim per task.
- `hei_core.memory_gate`: fail-closed validation of a complete immutable memory snapshot, including SHA-256 hashes, Git blob hashes, reconstructed Git tree SHA, file inventory and provenance pointers.
- `hei_core.review_packet`: frozen packet construction without Git/IDE metadata, configurable identity-marker scan, Stage 1 report sealing and Stage 2 release precondition.
- `hei_core.diagnostics`: separate benchmark metrics for known-outcome diagnostic cases.
- `.github/workflows/hei-foundation.yml`: automated Python test suite.

## Local development

```bash
python -m pip install -e .
python -m pip install pytest
pytest -q
```

Memory snapshot validation:

```bash
hei validate-memory ./memory-snapshot --expected-commit FULL_COMMIT_SHA --expected-tree FULL_TREE_SHA --max-age-seconds 3600
```

A snapshot directory contains `manifest.json` and the required `decisions.md`, `state.md`, and `failed.md` files. Manifest version 2.0 records SHA-256 and Git blob hashes for every file and a reconstructed Git tree SHA. The snapshot inventory must exactly match the manifest and include decisions.md, state.md and failed.md. Both expected commit and expected tree SHAs must come from independently trusted authoritative pointers, not from the untrusted snapshot.

## Important limits

This code is a first reference implementation. Passing unit tests proves only the tested library behavior.

- SQLite is suitable for a local single-host reference implementation. It is not a distributed database, a network lock service, or a multi-region concurrency authority.
- Notion is not connected as a transaction store.
- The Memory Gate CLI validates a local snapshot. Neither AI application's actual response-generation or tool-execution entry point is integrated. Until both applications enforce the gate, it is not an operational per-response gate.
- The review-packet builder does not create hosting-platform ACLs, separate identity escrow, or a secure append-only evidence store. Marker scanning cannot prove anonymity. Stage 1 must run in a separate workspace with verified Reviewer-denied access to identity/history.
- Stage 1 sealing is a local integrity precondition, not a cryptographic signature or tamper-proof WORM store.
- Diagnostics currently scores supplied benchmark cases. It does not collect agent telemetry, trigger runs, independently acquire source records, or establish production reliability. Reliability remains UNMEASURED.
- No agent application/runtime source code was found in the accessible HEI repository or installed repositories. The separate Hooker repository is an Android accessibility diagnostics app and is not modified by this branch.

## Deployment work still required

1. Select and deploy a transactional shared database; migrate the SQLite contract and run multi-process/multi-host concurrency tests.
2. Integrate Memory Gate at the real response and action entry points of both agent applications; enforce fail-closed behavior and audit every gate run.
3. Deploy a packet service with separate Reviewer workspace permissions, identity escrow, metadata/leakage checks and write-once Stage 1 evidence.
4. Add trusted event collection and integrity controls for diagnostics; freeze a representative known-outcome benchmark and report measured results.
5. Run an end-to-end two-agent HEI trial and evaluate it independently.

Do not label any of the deployment requirements complete merely because this repository's unit tests pass.
