package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.SystemClock
import org.hei.shouter.core.ShouterObservationDisposition
import org.hei.shouter.core.ShouterObservationSource
import org.hei.shouter.core.TerminalCommandObservation
import java.util.ArrayDeque

/**
 * Opt-in, read-only candidate observer for the official ChatGPT Android package.
 *
 * This current bounded tree scan does not isolate one designated assistant message
 * or establish complete text capture. Its candidate observations remain ambiguous
 * and disconnected from command ingress. Shouter does not require generation-
 * completion or whole-response-finality proof to recognize a command; the future
 * producer must instead establish source identity, assistant-message scope and
 * capture completeness. This file remains candidate-only pending TC-006 gates.
 */
class ChatGptAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() != CHATGPT_PACKAGE) return

        val now = SystemClock.uptimeMillis()
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != CHATGPT_PACKAGE) return

        val scan = scanVisibleTree(root)
        if (scan.text.isBlank()) return

        val fingerprint = 31 * event.eventType + scan.text.hashCode()
        if (fingerprint == lastFingerprint && now - lastEmissionAt < COALESCE_WINDOW_MS) {
            return
        }
        lastFingerprint = fingerprint
        lastEmissionAt = now

        val observation = TerminalCommandObservation(
            source = ShouterObservationSource.CHATGPT_ANDROID,
            responseText = scan.text,
            responseCompletion = ShouterObservationDisposition.AMBIGUOUS,
            terminalFinality = ShouterObservationDisposition.AMBIGUOUS
        )
        observer?.invoke(observation, scan.visitedNodes, scan.truncated)
    }

    override fun onInterrupt() = Unit

    private fun scanVisibleTree(root: AccessibilityNodeInfo): ScanResult {
        val pending = ArrayDeque<NodeDepth>()
        pending.add(NodeDepth(root, 0))
        val text = StringBuilder()
        var visited = 0
        var truncated = false

        while (pending.isNotEmpty()) {
            if (visited >= MAX_NODES) {
                truncated = true
                break
            }
            val (node, depth) = pending.removeLast()
            visited++

            if (!node.isPassword) {
                appendCandidate(text, node.text?.toString())
                appendCandidate(text, node.contentDescription?.toString())
            }

            if (depth >= MAX_DEPTH) {
                if (node.childCount > 0) truncated = true
                continue
            }
            for (index in 0 until node.childCount) {
                if (visited + pending.size >= MAX_NODES) {
                    truncated = true
                    break
                }
                node.getChild(index)?.let { pending.add(NodeDepth(it, depth + 1)) }
            }
        }
        return ScanResult(text.toString(), visited, truncated)
    }

    private fun appendCandidate(target: StringBuilder, candidate: String?) {
        if (candidate.isNullOrBlank() || target.length >= MAX_TEXT_CHARS) return
        val normalized = candidate.trim()
        if (normalized.isEmpty()) return
        if (target.isNotEmpty()) target.append('\n')
        val remaining = MAX_TEXT_CHARS - target.length
        target.append(normalized.take(remaining))
    }

    private data class NodeDepth(val node: AccessibilityNodeInfo, val depth: Int)
    private data class ScanResult(val text: String, val visitedNodes: Int, val truncated: Boolean)

    companion object {
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val MAX_NODES = 500
        private const val MAX_DEPTH = 18
        private const val MAX_TEXT_CHARS = 20_000
        private const val COALESCE_WINDOW_MS = 250L

        @Volatile
        private var lastFingerprint: Int = 0
        @Volatile
        private var lastEmissionAt: Long = 0L

        /**
         * In-process diagnostic observer. Consumers must not persist captured
         * response text. The current candidate still reports legacy AMBIGUOUS
         * completion/finality fields and must be replaced under TC-006 before
         * integration with the amended T-002 observation contract.
         */
        @Volatile
        var observer: ((TerminalCommandObservation, Int, Boolean) -> Unit)? = null
    }
}
