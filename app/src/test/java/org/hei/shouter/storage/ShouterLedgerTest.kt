package org.hei.shouter.storage

import android.content.Context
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

    @Test fun sameCommandIdFromDifferentParticipantIsIndependent() {
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "shared", participant = ParticipantIds.GPT_WEB)).isCreated())
        assertTrue(ledger.process(command(CommandType.OWNER_ATTENTION, "shared", participant = ParticipantIds.CHATGPT_ANDROID)).isCreated())
        assertEquals(2, ledger.requestCount())
    }

    private fun ProcessingResult.isCreated() = this is ProcessingResult.Created
}
