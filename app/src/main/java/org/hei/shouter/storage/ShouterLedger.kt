package org.hei.shouter.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.hei.shouter.core.*
import java.util.UUID

/** Durable app-private ledger. A local request is not proof of external delivery. */
class ShouterLedger(context: Context, databaseName: String = DATABASE_NAME) :
    SQLiteOpenHelper(context.applicationContext, databaseName, null, DATABASE_VERSION) {

    fun process(event: NormalizedEvent, nowEpochMs: Long = System.currentTimeMillis()): ProcessingResult {
        when (val validation = event.validate()) {
            is EventValidation.Invalid -> return ProcessingResult.Invalid(validation.reason)
            EventValidation.Valid -> Unit
        }
        val requestId = UUID.randomUUID().toString()
        val db = writableDatabase
        db.beginTransaction()
        try {
            val reservation = when (event.type) {
                EventType.RESPONSE_FINISHED -> reserveResponse(db, event, requestId)
                EventType.OWNER_ATTENTION_REQUESTED, EventType.BROKEN_LOOP_REPORTED ->
                    reserveCommand(db, event, requestId)
            }
            if (!reservation.created) {
                // Duplicate observations remain harmless at capacity. Their optional audit
                // row is omitted when the retained-ledger ceiling has already been reached.
                if (ledgerRowCount(db) < MAX_LEDGER_ROWS) {
                    insertAudit(db, event, "DUPLICATE", reservation.existingRequestId)
                }
                db.setTransactionSuccessful()
                return ProcessingResult.Duplicate(reservation.existingRequestId!!)
            }

            // The reservation is already inserted inside this transaction. Reserve room for
            // the request and its audit row as well; otherwise roll back the new identity.
            if (ledgerRowCount(db) + 2 > MAX_LEDGER_ROWS) {
                return ProcessingResult.CapacityExceeded(MAX_LEDGER_ROWS)
            }

            val requestType = when (event.type) {
                EventType.RESPONSE_FINISHED -> LocalRequestType.ACTIVATE
                EventType.OWNER_ATTENTION_REQUESTED -> LocalRequestType.OWNER_ATTENTION
                EventType.BROKEN_LOOP_REPORTED -> LocalRequestType.BROKEN_LOOP
            }
            val content = when (event.type) {
                EventType.RESPONSE_FINISHED -> ShouterContent.ACTIVATION
                EventType.OWNER_ATTENTION_REQUESTED -> ShouterContent.OWNER_ATTENTION
                EventType.BROKEN_LOOP_REPORTED -> ShouterContent.BROKEN_LOOP
            }
            db.insertOrThrow("local_requests", null, ContentValues().apply {
                put("request_id", requestId)
                put("participant_id", event.participantId)
                put("request_type", requestType.name)
                put("content", content)
                put("detail", event.detail?.trim())
                put("state", RequestState.PENDING.name)
                put("created_at_ms", nowEpochMs)
            })
            insertAudit(db, event, "REQUEST_CREATED", requestId)
            db.setTransactionSuccessful()
            return ProcessingResult.Created(
                LocalRequest(requestId, event.participantId, requestType, content, RequestState.PENDING, nowEpochMs, event.detail?.trim())
            )
        } finally {
            db.endTransaction()
        }
    }

    fun markUncertain(requestId: String, reason: String, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        InputValidation.requireValid(requestId, "requestId")
        InputValidation.requireValid(reason, "reason")
        val values = ContentValues().apply {
            put("state", RequestState.UNCERTAIN.name)
            put("uncertain_reason", reason.trim())
            put("updated_at_ms", nowEpochMs)
        }
        return writableDatabase.update("local_requests", values,
            "request_id = ? AND state = ?", arrayOf(requestId, RequestState.PENDING.name)) == 1
    }

    /** Records evidence locally; never recreates, requeues, or replays a request. */
    fun reconcileUncertain(requestId: String, evidence: ReconciliationEvidence): Boolean {
        InputValidation.requireValid(requestId, "requestId")
        evidence.validate()
        val state = when (evidence.outcome) {
            ReconciliationEvidence.Outcome.CONFIRMED_CREATED -> RequestState.RECONCILED_CONFIRMED
            ReconciliationEvidence.Outcome.CONFIRMED_NOT_CREATED -> RequestState.RECONCILED_NOT_CONFIRMED
        }
        val values = ContentValues().apply {
            put("state", state.name)
            put("reconciliation_evidence_id", evidence.evidenceId.trim())
            put("reconciliation_source", evidence.source.trim())
            put("reconciliation_outcome", evidence.outcome.name)
            put("reconciled_at_ms", evidence.observedAtEpochMs)
        }
        return writableDatabase.update("local_requests", values,
            "request_id = ? AND state = ?", arrayOf(requestId, RequestState.UNCERTAIN.name)) == 1
    }

    fun getRequest(requestId: String): LocalRequest? {
        readableDatabase.query("local_requests", null, "request_id = ?", arrayOf(requestId),
            null, null, null).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return cursor.toLocalRequest()
        }
    }

    fun requestCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM local_requests", null).use {
            it.moveToFirst()
            return it.getInt(0)
        }
    }

    /** Counts every retained row covered by the no-eviction capacity contract. */
    fun ledgerRowCount(): Int = ledgerRowCount(readableDatabase)

    private fun ledgerRowCount(db: SQLiteDatabase): Int =
        db.rawQuery(
            """SELECT
                (SELECT COUNT(*) FROM response_reservations) +
                (SELECT COUNT(*) FROM command_reservations) +
                (SELECT COUNT(*) FROM local_requests) +
                (SELECT COUNT(*) FROM event_audit)""".trimIndent(),
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

    private data class ReservationResult(val created: Boolean, val existingRequestId: String?)

    private fun reserveResponse(db: SQLiteDatabase, event: NormalizedEvent, requestId: String): ReservationResult {
        val responseId = event.responseId!!.trim()
        val inserted = db.insertWithOnConflict("response_reservations", null, ContentValues().apply {
            put("participant_id", event.participantId)
            put("response_id", responseId)
            put("request_id", requestId)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted != -1L) return ReservationResult(true, null)
        val existing = db.rawQuery(
            "SELECT request_id FROM response_reservations WHERE participant_id = ? AND response_id = ?",
            arrayOf(event.participantId, responseId)
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        return ReservationResult(false, existing ?: "unknown-existing-reservation")
    }

    private fun reserveCommand(db: SQLiteDatabase, event: NormalizedEvent, requestId: String): ReservationResult {
        val commandType = event.commandType!!.name
        val commandId = event.commandId!!.trim()
        val inserted = db.insertWithOnConflict("command_reservations", null, ContentValues().apply {
            put("participant_id", event.participantId)
            put("command_type", commandType)
            put("command_id", commandId)
            put("request_id", requestId)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted != -1L) return ReservationResult(true, null)
        val existing = db.rawQuery(
            "SELECT request_id FROM command_reservations WHERE participant_id = ? AND command_type = ? AND command_id = ?",
            arrayOf(event.participantId, commandType, commandId)
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        return ReservationResult(false, existing ?: "unknown-existing-reservation")
    }

    private fun insertAudit(db: SQLiteDatabase, event: NormalizedEvent, disposition: String, requestId: String?) {
        db.insertOrThrow("event_audit", null, ContentValues().apply {
            put("event_id", event.eventId.trim())
            put("schema_version", event.schemaVersion)
            put("participant_id", event.participantId)
            put("event_type", event.type.name)
            put("response_id", event.responseId?.trim())
            put("command_type", event.commandType?.name)
            put("command_id", event.commandId?.trim())
            put("disposition", disposition)
            put("request_id", requestId)
            put("occurred_at_ms", event.occurredAtEpochMs)
            put("recorded_at_ms", System.currentTimeMillis())
        })
    }

    override fun onCreate(db: SQLiteDatabase) = createSchema(db)

    /** Idempotent additive schema creation; existing rows are never dropped. */
    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS response_reservations (
            participant_id TEXT NOT NULL, response_id TEXT NOT NULL, request_id TEXT NOT NULL,
            PRIMARY KEY (participant_id, response_id))""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS command_reservations (
            participant_id TEXT NOT NULL, command_type TEXT NOT NULL, command_id TEXT NOT NULL,
            request_id TEXT NOT NULL, PRIMARY KEY (participant_id, command_type, command_id))""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS local_requests (
            request_id TEXT PRIMARY KEY NOT NULL, participant_id TEXT NOT NULL,
            request_type TEXT NOT NULL, content TEXT NOT NULL, detail TEXT, state TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER, uncertain_reason TEXT,
            reconciliation_evidence_id TEXT, reconciliation_source TEXT,
            reconciliation_outcome TEXT, reconciled_at_ms INTEGER)""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS event_audit (
            audit_id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL,
            schema_version INTEGER NOT NULL, participant_id TEXT NOT NULL, event_type TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS event_audit_identity_idx ON event_audit(participant_id, event_type, response_id, command_type, command_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS local_requests_state_idx ON local_requests(state, created_at_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Shipped v2 and current v3 use the same column layout. Recreate missing tables
        // and indexes without dropping or rewriting existing reservation/request rows.
        createSchema(db)
    }

    private fun android.database.Cursor.toLocalRequest() = LocalRequest(
        requestId = getString(getColumnIndexOrThrow("request_id")),
        participantId = getString(getColumnIndexOrThrow("participant_id")),
        type = LocalRequestType.valueOf(getString(getColumnIndexOrThrow("request_type"))),
        content = getString(getColumnIndexOrThrow("content")),
        state = RequestState.valueOf(getString(getColumnIndexOrThrow("state"))),
        createdAtEpochMs = getLong(getColumnIndexOrThrow("created_at_ms")),
        detail = getString(getColumnIndexOrThrow("detail")),
        uncertainReason = getString(getColumnIndexOrThrow("uncertain_reason")),
        reconciliationEvidenceId = getString(getColumnIndexOrThrow("reconciliation_evidence_id")),
        reconciliationOutcome = getString(getColumnIndexOrThrow("reconciliation_outcome"))
    )

    companion object {
        const val DATABASE_NAME = "shouter-ledger.db"
        const val DATABASE_VERSION = 3
        const val MAX_LEDGER_ROWS = 10_000
    }
}
