# SHOUTER-T-002 T01–T31 acceptance traceability

Task baseline: `8cfceffe5e78dc172b1aa859d4ef34a488d0d227`.  
Recovery branch: `hei-pilot-002/shouter-t-002-recovery`.  
Verified code/test head: `3d04e7e2cc60babe9e28564a5bb35cea26dff7ad`.  
Current documentation head before this evidence correction: `a38647f4f9486059ad93f7c60d4c925739c43694`.

**Verification boundary:** the 40 Robolectric/JUnit test methods in `ShouterLedgerTest` were executed successfully on the exact code/test head `3d04e7e...`. A later documentation-only head `a38647f...` also passed the same CI workflow. The two runs and their APK artifacts are listed separately below. Neither result is Android device instrumentation or live platform integration.

| Vector | Acceptance subject | Concrete test/evidence | Exact-head result |
|---|---|---|---|
| T01 | Valid GPT Web finish creates one exact activation request | `t01ValidGptWebFinishCreatesExactActivationRequest`; producer and fixture provenance asserted | PASS |
| T02 | Valid ChatGPT Android finish | `t02ValidChatGptAndroidFinishCreatesExactActivationRequest`; platform-specific test producer and fixture provenance | PASS |
| T03 | Replay is duplicate | `t03ReplayIsDuplicateAndCreatesNoSecondRequest` | PASS |
| T04 | Same response ID across participants independent | `t04SameResponseIdAcrossParticipantsIsIndependent` | PASS |
| T05 | Distinct consecutive response IDs | `t05DistinctConsecutiveResponseIdsCreateTwoRequests` | PASS |
| T06 | Blank event ID rejected | `t06BlankEventIdIsRejected` | PASS |
| T07 | Overlong/control-character IDs and metadata rejected | `t07OversizedAndControlCharacterIdentifiersAreRejected`; event/response/producer/provenance/detail bounds | PASS |
| T08 | Unsupported schema rejected | `t08UnsupportedSchemaIsRejected` | PASS |
| T09 | Missing response correlation rejected | `t09MissingResponseCorrelationIsRejected` | PASS |
| T10 | Concurrent duplicate reservation exactly once | `t10ConcurrentDuplicateDeliveryCreatesExactlyOneRequest`; capacity-boundary race test also executed | PASS |
| T11 | Reservation survives repository recreation | `t11ReservationSurvivesLedgerReopen` | PASS |
| T12 | Uncertain request never auto-replayed | `t12UncertainRequestIsNeverAutomaticallyRecreated` | PASS |
| T13 | Storage failure creates no request/reservation/audit | `t13InjectedStorageFailuresRollbackReservationRequestAndAudit`; reconciliation-audit rollback test; explicit `STORAGE_FAILURE` outcomes | PASS |
| T14 | 10,000 retained ledger entries, no eviction | `t14TenThousandRetainedLedgerEntriesFailClosedWithoutEviction`; `capacityBoundaryRaceCreatesOnlyTheRemainingLedgerSlot` | PASS for 10,000 retained-key contract; separate 256 active-work policy decision remains pending |
| T15 | Explicit OwnerAttention creates typed request | `t15AndT16ExplicitCommandsCreateDistinctTypedRequests` | PASS |
| T16 | Explicit BrokenLoop creates typed request without diagnosis | `t15AndT16ExplicitCommandsCreateDistinctTypedRequests` | PASS |
| T17 | No command means no Owner notification request | `t17NoCommandEventCreatesNoOwnerNotificationRequest` | PASS |
| T18 | Ambiguous outcome remains UNCERTAIN | `t18AmbiguousOutcomeRemainsUncertainAndIsNotReplayed`; fake ambiguous result is test-only | PASS within local/test-only boundary |
| T19 | Fake adapter rejection maps to test-only FAILED disposition | `t19FakeAdapterRejectionIsOnlyTestEvidenceNotProductDelivery` | PASS as test-only evidence; no real adapter or product delivery state |
| T20 | Fake evidence is typed, complete and correctly correlated | `t20FakeEvidenceRequiresCompleteCorrelationAndIsTestScoped` | PASS; no `DELIVERY_VERIFIED` state exists |
| T21 | Same response identity ignores event ID/schema version | `t21SameResponseIdentityIgnoresEventIdAndSchemaVersion` | PASS |
| T22 | Response identity and event-audit history survive migration | `t22MigrationPreservesResponseReservationRequestAndAuditHistory`; `upgradeFromV3PreservesIdentityAndAuditRows`; partial-v2 and malformed-schema fixtures | PASS for supported v2/v3/v4 shapes tested; malformed core schema fails closed |
| T23 | Same response ID across participants remains independent | `t23SameResponseAcrossParticipantsRemainsIndependentAfterMigrationContract` | PASS |
| T24 | Same command identity with different event IDs dedupes | `t24SameCommandIdentityWithDifferentEventIdsDeduplicates` | PASS |
| T25 | Same command ID with different command types is independent | `t25SameCommandIdWithDifferentCommandTypesIsIndependent` | PASS |
| T26 | Failure before transaction commit leaves no reservation/request | `t26FailureBeforeCommitLeavesNoReservationAndRetryCreatesOne`; fault points after reservation, request insertion and audit insertion | PASS |
| T27 | Post-commit recovery finds existing request, creates no duplicate | `t27PostCommitRecoveryFindsExistingRequestAndDoesNotRecreate` | PASS |
| T28 | Reservation/request mismatch or duplicate mapping is surfaced UNCERTAIN | `t28MissingRequestForRetainedReservationIsSurfacedAsUncertain`; `t28DuplicateInternalRequestMappingsRemainUncertain` | PASS |
| T29 | CONFIRM_REQUEST_EXISTS requires one matching request | `t29ConfirmRequestExistsRequiresOneMatchingRequestAndNeverCreatesAnother`; incomplete evidence is rejected first | PASS |
| T30 | CONFIRM_NO_REQUEST_NO_ACTION retains identity tombstone | `t30ConfirmNoRequestNoActionRetainsIdentityTombstone`; decision rejected when request still exists | PASS |
| T31 | Ambiguous/mismatched evidence remains UNCERTAIN | `t31AmbiguousOrMismatchedEvidenceLeavesCaseUncertain`; incomplete, ambiguous and external-action evidence gates | PASS |

## Implementation evidence

- `ShouterLedger.kt:61`: new reservation is rejected transactionally when retained reservation count exceeds the configured retained-key limit.
- `ShouterLedger.kt:139`: recovery scan identifies inconsistent reservation/request pairs without replay.
- `ShouterLedger.kt:176`: explicit evidence-bound reconciliation operation.
- `ShouterLedger.kt:267`: retained count sums response and command reservation tables.
- `ShouterLedger.kt:556`: additive migration and full required-column validation.
- `ShouterLedger.kt:639`: default `MAX_LEDGER_ENTRIES = 10_000`.
- `ShouterLedger.kt` contains no reservation eviction/delete operation.
- `NormalizedEvent.kt:20-21`: normalized events require producer identity and provenance reference; both are persisted in event audit.
- Fake adapter implementation and fake adapter evidence types live under test sources only. Legacy rows lacking provenance receive a `legacy-unknown` marker and cannot pass positive reconciliation identity checks.

## T14 active-work policy decision

The source acceptance contract requires 10,000 retained identity-ledger entries and no automatic eviction. The implementation enforces that requirement independently. A separate 256 active-request backpressure limit remains, with a distinct `ACTIVE_REQUESTS` capacity result. The formal Owner decision request is [here](https://app.notion.com/p/43856164cab481c6ae0fc0b2404ac01f). AI A recommends retaining both limits, but the Owner's A/B/C decision remains PENDING. No Owner approval is inferred.

Supplemental test for the separate backpressure ceiling: `activeWorkBackpressureOverflowDoesNotReserveAndAllowsRetryAfterNoActionResolution` verifies that the 257th active request does not reserve its identity, that an explicitly reconciled no-request/no-action case frees active capacity, and that retry succeeds while the original identity tombstone continues to deduplicate. This test is supplemental to T14's 10,000 retained-key acceptance contract.

## Exact-head CI and artifact evidence

### Code/test head (40 test methods)

- Commit: `3d04e7e2cc60babe9e28564a5bb35cea26dff7ad`.
- Run: [49832522366](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49832522366) — SUCCESS.
- Job `verify` / ID `153544055411`: SUCCESS.
- Raw log confirms `:app:testDebugUnitTest`, `:app:assembleDebug`, and `BUILD SUCCESSFUL in 2m 19s`.
- Test source contains 40 Robolectric/JUnit test methods.
- Debug APK artifact: [shouter-debug-apk, artifact 17015114079](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49832522366/artifacts/17015114079).
- Uploaded artifact ZIP SHA-256: `fd86a9516a4da61bcda33c9197da70d8083a23b8a567cd12270cf7ee1304eb01`.

### Documentation-only head (traceability update and supplemental mapping)

- Commit: `a38647f4f9486059ad93f7c60d4c925739c43694`; this commit changed only this traceability document relative to the preceding implementation state.
- Run: [49833605538](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49833605538) — COMPLETED / SUCCESS.
- Job `verify` / ID `153547928090`: SUCCESS.
- Raw log confirms checkout of exact commit `a38647f...`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `BUILD SUCCESSFUL in 1m 57s`, and successful artifact upload.
- Debug APK artifact: [shouter-debug-apk, artifact 17015739120](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49833605538/artifacts/17015739120).
- Uploaded artifact ZIP SHA-256: `86ae3f511cd4d53654c109274e4ecfff5b50c000781596b07d8b39d9ec7bbf30`.
- This documentation-head run is not described as a new change to the code/test implementation. The 40-test code/test result remains attributed to the exact code/test head above.

- CI environment observed in the documentation-head log: GitHub-hosted Ubuntu 26.04 runner, Temurin Java 17.0.21+2, Gradle 8.9.
- Declared project configuration: Android Gradle Plugin 8.7.3; Kotlin Android plugin 2.0.21; compile/target SDK 35; min SDK 26; Java/Kotlin JVM target 17; JUnit 4.13.2; Robolectric 4.14.1.
- Exact installed Android SDK build-tools revision and emulator/device identity: NOT VERIFIED.
- Android instrumentation: NOT RUN.

## Remaining project boundaries and separate deliverables

- GPT Web Chrome extension and ChatGPT Android producers remain NOT IMPLEMENTED in this task.
- Live composer insertion, message submission, external notification delivery and Owner-notification transport remain excluded.
- The Owner-selected Concept C Handoff Gate launcher/adaptive icon is a separate explicit Shouter project deliverable. It is NOT included in this PR. The Notion comment attachment is reported only as `image-attached-count=1`; the connected Notion retrieval result exposes no downloadable URL or stable file-block reference for the approved SVG. No substitute geometry has been invented. The exact source SVG must be available as a Notion file block or chat upload before it can be faithfully integrated.
- PR #6 remains OPEN, DRAFT and UNMERGED; independent Reviewer acceptance is NOT GRANTED. PR #5 is superseded and remains open/draft/unmerged as historical provenance.
- No merge or release occurred.
