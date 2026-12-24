package org.hei.shouter.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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

    private fun response(id: String, event: String = "evt-1", participant: String = ParticipantIds.GPT_WEB, version: Int = 1) =
        NormalizedEvent(version, event, participant, EventType.RESPONSE_FINISHED, 1_800_000_000_000,
            responseId = id)

    private fun command(type: CommandType, id: String, event: String = "cmd-event",
                        participant: String = ParticipantIds.GPT_WEB) =
        NormalizedEvent(1, event, participant,
            if (type == CommandType.OWNER_ATTENTION) EventType.OWNER_ATTENTION_REQUESTED else EventType.BROKEN_LOOP_REPORTED,
            1_800_000_000_000, commandType = type, commandId = id, detail = "test detail")

    @Test fun responseIdentityIgnoresEventIdAndSchemaVersion() {
        assertTrue(ledger.process(response("resp-1", "event-a", version = 1)) is ProcessingResult.Created)
        assertTrue(ledger.process(response("resp-1", "event-b", version = 2)) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun participantNamespacesRemainIndependent() {
        assertTrue(ledger.process(response("same")).isCreated())
        assertTrue(ledger.process(response("same", participant = ParticipantIds.CHATGPT_ANDROID)).isCreated())
        assertEquals(2, ledger.requestCount())
    }

    @Test fun commandIdentityIsTypedAndScoped() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "cmd-1")).isCreated())
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "cmd-1", "event-2")) is ProcessingResult.Duplicate)
        assertTrue(ledger.process(command(CommandType.BROKEN_LOOP, "cmd-1")).isCreated())
        val ownerRequest = (ledger.process(command(CommandType.OWNER_ATTENTION, "cmd-2")) as ProcessingResult.Created).request
        val loopRequest = (ledger.process(command(CommandType.BROKEN_LOOP, "cmd-2")) as ProcessingResult.Created).request
        assertEquals(LocalRequestType.OWNER_ATTENTION, ownerRequest.type)
        assertEquals(LocalRequestType.BROKEN_LOOP, loopRequest.type)
        assertEquals("test detail", ownerRequest.detail)
        assertEquals(4, ledger.requestCount())
    }

    @Test fun reservationSurvivesLedgerReopen() {
        assertTrue(ledger.process(response("persisted")).isCreated())
        ledger.close()
        ledger = ShouterLedger(context)
        assertTrue(ledger.process(response("persisted", "different-event")) is ProcessingResult.Duplicate)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun uncertainRequestIsNeverAutomaticallyRecreated() {
        val created = (ledger.process(response("uncertain")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(created.requestId, "Local outcome could not be established"))
        assertTrue(ledger.process(response("uncertain", "replay-event")) is ProcessingResult.Duplicate)
        assertEquals(RequestState.UNCERTAIN, ledger.getRequest(created.requestId)?.state)
        assertEquals(1, ledger.requestCount())
    }

    @Test fun reconciliationRequiresEvidenceAndDoesNotCreateAnotherRequest() {
        val created = (ledger.process(response("reconcile")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(created.requestId, "ambiguous local state"))
        assertTrue(ledger.reconcileUncertain(created.requestId,
            ReconciliationEvidence("evidence-1", "local-ledger-inspection", 1_800_000_000_100,
                ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED, "test-operator", "Inspected local request ledger")))
        assertEquals(RequestState.RECONCILED_NOT_CONFIRMED, ledger.getRequest(created.requestId)?.state)
        assertEquals(1, ledger.requestCount())
        assertFalse(ledger.reconcileUncertain(created.requestId,
            ReconciliationEvidence("evidence-2", "second-check", 1_800_000_000_200,
                ReconciliationEvidence.Outcome.CONFIRMED_CREATED, "test-operator", "Replay must not change prior decision")))
    }

    @Test fun invalidEventsFailClosedWithoutWritingRequests() {
        assertTrue(ledger.process(response("  ")) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
    }

    @Test fun retainedLedgerCapacityFailsClosedWithoutEvictionOrCapacityReuse() {
        val db = ledger.writableDatabase
        db.beginTransaction()
        try {
            for (index in 0 until ShouterLedger.MAX_LEDGER_ENTRIES / 2) {
                db.insertOrThrow("response_reservations", null, android.content.ContentValues().apply {
                    put("participant_id", ParticipantIds.GPT_WEB)
                    put("response_id", "capacity-response-$index")
                    put("request_id", "seed-response-$index")
                })
                db.insertOrThrow("command_reservations", null, android.content.ContentValues().apply {
                    put("participant_id", ParticipantIds.GPT_WEB)
                    put("command_type", CommandType.OWNER_ATTENTION.name)
                    put("command_id", "capacity-command-$index")
                    put("request_id", "seed-command-$index")
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val retainedReservations = db.rawQuery(
            "SELECT (SELECT COUNT(*) FROM response_reservations) + (SELECT COUNT(*) FROM command_reservations)",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(ShouterLedger.MAX_LEDGER_ENTRIES, retainedReservations)

        val overflow = ledger.process(response("overflow-at-10000")) as ProcessingResult.CapacityExceeded
        assertEquals("RETAINED_LEDGER_ENTRIES", overflow.scope)
        assertEquals(ShouterLedger.MAX_LEDGER_ENTRIES, db.rawQuery(
            "SELECT (SELECT COUNT(*) FROM response_reservations) + (SELECT COUNT(*) FROM command_reservations)",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(0, ledger.requestCount())

        // A replay of an already retained identity remains a duplicate at capacity.
        assertTrue(ledger.process(response("capacity-response-0", "replay-at-capacity")) is ProcessingResult.Duplicate)
        assertEquals(ShouterLedger.MAX_LEDGER_ENTRIES, db.rawQuery(
            "SELECT (SELECT COUNT(*) FROM response_reservations) + (SELECT COUNT(*) FROM command_reservations)",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
    }

    @Test fun activeWorkBackpressureRemainsSeparateFromRetainedLedgerCapacity() {
        repeat(ShouterLedger.MAX_ACTIVE_REQUESTS) { index ->
            assertTrue("active request $index", ledger.process(response("active-$index")).isCreated())
        }
        val overflow = ledger.process(response("active-overflow")) as ProcessingResult.CapacityExceeded
        assertEquals("ACTIVE_REQUESTS", overflow.scope)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.requestCount())
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.writableDatabase.rawQuery(
            "SELECT COUNT(*) FROM response_reservations", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
    }

    @Test fun capacityBoundaryRaceCreatesOnlyTheRemainingLedgerSlot() {
        val name = "capacity-race.db"
        context.deleteDatabase(name)
        val isolated = ShouterLedger(context, name, maxLedgerEntries = 3, maxActiveRequests = 100)
        assertTrue(isolated.process(response("seed-a", "seed-event-a")) is ProcessingResult.Created)
        assertTrue(isolated.process(response("seed-b", "seed-event-b")) is ProcessingResult.Created)

        val results = java.util.Collections.synchronizedList(mutableListOf<ProcessingResult>())
        val threads = (1..8).map { index ->
            Thread { results += isolated.process(response("race-$index", "race-event-$index")) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals(1, results.count { it is ProcessingResult.Created })
        assertEquals(7, results.count {
            it is ProcessingResult.CapacityExceeded && it.scope == "RETAINED_LEDGER_ENTRIES"
        })
        assertEquals(3, isolated.requestCount())
        val retained = isolated.writableDatabase.rawQuery(
            "SELECT (SELECT COUNT(*) FROM response_reservations) + (SELECT COUNT(*) FROM command_reservations)",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(3, retained)
        isolated.close()
        context.deleteDatabase(name)
    }

    @Test fun upgradeFromPartialV2SchemaAddsMissingTablesWithoutDroppingRows() {
        ledger.close()
        context.deleteDatabase(ShouterLedger.DATABASE_NAME)
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(ShouterLedger.DATABASE_NAME), null)
        db.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, detail TEXT, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER, uncertain_reason TEXT,
            reconciliation_evidence_id TEXT, reconciliation_source TEXT,
            reconciliation_outcome TEXT, reconciled_at_ms INTEGER)""".trimIndent())
        db.execSQL("""INSERT INTO local_requests
            (request_id, participant_id, request_type, content, state, created_at_ms)
            VALUES ('legacy-request', 'gpt-web', 'ACTIVATE', 'Wake up and read', 'PENDING', 1800000000000)""")
        db.version = 2
        db.close()

        ledger = ShouterLedger(context)
        assertEquals("legacy-request", ledger.getRequest("legacy-request")?.requestId)
        assertTrue(ledger.process(response("after-upgrade")).isCreated())
        assertEquals(2, ledger.requestCount())
    }

    @Test fun sameCommandIdFromDifferentParticipantIsIndependent() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "shared", participant = ParticipantIds.GPT_WEB)).isCreated())
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "shared", participant = ParticipantIds.CHATGPT_ANDROID)).isCreated())
        assertEquals(2, ledger.requestCount())
    }


    @Test fun validationRejectsUnknownParticipantsOversizedAndControlCharacters() {
        assertTrue(ledger.process(response("valid", participant = "other-platform")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("x".repeat(NormalizedEvent.MAX_ID + 1))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("bad\\nidentity")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("valid", event = "e".repeat(NormalizedEvent.MAX_EVENT_ID + 1))) is ProcessingResult.Invalid)
        val badDetail = command(CommandType.OWNER_ATTENTION, "detail-1").copy(detail = "x".repeat(NormalizedEvent.MAX_DETAIL + 1))
        assertTrue(ledger.process(badDetail) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
    }

    @Test fun canonicalIdentityIsUsedForReservationAndAudit() {
        assertTrue(ledger.process(response("  canonical-id  ")).isCreated())
        assertTrue(ledger.process(response("canonical-id", "second-event")) is ProcessingResult.Duplicate)
    }

    @Test fun reconciliationWritesImmutableAuditAndRequiresActorAndReason() {
        val request = (ledger.process(response("audit-reconcile")) as ProcessingResult.Created).request
        assertTrue(ledger.markUncertain(request.requestId, "ambiguous"))
        try {
            ledger.reconcileUncertain(request.requestId, ReconciliationEvidence(
                "evidence-a", "local-inspection", 1_800_000_000_100,
                ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED, "", "reason"))
            fail("Missing actor must be rejected")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, ledger.reconciliationAuditCount())
        assertTrue(ledger.reconcileUncertain(request.requestId, ReconciliationEvidence(
            "evidence-b", "local-inspection", 1_800_000_000_100,
            ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED, "operator", "Compared local durable records")))
        assertEquals(1, ledger.reconciliationAuditCount())
        assertFalse(ledger.reconcileUncertain(request.requestId, ReconciliationEvidence(
            "evidence-c", "second-inspection", 1_800_000_000_200,
            ReconciliationEvidence.Outcome.CONFIRMED_CREATED, "operator", "Replay")))
        assertEquals(1, ledger.reconciliationAuditCount())
    }

    @Test fun concurrentDuplicateDeliveryCreatesExactlyOneRequest() {
        val results = java.util.Collections.synchronizedList(mutableListOf<ProcessingResult>())
        val threads = (1..8).map { index ->
            Thread { results += ledger.process(response("concurrent-same", "event-$index")) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, results.count { it is ProcessingResult.Created })
        assertEquals(7, results.count { it is ProcessingResult.Duplicate })
        assertEquals(1, ledger.requestCount())
    }

    @Test fun auditInsertFailureRollsBackReservationAndRequest() {
        val db = ledger.writableDatabase
        db.execSQL("DROP TABLE event_audit")
        try {
            ledger.process(response("rollback-on-audit"))
            fail("Missing audit table should fail the transaction")
        } catch (_: Exception) { }
        assertEquals(0, ledger.requestCount())
        db.execSQL("""CREATE TABLE event_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL,
            schema_version INTEGER NOT NULL, participant_id TEXT NOT NULL, event_type TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL, detail TEXT)""")
        assertTrue(ledger.process(response("rollback-on-audit", "retry")).isCreated())
    }

    private fun ProcessingResult.isCreated() = this is ProcessingResult.Created
}
