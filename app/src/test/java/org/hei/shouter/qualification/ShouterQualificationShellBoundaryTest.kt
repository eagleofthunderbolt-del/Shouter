package org.hei.shouter.qualification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterQualificationShellBoundaryTest {
    private class FakeObservation(var next: AssistantMessageSnapshot?) : AssistantSnapshotPort {
        var reads = 0
        override fun nextSnapshot(): AssistantMessageSnapshot? {
            reads++
            return next
        }
    }

    private class FakeNotifications(
        var result: NotificationPostResult = NotificationPostResult.POSTED
    ) : NotificationRequestPort {
        val bodies = mutableListOf<String>()
        override fun post(body: String): NotificationPostResult {
            bodies += body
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

    private fun snapshot(
        text: String,
        surface: SnapshotSurface = SnapshotSurface.CHATGPT_ANDROID,
        messageId: String = "assistant-message-1",
        author: SnapshotAuthor = SnapshotAuthor.ASSISTANT,
        designated: Boolean = true,
        captured: Boolean = true
    ) = AssistantMessageSnapshot(surface, messageId, author, designated, captured, text)

    private fun shell(
        observation: FakeObservation,
        notifications: FakeNotifications = FakeNotifications(),
        composer: FakeComposer = FakeComposer(),
        follow: FakeAutoFollow = FakeAutoFollow(),
        state: ShouterRuntimeState
    ) = ShouterQualificationShell(observation, notifications, composer, follow, state)

    @Test fun shellReadsOnlySnapshotPortAndUsesExactNotificationPayload() {
        val observation = FakeObservation(snapshot(
            "assistant preface\n//Shouter-NotifyButContinue (New task received)\nassistant suffix"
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

    @Test fun untrustedSnapshotsNeverReachCommandOrEffectPorts() {
        val invalid = listOf(
            snapshot("//Shouter-NotifyOwner (x)", surface = SnapshotSurface.UNKNOWN),
            snapshot("//Shouter-NotifyOwner (x)", messageId = " "),
            snapshot("//Shouter-NotifyOwner (x)", author = SnapshotAuthor.USER),
            snapshot("//Shouter-NotifyOwner (x)", author = SnapshotAuthor.UNKNOWN),
            snapshot("//Shouter-NotifyOwner (x)", designated = false),
            snapshot("//Shouter-NotifyOwner (x)", captured = false)
        )
        invalid.forEach { item ->
            val notifications = FakeNotifications()
            val composer = FakeComposer()
            val follow = FakeAutoFollow()
            val shell = shell(FakeObservation(item), notifications, composer, follow, ShouterRuntimeState(true, true))

            assertEquals(ShellProcessResult.IgnoredUntrustedSnapshot, shell.processNextSnapshot())
            assertTrue(notifications.bodies.isEmpty())
            assertTrue(composer.insertions.isEmpty())
            assertEquals(0, follow.contentFollows)
            assertEquals(0, follow.composerFollows)
            assertTrue(shell.state.masterEnabled)
        }
    }

    @Test fun imDeactivatingRequestsExactComposerTextAndConditionalFollow() {
        val notifications = FakeNotifications()
        val composer = FakeComposer()
        val follow = FakeAutoFollow()
        val shell = shell(
            FakeObservation(snapshot("before\n//Shouter-ImDeactivating\nafter")),
            notifications, composer, follow, ShouterRuntimeState(true, true)
        )

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.Applied)
        assertEquals(listOf("Wake up and read"), composer.insertions)
        assertEquals(1, follow.composerFollows)
        assertTrue(notifications.bodies.isEmpty())

        val noFollow = FakeAutoFollow()
        val disabledShell = shell(
            FakeObservation(snapshot("//Shouter-ImDeactivating")),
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
        val shell = shell(
            FakeObservation(snapshot("//Shouter-NotifyOwner (done)")),
            notifications, composer, follow,
            ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = true)
        )

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.Applied)
        assertTrue(notifications.bodies.isEmpty())
        assertTrue(composer.insertions.isEmpty())
        assertEquals(0, follow.contentFollows)
        assertEquals(0, follow.composerFollows)
        assertFalse(shell.state.masterEnabled)
        assertTrue(shell.state.autoFollowEnabled)
    }

    @Test fun notifyOwnerTurnsOffOnlyAfterSuccessfulLocalPost() {
        val notifications = FakeNotifications(NotificationPostResult.POSTED)
        val shell = shell(
            FakeObservation(snapshot("//Shouter-NotifyOwner (App is complete)")),
            notifications,
            state = ShouterRuntimeState(true, true)
        )

        assertTrue(shell.processNextSnapshot() is ShellProcessResult.Applied)
        assertEquals(listOf("App is complete"), notifications.bodies)
        assertFalse(shell.state.masterEnabled)
        assertTrue(shell.state.autoFollowEnabled)
    }

    @Test fun notifyOwnerFailureIsSurfacedWithoutInventingShutdownPolicy() {
        listOf(NotificationPostResult.DENIED, NotificationPostResult.FAILED).forEach { failure ->
            val notifications = FakeNotifications(failure)
            val shell = shell(
                FakeObservation(snapshot("//Shouter-NotifyOwner (App is complete)")),
                notifications,
                state = ShouterRuntimeState(true, true)
            )

            assertEquals(
                ShellProcessResult.OwnerDecisionRequiredAfterNotifyFailure,
                shell.processNextSnapshot()
            )
            assertEquals(listOf("App is complete"), notifications.bodies)
            assertTrue(shell.state.masterEnabled)
        }
    }

    @Test fun notifyButContinuePostFailureDoesNotChangeMasterState() {
        val notifications = FakeNotifications(NotificationPostResult.DENIED)
        val shell = shell(
            FakeObservation(snapshot("//Shouter-NotifyButContinue (New task received)")),
            notifications,
            state = ShouterRuntimeState(true, true)
        )

        assertEquals(
            ShellProcessResult.NotificationNotPosted(NotificationPostResult.DENIED),
            shell.processNextSnapshot()
        )
        assertTrue(shell.state.masterEnabled)
    }

    @Test fun shellRequiresExplicitInitialStateAndContainsNoLiveObserverImplementation() {
        // The observation contract intentionally exposes only nextSnapshot().
        // No start/enable/permission operation exists on this task's port.
        val methods = AssistantSnapshotPort::class.java.methods.map { it.name }
        assertEquals(listOf("nextSnapshot"), methods.toList())

        // Initial state is supplied explicitly; this class does not choose a
        // fresh-install default or migrate the legacy pause preference.
        val shell = shell(FakeObservation(null), state = ShouterRuntimeState(false, true))
        assertEquals(ShellProcessResult.NoSnapshot, shell.processNextSnapshot())
        assertFalse(shell.state.masterEnabled)
    }
}
