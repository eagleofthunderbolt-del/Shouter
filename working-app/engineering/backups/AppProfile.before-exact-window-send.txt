package com.shouter.app

import android.os.Bundle
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo

enum class ActivationResult {
    SENT,
    FAILED
}

interface AppProfile {
    val packageName: String
    fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand>
    fun sendActivation(root: AccessibilityNodeInfo, context: Context): ActivationResult
}

abstract class AccessibilityAppProfile(
    final override val packageName: String
) : AppProfile {
    override fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand> {
        val found = mutableListOf<ShouterCommand>()
        walk(root) { node ->
            val text = node.text?.toString() ?: return@walk
            text.lineSequence().mapNotNull(CommandParser::parse).forEach(found::add)
        }
        return found.distinctBy { it.id }
    }

    override fun sendActivation(root: AccessibilityNodeInfo, context: Context): ActivationResult {
        val input = findNode(root) { it.isEditable }
        if (input == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer not found: no editable accessibility node")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "INSPECTION", "Editable composer node found")

        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "Wake up and read"
            )
        }
        if (!input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer rejected ACTION_SET_TEXT")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "ACTION", "Activation text inserted into composer")

        val send = findNode(root) { node ->
            val label = labelOf(node)
            node.isClickable && (label.contains("send") || label.contains("submit"))
        }
        if (send == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Send control not found: no clickable node labelled send or submit")
            return ActivationResult.FAILED
        }

        ShouterDiagnostics.record(context, "INSPECTION", "Candidate Send control found")
        val clicked = send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ShouterDiagnostics.record(
            context,
            if (clicked) "ACTION" else "FAILURE",
            "Send click " + if (clicked) "accepted by Android UI" else "rejected by Android UI"
        )
        return if (clicked) ActivationResult.SENT else ActivationResult.FAILED
    }

    private fun labelOf(node: AccessibilityNodeInfo): String =
        listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.viewIdResourceName
        ).joinToString(" ").lowercase()

    protected fun findNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(root)) return root
        for (index in 0 until root.childCount) {
            val child = root.getChild(index) ?: continue
            val match = findNode(child, predicate)
            if (match != null) return match
        }
        return null
    }

    private fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        visit(root)
        for (index in 0 until root.childCount) {
            root.getChild(index)?.let { walk(it, visit) }
        }
    }
}

class GptAndroidProfile : AccessibilityAppProfile("com.openai.chatgpt") {
    override fun sendActivation(
        root: AccessibilityNodeInfo,
        context: Context
    ): ActivationResult {
        val input = findNode(root) { it.isEditable }
        if (input == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer not found: no editable accessibility node")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "INSPECTION", "Editable composer node found")

        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "Wake up and read"
            )
        }
        if (!input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer rejected ACTION_SET_TEXT")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "ACTION", "Activation text inserted into composer")

        // Refresh the accessibility tree because ChatGPT swaps the microphone
        // for Send after text enters the composer.
        val service = context as? android.accessibilityservice.AccessibilityService
        val targetWindow = service?.windows.orEmpty().firstOrNull {
            it.root?.packageName?.toString() == packageName
        }
        val freshRoot = targetWindow?.root
        if (freshRoot == null) {
            ShouterDiagnostics.record(context, "FAILURE", "ChatGPT Android window unavailable after injection; Send was not clicked")
            return ActivationResult.FAILED
        }
        ShouterUiInspector.capture(
            context,
            freshRoot,
            packageName,
            targetWindow.id,
            force = true
        )

        val freshSend = findNode(freshRoot) { node ->
            node.isClickable && node.isEnabled && sendLabel(node)
        }
        if (freshSend == null) {
            ShouterDiagnostics.record(
                context,
                "FAILURE",
                "ChatGPT Android Send control not positively identified after injection; no control clicked"
            )
            return ActivationResult.FAILED
        }

        ShouterDiagnostics.record(context, "INSPECTION", "ChatGPT Android Send control identified by accessibility label")
        val clicked = freshSend.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ShouterDiagnostics.record(
            context,
            if (clicked) "ACTION" else "FAILURE",
            "Send click " + if (clicked) "accepted by Android UI" else "rejected by Android UI"
        )
        return if (clicked) ActivationResult.SENT else ActivationResult.FAILED
    }

    private fun sendLabel(node: AccessibilityNodeInfo): Boolean {
        val labels = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.viewIdResourceName
        ).joinToString(" ").lowercase()
        return labels.contains("send") || labels.contains("submit")
    }
}

class GptWebProfile : AccessibilityAppProfile("com.android.chrome")
