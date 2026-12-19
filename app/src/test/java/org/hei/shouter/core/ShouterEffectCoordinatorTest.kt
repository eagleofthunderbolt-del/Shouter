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
        var outcome = ComposerRequestOutcome.SENT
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

    @Test fun eventEnvelopeOriginSurvivesEffectCoordination() {
        val fixture = Fixture()
        val envelope = CommandEnvelope(
            command = CommandParseResult.Recognized(
                action = ShouterAction.NOTIFY_BUT_CONTINUE,
                commandToken = "Shouter-NotifyButContinue",
                responseText = "",
                payload = "from Chrome"
            ),
            origin = CommandOrigin.CHROME_ANDROID,
            observedAtMillis = 9876L,
            eventType = 2048
        )
        val execution = fixture.coordinator.process(envelope)
        assertEquals(CommandOrigin.CHROME_ANDROID, execution.origin)
        assertEquals(9876L, execution.observedAtMillis)
        assertEquals(2048, execution.eventType)
        assertEquals(ShouterEffectResult.NotificationAndComposerRequested(NotificationOutcome.POSTED, ComposerRequestOutcome.SENT), execution.result)
        assertEquals(listOf("from Chrome"), fixture.notifications.payloads)
        assertEquals(listOf("Wake up and read"), fixture.composer.requests)
    }


    @Test fun distinctMessageOccurrencesExecuteEvenWhenCommandTextIsIdentical() {
        val fixture = Fixture()
        fun envelope(at: Long, occurrenceId: String) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_BUT_CONTINUE,
                "Shouter-NotifyButContinue",
                "",
                "same command text"
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048,
            occurrenceId = occurrenceId
        )

        val first = fixture.coordinator.process(envelope(10_000L, "message-1"))
        val second = fixture.coordinator.process(envelope(10_100L, "message-2"))
        val repeatedScan = fixture.coordinator.process(envelope(10_200L, "message-2"))

        val expected = ShouterEffectResult.NotificationAndComposerRequested(
            NotificationOutcome.POSTED, ComposerRequestOutcome.SENT
        )
        assertEquals(expected, first.result)
        assertEquals(expected, second.result)
        assertEquals(ShouterEffectResult.DuplicateCommand, repeatedScan.result)
        assertEquals(
            listOf("same command text", "same command text"),
            fixture.notifications.payloads
        )
        assertEquals(
            listOf("Wake up and read", "Wake up and read"),
            fixture.composer.requests
        )
    }

    @Test fun repeatedVisibleCommandExecutesNotificationAndContinuationOnlyOnceWithinDedupeWindow() {
        val fixture = Fixture()
        fun envelope(at: Long) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_BUT_CONTINUE,
                "Shouter-NotifyButContinue",
                "",
                "same visible command"
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048
        )

        val first = fixture.coordinator.process(envelope(10_000L))
        val repeated = fixture.coordinator.process(envelope(11_000L))
        val afterWindow = fixture.coordinator.process(
            envelope(11_000L + ShouterEffectCoordinator.COMMAND_DEDUPE_WINDOW_MILLIS)
        )

        val expected = ShouterEffectResult.NotificationAndComposerRequested(NotificationOutcome.POSTED, ComposerRequestOutcome.SENT)
        assertEquals(expected, first.result)
        assertEquals(ShouterEffectResult.DuplicateCommand, repeated.result)
        assertEquals(expected, afterWindow.result)
        assertEquals(listOf("same visible command", "same visible command"), fixture.notifications.payloads)
        assertEquals(listOf("Wake up and read", "Wake up and read"), fixture.composer.requests)
    }

    @Test fun activationCommandRetriesAfterBusyComposerWithoutConsumingDedupeIdentity() {
        val fixture = Fixture()
        fixture.composer.outcome = ComposerRequestOutcome.COMPOSER_NOT_EMPTY
        fun envelope(at: Long) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.INSERT_ACTIVATION_TEXT,
                "Shouter-ImDeactivating",
                "//Shouter-ImDeactivating",
                null
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048
        )

        val blocked = fixture.coordinator.process(envelope(10_000L))
        fixture.composer.outcome = ComposerRequestOutcome.SEND_ACTION_DISPATCHED
        val retried = fixture.coordinator.process(envelope(11_000L))
        val duplicate = fixture.coordinator.process(envelope(12_000L))

        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.COMPOSER_NOT_EMPTY),
            blocked.result
        )
        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_ACTION_DISPATCHED),
            retried.result
        )
        assertEquals(ShouterEffectResult.DuplicateCommand, duplicate.result)
        assertEquals(listOf("Wake up and read", "Wake up and read"), fixture.composer.requests)
    }

    @Test fun scheduledSendConsumesActivationOccurrenceWithoutRetryingOrResending() {
        val fixture = Fixture()
        fixture.composer.outcome = ComposerRequestOutcome.SEND_ACTION_SCHEDULED
        fun envelope(at: Long) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.INSERT_ACTIVATION_TEXT,
                "Shouter-ImDeactivating",
                "//Shouter-ImDeactivating",
                null
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048,
            occurrenceId = "scheduled-send"
        )

        val scheduled = fixture.coordinator.process(envelope(10_000L))
        val repeated = fixture.coordinator.process(envelope(11_000L))

        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_ACTION_SCHEDULED),
            scheduled.result
        )
        assertEquals(ShouterEffectResult.DuplicateCommand, repeated.result)
        assertEquals(listOf("Wake up and read"), fixture.composer.requests)
    }

    @Test fun exactActivationDraftCanBeReusedButOtherDraftsCannot() {
        assertTrue(canReuseComposerDraft("Wake up and read", "Wake up and read"))
        assertFalse(canReuseComposerDraft("My unsent message", "Wake up and read"))
        assertFalse(canReuseComposerDraft(null, "Wake up and read"))
    }

    @Test fun unconfirmedSendDoesNotConsumeCommandDeduplicationIdentity() {
        val fixture = Fixture()
        fixture.composer.outcome = ComposerRequestOutcome.SEND_NOT_CONFIRMED
        fun envelope(at: Long) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.INSERT_ACTIVATION_TEXT,
                "Shouter-ImDeactivating",
                "//Shouter-ImDeactivating",
                null
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048
        )

        val unconfirmed = fixture.coordinator.process(envelope(10_000L))
        fixture.composer.outcome = ComposerRequestOutcome.SEND_ACTION_DISPATCHED
        val confirmed = fixture.coordinator.process(envelope(11_000L))
        val duplicate = fixture.coordinator.process(envelope(12_000L))

        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_NOT_CONFIRMED),
            unconfirmed.result
        )
        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_ACTION_DISPATCHED),
            confirmed.result
        )
        assertEquals(ShouterEffectResult.DuplicateCommand, duplicate.result)
    }

    @Test fun activationCommandRetriesWhenSendControlCannotBeFound() {
        val fixture = Fixture()
        fixture.composer.outcome = ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND
        fun envelope(at: Long) = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.INSERT_ACTIVATION_TEXT,
                "Shouter-ImDeactivating",
                "//Shouter-ImDeactivating",
                null
            ),
            CommandOrigin.CHATGPT_ANDROID,
            at,
            2048
        )

        val failed = fixture.coordinator.process(envelope(10_000L))
        fixture.composer.outcome = ComposerRequestOutcome.SEND_ACTION_DISPATCHED
        val retried = fixture.coordinator.process(envelope(11_000L))

        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND),
            failed.result
        )
        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SEND_ACTION_DISPATCHED),
            retried.result
        )
        assertEquals(listOf("Wake up and read", "Wake up and read"), fixture.composer.requests)
    }

    @Test fun notifyButContinueDoesNotRepeatNotificationWhenComposerSendIsUnconfirmed() {
        val fixture = Fixture()
        fixture.composer.outcome = ComposerRequestOutcome.SEND_NOT_CONFIRMED
        val envelope = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_BUT_CONTINUE,
                "Shouter-NotifyButContinue",
                "",
                "owner notification"
            ),
            CommandOrigin.CHATGPT_ANDROID,
            10_000L,
            2048
        )

        val first = fixture.coordinator.process(envelope)
        val repeated = fixture.coordinator.process(envelope.copy(observedAtMillis = 11_000L))

        assertEquals(
            ShouterEffectResult.NotificationAndComposerRequested(
                NotificationOutcome.POSTED,
                ComposerRequestOutcome.SEND_NOT_CONFIRMED
            ),
            first.result
        )
        assertEquals(ShouterEffectResult.DuplicateCommand, repeated.result)
        assertEquals(listOf("owner notification"), fixture.notifications.payloads)
        assertEquals(listOf("Wake up and read"), fixture.composer.requests)
    }

    @Test fun masterOffDoesNotConsumeCommandDeduplicationIdentity() {
        val master = FakeMaster(enabled = false)
        val fixture = Fixture(master = master)
        val envelope = CommandEnvelope(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_BUT_CONTINUE,
                "Shouter-NotifyButContinue",
                "",
                "retry after master on"
            ),
            CommandOrigin.CHATGPT_ANDROID,
            20_000L,
            2048
        )
        assertEquals(ShouterEffectResult.MasterOff, fixture.coordinator.process(envelope).result)
        master.enabled = true
        assertEquals(
            ShouterEffectResult.NotificationAndComposerRequested(NotificationOutcome.POSTED, ComposerRequestOutcome.SENT),
            fixture.coordinator.process(envelope).result
        )
        assertEquals(listOf("retry after master on"), fixture.notifications.payloads)
    }

    @Test fun passesEnvelopeOriginToOriginAwareComposer() {
        val notifications = FakeNotifications()
        val observedOrigins = mutableListOf<CommandOrigin>()
        val composer = object : ShouterOriginAwareComposerPort {
            override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
                observedOrigins += origin
                return ComposerRequestOutcome.SENT
            }
        }
        val fixture = Fixture()
        val coordinator = ShouterEffectCoordinator(
            ShouterCommandParser(listOf(CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT))),
            fixture.master, notifications, composer
        )
        val envelope = CommandEnvelope(
            CommandParseResult.Recognized(
                action = ShouterAction.INSERT_ACTIVATION_TEXT,
                commandToken = "Shouter-ImDeactivating",
                responseText = "//Shouter-ImDeactivating",
                payload = null
            ),
            CommandOrigin.CHROME_ANDROID,
            123L,
            16
        )
        val result = coordinator.process(envelope)
        assertEquals(ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SENT), result.result)
        assertEquals(listOf(CommandOrigin.CHROME_ANDROID), observedOrigins)
    }

    @Test fun masterOffShortCircuitsBeforeCapture() {
        val fixture = Fixture(master = FakeMaster(enabled = false))
        val result = fixture.coordinator.process {
            throw AssertionError("Capture must not be accessed while master is OFF")
        }
        assertEquals(ShouterEffectResult.MasterOff, result)
        assertEquals(1, fixture.master.reads)
    }

    @Test fun unreadableMasterStateFailsClosedBeforeCapture() {
        val master = FakeMaster().apply { throwOnRead = true }
        val fixture = Fixture(master = master)
        val result = fixture.coordinator.process {
            throw AssertionError("Capture must not be accessed when state is unreadable")
        }
        assertEquals(ShouterEffectResult.MasterOff, result)
    }

    @Test fun incompleteCaptureNeverReachesParserOrEffects() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Incomplete("node limit reached")
        }
        assertEquals(ShouterEffectResult.CaptureIncomplete("node limit reached"), result)
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertTrue(fixture.composer.requests.isEmpty())
        assertEquals(0, fixture.master.disables)
    }

    @Test fun unavailableCaptureHasNoEffects() {
        val fixture = Fixture()
        assertEquals(
            ShouterEffectResult.CaptureUnavailable,
            fixture.coordinator.process { ConversationCaptureResult.Unavailable }
        )
        assertTrue(fixture.notifications.payloads.isEmpty())
    }

    @Test fun ordinarySnapshotHasNoEffects() {
        val fixture = Fixture()
        assertEquals(
            ShouterEffectResult.NoCommand,
            fixture.coordinator.process { ConversationCaptureResult.Complete("ordinary response") }
        )
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertTrue(fixture.composer.requests.isEmpty())
    }

    @Test fun activationCommandUsesOwnerConfiguredInjectionText() {
        val fixture = Fixture()
        val coordinator = ShouterEffectCoordinator(
            ShouterCommandParser(listOf(CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT))),
            fixture.master,
            fixture.notifications,
            fixture.composer,
            activationText = { "Please wake up, read the latest response, and continue." }
        )
        val result = coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-ImDeactivating")
        }
        assertEquals(ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SENT), result)
        assertEquals(listOf("Please wake up, read the latest response, and continue."), fixture.composer.requests)
    }

    @Test fun activationCommandRequestsExactComposerTextAndSend() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-ImDeactivating")
        }
        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.SENT),
            result
        )
        assertEquals(listOf("Wake up and read"), fixture.composer.requests)
        assertTrue(fixture.notifications.payloads.isEmpty())
        assertEquals(0, fixture.master.disables)
    }

    @Test fun notifyOwnerDisablesMasterAfterSuccessfulPost() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterEffectResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, true),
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
            ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterEffectResult.OwnerNotifiedAndDisabled(NotificationOutcome.FAILED, true),
            result
        )
        assertEquals(1, fixture.master.disables)
        assertFalse(fixture.master.enabled)
    }

    @Test fun notifyOwnerReportsFailedMasterPersistence() {
        val master = FakeMaster().apply { disableResult = false }
        val fixture = Fixture(master = master)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterEffectResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, false),
            result
        )
        assertEquals(1, master.disables)
    }

    @Test fun notifyOwnerLatchesSessionOffWhenMasterPersistenceFails() {
        val master = FakeMaster().apply { disableResult = false }
        val fixture = Fixture(master = master)
        val first = fixture.coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
        }
        assertTrue(first is ShouterEffectResult.OwnerNotifiedAndDisabled)

        val second = fixture.coordinator.process {
            throw AssertionError("Session must remain disabled after NotifyOwner")
        }
        assertEquals(ShouterEffectResult.SessionDisabled, second)
        assertEquals(1, master.disables)
    }

    @Test fun notifyOwnerDisablesMasterAfterDeniedAndFailedPost() {
        for (outcome in listOf(NotificationOutcome.DENIED, NotificationOutcome.FAILED)) {
            val notifications = FakeNotifications().apply { this.outcome = outcome }
            val fixture = Fixture(notifications = notifications)
            val result = fixture.coordinator.process {
                ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
            }
            assertEquals(
                ShouterEffectResult.OwnerNotifiedAndDisabled(outcome, true),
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
            ConversationCaptureResult.Complete("//Shouter-NotifyOwner (Need your input)")
        }
        assertEquals(
            ShouterEffectResult.OwnerNotifiedAndDisabled(NotificationOutcome.POSTED, false),
            result
        )
        assertEquals(1, master.disables)
    }

    @Test fun composerExceptionBecomesFailedInsertionOutcome() {
        val composer = FakeComposer().apply { throwOnRequest = true }
        val fixture = Fixture(composer = composer)
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-ImDeactivating")
        }
        assertEquals(
            ShouterEffectResult.ComposerInsertionRequested(ComposerRequestOutcome.FAILED),
            result
        )
        assertEquals(listOf("Wake up and read"), composer.requests)
    }

    @Test fun notifyButContinuePostsExactPayloadBeforeInjectingAndSendingActivationText() {
        val events = mutableListOf<String>()
        val notifications = object : ShouterNotificationPort {
            override fun post(payload: String): NotificationOutcome {
                events += "notification:$payload"
                return NotificationOutcome.POSTED
            }
        }
        val composer = object : ShouterComposerPort {
            override fun requestTextInsertion(text: String): ComposerRequestOutcome {
                events += "composer:$text"
                return ComposerRequestOutcome.SENT
            }
        }
        val fixture = Fixture(notifications = FakeNotifications(), composer = FakeComposer())
        val coordinator = ShouterEffectCoordinator(
            ShouterCommandParser(listOf(CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE))),
            fixture.master, notifications, composer,
            activationText = { "Wake up and read" }
        )
        val result = coordinator.process {
            ConversationCaptureResult.Complete("//Shouter-NotifyButContinue (The exact owner message)")
        }
        assertEquals(
            ShouterEffectResult.NotificationAndComposerRequested(NotificationOutcome.POSTED, ComposerRequestOutcome.SENT),
            result
        )
        assertEquals(
            listOf("notification:The exact owner message", "composer:Wake up and read"),
            events
        )
        assertTrue(fixture.master.enabled)
        assertEquals(0, fixture.master.disables)
    }

    @Test fun multipleCommandsAreRejectedWithoutEffects() {
        val fixture = Fixture()
        val result = fixture.coordinator.process {
            ConversationCaptureResult.Complete(
                "//Shouter-NotifyOwner (First)\n//Shouter-NotifyButContinue (Second)"
            )
        }
        assertTrue(result is ShouterEffectResult.Rejected)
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
            ConversationCaptureResult.Complete("//Shouter-ImDeactivating")
        }
        assertEquals(ShouterEffectResult.MasterOff, result)
        assertTrue(fixture.composer.requests.isEmpty())
    }
}
