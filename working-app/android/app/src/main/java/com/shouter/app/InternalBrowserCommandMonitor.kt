package com.shouter.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/**
 * Watches the page DOM, not Android accessibility events, for Shouter commands.
 * UUIDs are reserved while an action is running and committed only after success,
 * so a failed composer/send attempt can be retried by a later poll.
 */
internal class InternalBrowserCommandMonitor(
    private val context: Context,
    private val webView: WebView,
    private val browserId: String,
    private val onStatus: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
    private var active = false
    private var pollCount = 0
    private var lastObservedConversationId = ""
    private var contextRecoveryStartedAt = 0L
    private var contextRecoveryFailed = false
    private var shouterControlPageLogged = false
    private var contextNewChatLookupAfter = 0L
    private var lastContextDebugLogged = ""
    private var contextRecoveryBannerConfirmed = false
    private var contextRecoveryClickConfirmed = false
    private var contextRecoveryOriginalUrl = ""
    private var lastContextConfirmationWait = ""
    private var lastRecoveryReadinessLogged = ""
    private var pendingContextCommand: ShouterCommand? = null
    private var activeCommand: ShouterCommand? = null
    private var backgrounded = false
    private var inspectionInFlight = false
    private var inspectionSequence = 0
    private val retryAfterByCommand = mutableMapOf<String, Long>()
    private val developerRequestLedger = ShouterDeveloperRequestLedger(256)
    private val DEV_REQUEST_IDS_KEY = "developer_request_ids"

    private val pollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!active) return
            if (!prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)) {
                record("MONITOR", "Stopped because global Shouter monitoring is OFF")
                stop()
                return
            }
            if (inspectionInFlight) {
                handler.postDelayed(this, currentPollIntervalMs())
                return
            }
            inspectionInFlight = true
            val inspectionToken = ++inspectionSequence
            BrowserAutomationEngine.inspect(webView) { page ->
                if (inspectionToken != inspectionSequence) return@inspect
                inspectionInFlight = false
                if (!active) return@inspect
                if (page != null && isShouterControlConversation(page.url) &&
                    contextRecoveryStartedAt == 0L &&
                    activeCommand?.let { pendingSendUrl(it.id) != null } != true &&
                    !isContextLimitNotice(page.visibleText) && !hasContextPanelNewChat(page)) {
                    if (!shouterControlPageLogged) {
                        record("MONITOR", "Skipped Shouter control conversation; this page belongs to the user-facing layer")
                        shouterControlPageLogged = true
                    }
                } else if (page == null) {
                    shouterControlPageLogged = false
                    record("INSPECT", "Page snapshot unavailable")
                } else {
                    shouterControlPageLogged = false
                    val currentConversationId = conversationId(page.url)
                    if (currentConversationId.isNotBlank() &&
                        lastObservedConversationId.isNotBlank() &&
                        currentConversationId != lastObservedConversationId) {
                        record(
                            "CHAT_SWITCH",
                            "Different conversation detected · previous=$lastObservedConversationId · current=$currentConversationId · URL=${safeUrl(page.url)}"
                        )
                    }
                    if (currentConversationId.isNotBlank()) {
                        lastObservedConversationId = currentConversationId
                    }
                    val parsed = page.visibleText.lineSequence()
                        .mapNotNull(CommandParser::parse)
                        .distinctBy { it.id }
                        .toList()
                    // Developer requests are parsed independently and only on approved AI origins.
                    val developerRequests = if (isDeveloperOrigin(page.url)) {
                        ShouterDeveloperProtocol.parseRequests(page.visibleText)
                    } else emptyList()
                    val now = System.currentTimeMillis()
                    if (contextRecoveryStartedAt != 0L && contextRecoveryClickConfirmed) {
                        val originalConversationId = conversationId(contextRecoveryOriginalUrl)
                        val currentConversationId = conversationId(page.url)
                        val newConversationConfirmed = originalConversationId.isNotBlank() &&
                            currentConversationId.isNotBlank() &&
                            currentConversationId != originalConversationId &&
                            isChatGPTContinuationUrlTransition(contextRecoveryOriginalUrl, page.url)
                        if (newConversationConfirmed && isContinuationBanner(page.visibleText)) {
                            if (!contextRecoveryBannerConfirmed) {
                                record("CONTEXT_CONFIRM", "New Chat click confirmed, GPT conversation changed, and continuation banner is visible · previous=$originalConversationId · current=$currentConversationId")
                            }
                            contextRecoveryBannerConfirmed = true
                            lastContextConfirmationWait = ""
                        } else if (isContinuationBanner(page.visibleText)) {
                            val waitState = "clickConfirmed=true conversationChanged=$newConversationConfirmed previous=$originalConversationId current=$currentConversationId"
                            if (waitState != lastContextConfirmationWait) {
                                record("CONTEXT_CONFIRM_WAIT", "Continuation wording is visible, but the post-click conversation transition is not yet verified · $waitState")
                                lastContextConfirmationWait = waitState
                            }
                        }
                    }
                    val continuationBannerConfirmed =
                        contextRecoveryStartedAt != 0L && contextRecoveryClickConfirmed && contextRecoveryBannerConfirmed
                    if (!isContextLimitNotice(page.visibleText) && !hasContextPanelNewChat(page)) {
                        lastContextDebugLogged = ""
                    }
                    if ((isContextLimitNotice(page.visibleText) || hasContextPanelNewChat(page)) &&
                        !continuationBannerConfirmed) {
                        if (pendingContextCommand == null) {
                            // Context recovery outranks page classification. Preserve the
                            // active command only while it is in flight, has a pending Send,
                            // or is still present in this page snapshot.
                            val resumableActiveCommand = activeCommand?.takeIf { candidate ->
                                !isHandled(candidate.id) &&
                                    (isInFlight(candidate.id) ||
                                        pendingSendUrl(candidate.id) != null ||
                                        parsed.any { it.id == candidate.id })
                            }
                            pendingContextCommand = resumableActiveCommand
                                ?: parsed.firstOrNull { candidate ->
                                    !isHandledOrInFlight(candidate.id)
                                }
                            if (pendingContextCommand == null) {
                                activeCommand?.takeIf { isHandled(it.id) }?.let { completed ->
                                    record(
                                        "CONTEXT",
                                        "Context limit appeared after command UUID=${completed.id} was already submitted; no duplicate reinsertion will be attempted"
                                    )
                                }
                            }
                        }
                        if (!contextRecoveryFailed && contextRecoveryStartedAt == 0L && now >= contextNewChatLookupAfter) {
                            // Select by the button's own explicit label inside the context panel.
                            // Do not infer identity from vertical position or the separate global action.
                            val panelNewChatCandidates = page.controls.filter { control ->
                                control.enabled &&
                                    control.inContextPanel &&
                                    normalizeLabel(control.label + " " + control.placeholder).contains("new chat")
                            }
                            val newChat = panelNewChatCandidates.singleOrNull()
                            if (newChat == null) {
                                record(
                                    "CONTEXT",
                                    "New Chat selection failed · context candidates=${panelNewChatCandidates.size} · total controls=${page.controls.size} · labelled New Chat controls=${page.controls.count { normalizeLabel(it.label + " " + it.placeholder).contains("new chat") }}"
                                )
                                val labelledNewChatControls = page.controls.withIndex().filter { (_, control) ->
                                    normalizeLabel(control.label + " " + control.placeholder).contains("new chat")
                                }
                                val controlAudit = labelledNewChatControls.joinToString("\n") { (index, control) ->
                                    "NEW_CHAT_CANDIDATE index=$index tag=${control.tag} role=${control.role} enabled=${control.enabled} editable=${control.editable} inPanel=${control.inContextPanel} label=${control.label.take(120)} placeholder=${control.placeholder.take(120)} selector=${control.selector.take(220)}"
                                }.ifBlank { "NEW_CHAT_CANDIDATES none" }
                                val diagnostic = (
                                    page.contextDebug +
                                        "\nNEW_CHAT_CANDIDATE_AUDIT count=${labelledNewChatControls.size} panelEligible=${panelNewChatCandidates.size}" +
                                        "\nCONTROL_AUDIT\n" + controlAudit
                                    ).take(8500)
                                if (diagnostic != lastContextDebugLogged) {
                                    record("CONTEXT_DOM", diagnostic)
                                    lastContextDebugLogged = diagnostic
                                }
                                contextNewChatLookupAfter = now + NEW_CHAT_LOOKUP_BACKOFF_MS
                                publishStatus("Context window is full, but the New Chat control inside its panel could not be identified.")
                            } else {
                                contextRecoveryStartedAt = now
                                contextRecoveryBannerConfirmed = false
                                contextRecoveryClickConfirmed = false
                                contextRecoveryOriginalUrl = page.url
                                lastContextConfirmationWait = ""
                                lastRecoveryReadinessLogged = ""
                                record("CONTEXT", "Context limit detected; clicking the explicitly labelled New Chat button")
                                BrowserAutomationEngine.clickContextNewChat(webView) { clicked ->
                                    if (!clicked) {
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryClickConfirmed = false
                                        contextRecoveryOriginalUrl = ""
                                        lastContextConfirmationWait = ""
                                        lastRecoveryReadinessLogged = ""
                                        contextNewChatLookupAfter = System.currentTimeMillis() + NEW_CHAT_LOOKUP_BACKOFF_MS
                                    } else {
                                        contextRecoveryClickConfirmed = true
                                    }
                                    record(
                                        "CONTEXT",
                                        if (clicked) "New Chat click dispatched; waiting for a different GPT conversation and its continuation banner"
                                        else "New Chat click was rejected; waiting for page update before retry"
                                    )
                                    publishStatus(
                                        if (clicked) "Starting a new chat and waiting for continuation confirmation."
                                        else "Could not click New Chat."
                                    )
                                }
                            }
                        } else if (contextRecoveryStartedAt != 0L && now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                            record("CONTEXT", "Continuation banner not detected before timeout; recovery stopped")
                            contextRecoveryStartedAt = 0L
                            contextRecoveryBannerConfirmed = false
                            contextRecoveryClickConfirmed = false
                            contextRecoveryOriginalUrl = ""
                            lastContextConfirmationWait = ""
                            contextRecoveryFailed = true
                            lastRecoveryReadinessLogged = ""
                            pendingContextCommand = null
                            publishStatus("New Chat recovery could not be confirmed. No command was sent.")
                        }
                    } else if (contextRecoveryFailed) {
                        contextRecoveryFailed = false
                        contextNewChatLookupAfter = 0L
                        contextRecoveryBannerConfirmed = false
                        contextRecoveryClickConfirmed = false
                        contextRecoveryOriginalUrl = ""
                        lastContextConfirmationWait = ""
                        lastRecoveryReadinessLogged = ""
                        pendingContextCommand = null
                    } else if (contextRecoveryStartedAt != 0L) {
                        if (continuationBannerConfirmed) {
                            val pending = pendingContextCommand
                            if (pending == null) {
                                record(
                                    "CONTEXT",
                                    "'continued from' banner confirmed; active UUID=${activeCommand?.id ?: "none"} was already submitted or no command needs replay. No duplicate insertion."
                                )
                                contextRecoveryStartedAt = 0L
                                contextRecoveryBannerConfirmed = false
                                contextRecoveryClickConfirmed = false
                                contextRecoveryOriginalUrl = ""
                                lastContextConfirmationWait = ""
                                lastRecoveryReadinessLogged = ""
                            } else {
                                val composerCount = page.controls.count { control ->
                                    control.enabled && control.editable &&
                                        (control.label + " " + control.placeholder).lowercase().let { description ->
                                            description.contains("message") || description.contains("prompt") ||
                                                description.contains("chat") || description.contains("reply") ||
                                                description.contains("ask")
                                        }
                                }
                                val readiness = "documentReady=${page.documentReadyState} pageBusy=${page.pageBusy} visibleComposerCandidates=$composerCount"
                                when {
                                    isHandled(pending.id) -> {
                                        record("CONTEXT", "UUID=${pending.id} was already submitted before recovery; refusing duplicate reinsertion")
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryClickConfirmed = false
                                        contextRecoveryOriginalUrl = ""
                                        lastContextConfirmationWait = ""
                                        lastRecoveryReadinessLogged = ""
                                        pendingContextCommand = null
                                    }
                                    isInFlight(pending.id) -> {
                                        if (readiness != lastRecoveryReadinessLogged) {
                                            record("COMPOSER_READINESS_WAIT", "Waiting for existing UUID=${pending.id} attempt to finish before recovery replay · $readiness")
                                            lastRecoveryReadinessLogged = readiness
                                        }
                                        publishStatus("New Chat continued. Waiting for the existing command attempt to finish.")
                                    }
                                    page.documentReadyState != "complete" || composerCount != 1 -> {
                                        if (readiness != lastRecoveryReadinessLogged) {
                                            record("COMPOSER_READINESS_WAIT", "Continuation confirmed; waiting for one visible composer · $readiness\n${page.composerAudit}".take(4200))
                                            lastRecoveryReadinessLogged = readiness
                                        }
                                        publishStatus("New Chat continued. Waiting for the page and composer to become ready.")
                                    }
                                    else -> {
                                        record(
                                            "CONTEXT",
                                            "'continued from' banner confirmed; resuming original UUID=${pending.id} · URL=${safeUrl(page.url)} · documentReady=${page.documentReadyState} · pageBusy=${page.pageBusy}"
                                        )
                                        record("COMPOSER_READINESS", "Post-recovery composer ready · URL=${safeUrl(page.url)} · $readiness\n${page.composerAudit}".take(4200))
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryClickConfirmed = false
                                        contextRecoveryOriginalUrl = ""
                                        lastContextConfirmationWait = ""
                                        lastRecoveryReadinessLogged = ""
                                        pendingContextCommand = null
                                        record("DETECTED", "${pending.type} UUID=${pending.id} resumed after New Chat confirmation")
                                        handle(pending, page, afterContextRecovery = true)
                                    }
                                }
                                if (contextRecoveryStartedAt != 0L &&
                                    now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                                    record("CONTEXT", "Continuation was confirmed, but the new composer did not become ready before timeout; recovery stopped · UUID=${pending.id}")
                                    contextRecoveryStartedAt = 0L
                                    contextRecoveryBannerConfirmed = false
                                    contextRecoveryClickConfirmed = false
                                    contextRecoveryOriginalUrl = ""
                                    lastContextConfirmationWait = ""
                                    contextRecoveryFailed = true
                                    lastRecoveryReadinessLogged = ""
                                    pendingContextCommand = null
                                    publishStatus("New Chat continued, but its composer did not become ready. No duplicate command was sent.")
                                }
                            }
                        } else if (now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                            record("CONTEXT", "Continuation banner not detected before timeout; recovery stopped")
                            contextRecoveryStartedAt = 0L
                            contextRecoveryBannerConfirmed = false
                            contextRecoveryClickConfirmed = false
                            contextRecoveryOriginalUrl = ""
                            lastContextConfirmationWait = ""
                            contextRecoveryFailed = true
                            lastRecoveryReadinessLogged = ""
                            pendingContextCommand = null
                            publishStatus("New Chat recovery could not be confirmed. No command was sent.")
                        }
                    } else {
                        val reservedDeveloperIds = prefs.getStringSet(DEV_REQUEST_IDS_KEY, emptySet()).orEmpty()
                        val developerRequest = ShouterDeveloperProtocol.firstUnreserved(
                            developerRequests,
                            reservedDeveloperIds
                        )
                        if (developerRequest != null) {
                            handleDeveloperRequest(developerRequest, page)
                        } else {
                            val command = parsed.firstOrNull { candidate ->
                                !isHandledOrInFlight(candidate.id) &&
                                    retryAfter(candidate.id) <= now
                            }
                            if (command != null) {
                                record("DETECTED", "${command.type} UUID=${command.id} URL=${safeUrl(page.url)}")
                                handle(command, page)
                            } else if (pollCount++ % SCAN_LOG_EVERY == 0) {
                                val markerLines = page.visibleText.lineSequence()
                                    .count { it.contains("Shouter-", ignoreCase = true) }
                                record(
                                    "SCAN",
                                    "No new command · parsed=${parsed.size} markerLines=$markerLines chars=${page.visibleText.length} URL=${safeUrl(page.url)}"
                                )
                            }
                        }
                    }
                }
                if (active) handler.postDelayed(pollRunnable, currentPollIntervalMs())
            }
        }
    }

    fun start() {
        if (active) return
        active = true
        inspectionSequence += 1
        inspectionInFlight = false
        pollCount = 0
        record("MONITOR", "Started · URL=${safeUrl(webView.url.orEmpty())}")
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    fun setBackgrounded(value: Boolean) {
        if (backgrounded == value) return
        backgrounded = value
        record(
            "MONITOR_POLL_MODE",
            if (value) "Background polling interval=${BACKGROUND_POLL_INTERVAL_MS}ms"
            else "Foreground polling interval=${POLL_INTERVAL_MS}ms"
        )
        handler.removeCallbacks(pollRunnable)
        if (active && !inspectionInFlight) {
            handler.postDelayed(pollRunnable, currentPollIntervalMs())
        }
    }

    fun stop() {
        active = false
        inspectionSequence += 1
        inspectionInFlight = false
        handler.removeCallbacks(pollRunnable)
        record("MONITOR", "Stopped · URL=${safeUrl(webView.url.orEmpty())}")
    }

    private fun currentPollIntervalMs(): Long =
        if (backgrounded) BACKGROUND_POLL_INTERVAL_MS else POLL_INTERVAL_MS

    private fun handle(command: ShouterCommand, page: BrowserPageModel, afterContextRecovery: Boolean = false) {
        if (!reserve(command.id)) {
            record("DUPLICATE", "UUID=${command.id} already handled/in flight")
            return
        }
        record("ACTION", "Handling ${command.type} UUID=${command.id}")
        activeCommand = command
        when (command.type) {
            CommandType.IM_DEACTIVATING -> {
                activateComposer(commandId = command.id, page = page, preferVisibleComposer = afterContextRecovery) { succeeded -> finishAttempt(command.id, succeeded) }
            }
            CommandType.NOTIFY_BUT_CONTINUE -> {
                notifyOwnerOnce(command.id, command.message.orEmpty())
                activateComposer(commandId = command.id, page = page) { succeeded -> finishAttempt(command.id, succeeded) }
            }
            CommandType.NOTIFY_OWNER -> {
                notifyOwnerOnce(command.id, command.message.orEmpty())
                prefs.edit().putBoolean(ShouterState.SHOUTER_ENABLED, false).apply()
                finishAttempt(command.id, true)
                publishStatus("Owner notified. Shouter automation is OFF.")
                stop()
            }
        }
    }

    private fun activateComposer(commandId: String, page: BrowserPageModel, preferVisibleComposer: Boolean = false, completion: (Boolean) -> Unit) {
        val pendingUrl = pendingSendUrl(commandId)
        if (pendingUrl != null && pendingSendClicked(commandId)) {
            // ChatGPT may assign a conversation URL after the first submitted
            // message. Verify on the same origin rather than reinserting it.
            verifySendSubmission(commandId, pendingUrl, pendingSendText(commandId).orEmpty(), 0, completion)
            return
        }
        if (pendingUrl == page.url) {
            attemptSend(commandId, page.url, completion, pendingSendContextRecovery(commandId))
            return
        }
        if (pendingUrl != null) clearPendingSend(commandId)

        val composerCandidates = page.controls.filter { control ->
            if (!control.enabled || !control.editable) return@filter false
            val description = (control.label + " " + control.placeholder).lowercase()
            description.contains("message") || description.contains("prompt") ||
                description.contains("chat") || description.contains("reply") ||
                description.contains("ask")
        }
        val candidateSummary = composerCandidates.take(8).joinToString(" || ") { control ->
            "tag=${control.tag} role=${control.role} label=${control.label.take(90)} placeholder=${control.placeholder.take(90)} enabled=${control.enabled} selector=${control.selector.take(140)}"
        }.ifBlank { "none" }
        record(
            "COMPOSER_PREFLIGHT",
            "URL=${safeUrl(page.url)} · documentReady=${page.documentReadyState} · pageBusy=${page.pageBusy} · selectedCandidates=${composerCandidates.size} · selectorResolution=first visible matching element at insertion time\n${candidateSummary}\n${page.composerAudit}".take(5200)
        )
        if (composerCandidates.size != 1) {
            record("COMPOSER", "Expected one editable composer, found ${composerCandidates.size} · UUID=$commandId URL=${safeUrl(page.url)}")
            publishStatus("Command detected, but the page composer was not uniquely identified. Will retry.")
            completion(false)
            return
        }

        BrowserAutomationEngine.enterText(
            webView,
            composerCandidates.single().selector,
            prefs.getString(
                ShouterState.ACTIVATION_TEXT,
                ShouterState.DEFAULT_ACTIVATION_TEXT
            ).orEmpty(),
            preferVisibleMatch = true
        ) { result ->
            if (!result.inserted) {
                record("INSERT", "Text insertion FAILED · reason=${result.reason} · UUID=$commandId URL=${safeUrl(page.url)}")
                BrowserAutomationEngine.inspect(webView) { latest ->
                    if (latest == null) {
                        record("COMPOSER_FAILURE_AUDIT", "Fresh post-failure snapshot unavailable · reason=${result.reason} · UUID=$commandId · initialURL=${safeUrl(page.url)}")
                    } else {
                        record(
                            "COMPOSER_FAILURE_AUDIT",
                            "reason=${result.reason} · UUID=$commandId · initialURL=${safeUrl(page.url)} · currentURL=${safeUrl(latest.url)} · documentReady=${latest.documentReadyState} · pageBusy=${latest.pageBusy} · selectorResolution=selector was queried again by enterText; no DOM element reference was cached\n${latest.composerAudit}".take(4400)
                        )
                    }
                }
                if (result.reason == "target_not_visible" || result.reason == "target_missing_or_stale") {
                    scheduleRetry(commandId)
                    record("RETRY", "Composer target was stale or not visible; same UUID paused before retry")
                }
                publishStatus("Command detected, but text insertion failed (${result.reason}). Will retry after a short pause.")
                completion(false)
                return@enterText
            }
            record("INSERT", "Activation text inserted · method=${result.reason} · UUID=$commandId URL=${safeUrl(page.url)}")
            publishStatus("Activation text inserted in the target AI. Preparing Send.")
            savePendingSend(
                commandId,
                page.url,
                prefs.getString(
                    ShouterState.ACTIVATION_TEXT,
                    ShouterState.DEFAULT_ACTIVATION_TEXT
                ).orEmpty(),
                allowChatGPTContinuationTransition = preferVisibleComposer
            )
            handler.postDelayed({
                if (!active) {
                    completion(false)
                    return@postDelayed
                }
                attemptSend(commandId, page.url, completion, preferVisibleComposer)
            }, SEND_REFRESH_DELAY_MS)
        }
    }

    private fun attemptSend(
        commandId: String,
        expectedUrl: String,
        completion: (Boolean) -> Unit,
        allowChatGPTContinuationTransition: Boolean = false
    ) {
        BrowserAutomationEngine.inspect(webView) { refreshed ->
            if (!active) {
                // Activity pause is not evidence that the pending composer text vanished.
                // Keep the URL marker so the next active poll retries Send without reinserting.
                completion(false)
                return@inspect
            }
            if (refreshed == null) {
                record("SEND", "Fresh page snapshot unavailable · UUID=$commandId")
                publishStatus("Page inspection is temporarily unavailable. Will retry Send detection.")
                completion(false)
                return@inspect
            }
            // The context-limit panel can replace/canonicalize the page URL.
            // Detect it before URL mismatch handling so it cannot bypass recovery.
            val contextNoticeDetected = isContextLimitNotice(refreshed.visibleText)
            val contextPanelDetected = hasContextPanelNewChat(refreshed)
            if (contextNoticeDetected || contextPanelDetected) {
                pendingContextCommand = activeCommand?.takeIf { it.id == commandId }
                    ?: refreshed.visibleText.lineSequence()
                        .mapNotNull(CommandParser::parse)
                        .firstOrNull { it.id == commandId }
                clearPendingSend(commandId)
                record(
                    "CONTEXT",
                    "Context-window-full detected after insertion; Send blocked; notice=$contextNoticeDetected panelNewChat=$contextPanelDetected · UUID=$commandId"
                )
                publishStatus("Context window is full. New Chat recovery takes priority; Send is paused.")
                completion(false)
                return@inspect
            }
            record(
                "CONTEXT_CHECK",
                "Post-insertion check found no context-limit notice or context-panel New Chat control; Send lookup may proceed · UUID=$commandId"
            )
            if (refreshed.url != expectedUrl) {
                if (allowChatGPTContinuationTransition &&
                    isChatGPTContinuationUrlTransition(expectedUrl, refreshed.url)) {
                    val expectedText = pendingSendText(commandId).orEmpty()
                    val normalizeText = { value: String -> value.lowercase().replace(Regex("\\s+"), " ").trim() }
                    val composerCandidates = refreshed.controls.filter { control ->
                        control.enabled && control.editable &&
                            (control.label + " " + control.placeholder).lowercase().let { description ->
                                description.contains("message") || description.contains("prompt") ||
                                    description.contains("chat") || description.contains("reply") || description.contains("ask")
                            }
                    }
                    val textStillInComposer = composerCandidates.size == 1 &&
                        normalizeText(composerCandidates.single().value).contains(normalizeText(expectedText))
                    if (textStillInComposer) {
                        updatePendingSendUrl(commandId, refreshed.url)
                        record("NAVIGATION", "ChatGPT continuation URL assigned after reinsertion; text remains in the unique composer. Waiting for URL to settle · UUID=" + commandId + " · URL=" + safeUrl(refreshed.url))
                        handler.postDelayed({
                            attemptSend(commandId, refreshed.url, completion, true)
                        }, CHATGPT_NAVIGATION_SETTLE_DELAY_MS)
                        return@inspect
                    }
                    record("NAVIGATION", "ChatGPT continuation URL changed, but pending text was not verified in exactly one composer; Send blocked · UUID=" + commandId)
                    clearPendingSend(commandId)
                    publishStatus("ChatGPT changed conversations and the pending text could not be verified. No Send was attempted.")
                    completion(false)
                    return@inspect
                }
                record("NAVIGATION", "Page URL changed before Send and no recognized ChatGPT continuation transition was confirmed · UUID=" + commandId)
                clearPendingSend(commandId)
                publishStatus("Page changed before Send could be confirmed. Will retry.")
                completion(false)
                return@inspect
            }
            val sendCandidates = refreshed.controls.filter { control ->
                control.enabled &&
                    (control.tag == "button" || control.role == "button") &&
                    (control.label.trim().lowercase() in SEND_LABELS ||
                        control.type.trim().lowercase() == "submit")
            }
            if (sendCandidates.size != 1) {
                val isChatGPT = android.net.Uri.parse(refreshed.url).host
                    ?.equals("chatgpt.com", ignoreCase = true) == true
                val generating = isChatGPT && refreshed.controls.any { control ->
                    control.enabled &&
                        (control.tag == "button" || control.role == "button") &&
                        normalizeLabel(control.label) in setOf("stop", "stop generating")
                }
                if (generating) {
                    record("SEND_WAIT", "ChatGPT is still generating (Stop control visible); pending text is retained and Stop will not be clicked. Waiting for Send to appear · UUID=" + commandId)
                    publishStatus("ChatGPT is still generating. Shouter is waiting for Send and will not interrupt the response.")
                    completion(false)
                    return@inspect
                }
                val candidates = refreshed.controls
                    .filter { it.tag == "button" || it.role == "button" }
                    .take(20)
                    .joinToString(" || ") { "label=${it.label.take(70)} type=${it.type} selector=${it.selector.take(100)}" }
                record("SEND", "Expected one Send control, found ${sendCandidates.size} · visible buttons=$candidates · UUID=$commandId URL=${safeUrl(refreshed.url)}")
                publishStatus("Text is ready, but a unique Send control was not identified. Will retry Send detection.")
                completion(false)
                return@inspect
            }
            BrowserAutomationEngine.click(webView, sendCandidates.single().selector) { clicked ->
                if (!clicked) {
                    record("SEND", "Send click FAILED · UUID=$commandId")
                    publishStatus("Send control could not be activated. Will retry.")
                    completion(false)
                } else {
                    markPendingSendClicked(commandId)
                    record("SEND", "Send click dispatched; verifying actual submission · UUID=$commandId")
                    publishStatus("Send activated. Checking that the message appeared in the conversation.")
                    handler.postDelayed({
                        verifySendSubmission(commandId, expectedUrl, pendingSendText(commandId).orEmpty(), 0, completion)
                    }, SEND_VERIFY_DELAY_MS)
                }
            }
        }
    }

    private fun verifySendSubmission(
        commandId: String,
        expectedUrl: String,
        expectedText: String,
        attempt: Int,
        completion: (Boolean) -> Unit
    ) {
        if (!active) { completion(false); return }
        if (attempt >= SEND_VERIFY_ATTEMPTS) {
            record("SEND", "Submission not confirmed; preserving pending state to avoid duplicate Send · UUID=$commandId")
            publishStatus("Send was activated, but submission could not be confirmed. Shouter will verify again without sending a duplicate.")
            completion(false)
            return
        }
        BrowserAutomationEngine.inspect(webView) { page ->
            if (!active) { completion(false); return@inspect }
            val expectedHost = android.net.Uri.parse(expectedUrl).host
            val currentHost = page?.url?.let { android.net.Uri.parse(it).host }
            if (page == null || expectedHost.isNullOrBlank() || currentHost != expectedHost) {
                handler.postDelayed({ verifySendSubmission(commandId, expectedUrl, expectedText, attempt + 1, completion) }, SEND_VERIFY_DELAY_MS)
                return@inspect
            }
            val normalize = { value: String -> value.lowercase().replace(Regex("\\s+"), " ").trim() }
            val submittedInTranscript = normalize(page.visibleText).contains(normalize(expectedText))
            val composerCandidates = page.controls.filter { control ->
                control.enabled && control.editable &&
                    (control.label + " " + control.placeholder).lowercase().let { description ->
                        description.contains("message") || description.contains("prompt") ||
                            description.contains("chat") || description.contains("reply") || description.contains("ask")
                    }
            }
            val composerCleared = composerCandidates.size == 1 && composerCandidates.single().value.isBlank()
            if (submittedInTranscript && composerCleared) {
                clearPendingSend(commandId)
                record("SEND", "Message visible in conversation and composer cleared; submission confirmed · UUID=$commandId")
                publishStatus("Message submitted and confirmed in the conversation.")
                completion(true)
            } else {
                handler.postDelayed({ verifySendSubmission(commandId, expectedUrl, expectedText, attempt + 1, completion) }, SEND_VERIFY_DELAY_MS)
            }
        }
    }

    /**
     * The Shouter GPT conversation is the user's control surface, not an AI
     * target. Never parse commands or run page automation inside that page.
     */
    private fun isDeveloperOrigin(rawUrl: String): Boolean {
        val uri = runCatching { android.net.Uri.parse(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        if (!uri.userInfo.isNullOrBlank()) return false
        val host = uri.host?.lowercase() ?: return false
        val allowedHosts = setOf(
            "chatgpt.com", "claude.ai", "gemini.google.com", "copilot.microsoft.com",
            "chat.deepseek.com", "perplexity.ai", "grok.com", "chat.mistral.ai",
            "chat.qwen.ai", "kimi.com", "meta.ai", "poe.com"
        )
        return allowedHosts.any { host == it || host.endsWith(".$it") }
    }

    /** Developer channel is read-only except for returning its diagnostic response to the same AI chat. */
    private fun handleDeveloperRequest(request: ShouterDeveloperProtocol.Request, page: BrowserPageModel) {
        if (!isDeveloperOrigin(page.url)) return
        if (!reserveDeveloperRequest(request.id)) {
            record("DEV_DUPLICATE", "Developer request UUID already reserved; no action repeated · UUID=${request.id}")
            return
        }

        val (status, data) = ShouterDeveloperDiagnostics.inspect(context, browserId, page, request.command)
        val response = ShouterDeveloperProtocol.responseJson(request, status, data)
        val composerCandidates = page.controls.filter { control ->
            control.enabled && control.editable &&
                (control.label + " " + control.placeholder).lowercase().let { description ->
                    description.contains("message") || description.contains("prompt") ||
                        description.contains("chat") || description.contains("reply") || description.contains("ask")
                }
        }
        if (composerCandidates.size != 1) {
            val failure = ShouterDeveloperProtocol.responseJson(
                request,
                ShouterDeveloperProtocol.Status.UNKNOWN,
                mapOf("reason" to "A unique live composer was not identified; no response was inserted.")
            )
            developerRequestLedger.complete(request.id, failure)
            record("DEV_COMPOSER", "Developer response blocked; composer candidates=${composerCandidates.size} · UUID=${request.id}")
            publishStatus("Developer diagnostic captured, but its response was not sent because the composer was not unique.")
            return
        }

        record("DEV_REQUEST", "${request.command.wireName} UUID=${request.id} host=${android.net.Uri.parse(page.url).host}")
        BrowserAutomationEngine.enterText(
            webView,
            composerCandidates.single().selector,
            response,
            preferVisibleMatch = true
        ) { result ->
            if (!result.inserted) {
                val failure = ShouterDeveloperProtocol.responseJson(
                    request,
                    ShouterDeveloperProtocol.Status.FAIL,
                    mapOf("reason" to "Response insertion failed: ${result.reason}")
                )
                developerRequestLedger.complete(request.id, failure)
                record("DEV_INSERT", "Developer response insertion failed · reason=${result.reason} · UUID=${request.id}")
                publishStatus("Developer response could not be inserted (${result.reason}).")
                return@enterText
            }

            savePendingSend(request.id, page.url, response)
            record("DEV_INSERT", "Bounded diagnostic response inserted · UUID=${request.id}")
            handler.postDelayed({
                if (!active) {
                    developerRequestLedger.complete(
                        request.id,
                        ShouterDeveloperProtocol.responseJson(
                            request,
                            ShouterDeveloperProtocol.Status.UNKNOWN,
                            mapOf("reason" to "Internal browser became inactive before Send verification.")
                        )
                    )
                    return@postDelayed
                }
                attemptSend(request.id, page.url, { sent ->
                    val finalResponse = if (sent) response else ShouterDeveloperProtocol.responseJson(
                        request,
                        ShouterDeveloperProtocol.Status.FAIL,
                        mapOf(
                            "response_inserted" to "true",
                            "send_confirmed" to "false",
                            "reason" to "The existing Send verification did not confirm submission."
                        )
                    )
                    developerRequestLedger.complete(request.id, finalResponse)
                    record(
                        "DEV_RESPONSE",
                        "Developer response submission ${if (sent) "confirmed" else "not confirmed"} · UUID=${request.id}"
                    )
                })
            }, SEND_REFRESH_DELAY_MS)
        }
    }

    /** Persist UUID reservation so Activity/process recreation cannot replay a developer request. */
    private fun reserveDeveloperRequest(requestId: String): Boolean {
        synchronized(prefs) {
            val stored = prefs.getStringSet(DEV_REQUEST_IDS_KEY, emptySet()).orEmpty()
            if (requestId in stored) return false
            val updated = LinkedHashSet(stored)
            updated.add(requestId)
            while (updated.size > 256) updated.remove(updated.first())
            prefs.edit().putStringSet(DEV_REQUEST_IDS_KEY, updated).apply()
        }
        return developerRequestLedger.reserve(requestId)
    }

    private fun isShouterControlConversation(rawUrl: String): Boolean = try {
        android.net.Uri.parse(rawUrl).pathSegments.any { segment ->
            segment.equals("shouter", ignoreCase = true) ||
                (segment.startsWith("g-", ignoreCase = true) &&
                    segment.endsWith("-shouter", ignoreCase = true))
        }
    } catch (_: Exception) {
        false
    }

    private fun hasContextPanelNewChat(page: BrowserPageModel): Boolean =
        page.controls.any { control ->
            control.enabled && control.inContextPanel &&
                normalizeLabel(control.label + " " + control.placeholder).contains("new chat")
        }

    private fun isContextLimitNotice(text: String): Boolean {
        val normalized = normalizeLabel(text)
        return CONTEXT_LIMIT_PHRASES.any { phrase -> normalized.contains(normalizeLabel(phrase)) }
    }

    private fun isChatGPTContinuationUrlTransition(previousUrl: String, currentUrl: String): Boolean = try {
        val previous = android.net.Uri.parse(previousUrl)
        val current = android.net.Uri.parse(currentUrl)
        val oldParts = previous.pathSegments
        val newParts = current.pathSegments
        previous.host.equals(current.host, ignoreCase = true) &&
            previous.host.equals("chatgpt.com", ignoreCase = true) &&
            oldParts.size >= 4 && newParts.size >= 4 &&
            oldParts[0] == "g" && newParts[0] == "g" &&
            oldParts[1] == newParts[1] &&
            oldParts[2] == "c" && newParts[2] == "c" &&
            newParts.last().startsWith("local-chatgpt:", ignoreCase = true)
    } catch (_: Exception) {
        false
    }

    private fun isContinuationBanner(text: String): Boolean {
        // This is the explicit confirmation shown by ChatGPT after its
        // context-limit New Chat action. Do not treat a generic new-chat page
        // or unrelated "previous conversation" text as successful recovery.
        val normalized = normalizeLabel(text)
        // The continuation banner may render "continued from" as separate
        // text and link nodes, so confirm the stable lead-in rather than the
        // entire sentence or the clickable past-chat label.
        return normalized.contains("continued from")
    }

    private fun normalizeLabel(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")

    private fun pendingSendUrl(id: String): String? = prefs.getString(PENDING_SEND_URL_PREFIX + id, null)
    private fun pendingSendText(id: String): String? = prefs.getString(PENDING_SEND_TEXT_PREFIX + id, null)
    private fun pendingSendClicked(id: String): Boolean = prefs.getBoolean(PENDING_SEND_CLICKED_PREFIX + id, false)
    private fun pendingSendContextRecovery(id: String): Boolean =
        prefs.getBoolean(PENDING_SEND_CONTEXT_RECOVERY_PREFIX + id, false)
    private fun markPendingSendClicked(id: String) { prefs.edit().putBoolean(PENDING_SEND_CLICKED_PREFIX + id, true).apply() }

    private fun updatePendingSendUrl(id: String, url: String) {
        prefs.edit().putString(PENDING_SEND_URL_PREFIX + id, url).apply()
    }

    private fun savePendingSend(
        id: String,
        url: String,
        text: String,
        allowChatGPTContinuationTransition: Boolean = false
    ) = synchronized(HANDLED_LOCK) {
        val ids = readIds(PENDING_SEND_IDS_KEY).filterNot { it == id } + id
        prefs.edit()
            .putString(PENDING_SEND_IDS_KEY, ids.takeLast(MAX_REMEMBERED_IDS).joinToString("\n"))
            .putString(PENDING_SEND_URL_PREFIX + id, url)
            .putString(PENDING_SEND_TEXT_PREFIX + id, text)
            .putBoolean(PENDING_SEND_CONTEXT_RECOVERY_PREFIX + id, allowChatGPTContinuationTransition)
            .remove(PENDING_SEND_CLICKED_PREFIX + id)
            .apply()
    }

    private fun clearPendingSend(id: String) = synchronized(HANDLED_LOCK) {
        val ids = readIds(PENDING_SEND_IDS_KEY).filterNot { it == id }
        prefs.edit()
            .putString(PENDING_SEND_IDS_KEY, ids.joinToString("\n"))
            .remove(PENDING_SEND_URL_PREFIX + id)
            .remove(PENDING_SEND_TEXT_PREFIX + id)
            .remove(PENDING_SEND_CONTEXT_RECOVERY_PREFIX + id)
            .remove(PENDING_SEND_CLICKED_PREFIX + id)
            .apply()
    }

    private fun retryAfter(id: String): Long = maxOf(
        retryAfterByCommand[id] ?: 0L,
        prefs.getLong(RETRY_AFTER_PREFIX + id, 0L)
    )

    private fun scheduleRetry(id: String) {
        val until = System.currentTimeMillis() + INSERT_RETRY_BACKOFF_MS
        retryAfterByCommand[id] = until
        prefs.edit().putLong(RETRY_AFTER_PREFIX + id, until).apply()
    }

    private fun clearRetry(id: String) {
        retryAfterByCommand.remove(id)
        prefs.edit().remove(RETRY_AFTER_PREFIX + id).apply()
    }

    private fun isHandled(id: String): Boolean = synchronized(HANDLED_LOCK) {
        id in readIds(HANDLED_IDS_KEY)
    }

    private fun isInFlight(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val now = System.currentTimeMillis()
        readInFlight()[id]?.let { now - it < IN_FLIGHT_TTL_MS } == true
    }

    private fun isHandledOrInFlight(id: String): Boolean =
        isHandled(id) || isInFlight(id)

    private fun reserve(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val handled = readIds(HANDLED_IDS_KEY)
        val now = System.currentTimeMillis()
        val inFlight = readInFlight().filterValues { now - it < IN_FLIGHT_TTL_MS }.toMutableMap()
        if (id in handled || id in inFlight) {
            prefs.edit().putString(
                IN_FLIGHT_IDS_KEY,
                inFlight.entries.joinToString("\n") { "${it.key}|${it.value}" }
            ).apply()
            false
        } else {
            inFlight[id] = now
            prefs.edit().putString(
                IN_FLIGHT_IDS_KEY,
                inFlight.entries.toList().takeLast(MAX_REMEMBERED_IDS)
                    .joinToString("\n") { "${it.key}|${it.value}" }
            ).apply()
            true
        }
    }

    private fun finishAttempt(id: String, succeeded: Boolean) = synchronized(HANDLED_LOCK) {
        val inFlight = readInFlight().filterKeys { it != id }
        val handled = readIds(HANDLED_IDS_KEY).toMutableList()
        if (succeeded && id !in handled) handled.add(id)
        if (succeeded) {
            clearRetry(id)
        } else {
            // Every failed attempt gets the same persistent backoff. This covers
            // ambiguous composer/Send lookups as well as stale DOM selectors, so
            // one visible UUID cannot monopolize every 1.5-second monitor poll.
            scheduleRetry(id)
            record("RETRY", "Failed internal-browser attempt paused for ${INSERT_RETRY_BACKOFF_MS / 1000}s · UUID=$id")
        }
        prefs.edit()
            .putString(
                IN_FLIGHT_IDS_KEY,
                inFlight.entries.joinToString("\n") { "${it.key}|${it.value}" }
            )
            .putString(HANDLED_IDS_KEY, handled.takeLast(MAX_REMEMBERED_IDS).joinToString("\n"))
            .apply()
    }

    private fun notifyOwnerOnce(id: String, message: String) {
        val alreadyNotified = synchronized(HANDLED_LOCK) {
            id in readIds(NOTIFIED_IDS_KEY)
        }
        if (alreadyNotified) return
        // Notification IDs are stable, so a process restart between notify and
        // persistence replaces the same notification rather than duplicating it.
        notifyOwner(id, message)
        markNotified(id)
    }

    private fun markNotified(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val notified = readIds(NOTIFIED_IDS_KEY)
        if (id in notified) false else {
            prefs.edit().putString(
                NOTIFIED_IDS_KEY,
                (notified + id).takeLast(MAX_REMEMBERED_IDS).joinToString("\n")
            ).apply()
            true
        }
    }

    private fun readIds(key: String): List<String> =
        prefs.getString(key, "").orEmpty().split('\n').filter(String::isNotBlank)

    private fun readInFlight(): Map<String, Long> =
        prefs.getString(IN_FLIGHT_IDS_KEY, "").orEmpty()
            .lineSequence()
            .mapNotNull { line ->
                val separator = line.lastIndexOf('|')
                if (separator <= 0) null
                else {
                    val id = line.substring(0, separator)
                    val timestamp = line.substring(separator + 1).toLongOrNull()
                    timestamp?.let { id to it }
                }
            }.toMap()


    private fun notifyOwner(commandId: String, message: String) {
        val channelId = "shouter_commands"
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Shouter", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val receivedAt = System.currentTimeMillis()
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Shouter")
            .setContentText(message)
            .setWhen(receivedAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()
        manager.notify(commandId.hashCode(), notification)
    }

    private fun publishStatus(message: String) {
        // The automation layer publishes each state transition immediately;
        // the workspace is only its live visual reflection.
        InternalBrowserDiagnostics.publishStatus(context, browserId, message)
        onStatus(message)
    }

    private fun record(stage: String, detail: String) {
        InternalBrowserDiagnostics.record(context, browserId, stage, detail)
    }

    private fun conversationId(raw: String): String = try {
        val segments = android.net.Uri.parse(raw).pathSegments
        val index = segments.indexOf("c")
        if (index >= 0 && index + 1 < segments.size) segments[index + 1].take(100) else ""
    } catch (_: Exception) { "" }

    private fun safeUrl(raw: String): String = try {
        android.net.Uri.parse(raw).buildUpon().clearQuery().fragment(null).build().toString().take(180)
    } catch (_: Exception) { "unknown" }

    private companion object {
        const val POLL_INTERVAL_MS = 1_500L
        const val BACKGROUND_POLL_INTERVAL_MS = 5_000L
        const val SCAN_LOG_EVERY = 10
        const val SEND_REFRESH_DELAY_MS = 700L
        const val CHATGPT_NAVIGATION_SETTLE_DELAY_MS = 1200L
        const val INSERT_RETRY_BACKOFF_MS = 8_000L
        const val CONTEXT_RECOVERY_TIMEOUT_MS = 45_000L
        const val NEW_CHAT_LOOKUP_BACKOFF_MS = 5_000L
        val NEW_CHAT_LABELS = setOf("new chat")
        val CONTEXT_LIMIT_PHRASES = listOf(
            "context window full",
            "context window is full",
            "the context window is full",
            "context window limit",
            "context limit reached",
            "maximum context length",
            "context length exceeded",
            "this conversation is too long",
            "conversation is too long",
            "conversation is full",
            "chat is too long",
            "maximum conversation length",
            "you have reached the maximum",
            "you've reached the maximum",
            "start a new chat",
            "start a new conversation"
        )
        const val MAX_REMEMBERED_IDS = 500
        const val HANDLED_IDS_KEY = "internal_browser_handled_ids"
        const val NOTIFIED_IDS_KEY = "internal_browser_notified_ids"
        const val IN_FLIGHT_IDS_KEY = "internal_browser_in_flight_ids"
        const val PENDING_SEND_IDS_KEY = "internal_browser_pending_send_ids"
        const val PENDING_SEND_URL_PREFIX = "internal_browser_pending_send_url_"
        const val PENDING_SEND_TEXT_PREFIX = "internal_browser_pending_send_text_"
        const val PENDING_SEND_CONTEXT_RECOVERY_PREFIX = "internal_browser_pending_send_context_recovery_"
        const val PENDING_SEND_CLICKED_PREFIX = "internal_browser_pending_send_clicked_"
        const val SEND_VERIFY_DELAY_MS = 600L
        const val SEND_VERIFY_ATTEMPTS = 10
        const val RETRY_AFTER_PREFIX = "internal_browser_retry_after_"
        const val IN_FLIGHT_TTL_MS = 30_000L
        val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
        val HANDLED_LOCK = Any()
    }
}
 
/**
 * Bounded, isolated diagnostics for each internal browser profile.
 * Page text and activation-message contents are never stored.
 */
internal object InternalBrowserDiagnostics {
    private const val PREFS = "shouter_internal_browser_diagnostics"
    private const val EVENTS_PREFIX = "events_"
    private const val STATUS_PREFIX = "status_"
    private const val STATUS_TIME_PREFIX = "status_time_"
    private const val MAX_EVENTS = 120

    fun publishStatus(context: Context, browserId: String, status: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(STATUS_PREFIX + browserId, status)
            .putLong(STATUS_TIME_PREFIX + browserId, System.currentTimeMillis())
            .apply()
    }

    fun readStatus(context: Context, browserId: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(STATUS_PREFIX + browserId, null)

    fun record(context: Context, browserId: String, stage: String, detail: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = EVENTS_PREFIX + browserId
        val stamp = java.text.DateFormat.getTimeInstance().format(java.util.Date())
        synchronized(this) {
            val existing = prefs.getString(key, "").orEmpty()
                .lineSequence().filter(String::isNotBlank).toList()
            val next = (existing + "$stamp | $stage | $detail").takeLast(MAX_EVENTS)
            prefs.edit().putString(key, next.joinToString("\n")).apply()
        }
    }

    fun read(context: Context, browserId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(EVENTS_PREFIX + browserId, "").orEmpty()

    fun clear(context: Context, browserId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(EVENTS_PREFIX + browserId).apply()
    }
}
