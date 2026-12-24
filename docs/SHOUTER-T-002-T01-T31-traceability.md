# SHOUTER-T-002 T01–T31 acceptance traceability

Baseline reviewed by AI B: 1bda937f02e52d1268910379767cec72a51ec8e4.
Corrective branch: hei-pilot-002/shouter-t-002-corrections.

This matrix is deliberately evidence-based. A test name is mapped only where a corresponding assertion exists in the current test source. NOT COVERED means the acceptance vector is not demonstrated and must not be reported as passed.

| Vector | Acceptance subject | Current test/evidence | Status |
|---|---|---|---|
| T01 | Valid GPT Web finish creates one exact activation request | responseIdentityIgnoresEventIdAndSchemaVersion; ShouterContent.ACTIVATION | PARTIAL |
| T02 | Valid ChatGPT Android finish | participantNamespacesRemainIndependent | PARTIAL |
| T03 | Replay is duplicate | responseIdentityIgnoresEventIdAndSchemaVersion | COVERED |
| T04 | Same response ID across participants independent | participantNamespacesRemainIndependent | COVERED |
| T05 | Distinct consecutive response IDs | No dedicated test | NOT COVERED |
| T06 | Blank event ID rejected | invalidEventsFailClosedWithoutWritingRequests (tests blank response ID, not event ID) | PARTIAL |
| T07 | Overlong/control-character IDs rejected | validationRejectsUnknownParticipantsOversizedAndControlCharacters | PARTIAL |
| T08 | Unsupported schema rejected | No dedicated test | NOT COVERED |
| T09 | Missing response correlation rejected | invalidEventsFailClosedWithoutWritingRequests | PARTIAL |
| T10 | Concurrent duplicate reservation exactly once | concurrentDuplicateDeliveryCreatesExactlyOneRequest | COVERED (Robolectric; CI pending) |
| T11 | Reservation survives repository recreation | reservationSurvivesLedgerReopen | COVERED (same-process helper recreation) |
| T12 | Unresolved reservation/action state recovers uncertain without replay | uncertainRequestIsNeverAutomaticallyRecreated | PARTIAL |
| T13 | Storage failure creates no request/reservation | auditInsertFailureRollsBackReservationAndRequest | PARTIAL (audit insertion fault only) |
| T14 | 10,000 retained identity reservations, no eviction; separate 256 active-request backpressure | retainedLedgerCapacityFailsClosedWithoutEvictionOrCapacityReuse; activeWorkBackpressureRemainsSeparateFromRetainedLedgerCapacity | IMPLEMENTED / NOT VERIFIED (exact-head execution pending) |
| T15 | Explicit OwnerAttention creates typed request | commandIdentityIsTypedAndScoped | COVERED |
| T16 | Explicit BrokenLoop creates typed request without diagnosis | commandIdentityIsTypedAndScoped | PARTIAL |
| T17 | No command means no Owner notification | No dedicated test | NOT COVERED |
| T18 | Ambiguous adapter outcome remains uncertain | uncertainRequestIsNeverAutomaticallyRecreated | PARTIAL; no adapter lifecycle |
| T19 | Adapter rejection becomes FAILED | No real/fake adapter lifecycle state exists | NOT COVERED |
| T20 | Test-only fake evidence contract | No evidence object/test fixture contract | NOT COVERED |
| T21 | Same response ID, different event IDs dedupes | responseIdentityIgnoresEventIdAndSchemaVersion | COVERED |
| T22 | Response identity survives schema migration | Existing migration fixture does not include reservations | NOT COVERED |
| T23 | Same response ID across participants | participantNamespacesRemainIndependent | COVERED |
| T24 | Same command identity, different event IDs dedupes | commandIdentityIsTypedAndScoped | COVERED |
| T25 | Same command ID, different command type independent | commandIdentityIsTypedAndScoped | COVERED |
| T26 | Crash before transaction commit leaves no reservation/request | auditInsertFailureRollsBackReservationAndRequest | PARTIAL (injected audit failure) |
| T27 | Crash after commit preserves one reservation/request | reservationSurvivesLedgerReopen | PARTIAL |
| T28 | Inconsistent reservation/request pair becomes UNCERTAIN | No inconsistency detector/recovery routine | NOT COVERED |
| T29 | Confirm request exists without recreation | Current generic reconciliation does not verify exact request identity/payload | NOT COVERED |
| T30 | Confirm no request/no action retains tombstone | Current generic reconciliation semantics do not implement this decision | NOT COVERED |
| T31 | Ambiguous/mismatched evidence remains UNCERTAIN | Current evidence validation checks metadata only, not outcome-specific local evidence | NOT COVERED |

## Corrective implementation evidence in this branch

- NormalizedEvent canonicalization, participant allowlisting, identifier bounds, control-character rejection and bounded detail.
- Reconciliation evidence now requires actor and decision reason.
- T14 now counts retained identity reservations across both response_reservations and command_reservations, with a 10,000-entry ceiling and no automatic eviction. The separate 256 active-request backpressure check remains distinct; the Owner's policy decision on retaining that second ceiling remains pending.
- Reconciliation state update and append-only reconciliation_audit insert share one SQLite transaction.
- SQLite schema version 4 creates reconciliation_audit and adds event_audit.detail; upgrade adds the detail column and fails closed for missing required columns in supported core tables.
- Regression tests were added for validation, canonical identity, reconciliation audit/replay, concurrent duplicate delivery and rollback on audit insertion failure.

## Explicit remaining gaps

1. T14 implementation now checks the combined retained response- and command-reservation rows against the 10,000-entry limit; terminal reconciliation does not free capacity. A separate 256 PENDING/UNCERTAIN active-request ceiling remains in place and reports its own ACTIVE_REQUESTS capacity scope. The deterministic boundary test is added; exact-head execution is still pending.
2. T26–T31 require the amendment's exact crash and reconciliation decision semantics; generic CONFIRMED_CREATED / CONFIRMED_NOT_CREATED outcomes are not equivalent to CONFIRM_REQUEST_EXISTS / CONFIRM_NO_REQUEST_NO_ACTION.
3. Migration tests still need reservation identity and audit-history preservation fixtures, plus malformed/incompatible table fixtures.
4. Concurrency capacity-boundary races and deterministic injected failures at reservation/request/audit boundaries remain to be tested.
5. The complete matrix must be rerun against the exact final commit and CI output before any vector can be promoted from pending/partial to pass.
