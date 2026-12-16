package org.hei.shouter.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import org.hei.shouter.core.*
import java.util.UUID

internal enum class LedgerFaultPoint { AFTER_RESERVATION, AFTER_REQUEST_INSERT, AFTER_AUDIT_INSERT }

/** Durable app-private ledger. A local request is not proof of external delivery. */
class ShouterLedger(
    context: Context,
    databaseName: String = DATABASE_NAME,
    private val maxLedgerEntries: Int = MAX_LEDGER_ENTRIES,
    private val maxActiveRequests: Int = MAX_ACTIVE_REQUESTS
) : SQLiteOpenHelper(context.applicationContext, databaseName, null, DATABASE_VERSION) {

    internal var faultInjector: ((LedgerFaultPoint) -> Unit)? = null

    init {
        require(maxLedgerEntries > 0) { "maxLedgerEntries must be positive" }
        require(maxActiveRequests > 0) { "maxActiveRequests must be positive" }
    }

    fun process(inputEvent: NormalizedEvent, nowEpochMs: Long = System.currentTimeMillis()): ProcessingResult {
        val event = inputEvent.canonicalized()
        when (val validation = event.validate()) {
            is EventValidation.Invalid -> return ProcessingResult.Invalid(validation.reason)
            EventValidation.Valid -> Unit
        }
        val requestId = UUID.randomUUID().toString()
        val db = try {
            writableDatabase
        } catch (failure: SQLiteException) {
            return ProcessingResult.StorageFailure(failure.message ?: "SQLite database could not be opened")
        }
        try {
            db.beginTransaction()
        } catch (failure: SQLiteException) {
            return ProcessingResult.StorageFailure(failure.message ?: "SQLite transaction could not start")
        }
        try {
            val reservation = when (event.type) {
                EventType.RESPONSE_FINISHED -> reserveResponse(db, event, requestId)
                EventType.OWNER_ATTENTION_REQUESTED, EventType.BROKEN_LOOP_REPORTED ->
                    reserveCommand(db, event, requestId)
            }
            if (!reservation.created) {
                ensureCaseForReservation(db, reservation.existingRequestId!!)
                insertAudit(db, event, "DUPLICATE", reservation.existingRequestId)
                db.setTransactionSuccessful()
                return ProcessingResult.Duplicate(reservation.existingRequestId)
            }

            // The retained identity ledger has a hard 10,000-entry ceiling. A rejected
            // reservation is rolled back with this transaction; no key is evicted.
            if (reservationCount(db) > maxLedgerEntries) {
                return ProcessingResult.CapacityExceeded(maxLedgerEntries, "RETAINED_LEDGER_ENTRIES")
            }

            // A separate active-work ceiling provides backpressure without replacing
            // the 10,000-entry retained identity-ledger limit.
            val activeCount = db.rawQuery(
                "SELECT COUNT(*) FROM local_requests WHERE state IN (?, ?)",
                arrayOf(RequestState.PENDING.name, RequestState.UNCERTAIN.name)
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            if (activeCount >= maxActiveRequests) {
                return ProcessingResult.CapacityExceeded(maxActiveRequests, "ACTIVE_REQUESTS")
            }

            faultInjector?.invoke(LedgerFaultPoint.AFTER_RESERVATION)

            val requestType = requestTypeFor(event)
            val content = contentFor(event)
            db.insertOrThrow("local_requests", null, ContentValues().apply {
                put("request_id", requestId)
                put("participant_id", event.participantId)
                put("request_type", requestType.name)
                put("content", content)
                put("detail", event.detail)
                put("state", RequestState.PENDING.name)
                put("created_at_ms", nowEpochMs)
            })
            faultInjector?.invoke(LedgerFaultPoint.AFTER_REQUEST_INSERT)
            insertAudit(db, event, "REQUEST_CREATED", requestId)
            faultInjector?.invoke(LedgerFaultPoint.AFTER_AUDIT_INSERT)
            db.setTransactionSuccessful()
            return ProcessingResult.Created(
                LocalRequest(requestId, event.participantId, requestType, content, RequestState.PENDING, nowEpochMs, event.detail)
            )
        } catch (failure: SQLiteException) {
            return ProcessingResult.StorageFailure(failure.message ?: "SQLite processing failed")
        } finally {
            db.endTransaction()
        }
    }

    fun markUncertain(requestId: String, reason: String, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        require(reason.isNotBlank()) { "reason is required" }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val request = readRequest(db, requestId) ?: return false
            if (request.state != RequestState.PENDING && request.state != RequestState.UNCERTAIN) return false
            db.update("local_requests", ContentValues().apply {
                put("state", RequestState.UNCERTAIN.name)
                put("uncertain_reason", reason)
                put("updated_at_ms", nowEpochMs)
            }, "request_id = ?", arrayOf(requestId))
            val snapshot = reservationSnapshot(db, requestId) ?: return false
            insertOrUpdateCase(db, snapshot, reason)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Scans retained identity keys without replaying work. Any reservation whose request
     * is missing or whose request payload cannot be matched is surfaced as UNCERTAIN.
     */
    fun recoverInconsistentRecords(): List<RecoveryFinding> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val findings = recoverInconsistentRecords(db)
            db.setTransactionSuccessful()
            return findings
        } finally {
            db.endTransaction()
        }
    }

    private fun recoverInconsistentRecords(db: SQLiteDatabase): List<RecoveryFinding> {
        val findings = mutableListOf<RecoveryFinding>()
        val identities = mutableListOf<Pair<String, String>>()
        db.rawQuery("SELECT request_id, participant_id, response_id FROM response_reservations", null).use { c ->
            while (c.moveToNext()) identities.add(Pair(c.getString(0), "RESPONSE"))
        }
        db.rawQuery("SELECT request_id, participant_id, command_type || ':' || command_id FROM command_reservations", null).use { c ->
            while (c.moveToNext()) identities.add(Pair(c.getString(0), "COMMAND"))
        }
        for ((requestId, kind) in identities) {
            val snapshot = reservationSnapshot(db, requestId) ?: continue
            val request = readRequest(db, requestId)
            val matches = snapshot.payloadVerified && request != null && requestMatches(request, snapshot)
            if (!matches) {
                val reason = when {
                    !snapshot.payloadVerified -> "Original event audit is missing or does not match the retained identity key"
                    request == null -> "Identity reservation has no matching local request"
                    else -> "Local request identity or payload does not match its original event"
                }
                insertOrUpdateCase(db, snapshot, reason)
                if (request != null) {
                    db.update("local_requests", ContentValues().apply {
                        put("state", RequestState.UNCERTAIN.name)
                        put("uncertain_reason", reason)
                        put("updated_at_ms", System.currentTimeMillis())
                    }, "request_id = ?", arrayOf(requestId))
                }
                findings += RecoveryFinding(requestId, kind, snapshot.identityValue, reason)
            }
        }
        return findings
    }

    /**
     * Reconciliation is a local, explicit operator decision. A matching request is never
     * recreated. A no-request decision retains the original reservation as a tombstone.
     */
    fun reconcileUncertain(
        requestId: String,
        decision: ReconciliationDecision,
        evidence: ReconciliationEvidence
    ): ReconciliationResult {
        evidence.validate()
        val db = try {
            writableDatabase
        } catch (_: SQLiteException) {
            return ReconciliationResult.STORAGE_FAILURE
        }
        try {
            db.beginTransaction()
        } catch (_: SQLiteException) {
            return ReconciliationResult.STORAGE_FAILURE
        }
        try {
            val case = readCase(db, requestId) ?: return ReconciliationResult.NOT_FOUND
            if (case.state != ReconciliationCaseState.UNCERTAIN) return ReconciliationResult.NOT_FOUND

            val request = readRequest(db, requestId)
            val evidenceIsDefinitive = evidence.localInspectionComplete &&
                !evidence.ambiguous && !evidence.externalActionObserved

            val result = when (decision) {
                ReconciliationDecision.CONFIRM_REQUEST_EXISTS -> {
                    if (evidenceIsDefinitive && request != null && requestMatches(request, case)) {
                        db.update("local_requests", ContentValues().apply {
                            put("state", RequestState.PENDING.name)
                            put("reconciliation_evidence_id", evidence.evidenceId)
                            put("reconciliation_source", evidence.source)
                            put("reconciliation_outcome", decision.name)
                            put("reconciled_at_ms", evidence.observedAtEpochMs)
                            put("updated_at_ms", System.currentTimeMillis())
                        }, "request_id = ?", arrayOf(requestId))
                        db.update("reconciliation_cases", ContentValues().apply {
                            put("state", ReconciliationCaseState.REQUEST_CREATED.name)
                            put("updated_at_ms", System.currentTimeMillis())
                        }, "case_id = ?", arrayOf(case.caseId))
                        ReconciliationResult.RESOLVED_REQUEST_EXISTS
                    } else {
                        ReconciliationResult.REJECTED_UNCERTAIN
                    }
                }
                ReconciliationDecision.CONFIRM_NO_REQUEST_NO_ACTION -> {
                    if (evidenceIsDefinitive && request == null) {
                        // This core has no external-effect adapter. The reservation remains
                        // untouched, so a replay continues to deduplicate against this tombstone.
                        db.update("reconciliation_cases", ContentValues().apply {
                            put("state", ReconciliationCaseState.FAILED.name)
                            put("updated_at_ms", System.currentTimeMillis())
                        }, "case_id = ?", arrayOf(case.caseId))
                        ReconciliationResult.RESOLVED_NO_REQUEST_NO_ACTION
                    } else {
                        ReconciliationResult.REJECTED_UNCERTAIN
                    }
                }
            }

            db.insertOrThrow("reconciliation_audit", null, ContentValues().apply {
                put("request_id", requestId)
                put("actor", evidence.actor)
                put("decision_reason", evidence.reason)
                put("evidence_id", evidence.evidenceId)
                put("evidence_source", evidence.source)
                put("outcome", "${decision.name}:${result.name}")
                put("observed_at_ms", evidence.observedAtEpochMs)
                put("recorded_at_ms", System.currentTimeMillis())
            })
            db.setTransactionSuccessful()
            return result
        } catch (_: SQLiteException) {
            return ReconciliationResult.STORAGE_FAILURE
        } finally {
            db.endTransaction()
        }
    }

    fun getRequest(requestId: String): LocalRequest? = readRequest(readableDatabase, requestId)

    fun getReconciliationCase(requestId: String): ReconciliationCase? = readCase(readableDatabase, requestId)

    fun requestCount(): Int = count(readableDatabase, "local_requests")
    fun reconciliationAuditCount(): Int = count(readableDatabase, "reconciliation_audit")
    fun reconciliationCaseCount(): Int = count(readableDatabase, "reconciliation_cases")
    fun eventAuditCount(): Int = count(readableDatabase, "event_audit")
    fun reservationCount(): Int = reservationCount(readableDatabase)

    private fun count(db: SQLiteDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) }

    private fun reservationCount(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT (SELECT COUNT(*) FROM response_reservations) + (SELECT COUNT(*) FROM command_reservations)", null)
            .use { it.moveToFirst(); it.getInt(0) }

    private data class ReservationResult(val created: Boolean, val existingRequestId: String?)
    private data class ReservationSnapshot(
        val requestId: String,
        val participantId: String,
        val identityType: String,
        val identityValue: String,
        val expectedRequestType: LocalRequestType,
        val expectedContent: String,
        val expectedDetail: String?,
        val payloadVerified: Boolean
    )

    private fun requestTypeFor(event: NormalizedEvent): LocalRequestType = when (event.type) {
        EventType.RESPONSE_FINISHED -> LocalRequestType.ACTIVATE
        EventType.OWNER_ATTENTION_REQUESTED -> LocalRequestType.OWNER_ATTENTION
        EventType.BROKEN_LOOP_REPORTED -> LocalRequestType.BROKEN_LOOP
    }

    private fun contentFor(event: NormalizedEvent): String = when (event.type) {
        EventType.RESPONSE_FINISHED -> ShouterContent.ACTIVATION
        EventType.OWNER_ATTENTION_REQUESTED -> ShouterContent.OWNER_ATTENTION
        EventType.BROKEN_LOOP_REPORTED -> ShouterContent.BROKEN_LOOP
    }

    private fun reserveResponse(db: SQLiteDatabase, event: NormalizedEvent, requestId: String): ReservationResult {
        val responseId = event.responseId!!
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
        val commandId = event.commandId!!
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
            put("event_id", event.eventId)
            put("schema_version", event.schemaVersion)
            put("participant_id", event.participantId)
            put("event_type", event.type.name)
            put("producer_id", event.producerId)
            put("provenance_ref", event.provenanceRef)
            put("response_id", event.responseId)
            put("command_type", event.commandType?.name)
            put("command_id", event.commandId)
            put("disposition", disposition)
            put("request_id", requestId)
            put("occurred_at_ms", event.occurredAtEpochMs)
            put("recorded_at_ms", System.currentTimeMillis())
            put("detail", event.detail)
        })
    }

    private fun reservationSnapshot(db: SQLiteDatabase, requestId: String): ReservationSnapshot? {
        db.query("response_reservations", arrayOf("participant_id", "response_id"),
            "request_id = ?", arrayOf(requestId), null, null, null).use { c ->
            if (c.moveToFirst()) {
                val participant = c.getString(0)
                val responseId = c.getString(1)
                val audit = readAuditPayload(db, requestId)
                val verified = audit != null && audit.participantId == participant &&
                    audit.eventType == EventType.RESPONSE_FINISHED.name && audit.identityValue == responseId &&
                    audit.producerId != "legacy-unknown" && audit.provenanceRef != "legacy-unknown" &&
                    auditIdentityMappingIsUnique(db, participant, EventType.RESPONSE_FINISHED.name, "RESPONSE", responseId)
                return ReservationSnapshot(requestId, participant, "RESPONSE", responseId,
                    LocalRequestType.ACTIVATE, ShouterContent.ACTIVATION, audit?.detail, verified)
            }
        }
        db.query("command_reservations", arrayOf("participant_id", "command_type", "command_id"),
            "request_id = ?", arrayOf(requestId), null, null, null).use { c ->
            if (c.moveToFirst()) {
                val participant = c.getString(0)
                val commandType = c.getString(1)
                val commandId = c.getString(2)
                val requestType = if (commandType == CommandType.OWNER_ATTENTION.name) LocalRequestType.OWNER_ATTENTION else LocalRequestType.BROKEN_LOOP
                val expectedEvent = if (commandType == CommandType.OWNER_ATTENTION.name)
                    EventType.OWNER_ATTENTION_REQUESTED.name else EventType.BROKEN_LOOP_REPORTED.name
                val expectedContent = if (requestType == LocalRequestType.OWNER_ATTENTION)
                    ShouterContent.OWNER_ATTENTION else ShouterContent.BROKEN_LOOP
                val audit = readAuditPayload(db, requestId)
                val verified = audit != null && audit.participantId == participant &&
                    audit.eventType == expectedEvent && audit.identityValue == "$commandType:$commandId" &&
                    audit.producerId != "legacy-unknown" && audit.provenanceRef != "legacy-unknown" &&
                    auditIdentityMappingIsUnique(db, participant, expectedEvent, "COMMAND", "$commandType:$commandId")
                return ReservationSnapshot(requestId, participant, "COMMAND", "$commandType:$commandId",
                    requestType, expectedContent, audit?.detail, verified)
            }
        }
        return null
    }

    private data class AuditPayload(
        val participantId: String,
        val eventType: String,
        val identityValue: String,
        val producerId: String,
        val provenanceRef: String,
        val detail: String?
    )

    private fun auditIdentityMappingIsUnique(
        db: SQLiteDatabase,
        participantId: String,
        eventType: String,
        identityType: String,
        identityValue: String
    ): Boolean {
        val sql = if (identityType == "RESPONSE") {
            "SELECT COUNT(DISTINCT request_id), SUM(CASE WHEN request_id IS NULL THEN 1 ELSE 0 END) FROM event_audit WHERE participant_id = ? AND event_type = ? AND response_id = ?"
        } else {
            "SELECT COUNT(DISTINCT request_id), SUM(CASE WHEN request_id IS NULL THEN 1 ELSE 0 END) FROM event_audit WHERE participant_id = ? AND event_type = ? AND command_type || ':' || command_id = ?"
        }
        return db.rawQuery(sql, arrayOf(participantId, eventType, identityValue)).use { c ->
            c.moveToFirst() && c.getInt(0) == 1 && c.getInt(1) == 0
        }
    }

    private fun readAuditPayload(db: SQLiteDatabase, requestId: String): AuditPayload? {
        db.rawQuery(
            """SELECT participant_id, event_type,
                CASE WHEN response_id IS NOT NULL THEN response_id
                     WHEN command_id IS NOT NULL THEN command_type || ':' || command_id
                     ELSE '' END, producer_id, provenance_ref, detail
               FROM event_audit WHERE request_id = ? ORDER BY audit_id ASC LIMIT 1""",
            arrayOf(requestId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return AuditPayload(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5))
        }
    }

    private fun ensureCaseForReservation(db: SQLiteDatabase, requestId: String) {
        val snapshot = reservationSnapshot(db, requestId) ?: return
        val request = readRequest(db, requestId)
        if (!snapshot.payloadVerified || request == null || !requestMatches(request, snapshot)) {
            val reason = if (request == null) "Identity reservation has no matching local request"
                else "Local request identity or payload does not match its original event"
            insertOrUpdateCase(db, snapshot, reason)
            if (request != null) {
                db.update("local_requests", ContentValues().apply {
                    put("state", RequestState.UNCERTAIN.name)
                    put("uncertain_reason", reason)
                    put("updated_at_ms", System.currentTimeMillis())
                }, "request_id = ?", arrayOf(requestId))
            }
        }
    }

    private fun insertOrUpdateCase(db: SQLiteDatabase, snapshot: ReservationSnapshot, reason: String) {
        val existing = readCase(db, snapshot.requestId)
        if (existing == null) {
            db.insertOrThrow("reconciliation_cases", null, ContentValues().apply {
                put("case_id", UUID.randomUUID().toString())
                put("request_id", snapshot.requestId)
                put("participant_id", snapshot.participantId)
                put("identity_type", snapshot.identityType)
                put("identity_value", snapshot.identityValue)
                put("expected_request_type", snapshot.expectedRequestType.name)
                put("expected_content", snapshot.expectedContent)
                put("expected_detail", snapshot.expectedDetail)
                put("payload_verified", if (snapshot.payloadVerified) 1 else 0)
                put("state", ReconciliationCaseState.UNCERTAIN.name)
                put("reason", reason)
                put("created_at_ms", System.currentTimeMillis())
                put("updated_at_ms", System.currentTimeMillis())
            })
        } else {
            db.update("reconciliation_cases", ContentValues().apply {
                put("reason", reason)
                put("payload_verified", if (snapshot.payloadVerified) 1 else 0)
                if (existing.state != ReconciliationCaseState.FAILED) {
                    put("state", ReconciliationCaseState.UNCERTAIN.name)
                }
                put("updated_at_ms", System.currentTimeMillis())
            }, "case_id = ?", arrayOf(existing.caseId))
        }
    }

    private fun requestMatches(request: LocalRequest, snapshot: ReservationSnapshot): Boolean =
        request.requestId == snapshot.requestId &&
            request.participantId == snapshot.participantId &&
            request.type == snapshot.expectedRequestType &&
            request.content == snapshot.expectedContent &&
            request.detail == snapshot.expectedDetail

    private fun requestMatches(request: LocalRequest, case: ReconciliationCase): Boolean =
        case.payloadVerified &&
            request.requestId == case.requestId &&
            request.participantId == case.participantId &&
            request.type == case.expectedRequestType &&
            request.content == case.expectedContent &&
            request.detail == case.expectedDetail

    private fun readRequest(db: SQLiteDatabase, requestId: String): LocalRequest? {
        db.query("local_requests", null, "request_id = ?", arrayOf(requestId), null, null, null).use { c ->
            if (!c.moveToFirst()) return null
            return c.toLocalRequest()
        }
    }

    private fun readCase(db: SQLiteDatabase, requestId: String): ReconciliationCase? {
        db.query("reconciliation_cases", null, "request_id = ?", arrayOf(requestId), null, null, null).use { c ->
            if (!c.moveToFirst()) return null
            return ReconciliationCase(
                caseId = c.getString(c.getColumnIndexOrThrow("case_id")),
                requestId = c.getString(c.getColumnIndexOrThrow("request_id")),
                participantId = c.getString(c.getColumnIndexOrThrow("participant_id")),
                identityType = c.getString(c.getColumnIndexOrThrow("identity_type")),
                identityValue = c.getString(c.getColumnIndexOrThrow("identity_value")),
                expectedRequestType = LocalRequestType.valueOf(c.getString(c.getColumnIndexOrThrow("expected_request_type"))),
                expectedContent = c.getString(c.getColumnIndexOrThrow("expected_content")),
                expectedDetail = c.getString(c.getColumnIndexOrThrow("expected_detail")),
                payloadVerified = c.getInt(c.getColumnIndexOrThrow("payload_verified")) == 1,
                state = ReconciliationCaseState.valueOf(c.getString(c.getColumnIndexOrThrow("state"))),
                reason = c.getString(c.getColumnIndexOrThrow("reason"))
            )
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
        createIndexes(db)
    }

    /** Additive schema creation; migrations never drop reservation or audit history. */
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
            producer_id TEXT NOT NULL, provenance_ref TEXT NOT NULL,
            response_id TEXT, command_type TEXT, command_id TEXT, disposition TEXT NOT NULL,
            request_id TEXT, occurred_at_ms INTEGER NOT NULL, recorded_at_ms INTEGER NOT NULL, detail TEXT)""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS reconciliation_audit (
            reconciliation_id INTEGER PRIMARY KEY AUTOINCREMENT, request_id TEXT NOT NULL,
            actor TEXT NOT NULL, decision_reason TEXT NOT NULL, evidence_id TEXT NOT NULL,
            evidence_source TEXT NOT NULL, outcome TEXT NOT NULL, observed_at_ms INTEGER NOT NULL,
            recorded_at_ms INTEGER NOT NULL)""".trimIndent())
        db.execSQL("""CREATE TABLE IF NOT EXISTS reconciliation_cases (
            case_id TEXT PRIMARY KEY NOT NULL, request_id TEXT NOT NULL UNIQUE,
            participant_id TEXT NOT NULL, identity_type TEXT NOT NULL, identity_value TEXT NOT NULL,
            expected_request_type TEXT NOT NULL, expected_content TEXT NOT NULL, expected_detail TEXT,
            payload_verified INTEGER NOT NULL, state TEXT NOT NULL, reason TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)""".trimIndent())
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS event_audit_identity_idx ON event_audit(participant_id, event_type, response_id, command_type, command_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS local_requests_state_idx ON local_requests(state, created_at_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS reconciliation_cases_state_idx ON reconciliation_cases(state, updated_at_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        createSchema(db)
        // These nullable columns were optional in earlier v2/v3/v4 shapes. Add them
        // explicitly, then validate every column used by current reads and writes.
        listOf(
            "detail" to "TEXT",
            "updated_at_ms" to "INTEGER",
            "uncertain_reason" to "TEXT",
            "reconciliation_evidence_id" to "TEXT",
            "reconciliation_source" to "TEXT",
            "reconciliation_outcome" to "TEXT",
            "reconciled_at_ms" to "INTEGER"
        ).forEach { (column, type) -> ensureColumn(db, "local_requests", column, type) }
        listOf(
            "response_id" to "TEXT",
            "command_type" to "TEXT",
            "command_id" to "TEXT",
            "request_id" to "TEXT",
            "producer_id" to "TEXT NOT NULL DEFAULT 'legacy-unknown'",
            "provenance_ref" to "TEXT NOT NULL DEFAULT 'legacy-unknown'",
            "detail" to "TEXT"
        ).forEach { (column, type) -> ensureColumn(db, "event_audit", column, type) }

        requireColumns(db, "local_requests", setOf(
            "request_id", "participant_id", "request_type", "content", "detail", "state",
            "created_at_ms", "updated_at_ms", "uncertain_reason", "reconciliation_evidence_id",
            "reconciliation_source", "reconciliation_outcome", "reconciled_at_ms"
        ))
        requireColumns(db, "response_reservations", setOf("participant_id", "response_id", "request_id"))
        requireColumns(db, "command_reservations", setOf("participant_id", "command_type", "command_id", "request_id"))
        requireColumns(db, "event_audit", setOf(
            "audit_id", "event_id", "schema_version", "participant_id", "event_type", "producer_id",
            "provenance_ref", "response_id", "command_type", "command_id", "disposition", "request_id",
            "occurred_at_ms", "recorded_at_ms", "detail"
        ))
        requireColumns(db, "reconciliation_audit", setOf(
            "reconciliation_id", "request_id", "actor", "decision_reason", "evidence_id",
            "evidence_source", "outcome", "observed_at_ms", "recorded_at_ms"
        ))
        requireColumns(db, "reconciliation_cases", setOf(
            "case_id", "request_id", "participant_id", "identity_type", "identity_value",
            "expected_request_type", "expected_content", "expected_detail", "payload_verified",
            "state", "reason", "created_at_ms", "updated_at_ms"
        ))
        createIndexes(db)
    }

    private fun ensureColumn(db: SQLiteDatabase, table: String, column: String, type: String) {
        val columns = tableColumns(db, table)
        if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $type")
    }

    private fun requireColumns(db: SQLiteDatabase, table: String, required: Set<String>) {
        val missing = required - tableColumns(db, table)
        check(missing.isEmpty()) {
            "Unsupported legacy schema for $table; missing required columns: " + missing.sorted().joinToString()
        }
    }

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
        }
        return columns
    }

    private fun Cursor.toLocalRequest() = LocalRequest(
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
        const val DATABASE_VERSION = 5
        const val MAX_LEDGER_ENTRIES = 10_000
        const val MAX_ACTIVE_REQUESTS = 256
    }
}
