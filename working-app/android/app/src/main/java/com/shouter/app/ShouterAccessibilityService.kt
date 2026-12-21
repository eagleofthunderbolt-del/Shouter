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

class ShouterAccessibilityService : AccessibilityService() {
    companion object {
        private const val COMMAND_SCAN_DEBOUNCE_MS = 120L
        private val TARGET_PACKAGES = setOf("com.openai.chatgpt", "com.android.chrome", "mark.via.gp")
        private val COMMAND_SCAN_EVENT_TYPES = setOf(
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        )
        @Volatile private var activeInstance: ShouterAccessibilityService? = null

        fun clearDeduplicationMemory(): Boolean {
            val service = activeInstance ?: return false
            service.handledIds.clear()
            service.duplicateLoggedIds.clear()
            ShouterDiagnostics.record(service, "MEMORY", "Deduplication memory cleared manually")
            return true
        }
    }

    private val handledIds = mutableSetOf<String>()
    private val duplicateLoggedIds = mutableSetOf<String>()
    private val pendingRecoveryCommands = mutableMapOf<String, MutableList<ShouterCommand>>()
    private val autoFollow = AutoFollowController(this)
    private val scanHandler = Handler(Looper.getMainLooper())
    private val pendingScanPackages = linkedSetOf<String>()
    private var scanRunnable: Runnable? = null
    private val status by lazy { getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE) }
    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        status.edit().putBoolean(ShouterState.SERVICE_RUNNING, true).apply()
        ShouterDiagnostics.record(this, "SERVICE", "Accessibility service connected")
        recordAction("Monitoring service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        val packageName = event?.packageName?.toString()
        if (isShouterEnabled()) {
            autoFollow.onAccessibilityEvent(packageName, event?.eventType, event?.scrollY, event?.maxScrollY)
        } else autoFollow.cancel()
        status.edit()
            .putLong(ShouterState.LAST_SCAN, now)
            .putLong(ShouterState.SCAN_COUNT, status.getLong(ShouterState.SCAN_COUNT, 0L) + 1L)
            .putString(ShouterState.LAST_EVENT_APP, packageName ?: "Unknown")
            .apply()
        if (!isShouterEnabled()) return
        if (packageName == null || packageName !in TARGET_PACKAGES ||
            event == null || event.eventType !in COMMAND_SCAN_EVENT_TYPES
        ) return

        pendingScanPackages.add(packageName)
        if (scanRunnable == null) {
            val task = Runnable {
                scanRunnable = null
                val packagesToScan = pendingScanPackages.toSet()
                pendingScanPackages.clear()
                if (!isShouterEnabled()) return@Runnable

                windows.orEmpty().forEach { window ->
                    try {
                        inspectWindow(window, packagesToScan)
                    } finally {
                        window.recycle()
                    }
                }
            }
            scanRunnable = task
            scanHandler.postDelayed(task, COMMAND_SCAN_DEBOUNCE_MS)
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        autoFollow.cancel()
        scanRunnable?.let(scanHandler::removeCallbacks)
        scanRunnable = null
        pendingScanPackages.clear()
        status.edit().putBoolean(ShouterState.SERVICE_RUNNING, false).apply()
        ShouterDiagnostics.record(this, "SERVICE", "Accessibility service stopped")
        recordAction("Monitoring service stopped")
        super.onDestroy()
    }

    private fun isShouterEnabled(): Boolean =
        status.getBoolean(ShouterState.SHOUTER_ENABLED, true)

    private fun inspectWindow(window: AccessibilityWindowInfo, packagesToScan: Set<String>) {
        val root = window.root ?: return
        try {
            val packageName = root.packageName?.toString() ?: return
            if (packageName !in packagesToScan) return
            val profile = AppPluginRegistry.profileFor(this, packageName) ?: return
            val now = System.currentTimeMillis()
            when (packageName) {
                "com.openai.chatgpt" -> status.edit().putLong(ShouterState.GPT_ANDROID_SEEN, now).apply()
                "com.android.chrome" -> status.edit().putLong(ShouterState.GPT_WEB_SEEN, now).apply()
            }
            ShouterUiInspector.capture(this, root, packageName, window.id)
            val commands = profile.findCommands(root)
            if (ContextWindowRecovery.checkAndOpenNewChat(this, root, packageName, window.id) {
                    scheduleContextRecovery(profile, window.id)
                }) {
                queueCommandsUntilRecovery(packageName, window.id, commands)
                return
            }

            commands.forEach { command ->
                if (command.id in handledIds) {
                    if (duplicateLoggedIds.add(command.id)) {
                        ShouterDiagnostics.record(this, "DUPLICATE", "Previously handled UUID ignored · ${command.id}")
                    }
                } else {
                    recordDetected(command, packageName)
                    // Pass the originating window so Via Send can request a fresh
                    // root from that exact window after split-screen focus changes.
                    processCommand(command, profile, window.id, window, root)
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
    private fun scheduleContextRecovery(profile: AppProfile, windowId: Int) {
        Handler(Looper.getMainLooper()).postDelayed({
            attemptContextRecovery(profile, windowId, 0)
        }, 3_000L)
    }

    /** Wait for ChatGPT's continuation banner before sending anything. */
    private fun attemptContextRecovery(profile: AppProfile, windowId: Int, retry: Int) {
        if (activeInstance !== this || !isShouterEnabled()) return
        val root = findTargetWindow(windowId, profile.packageName)
        if (root == null) {
            retryContextRecovery(profile, windowId, retry, "New Chat window not available yet")
            return
        }

        if (!ContextWindowRecovery.isContinuationChat(root)) {
            if (retry == 0) {
                ShouterDiagnostics.record(
                    this,
                    "CONTEXT",
                    "Continuation check did not match; visible banner text: " +
                        ContextWindowRecovery.continuationTextDiagnostics(root)
                )
            }
            root.recycle()
            retryContextRecovery(profile, windowId, retry, "Waiting for 'Continued from your past chat' banner")
            return
        }

        try {
            ShouterDiagnostics.record(this, "CONTEXT", "Continuation banner visibly confirmed")
            val pending = pendingRecoveryCommands.remove(recoveryKey(profile.packageName, windowId)).orEmpty()
            if (pending.isNotEmpty()) {
                ShouterDiagnostics.record(this, "CONTEXT", "Resuming ${pending.size} held command(s) after continuation confirmation")
                pending.forEach { command ->
                    processCommand(command, profile, windowId)
                }
            } else {
                when (profile.sendActivation(root, this, windowId)) {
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
        } finally {
            root.recycle()
        }
    }

    private fun retryContextRecovery(
        profile: AppProfile,
        windowId: Int,
        retry: Int,
        reason: String
    ) {
        if (retry < 20) {
            if (retry == 0) ShouterDiagnostics.record(this, "CONTEXT", reason)
            Handler(Looper.getMainLooper()).postDelayed({
                attemptContextRecovery(profile, windowId, retry + 1)
            }, 250L)
        } else {
            ShouterDiagnostics.record(this, "FAILURE", "New Chat was not visibly confirmed in ${profile.packageName}; continuation banner was not found and activation was not sent")
            recordAction("Context recovery stopped: new chat not confirmed")
        }
    }

    private fun recordDetected(command: ShouterCommand, packageName: String) {
        val label = when (command.type) {
            CommandType.IM_DEACTIVATING -> "ImDeactivating"
            CommandType.NOTIFY_BUT_CONTINUE -> "NotifyButContinue"
            CommandType.NOTIFY_OWNER -> "NotifyOwner"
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
        originatingWindow: AccessibilityWindowInfo? = null,
        originatingRoot: android.view.accessibility.AccessibilityNodeInfo? = null
    ) {
        // Consume each UUID once per service session, even if its action fails.
        handledIds.add(command.id)

        when (command.type) {
            CommandType.IM_DEACTIVATING -> attemptActivation(command, profile, windowId, originatingWindow, originatingRoot)
            CommandType.NOTIFY_BUT_CONTINUE -> {
                notifyOwner(command.id, command.message.orEmpty())
                attemptActivation(command, profile, windowId, originatingWindow, originatingRoot)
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
        originatingWindow: AccessibilityWindowInfo? = null,
        originatingRoot: android.view.accessibility.AccessibilityNodeInfo? = null
    ) {
        // Reuse the root already inspected for this command. Only context-recovery
        // retries need to reacquire a window after the original screen has changed.
        val root = originatingRoot ?: findTargetWindow(windowId, profile.packageName)
        if (root == null) {
            ShouterDiagnostics.record(this, "FAILURE", "Target app window unavailable · ${command.id}")
            recordAction("Command found, but target window was unavailable")
            return
        }

        ShouterDiagnostics.record(this, "ACTION", "Attempting activation in ${profile.packageName} · ${command.id}")
        try {
            when (profile.sendActivation(root, this, windowId, originatingWindow)) {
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
                ShouterDiagnostics.record(this, "ACTION", "Browser Send identification scheduled; waiting for refreshed accessibility tree · ${command.id}")
                recordAction("Waiting for Chrome Send control · ${command.id}")
            }
        }
        } finally {
            if (originatingRoot == null) root.recycle()
        }
    }

    private fun findTargetWindow(
        preferredWindowId: Int,
        packageName: String
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val candidates = windows.orEmpty()
        val target = candidates.firstOrNull { it.id == preferredWindowId }
            ?: candidates.firstOrNull { it.root?.packageName?.toString() == packageName }
        val root = target?.root ?: return null
        return if (root.packageName?.toString() == packageName) root else null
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
