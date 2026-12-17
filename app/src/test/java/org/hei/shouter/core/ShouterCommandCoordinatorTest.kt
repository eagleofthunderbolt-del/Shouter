package org.hei.shouter.core

import org.junit.Assert.*
import org.junit.Test

class ShouterCommandCoordinatorTest {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
        )
    )

    private class FakeEffects : ShouterCommandCoordinator.Effects {
        val composerRequests = mutableListOf<String>()
        val notifications = mutableListOf<String>()
        val masterChanges = mutableListOf<Boolean>()
        var notificationResult = ShouterCommandCoordinator.NotificationResult.POSTED
        var throwOnNotification = false
        var throwOnComposer = false
        var throwOnMasterChange = false

        override fun requestComposerText(text: String) {
            if (throwOnComposer) error("composer failure")
            composerRequests += text
        }

        override fun notifyOwner(payload: String): ShouterCommandCoordinator.NotificationResult {
            notifications += payload
            if (throwOnNotification) error("notification failure")
            return notificationResult
        }

        override fun setMasterEnabled(enabled: Boolean) {
            if (throwOnMasterChange) error("preference failure")
            masterChanges += enabled
        }
    }

    private fun capture(text: String): BoundedSnapshotBuilder.SnapshotCapture =
        BoundedSnapshotBuilder().let { builder ->
            assertTrue(builder.visitNode())
            builder.appendText(text)
            builder.build()
        }

    @Test fun incompleteCaptureIsNeverParsedOrDispatched() {
        val effects = FakeEffects()
        val builder = BoundedSnapshotBuilder().apply {
            markIncomplete("node_limit")
            appendText("> //Shouter-NotifyOwner (unsafe)")
        }
        val result = ShouterCommandCoordinator(parser, effects).process(builder.build())
        assertTrue(result is ShouterCommandCoordinator.ProcessingResult.IgnoredIncomplete)
        assertTrue(effects.notifications.isEmpty())
        assertTrue(effects.masterChanges.isEmpty())
    }

    @Test fun activationRequestsExactComposerTextAndDoesNotSend() {
        val effects = FakeEffects()
        val result = ShouterCommandCoordinator(parser, effects)
            .process(capture("> //Shouter-ImDeactivating"))
        assertTrue(result is ShouterCommandCoordinator.ProcessingResult.EffectAttempted)
        assertEquals(listOf("Wake up and read"), effects.composerRequests)
        assertTrue(effects.notifications.isEmpty())
        assertTrue(effects.masterChanges.isEmpty())
    }

    @Test fun notifyOwnerDisablesMasterAfterPostedNotification() {
        assertOwnerNotificationAlwaysDisables(ShouterCommandCoordinator.NotificationResult.POSTED)
    }

    @Test fun notifyOwnerDisablesMasterAfterDeniedNotification() {
        assertOwnerNotificationAlwaysDisables(ShouterCommandCoordinator.NotificationResult.DENIED)
    }

    @Test fun notifyOwnerDisablesMasterAfterFailedNotification() {
        assertOwnerNotificationAlwaysDisables(ShouterCommandCoordinator.NotificationResult.FAILED)
    }

    @Test fun notifyOwnerDisablesMasterWhenNotificationAdapterThrows() {
        val effects = FakeEffects().apply { throwOnNotification = true }
        val result = ShouterCommandCoordinator(parser, effects)
            .process(capture("> //Shouter-NotifyOwner (Need your input)"))
        val owner = result as ShouterCommandCoordinator.ProcessingResult.OwnerNotified
        assertTrue(owner.notificationThrew)
        assertTrue(owner.masterDisableSucceeded)
        assertEquals(listOf(false), effects.masterChanges)
    }

    @Test fun notifyOwnerReportsMasterDisableFailureWithoutHidingNotificationResult() {
        val effects = FakeEffects().apply { throwOnMasterChange = true }
        val result = ShouterCommandCoordinator(parser, effects)
            .process(capture("> //Shouter-NotifyOwner (Need your input)"))
        val owner = result as ShouterCommandCoordinator.ProcessingResult.OwnerNotified
        assertEquals(ShouterCommandCoordinator.NotificationResult.POSTED, owner.notificationResult)
        assertFalse(owner.masterDisableSucceeded)
    }

    @Test fun notifyButContinueNeverDisablesMaster() {
        val effects = FakeEffects()
        val result = ShouterCommandCoordinator(parser, effects)
            .process(capture("> //Shouter-NotifyButContinue (Still working)"))
        assertTrue(result is ShouterCommandCoordinator.ProcessingResult.NotificationAttempted)
        assertTrue(effects.masterChanges.isEmpty())
        assertEquals(listOf("Still working"), effects.notifications)
    }

    @Test fun ordinaryTextProducesNoEffects() {
        val effects = FakeEffects()
        val result = ShouterCommandCoordinator(parser, effects).process(capture("Nothing to do"))
        assertTrue(result is ShouterCommandCoordinator.ProcessingResult.Parsed)
        assertTrue(effects.composerRequests.isEmpty())
        assertTrue(effects.notifications.isEmpty())
        assertTrue(effects.masterChanges.isEmpty())
    }

    private fun assertOwnerNotificationAlwaysDisables(
        result: ShouterCommandCoordinator.NotificationResult
    ) {
        val effects = FakeEffects().apply { notificationResult = result }
        val outcome = ShouterCommandCoordinator(parser, effects)
            .process(capture("> //Shouter-NotifyOwner (Need your input)"))
        val owner = outcome as ShouterCommandCoordinator.ProcessingResult.OwnerNotified
        assertEquals(result, owner.notificationResult)
        assertTrue(owner.masterDisableSucceeded)
        assertEquals(listOf(false), effects.masterChanges)
    }
}
