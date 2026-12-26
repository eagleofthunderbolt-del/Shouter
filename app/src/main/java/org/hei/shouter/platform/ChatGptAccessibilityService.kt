package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.AutoFollowController
import org.hei.shouter.core.ConversationMessageSnapshots
import org.hei.shouter.core.ConversationMessageDelta
import org.hei.shouter.core.ConversationViewportCandidate
import org.hei.shouter.core.ConversationViewportSelector

/** Opt-in ChatGPT Android adapter. It does not send messages or persist captured conversation text. */
class ChatGptAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var notifications: OwnerNotificationDelivery
    private var notificationMigrationReady = false
    private val autoFollowController = AutoFollowController()
    private var pendingComposerInsertionFollow = false
    private var previousMessages: List<String>? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        preferences = ShouterRuntimePreferences(this).also { it.migrateLegacyStateIfNeeded() }
        notifications = OwnerNotificationDelivery(this)
        notificationMigrationReady = notifications.clearLegacyPayloadNotificationOnce()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() != CHATGPT_PACKAGE) return
        if (!::preferences.isInitialized || !::notifications.isInitialized) return
        // Do not inspect or act on conversation content while a legacy payload-bearing
        // notification may still be active. Retry the idempotent migration on later events.
        var activeRoot: AccessibilityNodeInfo? = null
        val migrationGatePassed = runAfterNotificationMigration(
            currentlyReady = notificationMigrationReady,
            migrate = { notifications.clearLegacyPayloadNotificationOnce() },
            action = {
                notificationMigrationReady = true
                // Keep the existing master/consent boundary: do not acquire the tree while OFF.
                if (preferences.accessibilityDisclosureAccepted() && preferences.masterEnabled()) {
                    activeRoot = rootInActiveWindow
                }
            }
        )
        if (!migrationGatePassed) return
        // Master OFF is a hard privacy boundary: do not acquire or inspect the window tree.
        if (!preferences.accessibilityDisclosureAccepted() || !preferences.masterEnabled()) {
            previousMessages = null
            return
        }
        val root = activeRoot ?: return
        if (root.packageName?.toString() != CHATGPT_PACKAGE) return

        val viewport = findConversationViewport(root)

        if (preferences.masterEnabled()) {
            val messages = viewport?.let(::readConversationMessages).orEmpty()
            if (messages.isNotEmpty()) {
                val previous = previousMessages
                if (previous == null) {
                    // Initial window contents are a baseline, never a command trigger.
                    previousMessages = messages
                } else {
                    ConversationMessageDelta.newOrUpdatedTail(previous, messages).forEach { message ->
                        if (!preferences.masterEnabled()) return@forEach
                        when (val parsed = OwnerApprovedCommandParser.parse(message)) {
                            OwnerCommandParse.None, is OwnerCommandParse.Rejected -> Unit
                            is OwnerCommandParse.Accepted -> when (parsed.value.command) {
                                OwnerCommand.INSERT_ACTIVATION_TEXT -> insertActivationText(root)
                                OwnerCommand.NOTIFY_OWNER -> {
                                    try {
                                        notifications.deliver()
                                    } finally {
                                        preferences.setMasterEnabled(false)
                                        previousMessages = null
                                    }
                                }
                                OwnerCommand.NOTIFY_BUT_CONTINUE -> notifications.deliver()
                            }
                        }
                    }
                    if (preferences.masterEnabled()) previousMessages = messages
                }
            }
        }

        val followEvent = event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && pendingComposerInsertionFollow)
        if (followEvent) pendingComposerInsertionFollow = false
        // Auto Follow has its own persisted preference, but master OFF remains the global privacy gate.
        if (preferences.autoFollowEnabled() && followEvent && autoFollowController.shouldFollowOutputUpdate()) {
            viewport?.let(::followLatestContent)
        }
    }

    override fun onInterrupt() = Unit

    private fun findConversationViewport(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        data class Candidate(val node: AccessibilityNodeInfo, val model: ConversationViewportCandidate)
        val candidates = mutableListOf<Candidate>()
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_DEPTH) return
            if (node.isScrollable) {
                var messageChildren = 0
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    if (readVisibleText(child).isNotBlank()) messageChildren++
                }
                candidates += Candidate(
                    node,
                    ConversationViewportCandidate(node.viewIdResourceName, depth, true, messageChildren)
                )
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        val selected = ConversationViewportSelector.select(candidates.map { it.model }) ?: return null
        return candidates.firstOrNull { it.model == selected }?.node
    }

    private fun readConversationMessages(viewport: AccessibilityNodeInfo): List<String> {
        val childFragments = mutableListOf<List<String>>()
        for (i in 0 until viewport.childCount) {
            val child = viewport.getChild(i) ?: continue
            val fragments = readVisibleTextFragments(child)
            if (fragments.isNotEmpty()) childFragments += fragments
        }
        return ConversationMessageSnapshots.fromDirectChildTextFragments(childFragments).map { it.text }
    }

    private fun readVisibleText(node: AccessibilityNodeInfo): String =
        readVisibleTextFragments(node).joinToString("\n")

    private fun readVisibleTextFragments(root: AccessibilityNodeInfo): List<String> {
        val fragments = linkedSetOf<String>()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_DEPTH || visited >= MAX_NODES || fragments.sumOf { it.length } > MAX_TEXT_CHARS) return
            visited++
            if (node.isVisibleToUser && !node.isPassword && !node.isEditable) {
                node.text?.toString()?.takeIf { it.isNotBlank() }?.let(fragments::add)
                node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(fragments::add)
            }
            for (i in 0 until node.childCount) {
                if (visited >= MAX_NODES) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        return fragments.toList()
    }

    private fun followLatestContent(viewport: AccessibilityNodeInfo) {
        repeat(MAX_FOLLOW_SCROLLS) {
            if (!viewport.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return
        }
    }

    private fun insertActivationText(root: AccessibilityNodeInfo) {
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!target.isEditable || !target.isFocused || target.packageName?.toString() != CHATGPT_PACKAGE) return
        val current = target.text?.toString().orEmpty()
        val start = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) target.textSelectionStart else -1
        val end = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) target.textSelectionEnd else -1
        if (start < 0 || start != end || start > current.length) return
        val updated = current.substring(0, start) + ACTIVATION_TEXT + current.substring(start)
        val setText = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        pendingComposerInsertionFollow = true
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setText)) {
            val cursor = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + ACTIVATION_TEXT.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + ACTIVATION_TEXT.length)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor)
            autoFollowController.onComposerInsertionCompleted()
        } else {
            pendingComposerInsertionFollow = false
        }
    }

    companion object {
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val ACTIVATION_TEXT = "Wake up and read"
        private const val MAX_NODES = 600
        private const val MAX_TEXT_CHARS = 24_000
        private const val MAX_DEPTH = 20
        private const val MAX_FOLLOW_SCROLLS = 12
    }
}


/**
 * Prevents all event work until legacy payload-notification cleanup is durable.
 * The action callback is deliberately not invoked when migration fails.
 */
internal fun runAfterNotificationMigration(
    currentlyReady: Boolean,
    migrate: () -> Boolean,
    action: () -> Unit
): Boolean {
    if (!currentlyReady && !runCatching { migrate() }.getOrDefault(false)) return false
    action()
    return true
}
