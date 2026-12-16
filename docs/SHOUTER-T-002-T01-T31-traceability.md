# SHOUTER-T-002 T01–T31 acceptance traceability

Task baseline: 8cfceffe5e78dc172b1aa859d4ef34a488d0d227.
Corrective implementation base: 54e34ddc4f90646db9ec101357bf3dd4510d8848.
Current recovery branch: hei-pilot-002/shouter-t-002-recovery.

This matrix maps each vector to a concrete assertion in the recovery branch. All newly added test results remain PENDING until exact-head CI completes. A mapped test is not a pass by itself.

| Vector | Acceptance subject | Concrete test/evidence | Status before CI |
|---|---|---|---|
| T01 | Valid GPT Web finish creates one exact activation request | t01ValidGptWebFinishCreatesExactActivationRequest (producer + fixture provenance asserted) | PENDING |
| T02 | Valid ChatGPT Android finish | t02ValidChatGptAndroidFinishCreatesExactActivationRequest (platform-specific producer + fixture provenance) | PENDING |
| T03 | Replay is duplicate | t03ReplayIsDuplicateAndCreatesNoSecondRequest | PENDING |
| T04 | Same response ID across participants independent | t04SameResponseIdAcrossParticipantsIsIndependent | PENDING |
| T05 | Distinct consecutive response IDs | t05DistinctConsecutiveResponseIdsCreateTwoRequests | PENDING |
| T06 | Blank event ID rejected | t06BlankEventIdIsRejected | PENDING |
| T07 | Overlong/control-character IDs rejected | t07OversizedAndControlCharacterIdentifiersAreRejected (event/response/producer/provenance/detail bounds) | PENDING |
| T08 | Unsupported schema rejected | t08UnsupportedSchemaIsRejected | PENDING |
| T09 | Missing response correlation rejected | t09MissingResponseCorrelationIsRejected | PENDING |
| T10 | Concurrent duplicate reservation exactly once | t10ConcurrentDuplicateDeliveryCreatesExactlyOneRequest; capacityBoundaryRaceCreatesOnlyTheRemainingLedgerSlot (separate capacity-boundary race) | PENDING |
| T11 | Reservation survives repository recreation | t11ReservationSurvivesLedgerReopen | PENDING |
| T12 | Uncertain request never auto-replayed | t12UncertainRequestIsNeverAutomaticallyRecreated | PENDING |
| T13 | Storage failure creates no request/reservation | t13InjectedStorageFailuresRollbackReservationRequestAndAudit (explicit STORAGE_FAILURE result); reconciliation audit rollback test | PENDING |
| T14 | 10,000 retained ledger entries, no eviction | t14TenThousandRetainedLedgerEntriesFailClosedWithoutEviction; capacityBoundaryRaceCreatesOnlyTheRemainingLedgerSlot | PENDING; 256 active-work cap remains a separate backpressure limit |
| T15 | Explicit OwnerAttention creates typed request | t15AndT16ExplicitCommandsCreateDistinctTypedRequests | PENDING |
| T16 | Explicit BrokenLoop creates typed request without diagnosis | t15AndT16ExplicitCommandsCreateDistinctTypedRequests | PENDING |
| T17 | No command means no Owner notification request | t17NoCommandEventCreatesNoOwnerNotificationRequest | PENDING |
| T18 | Ambiguous outcome remains UNCERTAIN | t18AmbiguousOutcomeRemainsUncertainAndIsNotReplayed (plus test-only fake ambiguous outcome) | PENDING; no real adapter lifecycle is in scope |
| T19 | Fake adapter rejection is test-scoped only | t19FakeAdapterRejectionIsOnlyTestEvidenceNotProductDelivery (test-only FAILED disposition; production request unchanged) | PENDING; does not create a product FAILED/delivery claim |
| T20 | Fake evidence is typed, complete and correctly correlated | t20FakeEvidenceRequiresCompleteCorrelationAndIsTestScoped | PENDING; no DELIVERY_VERIFIED state is emitted |
| T21 | Same response ID with different event IDs dedupes | t21SameResponseIdentityIgnoresEventIdAndSchemaVersion | PENDING |
| T22 | Response identity and event-audit history survive migration | t22MigrationPreservesResponseReservationRequestAndAuditHistory; upgradeFromV3PreservesIdentityAndAuditRows; partial-v2 migration test | PENDING |
| T23 | Same response ID across participants remains independent | t23SameResponseAcrossParticipantsRemainsIndependentAfterMigration | PENDING |
| T24 | Same command identity with different event IDs dedupes | t24SameCommandIdentityWithDifferentEventIdsDeduplicates | PENDING |
| T25 | Same command ID with different command types is independent | t25SameCommandIdWithDifferentCommandTypesIsIndependent | PENDING |
| T26 | Failure before transaction commit leaves no reservation/request | t26FailureBeforeCommitLeavesNoReservationAndRetryCreatesOne (explicit STORAGE_FAILURE); fault points after reservation/request/audit | PENDING |
| T27 | Post-commit recovery finds existing request, creates no duplicate | t27PostCommitRecoveryFindsExistingRequestAndDoesNotRecreate | PENDING |
| T28 | Reservation/request mismatch is surfaced UNCERTAIN | t28MissingRequestForRetainedReservationIsSurfacedAsUncertain; t28DuplicateInternalRequestMappingsRemainUncertain | PENDING |
| T29 | CONFIRM_REQUEST_EXISTS requires exact matching request | t29ConfirmRequestExistsRequiresOneMatchingRequestAndNeverCreatesAnother (incomplete evidence rejected first) | PENDING |
| T30 | CONFIRM_NO_REQUEST_NO_ACTION retains identity tombstone | t30ConfirmNoRequestNoActionRetainsIdentityTombstone; confirmNoRequestDecisionIsRejectedWhileRequestStillExists | PENDING |
| T31 | Ambiguous/mismatched evidence remains UNCERTAIN | t31AmbiguousOrMismatchedEvidenceLeavesCaseUncertain; reconciliationRejectsAmbiguousAndExternalActionEvidence | PENDING |

## Implemented in recovery branch; verification pending

- Event canonicalization and field-by-field identifier/detail limits use Unicode code-point length and reject control characters.
- Only GPT Web and ChatGPT Android participant identifiers are accepted.
- Retained identity-ledger capacity is explicitly 10,000 response plus command reservations, with no automatic eviction. The existing 256 active-request limit remains a separate queue/backpressure limit and cannot stand in for T14.
- Capacity checks, reservation, request insertion and event audit share one SQLite transaction. Fault-injection points exercise failures after reservation, after request insertion and after audit insertion.
- Schema version 5 supports additive migration of nullable v2/v3/v4 columns, validates every column used by current reads/writes, and fails closed with a named missing-column error for incompatible core tables.
- Migration fixtures seed a real response reservation, local request and event-audit row, then verify all remain and replay deduplicates after upgrade.
- Recovery scans retained response/command reservations, checks the linked request against the original event audit identity and payload, and records inconsistent/missing request cases as UNCERTAIN without replay.
- Reconciliation uses explicit CONFIRM_REQUEST_EXISTS / CONFIRM_NO_REQUEST_NO_ACTION decisions, local-inspection completeness, ambiguity and external-action flags. Every decision attempt is append-only audited; invalid evidence leaves the case UNCERTAIN.
- CONFIRM_NO_REQUEST_NO_ACTION retains the original reservation as a tombstone; subsequent delivery is DUPLICATE and does not recreate a request.
- Normalized events require explicit producer identity and provenance reference; event audit persists both. Legacy rows receive a non-verified legacy marker and cannot satisfy positive reconciliation identity checks. Both the fake adapter implementation and fake adapter evidence types live under test sources only. Fake adapter evidence is explicitly test-scoped and correlation-bound. It cannot represent product delivery, external acceptance or Owner notification.

## T14 capacity decision request

The source acceptance contract requires a maximum of 10,000 retained identity-ledger entries and no automatic eviction. The implementation also has a separate maximum of 256 active local requests for backpressure. These are technically distinct limits, not substitutes. A formal Owner decision request is being recorded on whether the additional 256-active-request ceiling should remain alongside the 10,000 retained-key ceiling. Until that disposition is recorded, T14's 10,000-entry/no-eviction requirement is implemented and independently tested; the separate active-work ceiling is disclosed.

## Remaining verification boundaries

- All mapped tests require exact-head CI execution before their statuses can become PASS.
- Android device/process instrumentation remains NOT RUN; Robolectric persistence/reopen tests are not device instrumentation.
- GPT Web Chrome extension and ChatGPT Android producers remain NOT IMPLEMENTED in this task.
- No live composer insertion, message submission, external notification delivery, merge or release is performed.
