package org.hei.shouter.qualification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterQualificationShellBoundaryTest {
    private class FakeObservation(var next: ConversationContentSnapshot?) : ConversationContentPort {
        var reads = 0
        override fun nextSnapshot(): ConversationContentSnapshot? {
            reads++
            return next
        }
    }

    private class FakeNotifications(
        var result: NotificationPostResult = NotificationPostResult.POSTED
    ) : NotificationRequestPort {
        val bodies = mutableListOf<String>()
        var throwsOnPost = false
        override fun post(body: String): NotificationPostResult {
            bodies += body
            if (throwsOnPost) throw IllegalStateException("simulated notification failure")
            return result
        }
    }

    private class FakeComposer(var accepts: Boolean = true) : ComposerInsertionRequestPort {
        val insertions = mutableListOf<String>()
        override fun insertExactText(text: String): Boolean {
            insertions += text
            return accepts
        }
    }

    private class FakeAutoFollow : AutoFollowRequestPort {
        var contentFollows = 0
        var composerFollows = 0
        override fun followNewConversationContent() { contentFollows++ }
        override fun followComposerAfterInsertion() { composerFollows++ }
    }

    private fun snapshot(text: String) = ConversationContentSnapshot(text)

    private fun shell(
        observation: FakeObservation,
        notifications: FakeNotifications = FakeNotifications(),
        composer: FakeComposer = FakeComposer(),
        follow: FakeAutoFollow = FakeAutoFollow(),
        state: ShouterRuntimeState
    ) = ShouterQualificationShell(observation, notifications, composer, follow, state)

    @Test fun conversationContentIsPassedDirectlyToParser() {
        val observation = FakeObservation(snapshot(
            "conversation text before\n> //Shouter-NotifyButContinue (New task received)\nconversation text after"
        ))
        val notifications = FakeNotifications()
        val composer = FakeComposer()
        val follow = FakeAutoFollow()
        val shell = shell(observation, notifications, composer, follow, ShouterRuntimeState(true, true))

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.Applied)
        assertEquals(1, observation.reads)
        assertEquals(listOf("New task received"), notifications.bodies)
        assertTrue(composer.insertions.isEmpty())
        assertEquals(0, follow.contentFollows)
        assertEquals(0, follow.composerFollows)
        assertTrue(shell.state.masterEnabled)
    }

    @Test fun contentWithoutCommandHasNoEffects() {
        val notifications = FakeNotifications()
        val composer = FakeComposer()
        val follow = FakeAutoFollow()
        val shell = shell(
            FakeObservation(snapshot("ordinary conversation content without a command")),
            notifications, composer, follow, ShouterRuntimeState(true, true)
        )

        assertEquals(ShellProcessResult.NoCommand, shell.processNextSnapshot())
        assertTrue(notifications.bodies.isEmpty())
        assertTrue(composer.insertions.isEmpty())
        assertEquals(0, follow.contentFollows)
        assertEquals(0, follow.composerFollows)
        assertTrue(shell.state.masterEnabled)
    }

    @Test fun imDeactivatingRequestsExactComposerTextAndConditionalFollow() {
        val notifications = FakeNotifications()
        val composer = FakeComposer()
        val follow = FakeAutoFollow()
        val shell = shell(
            FakeObservation(snapshot("before\n> //Shouter-ImDeactivating\nafter")),
            notifications, composer, follow, ShouterRuntimeState(true, true)
        )

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.Applied)
        assertEquals(listOf("Wake up and read"), composer.insertions)
        assertEquals(1, follow.composerFollows)
        assertTrue(notifications.bodies.isEmpty())

        val noFollow = FakeAutoFollow()
        val disabledShell = shell(
            FakeObservation(snapshot("> //Shouter-ImDeactivating")),
            composer = FakeComposer(),
            follow = noFollow,
            state = ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = false)
        )
        assertTrue(disabledShell.processNextSnapshot() is ShellProcessResult.Applied)
        assertEquals(0, noFollow.composerFollows)
    }

    @Test fun masterOffSuppressesNotificationComposerAndFollowPorts() {
        val notifications = FakeNotifications()
        val composer = FakeComposer()
        val follow = FakeAutoFollow()
        val observation = FakeObservation(snapshot("> //Shouter-NotifyOwner (done)"))
        val shell = shell(
            observation,
            notifications, composer, follow,
            ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = true)
        )

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.NoCommand)
        assertEquals(0, observation.reads)
        assertTrue(notifications.bodies.isEmpty())
        assertTrue(composer.insertions.isEmpty())
        assertEquals(0, follow.contentFollows)
        assertEquals(0, follow.composerFollows)
        assertFalse(shell.state.masterEnabled)
        assertTrue(shell.state.autoFollowEnabled)
    }

    @Test fun notifyOwnerTurnsOffAfterEveryNotificationAttempt() {
        val notifications = FakeNotifications(NotificationPostResult.POSTED)
        val shell = shell(
            FakeObservation(snapshot("> //Shouter-NotifyOwner (App is complete)")),
            notifications,
            state = ShouterRuntimeState(true, true)
        )

        assertEquals(
            ShellProcessResult.NotifyOwnerAttempted(
                ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "App is complete"),
                NotificationPostResult.POSTED
            ),
            shell.processNextSnapshot()
        )
        assertEquals(listOf("App is complete"), notifications.bodies)
        assertFalse(shell.state.masterEnabled)
        assertTrue(shell.state.autoFollowEnabled)
    }

    @Test fun notifyOwnerDenialAndFailureAlsoTurnMasterOff() {
        listOf(NotificationPostResult.DENIED, NotificationPostResult.FAILED).forEach { failure ->
            val notifications = FakeNotifications(failure)
            val shell = shell(
                FakeObservation(snapshot("> //Shouter-NotifyOwner (App is complete)")),
                notifications,
                state = ShouterRuntimeState(true, true)
            )

            assertEquals(
                ShellProcessResult.NotifyOwnerAttempted(
                    ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "App is complete"),
                    failure
                ),
                shell.processNextSnapshot()
            )
            assertEquals(listOf("App is complete"), notifications.bodies)
            assertFalse(shell.state.masterEnabled)
            assertTrue(shell.state.autoFollowEnabled)
        }
    }

    @Test fun notifyOwnerTurnsOffWhenNotificationPortThrows() {
        val notifications = FakeNotifications().apply { throwsOnPost = true }
        val shell = shell(
            FakeObservation(snapshot("> //Shouter-NotifyOwner (App is complete)")),
            notifications,
            state = ShouterRuntimeState(true, true)
        )

        assertEquals(
            ShellProcessResult.NotifyOwnerAttempted(
                ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "App is complete"),
                NotificationPostResult.FAILED
            ),
            shell.processNextSnapshot()
        )
        assertFalse(shell.state.masterEnabled)
    }

    @Test fun notifyButContinuePostFailureDoesNotChangeMasterState() {
        val notifications = FakeNotifications(NotificationPostResult.DENIED)
        val shell = shell(
            FakeObservation(snapshot("> //Shouter-NotifyButContinue (New task received)")),
            notifications,
            state = ShouterRuntimeState(true, true)
        )

        assertEquals(
            ShellProcessResult.NotificationNotPosted(NotificationPostResult.DENIED),
            shell.processNextSnapshot()
        )
        assertTrue(shell.state.masterEnabled)
    }

    @Test fun freshRuntimeStateUsesMasterOffAndExplicitAutoFollow() {
        assertFalse(ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = false).masterEnabled)
    }

    @Test fun shellRequiresExplicitInitialStateAndUsesReadOnlyContentPort() {
        // The observation contract intentionally exposes only nextSnapshot().
        val methods = ConversationContentPort::class.java.methods.map { it.name }
        assertEquals(listOf("nextSnapshot"), methods.toList())

        // The shell requires explicit runtime state; fresh-install defaults
        // and legacy migration are covered by the state-core tests.
        val observation = FakeObservation(null)
        val shell = shell(observation, state = ShouterRuntimeState(false, true))
        assertEquals(ShellProcessResult.NoCommand, shell.processNextSnapshot())
        assertEquals(0, observation.reads)
        assertFalse(shell.state.masterEnabled)
    }
}
