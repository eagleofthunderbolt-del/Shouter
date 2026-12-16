package org.hei.shouter.core

/**
 * Test-only adapter evidence. It cannot represent product delivery, external acceptance,
 * message submission, or Owner notification.
 */
data class FakeAdapterEvidence(
    val evidenceKind: String,
    val testRunId: String,
    val fixtureId: String,
    val adapterId: String,
    val adapterVersion: String,
    val requestId: String,
    val participantId: String,
    val correlatedIdentity: String,
    val outcome: Outcome,
    val sequence: Long,
    val testCaseId: String,
    val assertionPassed: Boolean
) {
    enum class Outcome { ACCEPTED, REJECTED, AMBIGUOUS }
    enum class TestDisposition { TEST_ACCEPTED, TEST_FAILED, TEST_UNCERTAIN }

    fun testDisposition(): TestDisposition = when (outcome) {
        Outcome.ACCEPTED -> TestDisposition.TEST_ACCEPTED
        Outcome.REJECTED -> TestDisposition.TEST_FAILED
        Outcome.AMBIGUOUS -> TestDisposition.TEST_UNCERTAIN
    }

    fun validateAgainst(expectedRequestId: String, expectedParticipantId: String, expectedIdentity: String) {
        require(evidenceKind == "TEST_FAKE_ADAPTER") { "evidence must be explicitly test-scoped" }
        listOf(testRunId, fixtureId, adapterId, adapterVersion, requestId, participantId, correlatedIdentity, testCaseId)
            .forEach { require(it.isNotBlank() && it.none { ch -> ch.isISOControl() }) { "fake evidence metadata is invalid" } }
        require(sequence > 0L) { "deterministic test sequence is required" }
        require(assertionPassed) { "the linked test assertion did not pass" }
        require(requestId == expectedRequestId) { "request correlation mismatch" }
        require(participantId == expectedParticipantId) { "participant correlation mismatch" }
        require(correlatedIdentity == expectedIdentity) { "event/command correlation mismatch" }
    }
}
