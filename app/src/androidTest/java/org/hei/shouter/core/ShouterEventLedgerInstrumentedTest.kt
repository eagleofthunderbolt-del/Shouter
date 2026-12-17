package org.hei.shouter.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Device/emulator SQLite tests. Reopening the helper verifies persisted database
 * state across repository recreation in one app process; it is not process-death proof.
 */
@RunWith(AndroidJUnit4::class)
class ShouterEventLedgerInstrumentedTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var ledger: ShouterEventLedger

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "shouter-ledger-test-${UUID.randomUUID()}.db"
        ledger = ShouterEventLedger(context, databaseName)
    }

    @After
    fun tearDown() {
        ledger.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun sameParticipantAndResponseIdWithDifferentEventIdsIsDuplicateAfterReopen() {
        val first = ledger.reserve(responseEvent(eventId = "event-a"))
        assertTrue(first is ShouterLedgerResult.Created)
        val created = first as ShouterLedgerResult.Created
        assertEquals(ShouterRequestType.ACTIVATION, created.request.type)
        assertEquals(ShouterEventLedger.ACTIVATION_PAYLOAD, created.request.payload)

        ledger.close()
        ledger = ShouterEventLedger(context, databaseName)
        val replay = ledger.reserve(responseEvent(eventId = "event-b"))

        assertEquals(ShouterLedgerResult.Duplicate(ShouterLedgerState.REQUEST_CREATED), replay)
        assertEquals(1, ledger.entryCount())
    }

    @Test
    fun sameResponseIdInDifferentParticipantsIsIndependent() {
        assertTrue(ledger.reserve(responseEvent(participant = ShouterParticipant.GPT_WEB)) is ShouterLedgerResult.Created)
        assertTrue(ledger.reserve(responseEvent(participant = ShouterParticipant.CHATGPT_ANDROID)) is ShouterLedgerResult.Created)
        assertEquals(2, ledger.entryCount())
    }

    @Test
    fun commandIdentityIncludesCommandTypeAndProducesTypedNotificationRequest() {
        val ownerAttention = commandEvent(
            type = ShouterEventType.OWNER_ATTENTION_REQUESTED,
            eventId = "event-1",
            commandId = "same-command",
            category = "OWNER_ATTENTION"
        )
        val duplicateOwnerAttention = ownerAttention.copy(eventId = "event-2")
        val brokenLoop = commandEvent(
            type = ShouterEventType.BROKEN_LOOP_REPORTED,
            eventId = "event-3",
            commandId = "same-command",
            category = "BROKEN_LOOP"
        )

        val created = ledger.reserve(ownerAttention)
        assertTrue(created is ShouterLedgerResult.Created)
        val request = (created as ShouterLedgerResult.Created).request
        assertEquals(ShouterRequestType.OWNER_NOTIFICATION, request.type)
        assertEquals("OWNER_ATTENTION", request.category)
        assertEquals("", request.payload)

        assertTrue(ledger.reserve(duplicateOwnerAttention) is ShouterLedgerResult.Duplicate)
        assertTrue(ledger.reserve(brokenLoop) is ShouterLedgerResult.Created)
        assertEquals(2, ledger.entryCount())
    }

    @Test
    fun concurrentDuplicateReservationsCreateExactlyOneRequest() {
        val workers = 8
        val executor = Executors.newFixedThreadPool(workers)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(workers)
        try {
            val futures = (0 until workers).map { index ->
                executor.submit<ShouterLedgerResult> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    ledger.reserve(responseEvent(eventId = "concurrent-event-$index"))
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val results = futures.map { it.get(20, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it is ShouterLedgerResult.Created })
            assertEquals(workers - 1, results.count { it is ShouterLedgerResult.Duplicate })
            assertEquals(1, ledger.entryCount())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun invalidEventCreatesNoLedgerRow() {
        val invalid = responseEvent().copy(responseId = "  ")
        assertEquals(
            ShouterLedgerResult.Rejected("INVALID_RESPONSE_ID"),
            ledger.reserve(invalid)
        )
        assertEquals(0, ledger.entryCount())
    }

    private fun responseEvent(
        participant: ShouterParticipant = ShouterParticipant.GPT_WEB,
        eventId: String = "event-1"
    ) = NormalizedShouterEvent(
        schemaVersion = 1,
        participant = participant,
        eventType = ShouterEventType.RESPONSE_FINISHED,
        eventId = eventId,
        producerId = "test-adapter",
        provenanceRef = "fixture:response-1",
        responseId = "response-1"
    )

    private fun commandEvent(
        type: ShouterEventType,
        eventId: String,
        commandId: String,
        category: String
    ) = NormalizedShouterEvent(
        schemaVersion = 1,
        participant = ShouterParticipant.CHATGPT_ANDROID,
        eventType = type,
        eventId = eventId,
        producerId = "test-adapter",
        provenanceRef = "fixture:$commandId",
        commandId = commandId,
        category = category
    )
}
