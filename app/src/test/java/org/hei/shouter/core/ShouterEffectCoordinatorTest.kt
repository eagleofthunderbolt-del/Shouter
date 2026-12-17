package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterEffectCoordinatorTest {
    private class FakeMaster(var enabled: Boolean = true) : ShouterMasterPort {
        var reads = 0
        var disables = 0
        var disableResult = true
        var throwOnRead = false
        var throwOnDisable = false

        override fun isEnabled(): Boolean {
            reads++
            if (throwOnRead) throw IllegalStateException("preference read failed")
            return enabled
        }

        override fun disable(): Boolean {
            disables++
            if (throwOnDisable) throw IllegalStateException("preference write failed")
            if (disableResult) enabled = false
            return disableResult
        }
    }

    private class FakeNotifications : ShouterNotificationPort {
        val payloads = mutableListOf<String>()
        var outcome = NotificationOutcome.POSTED
        var throwOnPost = false
        override fun post(payload: String): NotificationOutcome {
            payloads += payload
            if (throwOnPost) throw IllegalStateException("notification failed")
            return outcome
        }
    }

    private class FakeComposer : ShouterComposerPort {
        val requests = mutableListOf<String>()
        var outcome = ComposerRequestOutcome.ACCEPTED
        var throwOnRequest = false
        override fun requestTextInsertion(text: String): ComposerRequestOutcome {
            requests += text
            if (throwOnRequest) throw IllegalStateException("composer failed")
            return outcome
        }
    }

    private data class Fixture(
        val master: FakeMaster = FakeMaster(),
        val notifications: FakeNotifications = FakeNotifications(),
        val composer: FakeComposer = FakeComposer()
    ) {
        val coordinator = ShouterEffectCoordinator(
            ShouterCommandParser(
                listOf(
                    CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
                    CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
                    CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
                )
            ),
            master,
            notifications,
            composer
        )
    }

    @Test fun masterOffShortCircuitsBeforeCapture() {
        val fixture = Fixture(master = FakeMaster(enabled = false))
        val result = fixture.coordinator.process {
            throw AssertionError("Capture must not be accessed while master is OFF")
        }
        assertEquals(ShouterExecutionResult.MasterOff, result)
        assertEquals(1, fixture.master.reads)
    }

    @Test fun unreadableMasterStateFailsClosedBeforeCapture() {
        val master = FakeMaster().apply { throwOnRead = true }
        val fixture = Fixture(master = master)
        val result = fixture.coordinator.process {
            throw AssertionError("Capture must not be accessed when state is unreadable")
        }
        assertEquals(ShouterExecutionResult.MasterOff, result)
    }

    @Test fun incompleteCaptureNeverReachesParserOrEffects() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Incomplete("node limit reached")
        }
        assertEquals(ShouterExecutionResult.CaptureIncomplete("node limit reached"), result)
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertTrue(fixture.composer.requests.isEmpty())
        assertEquals(0, fixture.master.disables)
    }

    @Test fun unavailableCaptureHasNoEffects() {
        val fixture = Fixture()
        assertEquals(
            ShouterExecutionResult.CaptureUnavailable,
            fixture.coordinator.process { ConversationCaptureResult.Unavailable }
        )
        assertTrue(fixture.notifications.payloads.isEmpty())
    }

    @Test fun ordinarySnapshotHasNoEffects() {
        val fixture = Fixture()
        assertEquals(
            ShouterExecutionResult.NoCommand,
            fixture.coordinator.process { ConversationCaptureResult.Complete("ordinary response") }
        )
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertTrue(fixture.composer.requests.isEmpty())
    }

    @Test fun activationCommandRequestsExactComposerTextWithoutSending() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-ImDeactivating")
        }
        assertEquals(
            ShouterExecutionResult.ComposerInsertionRequested(ComposerRequestOutcome.ACCEPTED),
            result
        )
        assertEquals(listOf("Wake up and read"), fixture.composer.requests)
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertEquals(0, fixture.master.disables)
    }

    @Test fun notifyOwnerDisablesMasterAfterSuccessfulPost() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterExecutionResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, true),
            result
        )
        assertEquals(listOf("Need your input"), fixture.notifications.payloads)
        assertEquals(1, fixture.master.disables)
        assertFalse(fixture.master.enabled)
    }

    @Test fun notifyOwnerDisablesMasterWhenNotificationThrows() {
        val notifications = FakeNotifications().apply { throwOnPost = true }
        val fixture = Fixture(notifications = notifications)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterExecutionResult.OwnerNotifiedAndDisabled(NotificationOutcome.FAILED, true),
            result
        )
        assertEquals(1, fixture.master.disables)
        assertFalse(fixture.master.enabled)
    }

    @Test fun notifyOwnerReportsFailedMasterPersistence() {
        val master = FakeMaster().apply { disableResult = false }
        val fixture = Fixture(master = master)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterExecutionResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, false),
            result
        )
        assertEquals(1, master.disables)
    }

    @Test fun notifyOwnerLatchesSessionOffWhenMasterPersistenceFails() {
        val master = FakeMaster().apply { disableResult = false }
        val fixture = Fixture(master = master)
        val first = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
        }
        assertTrue(first is ShouterExecutionResult.OwnerNotifiedAndDisabled)

        val second = fixture.coordinator.process {
            throw AssertionError("Session must remain disabled after NotifyOwner")
        }
        assertEquals(ShouterExecutionResult.MasterOff, second)
        assertEquals(1, master.disables)
    }

    @Test fun notifyOwnerDisablesMasterAfterDeniedAndFailedPost() {
        for (outcome in listOf(NotificationOutcome.DENIED, NotificationOutcome.FAILED)) {
            val notifications = FakeNotifications().apply { this.outcome = outcome }
            val fixture = Fixture(notifications = notifications)
            val result = fixture.coordinator.process {
                ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
            }
            assertEquals(
                ShouterExecutionResult.OwnerNotifiedAndDisabled(outcome, true),
                result
            )
            assertEquals(1, fixture.master.disables)
            assertFalse(fixture.master.enabled)
        }
    }

    @Test fun notifyOwnerReportsThrownMasterDisableAsNotPersisted() {
        val master = FakeMaster().apply { throwOnDisable = true }
        val fixture = Fixture(master = master)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterExecutionResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, false),
            result
        )
        assertEquals(1, master.disables)
    }

    @Test fun composerExceptionBecomesFailedInsertionOutcome() {
        val composer = FakeComposer().apply { throwOnRequest = true }
        val fixture = Fixture(composer = composer)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-ImDeactivating")
        }
        assertEquals(
            ShouterExecutionResult.ComposerInsertionRequested(ComposerRequestOutcome.FAILED),
            result
        )
        assertEquals(listOf("Wake up and read"), composer.requests)
    }

    @Test fun notifyButContinueLeavesMasterEnabled() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-NotifyButContinue (Repeated output)")
        }
        assertEquals(
            ShouterExecutionResult.NotificationAttempted(NotificationOutcome.POSTED),
            result
        )
        assertTrue(fixture.master.enabled)
        assertEquals(0, fixture.master.disables)
    }

    @Test fun multipleCommandsAreRejectedWithoutEffects() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete(
                "> //Shouter-NotifyOwner (First)\n> //Shouter-NotifyButContinue (Second)"
            )
        }
        assertTrue(result is ShouterExecutionResult.Rejected)
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertEquals(0, fixture.master.disables)
    }

    @Test fun masterIsCheckedAgainAfterCaptureBeforeEffects() {
        val master = object : ShouterMasterPort {
            var reads = 0
            override fun isEnabled(): Boolean = ++reads == 1
            override fun disable(): Boolean = true
        }
        val fixture = Fixture(master = FakeMaster())
        val coordinator = ShouterEffectCoordinator(
            ShouterCommandParser(
                listOf(CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT))
            ),
            master,
            fixture.notifications,
            fixture.composer
        )
        val result = coordinator.process {
            ConversationCaptureResult.Complete("> //Shouter-ImDeactivating")
        }
        assertEquals(ShouterExecutionResult.MasterOff, result)
        assertTrue(fixture.composer.requests.isEmpty())
    }
}
