package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

class ShouterAccessibilityService : AccessibilityService(), ExternalPluginStateProvider {
    companion object {
        @Volatile private var activeInstance: ShouterAccessibilityService? = null

        fun clearDeduplicationMemory(): Boolean {
            val service = activeInstance ?: return false
            service.handledIds.clear()
            service.duplicateLoggedIds.clear()
            ShouterDiagnostics.record(service, "MEMORY", "Deduplication memory cleared manually")
            return true
        }

        /** Called synchronously after an external plugin is disabled in preferences. */
        fun onExternalPluginDisabled(packageName: String) {
            activeInstance?.handleExternalPluginDisabled(packageName)
        }

        /** Stop all external work immediately when the global monitoring switch is turned off. */
        fun onGlobalMonitoringDisabled() {
            activeInstance?.handleGlobalMonitoringDisabled()
        }
    }

    private val handledIds = mutableSetOf<String>()
    private val duplicateLoggedIds = mutableSetOf<String>()
    private val pendingRecoveryCommands = mutableMapOf<String, MutableList<ShouterCommand>>()
    // Recovery intent survives callback cancellation; the next eligible window event re-arms it.
    private val pendingContextRecoveries = mutableSetOf<String>()
    private val autoFollow = AutoFollowController(this)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val contextRecoveryCallbacks = mutableMapOf<String, MutableSet<Runnable>>()
    private var externalMonitoringActive = false
    private val status by lazy { getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE) }
    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        status.edit().putBoolean(ShouterState.SERVICE_RUNNING, true).apply()
        ShouterDiagnostics.record(this, "SERVICE", "Accessibility service connected")
        recordAction("Monitoring service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Internal browser profiles use their own DOM monitor. If global monitoring
        // is off or every external-app plugin is disabled, do no accessibility work:
        // no window traversal, AutoFollow processing, counters, or preference writes.
        val packageName = event?.packageName?.toString()
        if (!isShouterEnabled()) {
            cancelAllExternalWork()
            return
        }
        val eventPackageEnabled = AppPluginRegistry.isExternalPackageEnabled(this, packageName)
        if (!AppPluginRegistry.hasEnabledExternalPlugins(this)) {
            cancelAllExternalWork()
            return
        }
        // A disabled app's event must not cancel another enabled app's work. We still
        // inspect other visible windows because an enabled target app may be in split-screen.
        if (!eventPackageEnabled) packageName?.let(::cancelExternalPackageWork)
        externalMonitoringActive = true
        val now = System.currentTimeMillis()
        if (eventPackageEnabled) autoFollow.onAccessibilityEvent(event)
        status.edit()
            .putLong(ShouterState.LAST_SCAN, now)
            .putLong(ShouterState.SCAN_COUNT, status.getLong(ShouterState.SCAN_COUNT, 0L) + 1L)
            .putString(ShouterState.LAST_EVENT_APP, packageName ?: "Unknown")
            .apply()
        windows.orEmpty().forEach { window ->
            try {
                // inspectWindow validates the actual window package immediately after
                // acquiring its root, preserving multi-window discovery for enabled apps.
                if (isShouterEnabled() && AppPluginRegistry.hasEnabledExternalPlugins(this)) {
                    inspectWindow(window)
                }
            } finally {
                window.recycle()
            }
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        cancelAllExternalWork()
        autoFollow.cancel()
        status.edit().putBoolean(ShouterState.SERVICE_RUNNING, false).apply()
        ShouterDiagnostics.record(this, "SERVICE", "Accessibility service stopped")
        recordAction("Monitoring service stopped")
        super.onDestroy()
    }

    override fun isExternalPluginEnabled(packageName: String): Boolean =
        isShouterEnabled() && AppPluginRegistry.isExternalPackageEnabled(this, packageName)

    private fun isShouterEnabled(): Boolean =
        status.getBoolean(ShouterState.SHOUTER_ENABLED, true)

    private fun handleGlobalMonitoringDisabled() {
        val action = Runnable { cancelAllExternalWork() }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    }

    private fun handleExternalPluginDisabled(packageName: String) {
        val action = Runnable {
            cancelExternalPackageWork(packageName)
            if (!isShouterEnabled() || !AppPluginRegistry.hasEnabledExternalPlugins(this)) {
                cancelAllExternalWork()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    }

    private fun cancelExternalPackageWork(packageName: String) {
        autoFollow.cancelPackage(packageName)
        val keys = contextRecoveryCallbacks.keys.filter { it.startsWith("$packageName:") }
        keys.forEach { key ->
            contextRecoveryCallbacks.remove(key)?.forEach(mainHandler::removeCallbacks)
        }
    }

    private fun cancelAllExternalWork() {
        autoFollow.cancel()
        contextRecoveryCallbacks.values.flatten().forEach(mainHandler::removeCallbacks)
        contextRecoveryCallbacks.clear()
        // Keep pendingContextRecoveries and pendingRecoveryCommands. They are re-armed
        // when an eligible accessibility event arrives after monitoring resumes.
        externalMonitoringActive = false
    }

    private fun postContextRecovery(
        profile: AppProfile,
        windowId: Int,
        delayMillis: Long,
        action: () -> Unit
    ) {
        val key = recoveryKey(profile.packageName, windowId)
        lateinit var callback: Runnable
        callback = Runnable {
            contextRecoveryCallbacks[key]?.let { callbacks ->
                callbacks.remove(callback)
                if (callbacks.isEmpty()) contextRecoveryCallbacks.remove(key)
            }
            if (activeInstance !== this || !isShouterEnabled() ||
                !AppPluginRegistry.isExternalPackageEnabled(this, profile.packageName)) return@Runnable
            action()
        }
        contextRecoveryCallbacks.getOrPut(key) { mutableSetOf() }.add(callback)
        mainHandler.postDelayed(callback, delayMillis)
    }

    private fun inspectWindow(window: AccessibilityWindowInfo) {
        val root = window.root ?: return
        try {
            val packageName = root.packageName?.toString() ?: return
            if (!isShouterEnabled() ||
                !AppPluginRegistry.isExternalPackageEnabled(this, packageName)) return
            val profile = AppPluginRegistry.profileFor(this, packageName) ?: return
            val now = System.currentTimeMillis()
            when (packageName) {
                "com.openai.chatgpt" -> status.edit().putLong(ShouterState.GPT_ANDROID_SEEN, now).apply()
                "com.android.chrome" -> status.edit().putLong(ShouterState.GPT_WEB_SEEN, now).apply()
            }
            ShouterUiInspector.capture(this, root, packageName, window.id)
            val commands = profile.findCommands(root)
            val contextLimitVisible = ContextWindowRecovery.checkAndOpenNewChat(
                this, root, packageName, window.id
            ) {
                scheduleContextRecovery(profile, window.id)
            }
            if (contextLimitVisible) {
                queueCommandsUntilRecovery(packageName, window.id, commands)
                resumePendingContextRecovery(profile, window.id)
                return
            }
            // A prior New Chat click may have an interrupted/cancelled callback. Keep
            // the recovery intent and re-arm it when this window becomes observable again.
            resumePendingContextRecovery(profile, window.id)

            commands.forEach { command ->
                if (command.id in handledIds) {
                    if (duplicateLoggedIds.add(command.id)) {
                        ShouterDiagnostics.record(this, "DUPLICATE", "Previously handled UUID ignored · ${command.id}")
                    }
                } else {
                    recordDetected(command, packageName)
                    // Pass the originating window so Via Send can request a fresh
                    // root from that exact window after split-screen focus changes.
                    processCommand(command, profile, window.id, window)
                }
            }
        } finally {
            root.recycle()
        }
    }

    /** Hold commands found on a context-limit screen until the new chat is confirmed. */
    private fun queueCommandsUntilRecovery(
        packageName: String,
        windowId: Int,
        commands: List<ShouterCommand>
    ) {
        if (commands.isEmpty()) return
        val key = recoveryKey(packageName, windowId)
        val pending = pendingRecoveryCommands.getOrPut(key) { mutableListOf() }
        commands.forEach { command ->
            if (command.id in handledIds) {
                if (duplicateLoggedIds.add(command.id)) {
                    ShouterDiagnostics.record(this, "DUPLICATE", "Previously handled UUID ignored · ${command.id}")
                }
            } else {
                handledIds.add(command.id)
                pending.add(command)
                recordDetected(command, packageName)
                ShouterDiagnostics.record(this, "CONTEXT", "Command held until new chat is visibly confirmed · ${command.id}")
            }
        }
        if (pending.isEmpty()) pendingRecoveryCommands.remove(key)
    }

    private fun recoveryKey(packageName: String, windowId: Int): String = "$packageName:$windowId"

    /**
     * After a context-limit screen appears, hold commands instead of trying to
     * inject into the missing composer. Once the continuation banner is visible,
     * process those commands normally. If no command was waiting, retain the
     * existing standalone context-recovery activation behavior.
     */
    private fun scheduleContextRecovery(
        profile: AppProfile,
        windowId: Int,
        delayMillis: Long = 3_000L
    ) {
        if (!isShouterEnabled() || !AppPluginRegistry.isExternalPackageEnabled(this, profile.packageName)) return
        val key = recoveryKey(profile.packageName, windowId)
        pendingContextRecoveries.add(key)
        if (contextRecoveryCallbacks[key]?.isNotEmpty() == true) return
        postContextRecovery(profile, windowId, delayMillis) {
            attemptContextRecovery(profile, windowId, 0)
        }
    }

    private fun resumePendingContextRecovery(profile: AppProfile, windowId: Int) {
        val key = recoveryKey(profile.packageName, windowId)
        if (key !in pendingContextRecoveries) return
        if (contextRecoveryCallbacks[key]?.isNotEmpty() == true) return
        scheduleContextRecovery(profile, windowId, 250L)
    }

    /** Wait for ChatGPT's continuation banner before sending anything. */
    private fun attemptContextRecovery(profile: AppProfile, windowId: Int, retry: Int, composerRetry: Int = 0) {
        if (activeInstance !== this || !isShouterEnabled() ||
            !AppPluginRegistry.isExternalPackageEnabled(this, profile.packageName)) return
        val root = findTargetWindow(windowId, profile.packageName)
        if (root == null) {
            retryContextRecovery(profile, windowId, retry, "New Chat window not available yet")
            return
        }

        // ChatGPT displays a visible "Continued from your past chat" banner
        // near the top after New Chat recovery. Use that banner as the explicit
        // confirmation signal before resuming a held command or sending recovery text.
        withOwnedRoot(root, { it.recycle() }) { ownedRoot ->
            val recoveryReady = ContextWindowRecovery.isContinuationChat(
                ownedRoot,
                allowShortBanner = profile.packageName == "com.openai.chatgpt"
            )
            if (!recoveryReady) {
                if (retry == 0) {
                    val detail = "Continuation banner check did not match; visible banner text: " +
                        ContextWindowRecovery.continuationTextDiagnostics(ownedRoot)
                    ShouterDiagnostics.record(this, "CONTEXT", detail)
                }
                val waitReason = "Waiting for 'Continued from your past chat' banner"
                retryContextRecovery(profile, windowId, retry, waitReason)
                return@withOwnedRoot
            }

            // The continuation banner can render before ChatGPT restores its composer.
            // Do not inject into the transition screen: wait for the native GPT composer.
            // This is deliberately limited to GPT Android; browser recovery stays unchanged.
            if (profile.packageName == "com.openai.chatgpt" && !hasEditableComposer(ownedRoot)) {
                if (composerRetry == 0) {
                    ShouterDiagnostics.record(this, "CONTEXT", "Continuation confirmed; waiting for GPT Android composer")
                }
                if (composerRetry == 20) {
                    ShouterDiagnostics.record(this, "CONTEXT", "GPT Android composer is still loading; continuing recovery checks with bounded backoff")
                }
                val nextRetry = ContextRecoveryRetryPolicy.nextAttempt(composerRetry)
                val delayMillis = ContextRecoveryRetryPolicy.delayMillis(composerRetry, 300L)
                postContextRecovery(profile, windowId, delayMillis) {
                    attemptContextRecovery(profile, windowId, retry, nextRetry)
                }
                return@withOwnedRoot
            }

            ShouterDiagnostics.record(
                this,
                "CONTEXT",
                "Continuation banner visibly confirmed and target composer is ready"
            )
            pendingContextRecoveries.remove(recoveryKey(profile.packageName, windowId))
            val pending = pendingRecoveryCommands.remove(recoveryKey(profile.packageName, windowId)).orEmpty()
            if (pending.isNotEmpty()) {
                ShouterDiagnostics.record(this, "CONTEXT", "Resuming ${pending.size} held command(s) after continuation confirmation")
                pending.forEach { command ->
                    processCommand(command, profile, windowId)
                }
            } else {
                when (profile.sendActivation(ownedRoot, this, windowId)) {
                    ActivationResult.SENT -> {
                        ShouterDiagnostics.record(this, "ACTION", "Recovery Send click accepted by Android UI")
                        recordAction("Context recovery Send click accepted")
                    }
                    ActivationResult.FAILED -> {
                        ShouterDiagnostics.record(this, "FAILURE", "Activation retry failed after continuation banner")
                        recordAction("Context recovery failed during retry")
                    }
                    ActivationResult.PENDING -> {
                        ShouterDiagnostics.record(this, "ACTION", "Recovery activation inserted; browser Send check scheduled")
                        recordAction("Context recovery waiting for browser Send check")
                    }
                }
            }
        }
    }

    /** True when the refreshed native ChatGPT window exposes an editable composer. */
    private fun hasEditableComposer(root: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var visited = 0
        val maxNodes = 800

        fun visit(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
            if (visited >= maxNodes) return false
            visited++
            if (node.isVisibleToUser && node.isEnabled && node.isEditable) return true
            for (index in 0 until node.childCount) {
                if (visited >= maxNodes) break
                val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                val found = try { visit(child) } finally { child.recycle() }
                if (found) return true
            }
            return false
        }
        return try {
            visit(root)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun retryContextRecovery(
        profile: AppProfile,
        windowId: Int,
        retry: Int,
        reason: String
    ) {
        if (retry == 0) ShouterDiagnostics.record(this, "CONTEXT", reason)
        if (retry == 20) {
            ShouterDiagnostics.record(this, "CONTEXT", "Continuation banner is taking longer than expected; recovery checks will continue with bounded backoff")
        }
        val nextRetry = ContextRecoveryRetryPolicy.nextAttempt(retry)
        val delayMillis = ContextRecoveryRetryPolicy.delayMillis(retry, 250L)
        postContextRecovery(profile, windowId, delayMillis) {
            attemptContextRecovery(profile, windowId, nextRetry)
        }
    }

    private fun recordDetected(command: ShouterCommand, packageName: String) {
        val label = when (command.type) {
            CommandType.IM_DEACTIVATING -> "ImDeactivating"
            CommandType.NOTIFY_BUT_CONTINUE -> "NotifyButContinue"
            CommandType.NOTIFY_OWNER -> "NotifyOwner"
            CommandType.MAINTENANCE_DIAGNOSTICS -> "Diagnostics"
            CommandType.MAINTENANCE_UPDATE_CHECK -> "UpdateCheck"
            CommandType.MAINTENANCE_UPDATE_STAGE -> "UpdateStage"
        }
        status.edit()
            .putString(ShouterState.LAST_COMMAND, "$label · UUID recorded")
            .putString(ShouterState.LAST_COMMAND_ID, command.id)
            .putString(ShouterState.LAST_COMMAND_APP, packageName)
            .putLong(ShouterState.COMMAND_COUNT, status.getLong(ShouterState.COMMAND_COUNT, 0L) + 1L)
            .apply()
        ShouterDiagnostics.record(this, "COMMAND", "$label detected in $packageName · UUID ${command.id}")
        recordAction("Command detected in $packageName")
    }

    private fun recordAction(message: String) {
        status.edit().putString(ShouterState.LAST_ACTION, message).apply()
    }

    private fun processCommand(
        command: ShouterCommand,
        profile: AppProfile,
        windowId: Int,
        originatingWindow: AccessibilityWindowInfo? = null
    ) {
        if (!isShouterEnabled() || !AppPluginRegistry.isExternalPackageEnabled(this, profile.packageName)) return
        // Consume each UUID once per service session, even if its action fails.
        handledIds.add(command.id)

        when (command.type) {
            CommandType.IM_DEACTIVATING -> attemptActivation(command, profile, windowId, originatingWindow)
            CommandType.NOTIFY_BUT_CONTINUE -> {
                notifyOwner(command.id, command.message.orEmpty())
                attemptActivation(command, profile, windowId, originatingWindow)
            }
            CommandType.MAINTENANCE_DIAGNOSTICS,
            CommandType.MAINTENANCE_UPDATE_CHECK,
            CommandType.MAINTENANCE_UPDATE_STAGE -> {
                ShouterDiagnostics.record(this, "MAINTENANCE", "Maintenance commands are supported only in the internal browser · ${command.type} · ${command.id}")
                recordAction("Maintenance command requires an internal browser")
            }
            CommandType.NOTIFY_OWNER -> {
                notifyOwner(command.id, command.message.orEmpty())
                ShouterDiagnostics.record(this, "DECISION", "NotifyOwner processed; Shouter is turning off · ${command.id}")
                recordAction("Owner notified · Shouter turned off")
                disableSelf()
            }
        }
    }

    private fun attemptActivation(
        command: ShouterCommand,
        profile: AppProfile,
        windowId: Int,
        originatingWindow: AccessibilityWindowInfo? = null
    ) {
        if (!isShouterEnabled() || !AppPluginRegistry.isExternalPackageEnabled(this, profile.packageName)) return
        val root = findTargetWindow(windowId, profile.packageName)
        if (root == null) {
            ShouterDiagnostics.record(this, "FAILURE", "Target app window unavailable · ${command.id}")
            recordAction("Command found, but target window was unavailable")
            return
        }

        withOwnedRoot(root, { it.recycle() }) { ownedRoot ->
            ShouterDiagnostics.record(this, "ACTION", "Attempting activation in ${profile.packageName} · ${command.id}")
            when (profile.sendActivation(ownedRoot, this, windowId, originatingWindow)) {
                ActivationResult.SENT -> {
                    ShouterDiagnostics.record(
                        this,
                        "LIMIT",
                        "Android accepted Send click; remote receipt is not observable here · ${command.id}"
                    )
                    recordAction("Send click accepted by Android UI · ${command.id}")
                }
                ActivationResult.FAILED -> {
                    ShouterDiagnostics.record(this, "FAILURE", "Activation attempt failed · ${command.id}")
                    recordAction("Command detected, but activation could not be sent · ${command.id}")
                }
                ActivationResult.PENDING -> {
                    val target = if (profile.packageName == "com.openai.chatgpt") "GPT Android" else "browser"
                    ShouterDiagnostics.record(this, "ACTION", "$target Send check scheduled; waiting for refreshed accessibility tree · ${command.id}")
                    recordAction("Waiting for $target Send control · ${command.id}")
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun findTargetWindow(
        preferredWindowId: Int,
        packageName: String
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (!isShouterEnabled() || !AppPluginRegistry.isExternalPackageEnabled(this, packageName)) return null
        var selectedRoot: android.view.accessibility.AccessibilityNodeInfo? = null
        var selectedIsPreferred = false
        try {
            windows.orEmpty().forEach { window ->
                var candidate: android.view.accessibility.AccessibilityNodeInfo? = null
                try {
                    candidate = window.root ?: return@forEach
                    if (candidate.packageName?.toString() != packageName) return@forEach

                    val isPreferred = window.id == preferredWindowId
                    if (selectedRoot == null || (isPreferred && !selectedIsPreferred)) {
                        selectedRoot?.recycle()
                        selectedRoot = candidate
                        candidate = null
                        selectedIsPreferred = isPreferred
                    }
                } catch (_: RuntimeException) {
                    // Window roots can be replaced during browser navigation.
                } finally {
                    candidate?.recycle()
                    window.recycle()
                }
            }
        } catch (_: RuntimeException) {
            // Retry on the next context-recovery tick if the window list is transient.
        }
        return selectedRoot
    }

    private fun notifyOwner(commandId: String, message: String) {
        val channelId = "shouter_commands"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Shouter", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val receivedAt = System.currentTimeMillis()
        val notification = Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Shouter")
            .setContentText(message)
            .setWhen(receivedAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()
        manager.notify(commandId.hashCode(), notification)
        ShouterDiagnostics.record(this, "NOTIFICATION", "Owner notification posted")
        recordAction("Owner notification posted")
    }

    override fun onInterrupt() = Unit
}
