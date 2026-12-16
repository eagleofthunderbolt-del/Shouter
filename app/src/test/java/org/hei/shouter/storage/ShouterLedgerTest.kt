package org.hei.shouter.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.hei.shouter.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ShouterLedgerTest {
    private lateinit var context: Context
    private lateinit var ledger: ShouterLedger

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(ShouterLedger.DATABASE_NAME)
        ledger = ShouterLedger(context)
    }

    @After fun tearDown() {
        ledger.close()
        context.deleteDatabase(ShouterLedger.DATABASE_NAME)
    }

    private fun response(
        id: String,
        event: String = "evt-1",
        participant: String = ParticipantIds.GPT_WEB,
        version: Int = 1
    ) = NormalizedEvent(
        version, event, participant, EventType.RESPONSE_FINISHED, 1_800_000_000_000,
        producerId = if (participant == ParticipantIds.GPT_WEB) "gpt-web-test-producer" else "chatgpt-android-test-producer",
        provenanceRef = "test-fixture://shouter/$event",
        responseId = id
    )

    private fun command(
        type: CommandType,
        id: String,
        event: String = "cmd-event",
        participant: String = ParticipantIds.GPT_WEB
    ) = NormalizedEvent(
        1, event, participant,
        if (type == CommandType.OWNER_ATTENTION) EventType.OWNER_ATTENTION_REQUESTED else EventType.BROKEN_LOOP_REPORTED,
        1_800_000_000_000,
        producerId = if (participant == ParticipantIds.GPT_WEB) "gpt-web-test-producer" else "chatgpt-android-test-producer",
        provenanceRef = "test-fixture://shouter/$event",
        commandType = type, commandId = id, detail = "test detail"
    )

    private fun evidence(
        id: String,
        localInspectionComplete: Boolean = true,
        ambiguous: Boolean = false,
        externalActionObserved: Boolean = false
    ) = ReconciliationEvidence(
        evidenceId = id,
        source = "local-sqlite-inspection",
        observedAtEpochMs = 1_800_000_000_100,
        actor = "test-operator",
        reason = "Compared retained identity and local request rows",
        localInspectionComplete = localInspectionComplete,
        ambiguous = ambiguous,
        externalActionObserved = externalActionObserved
    )

    @Test fun t01ValidGptWebFinishCreatesExactActivationRequest() {
        val event = response("r01")
        val result = ledger.process(event) as ProcessingResult.Created
        assertEquals(ParticipantIds.GPT_WEB, result.request.participantId)
        assertEquals("gpt-web-test-producer", event.producerId)
        assertEquals("test-fixture://shouter/evt-1", event.provenanceRef)
        assertEquals(LocalRequestType.ACTIVATE, result.request.type)
        assertEquals("Wake up and read", result.request.content)
        assertEquals(RequestState.PENDING, result.request.state)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t02ValidChatGptAndroidFinishCreatesExactActivationRequest() {
        val result = ledger.process(response("r02", participant = ParticipantIds.CHATGPT_ANDROID)) as ProcessingResult.Created
        assertEquals(ParticipantIds.CHATGPT_ANDROID, result.request.participantId)
        assertEquals("Wake up and read", result.request.content)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun adapterContractCarriesProducerAndFixtureProvenance() {
        val adapter = FakeNormalizedEventAdapter(ParticipantIds.GPT_WEB, "gpt-web-test-adapter")
        val normalized = adapter.normalize(AdapterEventInput(
            eventId = "adapter-event",
            eventType = EventType.RESPONSE_FINISHED,
            occurredAtEpochMs = 1_800_000_000_000,
            provenanceRef = "test-fixture://adapter-contract",
            responseId = "adapter-response"
        ))
        assertEquals("gpt-web-test-adapter", normalized.producerId)
        assertEquals("test-fixture://adapter-contract", normalized.provenanceRef)
        assertEquals(EventValidation.Valid, normalized.validate())
    }

    @Test fun t03ReplayIsDuplicateAndCreatesNoSecondRequest() {
        assertTrue(ledger.process(response("r03")) is ProcessingResult.Created)
        assertTrue(ledger.process(response("r03", "different-event")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t04SameResponseIdAcrossParticipantsIsIndependent() {
        assertTrue(ledger.process(response("same", participant = ParticipantIds.GPT_WEB)) is ProcessingResult.Created)
        assertTrue(ledger.process(response("same", participant = ParticipantIds.CHATGPT_ANDROID)) is ProcessingResult.Created)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun t05DistinctConsecutiveResponseIdsCreateTwoRequests() {
        assertTrue(ledger.process(response("first")) is ProcessingResult.Created)
        assertTrue(ledger.process(response("second", "event-2")) is ProcessingResult.Created)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun t06BlankEventIdIsRejected() {
        assertTrue(ledger.process(response("valid", event = "  ")) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
        assertEquals(0, ledger.reservationCount())
    }

    @Test fun t07OversizedAndControlCharacterIdentifiersAreRejected() {
        assertTrue(ledger.process(response("x".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("bad\nidentity")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("valid", event = "e".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("valid", event = "bad\u0001event")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("producer", event = "producer-event").copy(producerId = " ")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("long-producer").copy(producerId = "p".repeat(NormalizedEvent.MAX_PRODUCER_ID + 1))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("provenance", event = "provenance-event").copy(provenanceRef = "bad\u0001ref")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("long-provenance").copy(provenanceRef = "x".repeat(NormalizedEvent.MAX_PROVENANCE_REF + 1))) is ProcessingResult.Invalid)
        val badDetail = command(CommandType.OWNER_ATTENTION, "detail-too-long").copy(detail = "x".repeat(NormalizedEvent.MAX_DETAIL + 1))
        assertTrue(ledger.process(badDetail) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
    }

    @Test fun t08UnsupportedSchemaIsRejected() {
        assertTrue(ledger.process(response("unsupported", version = 99)) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
    }

    @Test fun t09MissingResponseCorrelationIsRejected() {
        val event = NormalizedEvent(
            1, "event", ParticipantIds.GPT_WEB, EventType.RESPONSE_FINISHED, 1_800_000_000_000,
            producerId = "gpt-web-test-producer", provenanceRef = "test-fixture://t09"
        )
        assertTrue(ledger.process(event) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
    }

    @Test fun t10ConcurrentDuplicateDeliveryCreatesExactlyOneRequest() {
        val results = java.util.Collections.synchronizedList(mutableListOf<ProcessingResult>())
        val threads = (1..8).map { index ->
            Thread { results += ledger.process(response("concurrent-same", "event-$index")) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, results.count { it is ProcessingResult.Created })
        assertEquals(7, results.count { it is ProcessingResult.Duplicate })
        assertEquals(1, ledger.requestCount())
        assertEquals(1, ledger.reservationCount())
    }

    @Test fun t11ReservationSurvivesLedgerReopen() {
        assertTrue(ledger.process(response("persisted")) is ProcessingResult.Created)
        ledger.close()
        ledger = ShouterLedger(context)
        assertTrue(ledger.process(response("persisted", "different-event")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
        assertEquals(1, ledger.reservationCount())
    }

    @Test fun t12UncertainRequestIsNeverAutomaticallyRecreated() {
        val created = (ledger.process(response("uncertain")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(created.requestId, "Local outcome could not be established"))
        assertTrue(ledger.process(response("uncertain", "replay-event")) is ProcessingResult.Duplicate)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(created.requestId)?.state)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t13InjectedStorageFailuresRollbackReservationRequestAndAudit() {
        val points = listOf(
            LedgerFaultPoint.AFTER_RESERVATION,
            LedgerFaultPoint.AFTER_REQUEST_INSERT,
            LedgerFaultPoint.AFTER_AUDIT_INSERT
        )
        points.forEachIndexed { index, point ->
            val name = "fault-$index.db"
            context.deleteDatabase(name)
            val isolated = ShouterLedger(context, name)
            isolated.faultInjector = { reached -> if (reached == point) throw SQLiteException("injected $point") }
            val failed = isolated.process(response("fault-response-$index"))
            assertTrue("fault at $point must be reported", failed is ProcessingResult.StorageFailure)
            assertEquals(0, isolated.requestCount())
            assertEquals(0, isolated.reservationCount())
            assertEquals(0, isolated.eventAuditCount())
            isolated.faultInjector = null
            assertTrue(isolated.process(response("fault-response-$index", "retry-$index")) is ProcessingResult.Created)
            assertEquals(1, isolated.requestCount())
            isolated.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun t14TenThousandRetainedLedgerEntriesFailClosedWithoutEviction() {
        val db = ledger.writableDatabase
        db.beginTransaction()
        try {
            for (index in 0 until ShouterLedger.MAX_LEDGER_ENTRIES) {
                db.insertOrThrow("response_reservations", null, ContentValues().apply {
                    put("participant_id", ParticipantIds.GPT_WEB)
                    put("response_id", "seed-$index")
                    put("request_id", "seed-request-$index")
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        assertEquals(10_000, ledger.reservationCount())
        val overflow = ledger.process(response("overflow-at-10000")) as ProcessingResult.CapacityExceeded
        assertEquals("RETAINED_LEDGER_ENTRIES", overflow.scope)
        assertEquals(10_000, ledger.reservationCount())
        assertEquals(0, ledger.requestCount())
        assertTrue(ledger.process(response("seed-0")) is ProcessingResult.Duplicate)
        assertEquals(10_000, ledger.reservationCount())
        assertEquals(0, ledger.requestCount())
    }

    @Test fun activeWorkBackpressureDoesNotReplaceRetainedLedgerCapacity() {
        repeat(ShouterLedger.MAX_ACTIVE_REQUESTS) { index ->
            assertTrue(ledger.process(response("active-$index")).isCreated())
        }
        val overflow = ledger.process(response("active-overflow")) as ProcessingResult.CapacityExceeded
        assertEquals("ACTIVE_REQUESTS", overflow.scope)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.requestCount())
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.reservationCount())
    }

    @Test fun activeWorkBackpressureOverflowDoesNotReserveAndAllowsRetryAfterNoActionResolution() {
        repeat(ShouterLedger.MAX_ACTIVE_REQUESTS) { index ->
            assertTrue(ledger.process(response("active-retry-seed-$index")).isCreated())
        }
        val overflow = ledger.process(response("active-retry-target")) as ProcessingResult.CapacityExceeded
        assertEquals("ACTIVE_REQUESTS", overflow.scope)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.reservationCount())

        val oldRequest = ledger.getRequest(
            (ledger.process(response("active-retry-seed-0", "duplicate-seed")) as ProcessingResult.Duplicate).existingRequestId
        )!!
        ledger.writableDatabase.delete("local_requests", "request_id = ?", arrayOf(oldRequest.requestId))
        assertEquals(1, ledger.recoverInconsistentRecords().size)
        assertEquals(ReconciliationResult.RESOLVED_NO_REQUEST_NO_ACTION, ledger.reconcileUncertain(
            oldRequest.requestId, ReconciliationDecision.CONFIRM_NO_REQUEST_NO_ACTION, evidence("active-retry-no-action")
        ))

        assertTrue(ledger.process(response("active-retry-target", "retry-after-capacity")) is ProcessingResult.Created)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.requestCount())
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS + 1, ledger.reservationCount())
        assertTrue(ledger.process(response("active-retry-seed-0", "replay-after-no-action")) is ProcessingResult.Duplicate)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.requestCount())
    }

    @Test fun capacityBoundaryRaceCreatesOnlyTheRemainingLedgerSlot() {
        val name = "capacity-race.db"
        context.deleteDatabase(name)
        val isolated = ShouterLedger(context, name, maxLedgerEntries = 3, maxActiveRequests = 100)
        assertTrue(isolated.process(response("seed-a")) is ProcessingResult.Created)
        assertTrue(isolated.process(response("seed-b")) is ProcessingResult.Created)
        val results = java.util.Collections.synchronizedList(mutableListOf<ProcessingResult>())
        val threads = (1..8).map { index ->
            Thread { results += isolated.process(response("race-$index", "race-event-$index")) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, results.count { it is ProcessingResult.Created })
        assertEquals(7, results.count { it is ProcessingResult.CapacityExceeded && it.scope == "RETAINED_LEDGER_ENTRIES" })
        assertEquals(3, isolated.reservationCount())
        assertEquals(3, isolated.requestCount())
        isolated.close()
        context.deleteDatabase(name)
    }

    @Test fun t15AndT16ExplicitCommandsCreateDistinctTypedRequests() {
        val owner = (ledger.process(command(CommandType.OWNER_ATTENTION, "owner")) as ProcessingResult.Created).request
        val loop = (ledger.process(command(CommandType.BROKEN_LOOP, "loop")) as ProcessingResult.Created).request
        assertEquals(LocalRequestType.OWNER_ATTENTION, owner.type)
        assertEquals(ShouterContent.OWNER_ATTENTION, owner.content)
        assertEquals(LocalRequestType.BROKEN_LOOP, loop.type)
        assertEquals(ShouterContent.BROKEN_LOOP, loop.content)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun t17NoCommandEventCreatesNoOwnerNotificationRequest() {
        ledger.process(response("response-only"))
        assertEquals(0, ledger.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM local_requests WHERE request_type IN ('OWNER_ATTENTION','BROKEN_LOOP')", null
        ).use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun t18AmbiguousOutcomeRemainsUncertainAndIsNotReplayed() {
        val request = (ledger.process(response("ambiguous")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "adapter outcome absent"))
        assertTrue(ledger.process(response("ambiguous", "replay")) is ProcessingResult.Duplicate)
        val fakeAmbiguous = FakeAdapterEvidence(
            "TEST_FAKE_ADAPTER", "run-18", "fixture-18", "fake-adapter", "1",
            request.requestId, request.participantId, "ambiguous",
            FakeAdapterEvidence.Outcome.AMBIGUOUS, 1, "T18", true
        )
        fakeAmbiguous.validateAgainst(request.requestId, request.participantId, "ambiguous")
        assertEquals(FakeAdapterEvidence.TestDisposition.TEST_UNCERTAIN, fakeAmbiguous.testDisposition())
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(request.requestId)?.state)
    }

    @Test fun t19FakeAdapterRejectionIsOnlyTestEvidenceNotProductDelivery() {
        val request = (ledger.process(response("fake-reject")) as ProcessingResult.Created).request
        val fake = FakeAdapterEvidence(
            "TEST_FAKE_ADAPTER", "run-19", "fixture-19", "fake-adapter", "1",
            request.requestId, request.participantId, "fake-reject",
            FakeAdapterEvidence.Outcome.REJECTED, 1, "T19", true
        )
        fake.validateAgainst(request.requestId, ParticipantIds.GPT_WEB, "fake-reject")
        assertEquals(FakeAdapterEvidence.TestDisposition.TEST_FAILED, fake.testDisposition())
        assertEquals(RequestState.PENDING, ledger.getRequest(request.requestId)?.state)
    }

    @Test fun t20FakeEvidenceRequiresCompleteCorrelationAndIsTestScoped() {
        val request = (ledger.process(response("fake-evidence")) as ProcessingResult.Created).request
        val valid = FakeAdapterEvidence(
            "TEST_FAKE_ADAPTER", "run-20", "fixture-20", "fake-adapter", "1",
            request.requestId, request.participantId, "fake-evidence",
            FakeAdapterEvidence.Outcome.ACCEPTED, 1, "T20", true
        )
        valid.validateAgainst(request.requestId, request.participantId, "fake-evidence")
        try {
            valid.validateAgainst(request.requestId, ParticipantIds.CHATGPT_ANDROID, "fake-evidence")
            fail("participant mismatch must fail")
        } catch (_: IllegalArgumentException) { }
        try {
            valid.copy(evidenceKind = "DELIVERY_VERIFIED").validateAgainst(request.requestId, request.participantId, "fake-evidence")
            fail("product-delivery claim must fail")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun t21SameResponseIdentityIgnoresEventIdAndSchemaVersion() {
        assertTrue(ledger.process(response("stable", "event-a", version = 1)) is ProcessingResult.Created)
        assertTrue(ledger.process(response("stable", "event-b", version = 2)) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t22MigrationPreservesResponseReservationRequestAndAuditHistory() {
        ledger.close()
        context.deleteDatabase(ShouterLedger.DATABASE_NAME)
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(ShouterLedger.DATABASE_NAME), null)
        db.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, detail TEXT, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER, uncertain_reason TEXT,
            reconciliation_evidence_id TEXT, reconciliation_source TEXT,
            reconciliation_outcome TEXT, reconciled_at_ms INTEGER)""".trimIndent())
        db.execSQL("""CREATE TABLE response_reservations (
            participant_id TEXT NOT NULL, response_id TEXT NOT NULL, request_id TEXT NOT NULL,
            PRIMARY KEY(participant_id,response_id))""".trimIndent())
        db.execSQL("""CREATE TABLE command_reservations (
            participant_id TEXT NOT NULL, command_type TEXT NOT NULL, command_id TEXT NOT NULL,
            request_id TEXT NOT NULL, PRIMARY KEY(participant_id,command_type,command_id))""".trimIndent())
        db.execSQL("""CREATE TABLE event_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL,
            schema_version INTEGER NOT NULL, participant_id TEXT NOT NULL, event_type TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""INSERT INTO local_requests
            (request_id,participant_id,request_type,content,detail,state,created_at_ms)
            VALUES ('legacy-r','gpt-web','ACTIVATE','Wake up and read',NULL,'PENDING',1800000000000)""")
        db.execSQL("""INSERT INTO response_reservations(participant_id,response_id,request_id)
            VALUES ('gpt-web','legacy-response','legacy-r')""")
        db.execSQL("""INSERT INTO event_audit
            (event_id,schema_version,participant_id,event_type,response_id,disposition,request_id,occurred_at_ms,recorded_at_ms)
            VALUES ('legacy-event',1,'gpt-web','RESPONSE_FINISHED','legacy-response','REQUEST_CREATED','legacy-r',1800000000000,1800000000001)""")
        db.version = 4
        db.close()

        ledger = ShouterLedger(context)
        assertEquals(1, ledger.reservationCount())
        assertEquals(1, ledger.eventAuditCount())
        assertEquals("legacy-r", ledger.getRequest("legacy-r")?.requestId)
        assertTrue(ledger.process(response("legacy-response", "post-migration")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
        assertEquals(2, ledger.eventAuditCount())
    }

    @Test fun upgradeFromV3PreservesIdentityAndAuditRows() {
        ledger.close()
        val name = "legacy-v3.db"
        context.deleteDatabase(name)
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null)
        db.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, detail TEXT, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER, uncertain_reason TEXT,
            reconciliation_evidence_id TEXT, reconciliation_source TEXT,
            reconciliation_outcome TEXT, reconciled_at_ms INTEGER)""".trimIndent())
        db.execSQL("""CREATE TABLE response_reservations (
            participant_id TEXT NOT NULL, response_id TEXT NOT NULL, request_id TEXT NOT NULL,
            PRIMARY KEY(participant_id,response_id))""".trimIndent())
        db.execSQL("""CREATE TABLE command_reservations (
            participant_id TEXT NOT NULL, command_type TEXT NOT NULL, command_id TEXT NOT NULL,
            request_id TEXT NOT NULL, PRIMARY KEY(participant_id,command_type,command_id))""".trimIndent())
        db.execSQL("""CREATE TABLE event_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL,
            schema_version INTEGER NOT NULL, participant_id TEXT NOT NULL, event_type TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""INSERT INTO local_requests
            (request_id,participant_id,request_type,content,detail,state,created_at_ms)
            VALUES ('v3-r','gpt-web','ACTIVATE','Wake up and read',NULL,'PENDING',1800000000000)""")
        db.execSQL("""INSERT INTO response_reservations(participant_id,response_id,request_id)
            VALUES ('gpt-web','v3-response','v3-r')""")
        db.execSQL("""INSERT INTO event_audit
            (event_id,schema_version,participant_id,event_type,response_id,disposition,request_id,occurred_at_ms,recorded_at_ms)
            VALUES ('v3-event',1,'gpt-web','RESPONSE_FINISHED','v3-response','REQUEST_CREATED','v3-r',1800000000000,1800000000001)""")
        db.version = 3
        db.close()

        val migrated = ShouterLedger(context, name)
        assertEquals(1, migrated.reservationCount())
        assertEquals(1, migrated.eventAuditCount())
        assertNull(migrated.getRequest("v3-r")?.detail)
        assertTrue(migrated.process(response("v3-response", "v3-replay")) is ProcessingResult.Duplicate)
        assertEquals(1, migrated.requestCount())
        migrated.close()
        context.deleteDatabase(name)
        ledger = ShouterLedger(context)
    }

    @Test fun migrationAddsSupportedOptionalV2ColumnsAndRejectsMalformedCoreSchema() {
        ledger.close()
        val name = "partial-v2.db"
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name)
        val db = SQLiteDatabase.openOrCreateDatabase(path, null)
        db.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""INSERT INTO local_requests
            (request_id,participant_id,request_type,content,state,created_at_ms)
            VALUES ('partial-r','gpt-web','ACTIVATE','Wake up and read','PENDING',1800000000000)""")
        db.version = 2
        db.close()
        val migrated = ShouterLedger(context, name)
        assertEquals("partial-r", migrated.getRequest("partial-r")?.requestId)
        assertTrue(migrated.process(response("after-partial-migration")) is ProcessingResult.Created)
        migrated.close()
        context.deleteDatabase(name)

        val badName = "malformed-v2.db"
        context.deleteDatabase(badName)
        val bad = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(badName), null)
        bad.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            content TEXT NOT NULL, state TEXT NOT NULL, created_at_ms INTEGER NOT NULL)""".trimIndent())
        bad.version = 2
        bad.close()
        val incompatible = ShouterLedger(context, badName)
        try {
            incompatible.writableDatabase
            fail("missing request_type must fail closed")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("request_type"))
        } finally {
            incompatible.close()
            context.deleteDatabase(badName)
        }
        ledger = ShouterLedger(context)
    }

    @Test fun t23SameResponseAcrossParticipantsRemainsIndependentAfterMigrationContract() {
        assertTrue(ledger.process(response("shared", participant = ParticipantIds.GPT_WEB)) is ProcessingResult.Created)
        assertTrue(ledger.process(response("shared", participant = ParticipantIds.CHATGPT_ANDROID)) is ProcessingResult.Created)
        assertEquals(2, ledger.reservationCount())
    }

    @Test fun t24SameCommandIdentityWithDifferentEventIdsDeduplicates() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "same-command", "event-a")) is ProcessingResult.Created)
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "same-command", "event-b")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t25SameCommandIdWithDifferentCommandTypesIsIndependent() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "same-id")) is ProcessingResult.Created)
        assertTrue(ledger.process(command(CommandType.BROKEN_LOOP, "same-id")) is ProcessingResult.Created)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun t26FailureBeforeCommitLeavesNoReservationAndRetryCreatesOne() {
        ledger.faultInjector = { if (it == LedgerFaultPoint.AFTER_RESERVATION) throw SQLiteException("simulated pre-commit crash") }
        assertTrue(ledger.process(response("crash-before-commit")) is ProcessingResult.StorageFailure)
        assertEquals(0, ledger.reservationCount())
        assertEquals(0, ledger.requestCount())
        ledger.faultInjector = null
        assertTrue(ledger.process(response("crash-before-commit", "retry")) is ProcessingResult.Created)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t27PostCommitRecoveryFindsExistingRequestAndDoesNotRecreate() {
        val created = (ledger.process(response("crash-after-commit")) as ProcessingResult.Created).request
        ledger.close()
        ledger = ShouterLedger(context)
        assertTrue(ledger.recoverInconsistentRecords().isEmpty())
        assertTrue(ledger.process(response("crash-after-commit", "replay")) is ProcessingResult.Duplicate)
        assertEquals(created.requestId, ledger.getRequest(created.requestId)?.requestId)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t28MissingRequestForRetainedReservationIsSurfacedAsUncertain() {
        val created = (ledger.process(response("mismatch-missing")) as ProcessingResult.Created).request
        ledger.writableDatabase.delete("local_requests", "request_id = ?", arrayOf(created.requestId))
        val findings = ledger.recoverInconsistentRecords()
        assertEquals(1, findings.size)
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(created.requestId)?.state)
        assertTrue(ledger.process(response("mismatch-missing", "replay")) is ProcessingResult.Duplicate)
        assertEquals(0, ledger.requestCount())
        assertEquals(1, ledger.reservationCount())
    }

    @Test fun t28DuplicateInternalRequestMappingsRemainUncertain() {
        val original = (ledger.process(response("duplicate-internal")) as ProcessingResult.Created).request
        ledger.writableDatabase.insertOrThrow("local_requests", null, ContentValues().apply {
            put("request_id", "second-internal-request")
            put("participant_id", ParticipantIds.GPT_WEB)
            put("request_type", LocalRequestType.ACTIVATE.name)
            put("content", ShouterContent.ACTIVATION)
            put("detail", null as String?)
            put("state", RequestState.PENDING.name)
            put("created_at_ms", 1_800_000_000_010)
        })
        ledger.writableDatabase.insertOrThrow("event_audit", null, ContentValues().apply {
            put("event_id", "duplicate-event")
            put("schema_version", 1)
            put("participant_id", ParticipantIds.GPT_WEB)
            put("event_type", EventType.RESPONSE_FINISHED.name)
            put("producer_id", "gpt-web-test-producer")
            put("provenance_ref", "test-fixture://duplicate-internal")
            put("response_id", "duplicate-internal")
            put("disposition", "REQUEST_CREATED")
            put("request_id", "second-internal-request")
            put("occurred_at_ms", 1_800_000_000_000)
            put("recorded_at_ms", 1_800_000_000_011)
        })
        assertEquals(1, ledger.recoverInconsistentRecords().size)
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(original.requestId)?.state)
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, ledger.reconcileUncertain(
            original.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS, evidence("duplicate-map-evidence")
        ))
        assertTrue(ledger.process(response("duplicate-internal", "duplicate-replay")) is ProcessingResult.Duplicate)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun t29ConfirmRequestExistsRequiresOneMatchingRequestAndNeverCreatesAnother() {
        val request = (ledger.process(response("confirm-exists")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "recovery inspection requested"))
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS,
            evidence("evidence-incomplete", localInspectionComplete = false)
        ))
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(request.requestId)?.state)
        val result = ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS, evidence("evidence-exists")
        )
        assertEquals(ReconciliationResult.RESOLVED_REQUEST_EXISTS, result)
        assertEquals(ReconciliationCaseState.REQUEST_CREATED, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(1, ledger.requestCount())
        assertEquals(2, ledger.reconciliationAuditCount())
        assertTrue(ledger.process(response("confirm-exists", "replay")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun t30ConfirmNoRequestNoActionRetainsIdentityTombstone() {
        val request = (ledger.process(response("confirm-no-request")) as ProcessingResult.Created).request
        ledger.writableDatabase.delete("local_requests", "request_id = ?", arrayOf(request.requestId))
        assertEquals(1, ledger.recoverInconsistentRecords().size)
        val result = ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_NO_REQUEST_NO_ACTION, evidence("evidence-no-request")
        )
        assertEquals(ReconciliationResult.RESOLVED_NO_REQUEST_NO_ACTION, result)
        assertEquals(ReconciliationCaseState.FAILED, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(1, ledger.reservationCount())
        assertEquals(0, ledger.requestCount())
        assertTrue(ledger.process(response("confirm-no-request", "replay")) is ProcessingResult.Duplicate)
        assertEquals(0, ledger.requestCount())
        assertEquals(1, ledger.reservationCount())
    }

    @Test fun confirmNoRequestDecisionIsRejectedWhileRequestStillExists() {
        val request = (ledger.process(response("no-request-but-present")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "test no-request precondition"))
        val result = ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_NO_REQUEST_NO_ACTION, evidence("evidence-request-present")
        )
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, result)
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(request.requestId)?.state)
    }

    @Test fun reconciliationRejectsAmbiguousAndExternalActionEvidence() {
        val request = (ledger.process(response("evidence-gates")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "evidence gate test"))
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS,
            evidence("ambiguous-gate", ambiguous = true)
        ))
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS,
            evidence("external-action-gate", externalActionObserved = true)
        ))
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(request.requestId)?.state)
        assertEquals(2, ledger.reconciliationAuditCount())
    }

    @Test fun t31AmbiguousOrMismatchedEvidenceLeavesCaseUncertain() {
        val request = (ledger.process(response("ambiguous-evidence")) as ProcessingResult.Created).request
        ledger.writableDatabase.update("local_requests", ContentValues().apply {
            put("content", "tampered payload")
        }, "request_id = ?", arrayOf(request.requestId))
        assertEquals(1, ledger.recoverInconsistentRecords().size)
        val result = ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS,
            evidence("evidence-mismatch", ambiguous = true)
        )
        assertEquals(ReconciliationResult.REJECTED_UNCERTAIN, result)
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(request.requestId)?.state)
        assertEquals(1, ledger.reconciliationAuditCount())
        assertEquals(1, ledger.requestCount())
    }

    @Test fun reconciliationAuditInsertionFailureRollsBackCaseTransition() {
        val request = (ledger.process(response("audit-rollback")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "audit failure test"))
        ledger.writableDatabase.execSQL("DROP TABLE reconciliation_audit")
        assertEquals(ReconciliationResult.STORAGE_FAILURE, ledger.reconcileUncertain(
            request.requestId, ReconciliationDecision.CONFIRM_REQUEST_EXISTS, evidence("audit-failure")
        ))
        assertEquals(ReconciliationCaseState.UNCERTAIN, ledger.getReconciliationCase(request.requestId)?.state)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(request.requestId)?.state)
    }

    private fun ProcessingResult.isCreated() = this is ProcessingResult.Created
}
