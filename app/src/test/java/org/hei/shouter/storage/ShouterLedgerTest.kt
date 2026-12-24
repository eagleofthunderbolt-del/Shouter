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
                        participant: String = ParticipantIds.GPT_WEB, detail: String = "test detail") =
        NormalizedEvent(1, event, participant,
            if (type == CommandType.OWNER_ATTENTION) EventType.OWNER_ATTENTION_REQUESTED else EventType.BROKEN_LOOP_REPORTED,
            1_800_000_000_000, commandType = type, commandId = id, detail = detail)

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

    @Test fun unsupportedParticipantNamespaceFailsClosed() {
        assertTrue(ledger.process(response("response", participant = "test-fixture")) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
        assertEquals(0, ledger.ledgerRowCount())
    }

    @Test fun identifiersUseUnicodeCodePointBoundsAndRejectControls() {
        assertTrue(ledger.process(response("x".repeat(256))).isCreated())
        assertTrue(ledger.process(response("y".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("bad\u0000id")) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("😀".repeat(256))).isCreated())
        assertTrue(ledger.process(response("😀".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("valid", event = "e".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(response("valid-control", event = "bad\u0001event")) is ProcessingResult.Invalid)
    }

    @Test fun commandIdentifiersAndReasonDetailsAreBounded() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "c".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "valid", detail = "d".repeat(257))) is ProcessingResult.Invalid)
        assertTrue(ledger.process(command(CommandType.BROKEN_LOOP, "valid-control", detail = "bad\u0002detail")) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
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
                ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED)))
        assertEquals(RequestState.RECONCILED_NOT_CONFIRMED, ledger.getRequest(created.requestId)?.state)
        assertEquals(1, ledger.requestCount())
        assertFalse(ledger.reconcileUncertain(created.requestId,
            ReconciliationEvidence("evidence-2", "second-check", 1_800_000_000_200,
                ReconciliationEvidence.Outcome.CONFIRMED_CREATED)))
    }

    @Test fun invalidEventsFailClosedWithoutWritingRequests() {
        assertTrue(ledger.process(response("  ")) is ProcessingResult.Invalid)
        assertEquals(0, ledger.requestCount())
        assertEquals(0, ledger.ledgerRowCount())
    }

    @Test fun retainedLedgerCapacityFailsClosedWithoutEviction() {
        val db = ledger.writableDatabase
        db.beginTransaction()
        try {
            repeat(ShouterLedger.MAX_LEDGER_ROWS) { index ->
                db.execSQL(
                    """INSERT INTO event_audit
                        (event_id, schema_version, participant_id, event_type, disposition, occurred_at_ms, recorded_at_ms)
                        VALUES (?, 1, ?, ?, 'SEED', 1, 1)""".trimIndent(),
                    arrayOf("seed-$index", ParticipantIds.GPT_WEB, EventType.RESPONSE_FINISHED.name)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        assertEquals(ShouterLedger.MAX_LEDGER_ROWS, ledger.ledgerRowCount())

        assertTrue(ledger.process(response("overflow")) is ProcessingResult.CapacityExceeded)
        assertEquals(ShouterLedger.MAX_LEDGER_ROWS, ledger.ledgerRowCount())
        assertEquals(0, ledger.requestCount())
    }

    @Test fun upgradeFromShippedV2SchemaPreservesRequestsAndReservations() {
        ledger.close()
        context.deleteDatabase(ShouterLedger.DATABASE_NAME)
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(ShouterLedger.DATABASE_NAME), null)
        db.execSQL("""CREATE TABLE response_reservations (
            participant_id TEXT NOT NULL, response_id TEXT NOT NULL, request_id TEXT NOT NULL,
            PRIMARY KEY (participant_id, response_id))""".trimIndent())
        db.execSQL("""CREATE TABLE command_reservations (
            participant_id TEXT NOT NULL, command_type TEXT NOT NULL, command_id TEXT NOT NULL,
            request_id TEXT NOT NULL, PRIMARY KEY (participant_id, command_type, command_id))""".trimIndent())
        db.execSQL("""CREATE TABLE local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, detail TEXT, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER, uncertain_reason TEXT,
            reconciliation_evidence_id TEXT, reconciliation_source TEXT,
            reconciliation_outcome TEXT, reconciled_at_ms INTEGER)""".trimIndent())
        db.execSQL("""CREATE TABLE event_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL,
            schema_version INTEGER NOT NULL, participant_id TEXT NOT NULL, event_type TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("CREATE INDEX event_audit_identity_idx ON event_audit(participant_id, event_type, response_id, command_type, command_id)")
        db.execSQL("CREATE INDEX local_requests_state_idx ON local_requests(state, created_at_ms)")
        db.execSQL("""INSERT INTO local_requests
            (request_id, participant_id, request_type, content, state, created_at_ms)
            VALUES ('legacy-request', 'gpt-web', 'ACTIVATE', 'Wake up and read', 'PENDING', 1800000000000)""")
        db.execSQL("""INSERT INTO response_reservations(participant_id, response_id, request_id)
            VALUES ('gpt-web', 'legacy-response', 'legacy-request')""")
        db.version = 2
        db.close()

        ledger = ShouterLedger(context)
        assertEquals("legacy-request", ledger.getRequest("legacy-request")?.requestId)
        assertTrue(ledger.process(response("legacy-response", "after-upgrade")) is ProcessingResult.Duplicate)
        assertTrue(ledger.process(response("new-response", "new-event")) is ProcessingResult.Created)
        assertEquals(2, ledger.requestCount())
    }

    @Test fun partialV2SchemaRepairAddsMissingTablesWithoutDroppingRows() {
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

    private fun ProcessingResult.isCreated() = this is ProcessingResult.Created
}
