package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Opt-in ChatGPT Android adapter. It does not send messages or persist captured conversation text. */
class ChatGptAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var notifications: OwnerNotificationDelivery
    private var previousSnapshot: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        preferences = ShouterRuntimePreferences(this).also { it.migrateLegacyStateIfNeeded() }
        notifications = OwnerNotificationDelivery(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() != CHATGPT_PACKAGE) return
        if (!::preferences.isInitialized || !preferences.masterEnabled()) {
            previousSnapshot = null
            return
        }
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != CHATGPT_PACKAGE) return
        val snapshot = readVisibleText(root)
        if (snapshot.isBlank()) return
        val previous = previousSnapshot
        if (snapshot == previous) return
        if (previous == null) {
            previousSnapshot = snapshot
            return
        }
        previousSnapshot = snapshot

        when (val parsed = OwnerApprovedCommandParser.parse(snapshot)) {
            OwnerCommandParse.None -> Unit
            is OwnerCommandParse.Rejected -> Unit
            is OwnerCommandParse.Accepted -> {
                if (previous != null && previous.lineSequence().any { it == parsed.value.activeLine }) return
                when (parsed.value.command) {
                    OwnerCommand.INSERT_ACTIVATION_TEXT -> insertActivationText(root)
                    OwnerCommand.NOTIFY_OWNER -> {
                        try {
                            notifications.deliver(requireNotNull(parsed.value.payload))
                        } finally {
                            preferences.setMasterEnabled(false)
                            previousSnapshot = null
                        }
                    }
                    OwnerCommand.NOTIFY_BUT_CONTINUE ->
                        notifications.deliver(requireNotNull(parsed.value.payload))
                }
            }
        }

        if (preferences.masterEnabled() && preferences.autoFollowEnabled() &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) followLatestContent(root)
    }

    override fun onInterrupt() = Unit

    private fun readVisibleText(root: AccessibilityNodeInfo): String {
        val lines = linkedSetOf<String>()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || visited >= MAX_NODES || lines.sumOf { it.length } > MAX_TEXT_CHARS) return
            visited++
            // Never interpret text being typed in the user's composer as conversation content.
            if (node.isVisibleToUser && !node.isPassword && !node.isEditable) {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(lines::add)
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(lines::add)
            }
            for (i in 0 until node.childCount) {
                if (visited >= MAX_NODES) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        return lines.joinToString("\n").take(MAX_TEXT_CHARS)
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
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setText)) {
            val cursor = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + ACTIVATION_TEXT.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + ACTIVATION_TEXT.length)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor)
        }
    }

    private fun followLatestContent(root: AccessibilityNodeInfo) {
        findScrollable(root, 0)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun findScrollable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 18) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollable(child, depth + 1)?.let { return it }
        }
        return null
    }

    companion object {
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val ACTIVATION_TEXT = "Wake up and read"
        private const val MAX_NODES = 600
        private const val MAX_TEXT_CHARS = 24_000
    }
}
