package org.hei.shouter.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

/**
 * Versioned, platform-neutral event envelope. It deliberately has no response-body field.
 *
 * RESPONSE_FINISHED identity is (participant, responseId), independent of eventId and
 * schemaVersion. Command identity is (participant, eventType, commandId).
 */
data class NormalizedShouterEvent(
    val schemaVersion: Int,
    val participant: ShouterParticipant,
    val eventType: ShouterEventType,
    val eventId: String,
    val producerId: String,
    val provenanceRef: String,
    val responseId: String? = null,
    val commandId: String? = null,
    val category: String? = null
)

enum class ShouterParticipant { GPT_WEB, CHATGPT_ANDROID }

enum class ShouterEventType {
    RESPONSE_FINISHED,
    OWNER_ATTENTION_REQUESTED,
    BROKEN_LOOP_REPORTED
}

enum class ShouterRequestType { ACTIVATION, OWNER_NOTIFICATION }

enum class ShouterLedgerState { REQUEST_CREATED, UNCERTAIN, FAILED }

sealed class ShouterEventValidation {
    data class Valid(val event: NormalizedShouterEvent) : ShouterEventValidation()
    data class Invalid(val reason: String) : ShouterEventValidation()
}

/** Strict validation and canonicalization shared by every platform adapter. */
object ShouterEventValidator {
    const val CURRENT_SCHEMA_VERSION = 1
    private const val MAX_IDENTIFIER_CODE_POINTS = 256
    private const val MAX_CATEGORY_CODE_POINTS = 64

    fun validate(input: NormalizedShouterEvent): ShouterEventValidation {
        if (input.schemaVersion != CURRENT_SCHEMA_VERSION) {
            return ShouterEventValidation.Invalid("UNSUPPORTED_SCHEMA_VERSION")
        }

        val eventId = canonicalIdentifier(input.eventId)
            ?: return ShouterEventValidation.Invalid("INVALID_EVENT_ID")
        val producerId = canonicalIdentifier(input.producerId)
            ?: return ShouterEventValidation.Invalid("INVALID_PRODUCER_ID")
        val provenanceRef = canonicalIdentifier(input.provenanceRef)
            ?: return ShouterEventValidation.Invalid("INVALID_PROVENANCE_REFERENCE")

        return when (input.eventType) {
            ShouterEventType.RESPONSE_FINISHED -> {
                val responseId = canonicalIdentifier(input.responseId)
                    ?: return ShouterEventValidation.Invalid("INVALID_RESPONSE_ID")
                if (input.commandId != null || input.category != null) {
                    return ShouterEventValidation.Invalid("UNEXPECTED_RESPONSE_FINISHED_FIELDS")
                }
                ShouterEventValidation.Valid(
                    input.copy(
                        eventId = eventId,
                        producerId = producerId,
                        provenanceRef = provenanceRef,
                        responseId = responseId
                    )
                )
            }

            ShouterEventType.OWNER_ATTENTION_REQUESTED,
            ShouterEventType.BROKEN_LOOP_REPORTED -> {
                val commandId = canonicalIdentifier(input.commandId)
                    ?: return ShouterEventValidation.Invalid("INVALID_COMMAND_ID")
                val category = canonicalCategory(input.category)
                    ?: return ShouterEventValidation.Invalid("INVALID_CATEGORY")
                if (input.responseId != null) {
                    return ShouterEventValidation.Invalid("UNEXPECTED_COMMAND_RESPONSE_ID")
                }
                ShouterEventValidation.Valid(
                    input.copy(
                        eventId = eventId,
                        producerId = producerId,
                        provenanceRef = provenanceRef,
                        commandId = commandId,
                        category = category
                    )
                )
            }
        }
    }

    private fun canonicalIdentifier(value: String?): String? {
        val normalized = value?.trim() ?: return null
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length) > MAX_IDENTIFIER_CODE_POINTS) {
            return null
        }
        if (normalized.any { it.code < 0x20 || it.code in 0x7f..0x9f }) return null
        return normalized
    }

    private fun canonicalCategory(value: String?): String? {
        val normalized = value?.trim() ?: return null
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length) > MAX_CATEGORY_CODE_POINTS) {
            return null
        }
        if (normalized.any { it.code < 0x20 || it.code in 0x7f..0x9f }) return null
        return normalized
    }
}

data class ShouterDurableRequest(
    val type: ShouterRequestType,
    /** Non-empty only for the fixed activation request. Never contains observed response text. */
    val payload: String,
    val category: String?,
    val participant: ShouterParticipant
)

sealed class ShouterLedgerResult {
    data class Created(val rowId: Long, val request: ShouterDurableRequest) : ShouterLedgerResult()
    data class Duplicate(val existingState: ShouterLedgerState) : ShouterLedgerResult()
    data class Rejected(val reason: String) : ShouterLedgerResult()
    data object CapacityExceeded : ShouterLedgerResult()
    data object StorageFailure : ShouterLedgerResult()
}

/**
 * App-private SQLite ledger. Identity reservation and typed local request creation
 * are committed in the same transaction. This class never performs external effects.
 */
class ShouterEventLedger(
    context: Context,
    databaseName: String = DEFAULT_DATABASE_NAME
) : SQLiteOpenHelper(context.applicationContext, databaseName, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                participant_id TEXT NOT NULL CHECK(participant_id IN ('GPT_WEB', 'CHATGPT_ANDROID')),
                identity_kind TEXT NOT NULL CHECK(identity_kind IN ('RESPONSE', 'COMMAND')),
                identity_type TEXT NOT NULL,
                identity_id TEXT NOT NULL,
                schema_version INTEGER NOT NULL,
                event_id TEXT NOT NULL,
                producer_id TEXT NOT NULL,
                provenance_ref TEXT NOT NULL,
                event_type TEXT NOT NULL,
                request_type TEXT NOT NULL CHECK(request_type IN ('ACTIVATION', 'OWNER_NOTIFICATION')),
                request_payload TEXT NOT NULL,
                category TEXT,
                state TEXT NOT NULL CHECK(state IN ('REQUEST_CREATED', 'UNCERTAIN', 'FAILED')),
                UNIQUE(participant_id, identity_kind, identity_type, identity_id)
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Never drop or recreate identity history. Unknown migrations fail closed.
        throw IllegalStateException("No safe Shouter ledger migration from $oldVersion to $newVersion")
    }

    fun reserve(event: NormalizedShouterEvent): ShouterLedgerResult {
        val validated = ShouterEventValidator.validate(event)
        if (validated is ShouterEventValidation.Invalid) {
            return ShouterLedgerResult.Rejected(validated.reason)
        }
        val normalized = (validated as ShouterEventValidation.Valid).event
        val identity = identityFor(normalized)
        val request = requestFor(normalized)

        return try {
            val db = writableDatabase
            var result: ShouterLedgerResult? = null
            db.beginTransaction()
            try {
                val existingState = findExistingState(
                    db, normalized.participant, identity.kind, identity.type, identity.id
                )
                if (existingState != null) {
                    result = ShouterLedgerResult.Duplicate(existingState)
                } else if (countRows(db) >= MAX_LEDGER_ROWS) {
                    result = ShouterLedgerResult.CapacityExceeded
                } else {
                    val values = ContentValues().apply {
                        put("participant_id", normalized.participant.name)
                        put("identity_kind", identity.kind)
                        put("identity_type", identity.type)
                        put("identity_id", identity.id)
                        put("schema_version", normalized.schemaVersion)
                        put("event_id", normalized.eventId)
                        put("producer_id", normalized.producerId)
                        put("provenance_ref", normalized.provenanceRef)
                        put("event_type", normalized.eventType.name)
                        put("request_type", request.type.name)
                        put("request_payload", request.payload)
                        if (request.category == null) putNull("category") else put("category", request.category)
                        put("state", ShouterLedgerState.REQUEST_CREATED.name)
                    }
                    val rowId = db.insertOrThrow(TABLE_EVENTS, null, values)
                    result = ShouterLedgerResult.Created(rowId, request)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            result ?: ShouterLedgerResult.StorageFailure
        } catch (_: SQLiteException) {
            ShouterLedgerResult.StorageFailure
        } catch (_: IllegalStateException) {
            ShouterLedgerResult.StorageFailure
        }
    }

    /** Test/diagnostic count only; it exposes no event or response content. */
    fun entryCount(): Int = try {
        countRows(readableDatabase)
    } catch (_: SQLiteException) {
        -1
    }

    private fun identityFor(event: NormalizedShouterEvent): EventIdentity =
        when (event.eventType) {
            ShouterEventType.RESPONSE_FINISHED ->
                EventIdentity("RESPONSE", ShouterEventType.RESPONSE_FINISHED.name, event.responseId!!)
            ShouterEventType.OWNER_ATTENTION_REQUESTED,
            ShouterEventType.BROKEN_LOOP_REPORTED ->
                EventIdentity("COMMAND", event.eventType.name, event.commandId!!)
        }

    private fun requestFor(event: NormalizedShouterEvent): ShouterDurableRequest =
        when (event.eventType) {
            ShouterEventType.RESPONSE_FINISHED ->
                ShouterDurableRequest(
                    ShouterRequestType.ACTIVATION,
                    ACTIVATION_PAYLOAD,
                    null,
                    event.participant
                )
            ShouterEventType.OWNER_ATTENTION_REQUESTED,
            ShouterEventType.BROKEN_LOOP_REPORTED ->
                ShouterDurableRequest(
                    ShouterRequestType.OWNER_NOTIFICATION,
                    "",
                    event.category,
                    event.participant
                )
        }

    private fun findExistingState(
        db: SQLiteDatabase,
        participant: ShouterParticipant,
        identityKind: String,
        identityType: String,
        identityId: String
    ): ShouterLedgerState? {
        db.query(
            TABLE_EVENTS,
            arrayOf("state"),
            "participant_id = ? AND identity_kind = ? AND identity_type = ? AND identity_id = ?",
            arrayOf(participant.name, identityKind, identityType, identityId),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return runCatching { ShouterLedgerState.valueOf(cursor.getString(0)) }.getOrNull()
                ?: ShouterLedgerState.UNCERTAIN
        }
    }

    private fun countRows(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM $TABLE_EVENTS", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private data class EventIdentity(
        val kind: String,
        val type: String,
        val id: String
    )

    companion object {
        const val DEFAULT_DATABASE_NAME = "shouter_event_ledger.db"
        const val MAX_LEDGER_ROWS = 10_000
        const val ACTIVATION_PAYLOAD = "Wake up and read"
        private const val DATABASE_VERSION = 1
        private const val TABLE_EVENTS = "shouter_event_ledger"
    }
}
