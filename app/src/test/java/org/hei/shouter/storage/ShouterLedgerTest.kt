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
    }

    @Test fun activeQueueCapacityFailsClosedAndDoesNotReserveOverflowIdentity() {
        repeat(ShouterLedger.MAX_ACTIVE_REQUESTS) { index ->
            assertTrue("request $index", ledger.process(response("capacity-$index")).isCreated())
        }
        assertTrue(ledger.process(response("overflow")) is ProcessingResult.CapacityExceeded)
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS, ledger.requestCount())

        val firstDuplicate = ledger.process(response("capacity-0")) as ProcessingResult.Duplicate
        assertTrue(ledger.markUncertain(firstDuplicate.existingRequestId, "test transition"))
        assertTrue(ledger.reconcileUncertain(firstDuplicate.existingRequestId,
            ReconciliationEvidence("capacity-evidence", "test", 1_800_000_000_200,
                ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED)))

        // Rejected event reservation rolled back with the transaction, so retry can proceed.
        assertTrue(ledger.process(response("overflow", "retry-event")).isCreated())
        assertEquals(ShouterLedger.MAX_ACTIVE_REQUESTS + 1, ledger.requestCount())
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

    private fun ProcessingResult.isCreated() = this is ProcessingResult.Created
}
