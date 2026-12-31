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
 * Backs off routine idle DOM inspections without slowing command or recovery work.
 * Foreground idle intervals grow from 1.5s to 5s; background remains 5s.
 */
internal fun internalBrowserProfileStateKey(key: String, browserId: String): String = "${key}_${browserId}"

internal fun internalBrowserPollIntervalMs(idlePollStreak: Int, backgrounded: Boolean): Long {
    if (backgrounded) return 5_000L
    return when (idlePollStreak.coerceAtLeast(0)) {
        in 0..2 -> 1_500L
        in 3..5 -> 2_500L
        in 6..9 -> 4_000L
        else -> 5_000L
    }
}

/**
 * A saved composer submission remains retryable even if its command comment is no
 * longer present in the page snapshot. Do not retry while another attempt is
 * active, after confirmation, or before its backoff expires.
 */
internal fun internalBrowserCommandRetryDue(
    handled: Boolean,
    inFlight: Boolean,
    retryAtMs: Long,
    nowMs: Long
): Boolean = !handled && !inFlight && retryAtMs <= nowMs

internal fun internalBrowserActiveCommandRetryDue(
    activeCommandId: String?,
    commandVisible: Boolean,
    handled: Boolean,
    inFlight: Boolean,
    retryAtMs: Long,
    nowMs: Long
): Boolean =
    activeCommandId != null && commandVisible &&
        internalBrowserCommandRetryDue(handled, inFlight, retryAtMs, nowMs)

internal fun internalBrowserShouldSerializeBehindActiveCommand(
    activeCommandId: String?,
    candidateCommandId: String,
    inFlight: Boolean,
    hasPendingSend: Boolean,
    contextRecoveryActive: Boolean,
    retryAtMs: Long,
    nowMs: Long
): Boolean =
    activeCommandId != null && activeCommandId != candidateCommandId &&
        (inFlight || hasPendingSend || contextRecoveryActive || retryAtMs > nowMs)

internal fun internalBrowserPendingSendRetryDue(
    hasPendingSend: Boolean,
    handled: Boolean,
    inFlight: Boolean,
    retryAtMs: Long,
    nowMs: Long
): Boolean = hasPendingSend && !handled && !inFlight && retryAtMs <= nowMs

internal fun dispatchWaitSignatureMatches(current: CharSequence, previous: String): Boolean {
    if (current.length != previous.length) return false
    for (index in current.indices) {
        if (current[index] != previous[index]) return false
    }
    return true
}

internal fun dispatchWaitMessage(signature: String): String =
    "No command dispatched; ${signature.replace("|", ", ")}"

internal fun internalBrowserShouldReinsertLegacyPendingSend(
    insertionVerified: Boolean,
    alreadyReinserted: Boolean,
    contextRecovery: Boolean,
    transcriptFound: Boolean,
    composerTextPresent: Boolean,
    composerHasUnexpectedText: Boolean,
    composerAmbiguous: Boolean,
    sameConversation: Boolean,
    composerExplicitlyEmpty: Boolean,
    composerValueReadable: Boolean
): Boolean =
    !insertionVerified && !alreadyReinserted && !contextRecovery && sameConversation &&
        !transcriptFound && composerExplicitlyEmpty && composerValueReadable && !composerTextPresent &&
        !composerHasUnexpectedText && !composerAmbiguous

private val BROWSER_COMPOSER_SEARCH_PATTERN =
    Regex("(^|[^a-z0-9])search([^a-z0-9]|$)")
private val BROWSER_COMPOSER_SEMANTIC_PATTERN =
    Regex("(^|[^a-z0-9])(message|prompt|reply|ask|chat)([^a-z0-9]|$)")
private val BROWSER_COMPOSER_HOST_PATTERN =
    Regex("(^|[-_])(composer|chat-input|message-input|prompt-input)([-_]|$)")

private fun appendComposerIdentityField(builder: StringBuilder, value: String) {
    if (value.isBlank()) return
    if (builder.isNotEmpty()) builder.append(' ')
    builder.append(value)
}

/**
 * Resolves one logical ChatGPT composer using stable DOM identity only.
 * Diagnostic labels and live text/value are deliberately excluded from identity.
 * Nested editable descendants collapse to their recorded logical root; ambiguity fails closed.
 *
 * This keeps the original eligibility, identity, and first-root-wins semantics while
 * avoiding per-control temporary lists and repeated Regex compilation.
 */
internal fun resolveBrowserComposerCandidates(controls: List<BrowserControl>): List<BrowserControl> {
    val candidates = ArrayList<BrowserControl>()
    val seenRootSelectors = HashSet<String>()

    for (control in controls) {
        if (!control.enabled || !control.isVisible || !control.editable) continue
        val tag = control.tagName.ifBlank { control.tag }.uppercase()
        val role = control.role.lowercase()
        val inputType = control.inputType.ifBlank { control.type }.lowercase()
        val contenteditable = control.contenteditableAttribute.lowercase()
        val supportedEditable = contenteditable == "true" || contenteditable == "plaintext-only" ||
            control.contentEditable || tag == "TEXTAREA" ||
            (tag == "INPUT" && (inputType.isBlank() || inputType == "text")) ||
            role == "textbox"
        if (!supportedEditable) continue
        if ((tag == "INPUT" && inputType == "search") || role == "searchbox") continue

        val identityBuilder = StringBuilder()
        appendComposerIdentityField(identityBuilder, control.ariaLabel)
        appendComposerIdentityField(identityBuilder, control.placeholder)
        appendComposerIdentityField(identityBuilder, control.title)
        appendComposerIdentityField(identityBuilder, control.id)
        appendComposerIdentityField(identityBuilder, control.name)
        appendComposerIdentityField(identityBuilder, control.dataTestId)
        val identityFields = identityBuilder.toString().lowercase()
        if (BROWSER_COMPOSER_SEARCH_PATTERN.containsMatchIn(identityFields)) continue
        val semanticIdentity =
            BROWSER_COMPOSER_SEMANTIC_PATTERN.containsMatchIn(identityFields)

        val stableIdentifierBuilder = StringBuilder()
        appendComposerIdentityField(stableIdentifierBuilder, control.id)
        appendComposerIdentityField(stableIdentifierBuilder, control.name)
        appendComposerIdentityField(stableIdentifierBuilder, control.dataTestId)
        val stableIdentifier = stableIdentifierBuilder.toString().lowercase()
        val hostIdentity = BROWSER_COMPOSER_HOST_PATTERN.containsMatchIn(stableIdentifier)
        if (!semanticIdentity && !hostIdentity) continue

        val rootSelector = control.composerRootSelector.ifBlank { control.selector }
        if (seenRootSelectors.add(rootSelector)) candidates.add(control)
    }
    return candidates
}

internal fun resolveChatGPTComposer(controls: List<BrowserControl>): BrowserControl? =
    resolveBrowserComposerCandidates(controls).singleOrNull()

internal data class BrowserSubmissionPair(
    val composer: BrowserControl,
    val send: BrowserControl
)

/**
 * The Send control must share a DOM submission scope with the unique logical composer.
 * A page-global unique Send button is not enough to authorize a click.
 */
internal fun resolveBrowserSubmissionPair(controls: List<BrowserControl>): BrowserSubmissionPair? {
    val composer = resolveBrowserComposerCandidates(controls).singleOrNull() ?: return null
    val scope = composer.submissionScopeSelector.takeIf { it.isNotBlank() } ?: return null
    val scopeKind = composer.submissionScopeKind
    if (scopeKind !in setOf("form", "composer-container")) return null
    val sends = controls.filter { control ->
        control.enabled && control.isVisible && control.isSendControl &&
            control.submissionScopeSelector == scope && control.submissionScopeKind == scopeKind
    }
    val send = sends.singleOrNull() ?: return null
    return BrowserSubmissionPair(composer, send)
}

private fun isChatGPTUrl(url: String): Boolean = try {
    val host = android.net.Uri.parse(url).host.orEmpty()
    host.equals("chatgpt.com", ignoreCase = true) || host.endsWith(".chatgpt.com", ignoreCase = true)
} catch (_: Exception) { false }

/**
 * Watches the page DOM, not Android accessibility events, for Shouter commands.
 * UUIDs are reserved while an action is running and committed only after success,
 * so a failed composer/send attempt can be retried by a later poll.
 */
internal fun internalBrowserComposerTextVerified(composerValues: List<String>, expectedText: String): Boolean {
    val normalize = { value: String -> value.lowercase().replace(Regex("\\s+"), " ").trim() }
    val expected = normalize(expectedText)
    return expected.isNotEmpty() &&
        composerValues.size == 1 &&
        normalize(composerValues.single()) == expected
}

internal class InternalBrowserCommandMonitor(
    private val context: Context,
    private val webView: WebView,
    private val browserId: String,
    private val onStatus: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
    private var active = false
    private var monitorGeneration = 0L
    private val monitorInstanceId = java.util.UUID.randomUUID().toString()
    private var pollCount = 0
    private var idlePollStreak = 0
    private var lastCommandAuditSignature = ""
    private var lastDispatchWaitSignature = ""
    private var lastObservedConversationId = ""
    private var contextRecoveryStartedAt = 0L
    private var contextRecoveryFailed = false
    private var shouterControlPageLogged = false
    private var contextNewChatLookupAfter = 0L
    private var lastContextDebugLogged = ""
    private var contextRecoveryBannerConfirmed = false
    private var contextRecoveryOriginUrl = ""
    private var lastRecoveryReadinessLogged = ""
    private var pendingContextCommand: ShouterCommand? = null
    private val queuedContextCommands = mutableListOf<ShouterCommand>()
    private var contextRecoveryCandidateUrl = ""
    private var contextRecoveryStableUrlChecks = 0
    private var contextRecoveryNeedsCompaction = false
    private var activeCommand: ShouterCommand? = null
    private var backgrounded = false
    private var inspectionInFlight = false
    private var inspectionSequence = 0
    private val retryAfterLock = Any()
    private val retryAfterByCommand = mutableMapOf<String, Long>()

    private val pollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!active) return
            if (!prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true) ||
                !AppPluginRegistry.isInternalMonitoringEnabled(context)) {
                record("MONITOR", "Stopped because global or internal-browser monitoring is OFF")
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
                var pageRequiresFastPolling = page == null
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
                    val commandInspection = inspectBrowserCommands(page.visibleText)
                    val markerDiagnostics = commandInspection.markerDiagnostics
                    val auditSignature = markerDiagnostics.joinToString("|")
                    if (markerDiagnostics.isNotEmpty() && auditSignature != lastCommandAuditSignature) {
                        val accepted = markerDiagnostics.count { it.startsWith("accepted:") }
                        val rejected = markerDiagnostics.count { it.startsWith("rejected:") }
                        val reasons = markerDiagnostics
                            .filter { it.startsWith("rejected:") }
                            .groupingBy { it.substringAfter(':') }
                            .eachCount()
                            .entries.joinToString(",") { "${it.key}=${it.value}" }
                        record(
                            "COMMAND_AUDIT",
                            "browser=$browserId · markerLines=${markerDiagnostics.size} · accepted=$accepted · rejected=$rejected · rejectionReasons=${reasons.ifBlank { "none" }} · acceptedCommands=" +
                                markerDiagnostics.filter { it.startsWith("accepted:") }
                                    .distinct().joinToString(",")
                        )
                        lastCommandAuditSignature = auditSignature
                    } else if (markerDiagnostics.isEmpty()) {
                        lastCommandAuditSignature = ""
                    }
                    val parsed = commandInspection.commands
                    val now = System.currentTimeMillis()
                    val actionableCommandPresent = parsed.any { candidate ->
                        !isHandledOrInFlight(candidate.id)
                    }
                    val activeCommandNeedsFastPolling = activeCommand?.let { command ->
                        isInFlight(command.id) || pendingSendUrl(command.id) != null
                    } == true
                    pageRequiresFastPolling = actionableCommandPresent ||
                        contextRecoveryStartedAt != 0L || pendingContextCommand != null ||
                        isContextLimitNotice(page.visibleText) || hasContextPanelNewChat(page) ||
                        activeCommandNeedsFastPolling
                    val continuationBannerDetected = isContinuationBanner(page.visibleText)
                    val continuationUrlDetected = contextRecoveryStartedAt != 0L &&
                        isChatGPTNewConversationTransition(contextRecoveryOriginUrl, page.url)
                    if (contextRecoveryStartedAt != 0L && continuationUrlDetected) {
                        if (contextRecoveryCandidateUrl == page.url) {
                            contextRecoveryStableUrlChecks += 1
                        } else {
                            contextRecoveryCandidateUrl = page.url
                            contextRecoveryStableUrlChecks = 1
                        }
                    } else {
                        contextRecoveryCandidateUrl = ""
                        contextRecoveryStableUrlChecks = 0
                    }
                    val stableNewConversation = continuationUrlDetected &&
                        contextRecoveryStableUrlChecks >= 2
                    if (contextRecoveryStartedAt != 0L && stableNewConversation) {
                        if (!contextRecoveryBannerConfirmed) {
                            record(
                                "CONTEXT",
                                "New Chat confirmed by stable ChatGPT conversation URL transition · bannerSeen=$continuationBannerDetected · checks=$contextRecoveryStableUrlChecks · from=${safeUrl(contextRecoveryOriginUrl)} · to=${safeUrl(page.url)}"
                            )
                        }
                        contextRecoveryBannerConfirmed = true
                    }
                    if (contextRecoveryStartedAt != 0L) hideWebViewKeyboard()
                    val continuationBannerConfirmed =
                        contextRecoveryStartedAt != 0L && contextRecoveryBannerConfirmed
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
                                val unfinished = !isHandled(candidate.id) &&
                                    (isInFlight(candidate.id) ||
                                        pendingSendUrl(candidate.id) != null ||
                                        parsed.any { it.id == candidate.id })
                                val completedButReplayable = isHandled(candidate.id) &&
                                    candidate.type in setOf(
                                        CommandType.IM_DEACTIVATING,
                                        CommandType.NOTIFY_BUT_CONTINUE
                                    ) && !contextReplayStarted(candidate.id)
                                unfinished || completedButReplayable
                            }
                            val contextCandidates = buildList {
                                resumableActiveCommand?.let { add(it) }
                                parsed.filter { candidate ->
                                    !isHandledOrInFlight(candidate.id) &&
                                        none { queued -> queued.id == candidate.id }
                                }.forEach { add(it) }
                            }
                            contextCandidates.forEach { candidate ->
                                if (queuedContextCommands.none { it.id == candidate.id }) {
                                    queuedContextCommands.add(candidate)
                                }
                            }
                            pendingContextCommand = queuedContextCommands.firstOrNull { candidate ->
                                !isHandled(candidate.id) || candidate.id == resumableActiveCommand?.id
                            } ?: resumableActiveCommand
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
                                val controlAudit = page.controls
                                    .filter { it.tag == "button" || it.role.isNotBlank() || it.label.isNotBlank() }
                                    .take(45)
                                    .joinToString("\n") { control ->
                                        val labelMatch = normalizeLabel(control.label + " " + control.placeholder).contains("new chat")
                                        "CONTROL tag=${control.tag} role=${control.role} enabled=${control.enabled} inPanel=${control.inContextPanel} newChatLabel=$labelMatch label=${control.label.take(100)} selector=${control.selector.take(160)}"
                                    }
                                val diagnostic = (page.contextDebug + "\nCONTROL_AUDIT\n" + controlAudit).take(8500)
                                if (diagnostic != lastContextDebugLogged) {
                                    record("CONTEXT_DOM", diagnostic)
                                    lastContextDebugLogged = diagnostic
                                }
                                contextNewChatLookupAfter = now + NEW_CHAT_LOOKUP_BACKOFF_MS
                                publishStatus("Context window is full, but the New Chat control inside its panel could not be identified.")
                            } else {
                                contextRecoveryStartedAt = now
                                contextRecoveryBannerConfirmed = false
                                contextRecoveryCandidateUrl = ""
                                contextRecoveryStableUrlChecks = 0
                                contextRecoveryNeedsCompaction = true
                                contextRecoveryOriginUrl = page.url
                                lastRecoveryReadinessLogged = ""
                                record("CONTEXT", "Context limit detected; clicking the explicitly labelled New Chat button")
                                BrowserAutomationEngine.clickContextNewChat(webView) { clicked ->
                                    if (!clicked) {
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryOriginUrl = ""
                                        lastRecoveryReadinessLogged = ""
                                        contextNewChatLookupAfter = System.currentTimeMillis() + NEW_CHAT_LOOKUP_BACKOFF_MS
                                    }
                                    if (clicked) hideWebViewKeyboard()
                                    record(
                                        "CONTEXT",
                                        if (clicked) "New Chat click dispatched; waiting for continuation banner or a confirmed conversation URL transition"
                                        else "New Chat click was rejected; waiting for page update before retry"
                                    )
                                    publishStatus(
                                        if (clicked) "Starting a new chat and waiting for continuation confirmation."
                                        else "Could not click New Chat."
                                    )
                                }
                            }
                        } else if (contextRecoveryStartedAt != 0L && now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                            record("CONTEXT", "New Chat transition was not confirmed before timeout; recovery stopped")
                            contextRecoveryStartedAt = 0L
                            contextRecoveryBannerConfirmed = false
                            contextRecoveryOriginUrl = ""
                            contextRecoveryFailed = true
                            lastRecoveryReadinessLogged = ""
                            pendingContextCommand = null
                            publishStatus("New Chat recovery could not be confirmed. No command was sent.")
                        }
                    } else if (contextRecoveryFailed) {
                        contextRecoveryFailed = false
                        contextNewChatLookupAfter = 0L
                        contextRecoveryBannerConfirmed = false
                        contextRecoveryOriginUrl = ""
                        lastRecoveryReadinessLogged = ""
                        pendingContextCommand = null
                    } else if (contextRecoveryStartedAt != 0L) {
                        if (continuationBannerConfirmed) {
                            val pending = pendingContextCommand
                            if (pending == null) {
                                if (queuedContextCommands.isEmpty() && activeCommand?.let { isHandled(it.id) } == true) {
                                    compactProfileUuidStorageAfterNewChat(activeCommand?.id.orEmpty())
                                    contextRecoveryNeedsCompaction = false
                                }
                                record(
                                    "CONTEXT",
                                    "New Chat transition confirmed; active UUID=${activeCommand?.id ?: "none"} was already submitted or no command needs replay. No duplicate insertion."
                                )
                                contextRecoveryStartedAt = 0L
                                contextRecoveryBannerConfirmed = false
                                contextRecoveryOriginUrl = ""
                                lastRecoveryReadinessLogged = ""
                            } else {
                                val composerCount = resolveBrowserComposerCandidates(page.controls).size
                                val readiness = "documentReady=${page.documentReadyState} pageBusy=${page.pageBusy} visibleComposerCandidates=$composerCount ready=${composerCount == 1}"
                                when {
                                    isHandled(pending.id) && contextReplayStarted(pending.id) -> {
                                        record("CONTEXT", "UUID=${pending.id} already used its one context-recovery replay; refusing another replay")
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryOriginUrl = ""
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
                                    composerCount != 1 -> {
                                        if (readiness != lastRecoveryReadinessLogged) {
                                            record("COMPOSER_READINESS_WAIT", "New Chat confirmed; waiting for one visible composer · $readiness\n${page.composerAudit}".take(4200))
                                            lastRecoveryReadinessLogged = readiness
                                        }
                                        publishStatus("New Chat continued. Waiting for one active visible composer.")
                                    }
                                    else -> {
                                        record(
                                            "CONTEXT",
                                            "New Chat transition confirmed; resuming original UUID=${pending.id} · URL=${safeUrl(page.url)} · documentReady=${page.documentReadyState} · pageBusy=${page.pageBusy}"
                                        )
                                        record("COMPOSER_READINESS", "Post-recovery composer ready · URL=${safeUrl(page.url)} · $readiness\n${page.composerAudit}".take(4200))
                                        contextRecoveryStartedAt = 0L
                                        contextRecoveryBannerConfirmed = false
                                        contextRecoveryOriginUrl = ""
                                        lastRecoveryReadinessLogged = ""
                                        pendingContextCommand = null
                                        if (isHandled(pending.id)) {
                                            markContextReplayStarted(pending.id)
                                            record("CONTEXT_REPLAY", "UUID=${pending.id} was already submitted in the old chat; replaying only its activation text once in the confirmed new chat")
                                            replayContextActivation(pending, page)
                                        } else {
                                            record("DETECTED", "${pending.type} UUID=${pending.id} resumed after New Chat confirmation")
                                            handle(pending, page, afterContextRecovery = true)
                                        }
                                    }
                                }
                                if (contextRecoveryStartedAt != 0L &&
                                    now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                                    record("CONTEXT", "New Chat transition was confirmed, but the new composer did not become ready before timeout; recovery stopped · UUID=${pending.id}")
                                    contextRecoveryStartedAt = 0L
                                    contextRecoveryBannerConfirmed = false
                                    contextRecoveryOriginUrl = ""
                                    contextRecoveryFailed = true
                                    lastRecoveryReadinessLogged = ""
                                    pendingContextCommand = null
                                    publishStatus("New Chat continued, but its composer did not become ready. No duplicate command was sent.")
                                }
                            }
                        } else if (now - contextRecoveryStartedAt > CONTEXT_RECOVERY_TIMEOUT_MS) {
                            record("CONTEXT", "New Chat transition was not detected before timeout; recovery stopped")
                            contextRecoveryStartedAt = 0L
                            contextRecoveryBannerConfirmed = false
                            contextRecoveryOriginUrl = ""
                            contextRecoveryFailed = true
                            lastRecoveryReadinessLogged = ""
                            pendingContextCommand = null
                            publishStatus("New Chat recovery could not be confirmed. No command was sent.")
                        }
                    } else {
                        val retryablePendingSend = activeCommand?.takeIf { candidate ->
                            internalBrowserPendingSendRetryDue(
                                hasPendingSend = pendingSendUrl(candidate.id) != null,
                                handled = isHandled(candidate.id),
                                inFlight = isInFlight(candidate.id),
                                retryAtMs = retryAfter(candidate.id),
                                nowMs = now
                            )
                        }
                        val retryableActiveCommand = activeCommand?.takeIf { candidate ->
                            internalBrowserActiveCommandRetryDue(
                                activeCommandId = candidate.id,
                                commandVisible = parsed.any { it.id == candidate.id } || queuedContextCommands.any { it.id == candidate.id },
                                handled = isHandled(candidate.id),
                                inFlight = isInFlight(candidate.id),
                                retryAtMs = retryAfter(candidate.id),
                                nowMs = now
                            )
                        }
                        val command = retryablePendingSend ?: retryableActiveCommand ?: queuedContextCommands.firstOrNull { candidate ->
                            internalBrowserCommandRetryDue(isHandled(candidate.id), isInFlight(candidate.id), retryAfter(candidate.id), now)
                        } ?: deferredMaintenanceCommands().firstOrNull { candidate ->
                            internalBrowserCommandRetryDue(isHandled(candidate.id), isInFlight(candidate.id), retryAfter(candidate.id), now)
                        } ?: parsed.firstOrNull { candidate ->
                            internalBrowserCommandRetryDue(isHandled(candidate.id), isInFlight(candidate.id), retryAfter(candidate.id), now)
                        }
                        if (command != null) {
                            lastDispatchWaitSignature = ""
                            if (activeCommand?.let { previous ->
                                    internalBrowserShouldSerializeBehindActiveCommand(
                                        activeCommandId = previous.id,
                                        candidateCommandId = command.id,
                                        inFlight = isInFlight(previous.id),
                                        hasPendingSend = pendingSendUrl(previous.id) != null,
                                        contextRecoveryActive = pendingContextCommand?.id == previous.id || contextRecoveryStartedAt != 0L,
                                        retryAtMs = retryAfter(previous.id),
                                        nowMs = now
                                    )
                                } == true) {
                                record(
                                    "COMMAND_SERIALIZE_WAIT",
                                    "UUID=${command.id} held behind active recovery UUID=${activeCommand?.id}; profile=$browserId"
                                )
                                deferMaintenanceCommand(command)
                            } else {
                                record("DETECTED", "${command.type} UUID=${command.id} URL=${safeUrl(page.url)}")
                                handle(command, page)
                            }
                        } else {
                            var dispatchWaitSignatureBuilder: StringBuilder? = null
                            var dispatchWaitCount = 0
                            for (candidate in parsed) {
                                when {
                                    isHandled(candidate.id) -> {
                                        val handledTimestamp = handledAt(candidate.id)
                                        val builder = dispatchWaitSignatureBuilder
                                            ?: StringBuilder().also { dispatchWaitSignatureBuilder = it }
                                        if (dispatchWaitCount++ > 0) builder.append('|')
                                        builder.append(candidate.id)
                                            .append(":already_handled_in_this_profile:handled_at_ms=")
                                            .append(handledTimestamp.takeIf { it > 0L } ?: "unknown_legacy_record")
                                    }
                                    isInFlight(candidate.id) -> {
                                        val reservedTimestamp = inFlightAt(candidate.id)
                                        val builder = dispatchWaitSignatureBuilder
                                            ?: StringBuilder().also { dispatchWaitSignatureBuilder = it }
                                        if (dispatchWaitCount++ > 0) builder.append('|')
                                        builder.append(candidate.id)
                                            .append(":already_in_flight_in_this_profile:reserved_at_ms=")
                                            .append(reservedTimestamp ?: "unknown")
                                    }
                                    else -> {
                                        val retryAt = retryAfter(candidate.id)
                                        if (retryAt > now) {
                                            val builder = dispatchWaitSignatureBuilder
                                                ?: StringBuilder().also { dispatchWaitSignatureBuilder = it }
                                            if (dispatchWaitCount++ > 0) builder.append('|')
                                            builder.append(candidate.id)
                                                .append(":retry_backoff_until=")
                                                .append(retryAt)
                                        }
                                    }
                                }
                            }
                            val waitSignatureBuilder = dispatchWaitSignatureBuilder
                            if (dispatchWaitCount > 0 && waitSignatureBuilder != null &&
                                !dispatchWaitSignatureMatches(waitSignatureBuilder, lastDispatchWaitSignature)
                            ) {
                                val waitSignature = waitSignatureBuilder.toString()
                                record("COMMAND_DISPATCH_WAIT", dispatchWaitMessage(waitSignature))
                                lastDispatchWaitSignature = waitSignature
                            }
                            if (pollCount++ % SCAN_LOG_EVERY == 0) {
                            val markerLines = page.visibleText.lineSequence()
                                .filter { it.contains("Shouter-", ignoreCase = true) }
                                .distinct()
                                .count()
                            record(
                                "SCAN",
                                "No new command · parsed=${parsed.size} markerLines=$markerLines chars=${page.visibleText.length} URL=${safeUrl(page.url)}"
                            )
                            }
                        }
                    }
                }
                if (pageRequiresFastPolling) {
                    idlePollStreak = 0
                } else {
                    idlePollStreak = (idlePollStreak + 1).coerceAtMost(10)
                }
                if (active) handler.postDelayed(pollRunnable, currentPollIntervalMs())
            }
        }
    }

    fun start() {
        if (active) return
        active = true
        monitorGeneration += 1
        inspectionSequence += 1
        inspectionInFlight = false
        pollCount = 0
        idlePollStreak = 0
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
            else "Adaptive foreground polling interval=${POLL_INTERVAL_MS}-${MAX_POLL_INTERVAL_MS}ms"
        )
        handler.removeCallbacks(pollRunnable)
        if (active && !inspectionInFlight) {
            handler.postDelayed(pollRunnable, currentPollIntervalMs())
        }
    }

    fun stop() {
        monitorGeneration += 1
        active = false
        inspectionSequence += 1
        inspectionInFlight = false
        handler.removeCallbacks(pollRunnable)
        record("MONITOR", "Stopped · URL=${safeUrl(webView.url.orEmpty())}")
    }

    private fun currentPollIntervalMs(): Long =
        internalBrowserPollIntervalMs(idlePollStreak, backgrounded)

    private fun handle(command: ShouterCommand, page: BrowserPageModel, afterContextRecovery: Boolean = false) {
        val previousCommand = activeCommand
        if (previousCommand != null && previousCommand.id != command.id &&
            (isInFlight(previousCommand.id) || pendingSendUrl(previousCommand.id) != null ||
                pendingContextCommand?.id == previousCommand.id || contextRecoveryStartedAt != 0L)) {
            record(
                "COMMAND_SERIALIZE_WAIT",
                "UUID=${command.id} held behind active recovery UUID=${previousCommand.id}; profile=$browserId"
            )
            deferMaintenanceCommand(command)
            return
        }
        if (!reserve(command.id)) {
            val handledTimestamp = handledAt(command.id)
            val inFlightTimestamp = inFlightAt(command.id)
            val reason = when {
                handledTimestamp > 0L -> "already_handled · handled_at_ms=$handledTimestamp"
                isHandled(command.id) -> "already_handled · handled_timestamp=unknown_legacy_record"
                inFlightTimestamp != null -> "already_in_flight · reserved_at_ms=$inFlightTimestamp"
                else -> "reservation_conflict"
            }
            record("DUPLICATE", "UUID=${command.id} · $reason")
            return
        }
        record("COMMAND_STATE", "UUID=${command.id} · state=reserved · profile=$browserId")
        record("ACTION", "Handling ${command.type} UUID=${command.id}")
        activeCommand?.let { previous ->
            prefs.edit().remove(contextReplayTextKey(previous.id)).apply()
        }
        activeCommand = command
        when (command.type) {
            CommandType.IM_DEACTIVATING -> {
                activateComposer(commandId = command.id, page = page, preferVisibleComposer = afterContextRecovery) { succeeded -> finishAttempt(command.id, succeeded) }
            }
            CommandType.NOTIFY_BUT_CONTINUE -> {
                notifyOwnerOnce(command.id, command.message.orEmpty())
                activateComposer(commandId = command.id, page = page) { succeeded -> finishAttempt(command.id, succeeded) }
            }
            CommandType.MAINTENANCE_DIAGNOSTICS -> executeMaintenanceCommand(command, page, MaintenanceKind.DIAGNOSTICS)
            CommandType.MAINTENANCE_UPDATE_CHECK -> executeMaintenanceCommand(command, page, MaintenanceKind.UPDATE_CHECK)
            CommandType.MAINTENANCE_UPDATE_STAGE -> executeMaintenanceCommand(command, page, MaintenanceKind.UPDATE_STAGE)
            CommandType.NOTIFY_OWNER -> {
                notifyOwnerOnce(command.id, command.message.orEmpty())
                prefs.edit().putBoolean(ShouterState.SHOUTER_ENABLED, false).apply()
                finishAttempt(command.id, true)
                publishStatus("Owner notified. Shouter automation is OFF.")
                stop()
            }
        }
    }


    private enum class MaintenanceKind { DIAGNOSTICS, UPDATE_CHECK, UPDATE_STAGE }

    /**
     * Maintenance work is deliberately isolated from ordinary activation commands.
     * Network work runs off the WebView thread; its bounded result is sent back through
     * the same verified composer/send path used by normal commands.
     */
    private fun executeMaintenanceCommand(
        command: ShouterCommand,
        page: BrowserPageModel,
        kind: MaintenanceKind
    ) {
        val maintenanceEnabled = prefs.getBoolean(ShouterState.AGENT_MAINTENANCE_ENABLED, false)
        val host = try { android.net.Uri.parse(page.url).host.orEmpty().lowercase() } catch (_: Exception) { "" }
        val trustedChatHost = host == "chatgpt.com" || host.endsWith(".chatgpt.com")
        if (!maintenanceEnabled || !trustedChatHost) {
            record(
                "MAINTENANCE",
                "UUID=${command.id} · kind=$kind · state=blocked · owner_enabled=$maintenanceEnabled · trusted_chat_host=$trustedChatHost"
            )
            finishAttempt(command.id, true)
            return
        }
        val fence = createMaintenanceCallbackFence(command, page)
        if (fence == null || !maintenanceCallbackAuthorized(fence, page)) {
            record("MAINTENANCE", "UUID=${command.id} · kind=$kind · state=callback_fence_unavailable · execution_blocked=true")
            finishAttempt(command.id, false)
            return
        }
        val claim = claimAndLaunchMaintenanceOperation(
            claim = { MaintenanceOperationLedger.claim(context, browserId, command.id, kind.name) },
            launch = { operation ->
                val operationGeneration = operation.generation
                record("MAINTENANCE", "UUID=${command.id} · kind=$kind · state=started · profile=$browserId · generation=$operationGeneration")
                if (kind == MaintenanceKind.DIAGNOSTICS) {
                    val report = AgentMaintenanceCommands.buildDiagnostics(context, browserId)
                    sendMaintenanceResult(command, page, report, null, operationGeneration, fence)
                } else {
                    Thread({
                        val result = try {
                            when (kind) {
                                MaintenanceKind.UPDATE_CHECK -> AgentMaintenanceCommands.checkForUpdate(context)
                                MaintenanceKind.UPDATE_STAGE -> AgentMaintenanceCommands.downloadAndStageUpdate(context)
                                MaintenanceKind.DIAGNOSTICS -> error("Diagnostics must run on the monitor thread")
                            }
                        } catch (error: Exception) {
                            AgentMaintenanceCommands.MaintenanceResult(
                                "SHOUTER MAINTENANCE RESULT\nstatus=ERROR\ncode=${error.javaClass.simpleName}\nNo install action was started."
                            )
                        }
                        handler.post {
                            sendMaintenanceResult(command, page, result.message, result.stagedApk, operationGeneration, fence)
                        }
                    }, "Shouter-Maintenance-${command.id.take(8)}").start()
                }
            }
        )
        when (claim) {
            is MaintenanceOperationClaim.Claimed -> Unit
            is MaintenanceOperationClaim.Existing -> {
                record(
                    "MAINTENANCE",
                    "UUID=${command.id} · kind=$kind · state=duplicate_blocked · existing_state=${claim.operation.state}"
                )
                finishAttempt(
                    command.id,
                    claim.operation.state != MaintenanceOperationState.RUNNING
                )
            }
            MaintenanceOperationClaim.Unavailable -> {
                record("MAINTENANCE", "UUID=${command.id} · kind=$kind · state=ledger_unavailable · execution_blocked=true")
                finishAttempt(command.id, false)
            }
        }
    }

    private fun sendMaintenanceResult(
        command: ShouterCommand,
        page: BrowserPageModel,
        message: String,
        stagedApk: AgentMaintenanceCommands.StagedApk?,
        operationGeneration: String,
        fence: MaintenanceCallbackFence
    ) {
        BrowserAutomationEngine.inspect(webView) { latest ->
            if (latest == null || !maintenanceCallbackAuthorized(fence, latest)) {
                quarantineMaintenanceOperation(command, operationGeneration, "result_context_mismatch")
                return@inspect
            }
            activateComposer(
                commandId = command.id,
                page = latest,
                activationTextOverride = message,
                maintenanceFence = fence
            ) { succeeded ->
                if (!succeeded) {
                    val ledgerCompleted = MaintenanceOperationLedger.complete(
                        context, browserId, command.id, operationGeneration,
                        MaintenanceOperationState.FAILED
                    )
                    finishAttempt(command.id, false)
                    record("MAINTENANCE", "UUID=${command.id} · state=result_send_not_confirmed · ledger_completed=$ledgerCompleted · installer_started=false")
                } else if (stagedApk == null) {
                    val ledgerCompleted = MaintenanceOperationLedger.complete(
                        context, browserId, command.id, operationGeneration,
                        MaintenanceOperationState.COMPLETED
                    )
                    finishAttempt(command.id, ledgerCompleted)
                    record("MAINTENANCE", "UUID=${command.id} · state=result_send_confirmed · ledger_completed=$ledgerCompleted · installer_started=false")
                } else {
                    // Re-inspect after the result is sent. Revocation or navigation
                    // between result submission and installer launch must block install.
                    BrowserAutomationEngine.inspect(webView) { beforeInstaller ->
                        if (beforeInstaller == null || !maintenanceCallbackAuthorized(fence, beforeInstaller)) {
                            quarantineMaintenanceOperation(command, operationGeneration, "installer_context_revoked")
                            return@inspect
                        }
                        // The production side-effect gate is adjacent to the Android installer call.
                        var installerResult = ""
                        val installerAuthorized = runMaintenanceSideEffectIfAuthorized(
                            fence,
                            maintenanceCallbackState(beforeInstaller)
                        ) {
                            installerResult = AgentMaintenanceCommands.openInstaller(context, stagedApk)
                        }
                        if (!installerAuthorized) {
                            quarantineMaintenanceOperation(command, operationGeneration, "installer_authorization_revoked")
                            return@inspect
                        }
                        val ledgerCompleted = MaintenanceOperationLedger.complete(
                            context, browserId, command.id, operationGeneration,
                            MaintenanceOperationState.COMPLETED
                        )
                        finishAttempt(command.id, ledgerCompleted)
                        record("MAINTENANCE", "UUID=${command.id} · state=installer_flow_requested · ledger_completed=$ledgerCompleted · result=$installerResult")
                    }
                }
            }
        }
    }

    private fun createMaintenanceCallbackFence(
        command: ShouterCommand,
        page: BrowserPageModel
    ): MaintenanceCallbackFence? {
        val origin = maintenanceOrigin(page.url)
        if (origin.isBlank() || page.documentIdentity.isBlank()) return null
        return MaintenanceCallbackFence(
            commandUuid = command.id,
            profileId = browserId,
            monitorGeneration = monitorGeneration,
            monitorInstanceId = monitorInstanceId,
            origin = origin,
            conversationId = conversationId(page.url),
            documentIdentity = page.documentIdentity,
            ownerAuthorizationGeneration = prefs.getLong(ShouterState.AGENT_MAINTENANCE_GENERATION, 0L)
        )
    }

    private fun maintenanceCallbackState(page: BrowserPageModel): MaintenanceCallbackState {
        val currentUrl = webView.url.orEmpty()
        return MaintenanceCallbackState(
            active = active,
            monitorGeneration = monitorGeneration,
            monitorInstanceId = monitorInstanceId,
            activeCommandUuid = activeCommand?.id.orEmpty(),
            profileId = browserId,
            pageOrigin = maintenanceOrigin(page.url),
            webViewOrigin = maintenanceOrigin(currentUrl),
            pageConversationId = conversationId(page.url),
            webViewConversationId = conversationId(currentUrl),
            documentIdentity = page.documentIdentity,
            ownerEnabled = prefs.getBoolean(ShouterState.AGENT_MAINTENANCE_ENABLED, false),
            ownerAuthorizationGeneration = prefs.getLong(ShouterState.AGENT_MAINTENANCE_GENERATION, 0L)
        )
    }

    private fun maintenanceCallbackAuthorized(
        fence: MaintenanceCallbackFence,
        page: BrowserPageModel
    ): Boolean = runMaintenanceSideEffectIfAuthorized(fence, maintenanceCallbackState(page)) { }

    private fun maintenanceOrigin(rawUrl: String): String {
        return try {
            val uri = android.net.Uri.parse(rawUrl)
            val scheme = uri.scheme.orEmpty().lowercase()
            val host = uri.host.orEmpty().lowercase()
            if (scheme.isBlank() || host.isBlank()) {
                ""
            } else {
                val port = uri.port
                val suffix = if (port != -1 && !((scheme == "https" && port == 443) || (scheme == "http" && port == 80))) ":$port" else ""
                "$scheme://$host$suffix"
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun quarantineMaintenanceOperation(
        command: ShouterCommand,
        operationGeneration: String,
        reason: String
    ) {
        val completed = MaintenanceOperationLedger.complete(
            context, browserId, command.id, operationGeneration,
            MaintenanceOperationState.QUARANTINED
        )
        finishAttempt(command.id, true)
        record("MAINTENANCE", "UUID=${command.id} · state=quarantined · reason=$reason · ledger_updated=$completed · installer_started=false")
    }

    private fun activateComposer(
        commandId: String,
        page: BrowserPageModel,
        preferVisibleComposer: Boolean = false,
        activationTextOverride: String? = null,
        maintenanceFence: MaintenanceCallbackFence? = null,
        completion: (Boolean) -> Unit
    ) {
        if (maintenanceFence != null && !maintenanceCallbackAuthorized(maintenanceFence, page)) {
            completion(false)
            return
        }
        val pendingUrl = pendingSendUrl(commandId)
        if (pendingUrl != null && pendingSendClicked(commandId)) {
            // ChatGPT may assign a conversation URL after the first submitted
            // message. Verify on the same origin rather than reinserting it.
            verifySendSubmission(commandId, pendingUrl, pendingSendText(commandId).orEmpty(), 0, completion, maintenanceFence)
            return
        }
        if (pendingUrl == page.url) {
            attemptSend(commandId, page.url, completion, pendingSendContextRecovery(commandId), maintenanceFence)
            return
        }
        if (pendingUrl != null) clearPendingSendForRetry(commandId)

        val queuedMessage = queuedActivationMessage()
        if (queuedMessage != null && page.controls.any { control ->
                control.enabled &&
                    (control.tag == "button" || control.role == "button") &&
                    normalizeLabel(control.label) in setOf("stop", "stop generating", "stop response", "stop responding")
            }) {
            record("QUEUE_WAIT", "A custom activation message is queued; current AI generation is still active, so insertion is waiting · browser=$browserId · UUID=$commandId")
            publishStatus("Custom message queued. Waiting for the AI to finish before inserting it.")
            completion(false)
            return
        }
        val legacyPendingText = if (pendingSendLegacyReinserted(commandId)) pendingSendText(commandId) else null
        val activationText = activationTextOverride?.takeIf { it.isNotBlank() } ?: legacyPendingText?.takeIf { it.isNotBlank() } ?: queuedMessage ?: prefs.getString(
            ShouterState.ACTIVATION_TEXT,
            ShouterState.DEFAULT_ACTIVATION_TEXT
        ).orEmpty()
        val composerCandidates = resolveBrowserComposerCandidates(page.controls)
        val candidateSummary = composerCandidates.take(8).joinToString(" || ") { control ->
            "tag=${control.tagName} role=${control.role} ariaLabel=${control.ariaLabel.take(90)} id=${control.id.take(80)} name=${control.name.take(80)} dataTestId=${control.dataTestId.take(90)} inputType=${control.inputType} contenteditable=${control.contenteditableAttribute} visible=${control.isVisible} enabled=${control.enabled} selector=${control.selector.take(140)}"
        }.ifBlank { "none" }
        val selectedTarget = composerCandidates.singleOrNull()?.let { control ->
            "tag=${control.tagName},role=${control.role},ariaLabel=${control.ariaLabel.take(90)},id=${control.id.take(80)},dataTestId=${control.dataTestId.take(90)}"
        } ?: "none"
        record(
            "COMPOSER_PREFLIGHT",
            "buildVersion=${BuildConfig.VERSION_NAME} · buildCode=${BuildConfig.VERSION_CODE} · preferVisibleMatch=true · URL=${safeUrl(page.url)} · documentReady=${page.documentReadyState} · pageBusy=${page.pageBusy} · selectedCandidates=${composerCandidates.size} · selectedTarget=${selectedTarget} · selectorResolution=live semantic composer resolved by stable identity and object-root dedup; live text is excluded from identity\n${candidateSummary}\n${page.composerAudit}".take(5200)
        )
        if (composerCandidates.size != 1) {
            record("COMPOSER", "Expected one editable composer, found ${composerCandidates.size} · UUID=$commandId URL=${safeUrl(page.url)}")
            publishStatus("Command detected, but the page composer was not uniquely identified. Will retry.")
            completion(false)
            return
        }

        val insertAction: () -> Unit = {
            BrowserAutomationEngine.enterText(
                webView,
            composerCandidates.single().selector,
            activationText,
            preferVisibleMatch = true,
            expectedDocumentIdentity = maintenanceFence?.documentIdentity
        ) { result ->
            if (maintenanceFence != null && !maintenanceCallbackAuthorized(maintenanceFence, page)) {
                completion(false)
                return@enterText
            }
            if (!result.inserted) {
                record("INSERT", "Text insertion FAILED · reason=${result.reason} · focusAcquired=${result.focusAcquired?.toString() ?: "unknown"} · preferVisibleMatch=true · UUID=$commandId URL=${safeUrl(page.url)}")
                BrowserAutomationEngine.inspect(webView) { latest ->
                    if (latest == null) {
                        record("COMPOSER_FAILURE_AUDIT", "buildVersion=${BuildConfig.VERSION_NAME} · buildCode=${BuildConfig.VERSION_CODE} · preferVisibleMatch=true · reason=${result.reason} · focusAcquired=${result.focusAcquired?.toString() ?: "unknown"} · UUID=$commandId · initialURL=${safeUrl(page.url)}")
                    } else {
                        record(
                            "COMPOSER_FAILURE_AUDIT",
                            "buildVersion=${BuildConfig.VERSION_NAME} · buildCode=${BuildConfig.VERSION_CODE} · preferVisibleMatch=true · reason=${result.reason} · focusAcquired=${result.focusAcquired?.toString() ?: "unknown"} · UUID=$commandId · initialURL=${safeUrl(page.url)} · currentURL=${safeUrl(latest.url)} · documentReady=${latest.documentReadyState} · pageBusy=${latest.pageBusy} · selectorResolution=ChatGPT uses live semantic composer resolution; no snapshot CSS selector is reused\n${latest.composerAudit}".take(4400)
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
            hideWebViewKeyboard()
            record("INSERT", "Activation text inserted · method=${result.reason} · focusAcquired=${result.focusAcquired?.toString() ?: "unknown"} · preferVisibleMatch=true · UUID=$commandId URL=${safeUrl(page.url)}")
            publishStatus("Activation text inserted in the target AI. Preparing Send.")
            savePendingSend(
                commandId,
                page.url,
                activationText,
                allowChatGPTContinuationTransition = preferVisibleComposer
            )
            handler.postDelayed({
                if (!active) {
                    completion(false)
                    return@postDelayed
                }
                if (maintenanceFence != null && !maintenanceCallbackAuthorized(maintenanceFence, page)) {
                    completion(false)
                    return@postDelayed
                }
                attemptSend(commandId, page.url, completion, preferVisibleComposer, maintenanceFence)
            }, SEND_REFRESH_DELAY_MS)
            }
        }
        if (maintenanceFence == null) {
            insertAction()
        } else if (!runMaintenanceSideEffectIfAuthorized(
                maintenanceFence,
                maintenanceCallbackState(page),
                insertAction
            )) {
            completion(false)
        }
    }

    private fun attemptSend(
        commandId: String,
        expectedUrl: String,
        completion: (Boolean) -> Unit,
        allowChatGPTContinuationTransition: Boolean = false,
        maintenanceFence: MaintenanceCallbackFence? = null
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
            if (maintenanceFence != null && !maintenanceCallbackAuthorized(maintenanceFence, refreshed)) {
                completion(false)
                return@inspect
            }
            // The context-limit panel can replace/canonicalize the page URL.
            // Detect it before URL mismatch handling so it cannot bypass recovery.
            val contextNoticeDetected = isContextLimitNotice(refreshed.visibleText)
            val contextPanelDetected = hasContextPanelNewChat(refreshed)
            if (contextNoticeDetected || contextPanelDetected) {
                activeCommand?.takeIf { it.id == commandId }?.let { active ->
                    if (queuedContextCommands.none { it.id == active.id }) queuedContextCommands.add(0, active)
                }
                refreshed.visibleText.lineSequence()
                    .mapNotNull(CommandParser::parse)
                    .distinctBy { it.id }
                    .filterNot { isHandled(it.id) }
                    .forEach { candidate ->
                        if (queuedContextCommands.none { it.id == candidate.id }) queuedContextCommands.add(candidate)
                    }
                pendingContextCommand = activeCommand?.takeIf { it.id == commandId }
                    ?: queuedContextCommands.firstOrNull { it.id == commandId }
                rememberContextReplayText(commandId, pendingSendText(commandId).orEmpty())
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
                    val composer = resolveBrowserComposerCandidates(refreshed.controls).singleOrNull()
                    val textStillInComposer = composer != null &&
                        normalizeText(composer.value) == normalizeText(expectedText)
                    if (textStillInComposer) {
                        updatePendingSendUrl(commandId, refreshed.url)
                        record("NAVIGATION", "ChatGPT continuation URL assigned after reinsertion; text remains in the unique composer. Waiting for URL to settle · UUID=" + commandId + " · URL=" + safeUrl(refreshed.url))
                        handler.postDelayed({
                            attemptSend(commandId, refreshed.url, completion, true, maintenanceFence)
                        }, CHATGPT_NAVIGATION_SETTLE_DELAY_MS)
                        return@inspect
                    }
                    record("NAVIGATION", "ChatGPT continuation URL changed, but pending text was not verified in exactly one composer; Send blocked · UUID=" + commandId)
                    clearPendingSendForRetry(commandId)
                    publishStatus("ChatGPT changed conversations and the pending text could not be verified. No Send was attempted.")
                    completion(false)
                    return@inspect
                }
                record("NAVIGATION", "Page URL changed before Send and no recognized ChatGPT continuation transition was confirmed · UUID=" + commandId)
                clearPendingSendForRetry(commandId)
                publishStatus("Page changed before Send could be confirmed. Will retry.")
                completion(false)
                return@inspect
            }
            // A successful DOM mutation is not enough: confirm the text is still
            // present in the live, unique composer snapshot before activating Send.
            // If a framework rejected the synthetic edit, retry insertion instead
            // of dispatching Send against an empty composer.
            val expectedComposerText = pendingSendText(commandId).orEmpty()
            val liveComposerCandidates = resolveBrowserComposerCandidates(refreshed.controls)
            val liveComposerValues = liveComposerCandidates.map { it.value }
            if (!internalBrowserComposerTextVerified(liveComposerValues, expectedComposerText)) {
                val reason = when {
                    liveComposerCandidates.isEmpty() -> "no stable-identity composer in refreshed page"
                    liveComposerCandidates.size > 1 -> "ambiguous logical composers (${liveComposerCandidates.size})"
                    else -> "expected activation text absent from the identified composer"
                }
                record(
                    "INSERT_VERIFY",
                    "Live composer verification FAILED · $reason · Send not attempted · UUID=$commandId URL=${safeUrl(refreshed.url)}"
                )
                clearPendingSendForRetry(commandId)
                publishStatus("Activation text was not present in the live composer. Retrying insertion; Send was not attempted.")
                completion(false)
                return@inspect
            }
            markPendingSendInsertionVerified(commandId)
            record("INSERT_VERIFY", "Activation text confirmed in the unique live composer; Send may proceed · UUID=$commandId")

            val submissionPair = resolveBrowserSubmissionPair(refreshed.controls)
            if (submissionPair == null) {
                val isChatGPT = android.net.Uri.parse(refreshed.url).host
                    ?.equals("chatgpt.com", ignoreCase = true) == true
                val generating = isChatGPT && refreshed.controls.any { control ->
                    control.enabled &&
                        (control.tag == "button" || control.role == "button") &&
                        normalizeLabel(control.label) in setOf("stop", "stop generating")
                }
                if (generating) {
                    record("SEND_WAIT", "ChatGPT is still generating (Stop control visible); verified composer text is retained and Stop will not be clicked. Waiting for scoped Send · UUID=" + commandId)
                    publishStatus("ChatGPT is still generating. Shouter is waiting for the composer-scoped Send control.")
                } else {
                    record("SEND_WAIT", "Composer text is verified, but no unique Send control exists in its bounded submission scope; retaining text and retrying detection · UUID=$commandId")
                    publishStatus("Activation text is ready. Waiting for its associated Send control.")
                }
                completion(false)
                return@inspect
            }
            val sendCandidates = listOf(submissionPair.send)
            if (maintenanceFence != null && !maintenanceCallbackAuthorized(maintenanceFence, refreshed)) {
                completion(false)
                return@inspect
            }
            val sendAction: () -> Unit = {
                BrowserAutomationEngine.click(
                    webView,
                    sendCandidates.single().selector,
                expectedDocumentIdentity = maintenanceFence?.documentIdentity
            ) { clicked ->
                if (!clicked) {
                    record("SEND", "Send click FAILED · UUID=$commandId")
                    publishStatus("Send control could not be activated. Will retry.")
                    completion(false)
                } else {
                    markPendingSendClicked(commandId)
                    record("SEND", "Send click dispatched; verifying actual submission · UUID=$commandId")
                    publishStatus("Send activated. Checking that the message appeared in the conversation.")
                    handler.postDelayed({
                        verifySendSubmission(commandId, expectedUrl, pendingSendText(commandId).orEmpty(), 0, completion, maintenanceFence)
                    }, SEND_VERIFY_DELAY_MS)
                }
                }
            }
            if (maintenanceFence == null) {
                sendAction()
            } else if (!runMaintenanceSideEffectIfAuthorized(
                    maintenanceFence,
                    maintenanceCallbackState(refreshed),
                    sendAction
                )) {
                completion(false)
            }
        }
    }

    private fun verifySendSubmission(
        commandId: String,
        expectedUrl: String,
        expectedText: String,
        attempt: Int,
        completion: (Boolean) -> Unit,
        maintenanceFence: MaintenanceCallbackFence? = null
    ) {
        if (!active) { completion(false); return }
        if (attempt >= SEND_VERIFY_ATTEMPTS) {
            BrowserAutomationEngine.inspect(webView) { page ->
                if (!active) { completion(false); return@inspect }
                if (maintenanceFence != null && (page == null || !maintenanceCallbackAuthorized(maintenanceFence, page))) {
                    completion(false)
                    return@inspect
                }
                val expectedHost = android.net.Uri.parse(expectedUrl).host
                val currentHost = page?.url?.let { android.net.Uri.parse(it).host }
                if (page == null || expectedHost.isNullOrBlank() || currentHost != expectedHost) {
                    record("SEND", "Submission remains unconfirmed and final page snapshot is unavailable; preserving pending state · UUID=$commandId")
                    completion(false)
                    return@inspect
                }
                val normalize = { value: String -> value.lowercase().replace(Regex("\\s+"), " ").trim() }
                val expected = normalize(expectedText)
                val submittedInTranscript = normalize(page.visibleText).contains(expected)
                val composerCandidates = resolveBrowserComposerCandidates(page.controls)
                val composer = composerCandidates.singleOrNull()
                val composerTextPresent = composer != null && normalize(composer.value) == expected
                val composerHasUnexpectedText = composer != null && composer.value.isNotBlank() && !composerTextPresent
                val composerCleared = composer != null && composer.value.isBlank()
                if (!pendingSendInsertionVerified(commandId) && !submittedInTranscript && composerTextPresent) {
                    clearPendingSendClicked(commandId)
                    record("SEND_RECOVERY", "Legacy pending Send still has the exact activation text in its composer; retrying scoped Send without reinsertion · UUID=$commandId")
                    attemptSend(commandId, page.url, completion, pendingSendContextRecovery(commandId), maintenanceFence)
                    return@inspect
                }
                if (submittedInTranscript && composerCleared) {
                    rememberContextReplayText(commandId, expectedText)
                    clearPendingSend(commandId)
                    consumeQueuedActivationMessage(expectedText)
                    record("SEND", "Message visible in conversation and composer cleared; submission confirmed on final check · UUID=$commandId")
                    publishStatus("Message submitted and confirmed in the conversation.")
                    completion(true)
                    return@inspect
                }
                val reinsertLegacy = internalBrowserShouldReinsertLegacyPendingSend(
                    insertionVerified = pendingSendInsertionVerified(commandId),
                    alreadyReinserted = pendingSendLegacyReinserted(commandId),
                    contextRecovery = pendingSendContextRecovery(commandId),
                    transcriptFound = submittedInTranscript,
                    composerTextPresent = composerTextPresent,
                    composerHasUnexpectedText = composerHasUnexpectedText,
                    composerAmbiguous = composerCandidates.size > 1,
                    sameConversation = page.url == expectedUrl,
                    composerExplicitlyEmpty = composerCandidates.size == 1 && composer?.value?.isBlank() == true,
                    composerValueReadable = composerCandidates.size == 1 && composer?.valueReadable == true
                )
                if (reinsertLegacy) {
                    markPendingSendLegacyReinserted(commandId)
                    clearPendingSend(commandId, preserveLegacyReinserted = true, preserveLegacyText = true)
                    record("SEND_RECOVERY", "Legacy pending Send had no verified insertion or transcript; requeueing same UUID for one bounded reinsertion · UUID=$commandId")
                    publishStatus("An older unverified Send is being retried once because its activation text was never confirmed in the composer.")
                } else {
                    record("SEND", "Submission not confirmed; preserving pending state to avoid duplicate Send · UUID=$commandId")
                    publishStatus("Send was activated, but submission could not be confirmed. Shouter will verify again without sending a duplicate.")
                }
                completion(false)
            }
            return
        }
        BrowserAutomationEngine.inspect(webView) { page ->
            if (!active) { completion(false); return@inspect }
            if (maintenanceFence != null && (page == null || !maintenanceCallbackAuthorized(maintenanceFence, page))) {
                completion(false)
                return@inspect
            }
            val expectedHost = android.net.Uri.parse(expectedUrl).host
            val currentHost = page?.url?.let { android.net.Uri.parse(it).host }
            if (page == null || expectedHost.isNullOrBlank() || currentHost != expectedHost) {
                handler.postDelayed({ verifySendSubmission(commandId, expectedUrl, expectedText, attempt + 1, completion, maintenanceFence) }, SEND_VERIFY_DELAY_MS)
                return@inspect
            }
            val normalize = { value: String -> value.lowercase().replace(Regex("\\s+"), " ").trim() }
            val expected = normalize(expectedText)
            val submittedInTranscript = normalize(page.visibleText).contains(expected)
            val composerCandidates = resolveBrowserComposerCandidates(page.controls)
            val composer = composerCandidates.singleOrNull()
            val composerCleared = composer != null && composer.value.isBlank()
            val composerTextPresent = composer != null && normalize(composer.value) == expected
            if (submittedInTranscript && composerCleared) {
                rememberContextReplayText(commandId, expectedText)
                clearPendingSend(commandId)
                consumeQueuedActivationMessage(expectedText)
                record("SEND", "Message visible in conversation and composer cleared; submission confirmed · UUID=$commandId")
                publishStatus("Message submitted and confirmed in the conversation.")
                completion(true)
            } else if (!pendingSendInsertionVerified(commandId) && !submittedInTranscript && composerTextPresent) {
                clearPendingSendClicked(commandId)
                record("SEND_RECOVERY", "Legacy pending Send still has the exact activation text in its composer; retrying scoped Send without reinsertion · UUID=$commandId")
                attemptSend(commandId, page.url, completion, pendingSendContextRecovery(commandId), maintenanceFence)
            } else {
                handler.postDelayed({ verifySendSubmission(commandId, expectedUrl, expectedText, attempt + 1, completion, maintenanceFence) }, SEND_VERIFY_DELAY_MS)
            }
        }
    }

    /**
     * The Shouter GPT conversation is the user's control surface, not an AI
     * target. Never parse commands or run page automation inside that page.
     */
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

    private fun hideWebViewKeyboard() {
        val activity = context as? android.app.Activity ?: return
        if (activity.currentFocus is android.widget.EditText) return
        val inputMethod = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        inputMethod.hideSoftInputFromWindow(webView.windowToken, 0)
    }

    private fun isChatGPTNewConversationTransition(previousUrl: String, currentUrl: String): Boolean {
        return try {
            val previous = android.net.Uri.parse(previousUrl)
            val current = android.net.Uri.parse(currentUrl)
            if (!previous.host.equals("chatgpt.com", ignoreCase = true) ||
                !current.host.equals("chatgpt.com", ignoreCase = true)) {
                false
            } else {
                val oldParts = previous.pathSegments
                val newParts = current.pathSegments
                val oldChatIndex = oldParts.indexOf("c")
                val newChatIndex = newParts.indexOf("c")
                oldChatIndex >= 0 && newChatIndex >= 0 &&
                    oldParts.take(oldChatIndex) == newParts.take(newChatIndex) &&
                    oldParts.getOrNull(oldChatIndex + 1).orEmpty().isNotBlank() &&
                    newParts.getOrNull(newChatIndex + 1).orEmpty().isNotBlank() &&
                    oldParts[oldChatIndex + 1] != newParts[newChatIndex + 1]
            }
        } catch (_: Exception) {
            false
        }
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

    private fun contextReplayTextKey(id: String): String = internalBrowserProfileStateKey(CONTEXT_REPLAY_TEXT_PREFIX, browserId) + id

    private fun rememberContextReplayText(id: String, text: String) {
        if (text.isNotBlank() && activeCommand?.id == id &&
            activeCommand?.type in setOf(CommandType.IM_DEACTIVATING, CommandType.NOTIFY_BUT_CONTINUE)) {
            prefs.edit().putString(contextReplayTextKey(id), text).apply()
        }
    }

    private fun contextReplayText(id: String): String? =
        prefs.getString(contextReplayTextKey(id), null)?.takeIf { it.isNotBlank() }

    private fun contextReplayKey(id: String): String = internalBrowserProfileStateKey(CONTEXT_REPLAY_STARTED_PREFIX, browserId) + id

    private fun contextReplayStarted(id: String): Boolean =
        prefs.getBoolean(contextReplayKey(id), false)

    private fun markContextReplayStarted(id: String) {
        prefs.edit().putBoolean(contextReplayKey(id), true).apply()
    }

    /**
     * A command may have been successfully sent to the old conversation just
     * before ChatGPT exposes its context-limit panel. In that case the command
     * UUID remains handled, but its activation text still needs one delivery in
     * the confirmed new conversation. Do not rerun notification/owner actions.
     */
    private fun replayContextActivation(command: ShouterCommand, page: BrowserPageModel, attempt: Int = 0) {
        activateComposer(
            command.id,
            page,
            preferVisibleComposer = true,
            activationTextOverride = contextReplayText(command.id)
        ) { succeeded ->
            finishAttempt(command.id, succeeded)
            if (succeeded) prefs.edit().remove(contextReplayTextKey(command.id)).apply()
            if (!succeeded && attempt < CONTEXT_REPLAY_RETRY_ATTEMPTS && active) {
                record(
                    "CONTEXT_REPLAY",
                    "Activation replay attempt ${attempt + 1} was not confirmed; retrying without repeating owner notification · UUID=${command.id}"
                )
                handler.postDelayed({
                    if (!active) return@postDelayed
                    BrowserAutomationEngine.inspect(webView) { latest ->
                        if (latest != null &&
                            !isContextLimitNotice(latest.visibleText) &&
                            !hasContextPanelNewChat(latest)) {
                            replayContextActivation(command, latest, attempt + 1)
                        } else {
                            record("CONTEXT_REPLAY", "Retry paused because the new conversation is not ready · UUID=${command.id}")
                        }
                    }
                }, INSERT_RETRY_BACKOFF_MS)
            } else if (succeeded) {
                record("CONTEXT_REPLAY", "Activation text replay submitted in the new conversation · UUID=${command.id}")
            } else {
                record("CONTEXT_REPLAY", "Activation replay could not be confirmed after bounded retries · UUID=${command.id}")
            }
        }
    }

    private fun deferredMaintenanceQueueKey(): String =
        internalBrowserProfileStateKey(DEFERRED_MAINTENANCE_COMMANDS_KEY, browserId)

    private fun deferredMaintenanceCommands(): List<ShouterCommand> =
        DeferredMaintenanceCommandQueue.decode(prefs.getString(deferredMaintenanceQueueKey(), "").orEmpty())

    private fun deferMaintenanceCommand(command: ShouterCommand) {
        if (command.type !in setOf(
                CommandType.MAINTENANCE_DIAGNOSTICS,
                CommandType.MAINTENANCE_UPDATE_CHECK,
                CommandType.MAINTENANCE_UPDATE_STAGE
            )) return
        synchronized(HANDLED_LOCK) {
            val key = deferredMaintenanceQueueKey()
            val current = prefs.getString(key, "").orEmpty()
            val updated = DeferredMaintenanceCommandQueue.add(current, command)
            if (updated != current && prefs.edit().putString(key, updated).commit()) {
                record("MAINTENANCE_QUEUE", "UUID=" + command.id + " · state=durably_deferred · type=" + command.type)
            }
        }
    }

    private fun clearDeferredMaintenanceCommand(commandId: String) {
        synchronized(HANDLED_LOCK) {
            val key = deferredMaintenanceQueueKey()
            val current = prefs.getString(key, "").orEmpty()
            val updated = DeferredMaintenanceCommandQueue.remove(current, commandId)
            if (updated != current) prefs.edit().putString(key, updated).commit()
        }
    }

    private fun queuedActivationMessage(): String? =
        prefs.getString(QUEUED_MESSAGE_PREF_PREFIX + browserId, null)?.takeIf { it.isNotBlank() }

    private fun consumeQueuedActivationMessage(sentText: String) {
        val key = QUEUED_MESSAGE_PREF_PREFIX + browserId
        if (prefs.getString(key, null) == sentText) {
            prefs.edit().remove(key).apply()
        }
    }

    private fun pendingSendUrl(id: String): String? = prefs.getString(internalBrowserProfileStateKey(PENDING_SEND_URL_PREFIX, browserId) + id, null)
    private fun pendingSendText(id: String): String? = prefs.getString(internalBrowserProfileStateKey(PENDING_SEND_TEXT_PREFIX, browserId) + id, null)
    private fun pendingSendClicked(id: String): Boolean = prefs.getBoolean(internalBrowserProfileStateKey(PENDING_SEND_CLICKED_PREFIX, browserId) + id, false)
    private fun pendingSendContextRecovery(id: String): Boolean =
        prefs.getBoolean(internalBrowserProfileStateKey(PENDING_SEND_CONTEXT_RECOVERY_PREFIX, browserId) + id, false)
    private fun pendingSendInsertionVerified(id: String): Boolean =
        prefs.getBoolean(internalBrowserProfileStateKey(PENDING_SEND_INSERTION_VERIFIED_PREFIX, browserId) + id, false)
    private fun pendingSendLegacyReinserted(id: String): Boolean =
        prefs.getBoolean(internalBrowserProfileStateKey(PENDING_SEND_LEGACY_REINSERTED_PREFIX, browserId) + id, false)
    private fun markPendingSendInsertionVerified(id: String) {
        prefs.edit().putBoolean(internalBrowserProfileStateKey(PENDING_SEND_INSERTION_VERIFIED_PREFIX, browserId) + id, true).apply()
    }
    private fun markPendingSendLegacyReinserted(id: String) {
        prefs.edit().putBoolean(internalBrowserProfileStateKey(PENDING_SEND_LEGACY_REINSERTED_PREFIX, browserId) + id, true).apply()
    }
    private fun clearPendingSendClicked(id: String) {
        prefs.edit().remove(internalBrowserProfileStateKey(PENDING_SEND_CLICKED_PREFIX, browserId) + id).apply()
    }
    private fun markPendingSendClicked(id: String) { prefs.edit().putBoolean(internalBrowserProfileStateKey(PENDING_SEND_CLICKED_PREFIX, browserId) + id, true).apply() }

    private fun updatePendingSendUrl(id: String, url: String) {
        prefs.edit().putString(internalBrowserProfileStateKey(PENDING_SEND_URL_PREFIX, browserId) + id, url).apply()
    }

    private fun savePendingSend(
        id: String,
        url: String,
        text: String,
        allowChatGPTContinuationTransition: Boolean = false
    ) = synchronized(HANDLED_LOCK) {
        val ids = readIds(internalBrowserProfileStateKey(PENDING_SEND_IDS_KEY, browserId)).filterNot { it == id } + id
        prefs.edit()
            .putString(internalBrowserProfileStateKey(PENDING_SEND_IDS_KEY, browserId), ids.takeLast(MAX_REMEMBERED_IDS).joinToString("\n"))
            .putString(internalBrowserProfileStateKey(PENDING_SEND_URL_PREFIX, browserId) + id, url)
            .putString(internalBrowserProfileStateKey(PENDING_SEND_TEXT_PREFIX, browserId) + id, text)
            .putBoolean(internalBrowserProfileStateKey(PENDING_SEND_CONTEXT_RECOVERY_PREFIX, browserId) + id, allowChatGPTContinuationTransition)
            .remove(internalBrowserProfileStateKey(PENDING_SEND_CLICKED_PREFIX, browserId) + id)
            .remove(internalBrowserProfileStateKey(PENDING_SEND_INSERTION_VERIFIED_PREFIX, browserId) + id)
            .apply()
    }

    private fun clearPendingSend(
        id: String,
        preserveLegacyReinserted: Boolean = false,
        preserveLegacyText: Boolean = false
    ) = synchronized(HANDLED_LOCK) {
        val ids = readIds(internalBrowserProfileStateKey(PENDING_SEND_IDS_KEY, browserId)).filterNot { it == id }
        prefs.edit()
            .putString(internalBrowserProfileStateKey(PENDING_SEND_IDS_KEY, browserId), ids.joinToString("\n"))
            .remove(internalBrowserProfileStateKey(PENDING_SEND_URL_PREFIX, browserId) + id)
            .remove(internalBrowserProfileStateKey(PENDING_SEND_CONTEXT_RECOVERY_PREFIX, browserId) + id)
            .remove(internalBrowserProfileStateKey(PENDING_SEND_CLICKED_PREFIX, browserId) + id)
            .remove(internalBrowserProfileStateKey(PENDING_SEND_INSERTION_VERIFIED_PREFIX, browserId) + id)
            .apply()
        if (!preserveLegacyText) {
            prefs.edit().remove(internalBrowserProfileStateKey(PENDING_SEND_TEXT_PREFIX, browserId) + id).apply()
        }
        if (!preserveLegacyReinserted) {
            prefs.edit().remove(internalBrowserProfileStateKey(PENDING_SEND_LEGACY_REINSERTED_PREFIX, browserId) + id).apply()
        }
    }

    private fun clearPendingSendForRetry(id: String) {
        val preserveLegacyState = pendingSendLegacyReinserted(id)
        clearPendingSend(
            id,
            preserveLegacyReinserted = preserveLegacyState,
            preserveLegacyText = preserveLegacyState
        )
    }

    private fun retryAfter(id: String): Long = synchronized(retryAfterLock) {
        pruneExpiredRetryDeadlines(retryAfterByCommand, System.currentTimeMillis())
        maxOf(
            retryAfterByCommand[id] ?: 0L,
            prefs.getLong(internalBrowserProfileStateKey(RETRY_AFTER_PREFIX, browserId) + id, 0L)
        )
    }

    private fun scheduleRetry(id: String) {
        val now = System.currentTimeMillis()
        val until = now + INSERT_RETRY_BACKOFF_MS
        synchronized(retryAfterLock) {
            pruneExpiredRetryDeadlines(retryAfterByCommand, now)
            retryAfterByCommand[id] = until

            // Retry deadlines are persisted per command across all profiles.
            // One app-wide throttle prevents each profile from copying prefs.all.
            val retryPrefix = internalBrowserProfileStateKey(RETRY_AFTER_PREFIX, browserId)
            synchronized(RETRY_DEADLINE_PRUNE_LOCK) {
                val editor = prefs.edit()
                if (shouldPrunePersistedRetryDeadlines(prefs.getLong(RETRY_DEADLINE_PRUNED_AT_KEY, 0L), now)) {
                    expiredRetryDeadlinePreferenceKeys(prefs.all, RETRY_AFTER_PREFIX, now).forEach(editor::remove)
                    editor.putLong(RETRY_DEADLINE_PRUNED_AT_KEY, now)
                }
                editor.putLong(retryPrefix + id, until).apply()
            }
        }
    }

    private fun clearRetry(id: String) = synchronized(retryAfterLock) {
        retryAfterByCommand.remove(id)
        prefs.edit().remove(internalBrowserProfileStateKey(RETRY_AFTER_PREFIX, browserId) + id).apply()
    }

    private fun handledAt(id: String): Long =
        prefs.getLong(internalBrowserProfileStateKey(HANDLED_AT_PREFIX, browserId) + id, 0L)

    private fun inFlightAt(id: String): Long? =
        persistedInFlightTimestamp(
            prefs.getString(internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId), "").orEmpty(),
            id
        )

    private fun isHandled(id: String): Boolean = synchronized(HANDLED_LOCK) {
        persistedCommandIdListContains(
            prefs.getString(internalBrowserProfileStateKey(HANDLED_IDS_KEY, browserId), "").orEmpty(),
            id
        )
    }

    private fun isInFlight(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val now = System.currentTimeMillis()
        persistedInFlightTimestamp(
            prefs.getString(internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId), "").orEmpty(),
            id
        )?.let { now - it < IN_FLIGHT_TTL_MS } == true
    }

    private fun isHandledOrInFlight(id: String): Boolean =
        isHandled(id) || isInFlight(id)

    private fun reserve(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val handled = readIds(internalBrowserProfileStateKey(HANDLED_IDS_KEY, browserId))
        val now = System.currentTimeMillis()
        val inFlight = readInFlight().filterValues { now - it < IN_FLIGHT_TTL_MS }.toMutableMap()
        if (id in handled || id in inFlight) {
            prefs.edit().putString(
                internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId),
                inFlight.entries.joinToString("\n") { "${it.key}|${it.value}" }
            ).apply()
            false
        } else {
            inFlight[id] = now
            prefs.edit().putString(
                internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId),
                inFlight.entries.toList().takeLast(MAX_REMEMBERED_IDS)
                    .joinToString("\n") { "${it.key}|${it.value}" }
            ).apply()
            true
        }
    }

    private fun finishAttempt(id: String, succeeded: Boolean) = synchronized(HANDLED_LOCK) {
        val completedAt = System.currentTimeMillis()
        val inFlight = readInFlight().filterKeys { it != id }
        val handled = readIds(internalBrowserProfileStateKey(HANDLED_IDS_KEY, browserId)).toMutableList()
        if (succeeded && id !in handled) {
            handled.add(id)
            prefs.edit()
                .putLong(internalBrowserProfileStateKey(HANDLED_AT_PREFIX, browserId) + id, completedAt)
                .apply()
            record("COMMAND_STATE", "UUID=$id · state=in_flight_to_handled · outcome=success · handled_at_ms=$completedAt · profile=$browserId")
        }
        if (succeeded) {
            clearRetry(id)
            clearDeferredMaintenanceCommand(id)
        } else {
            record("COMMAND_STATE", "UUID=$id · state=in_flight_to_retry · outcome=not_confirmed · retry_at_ms=${completedAt + INSERT_RETRY_BACKOFF_MS} · profile=$browserId")
            // Every failed attempt gets the same persistent backoff. This covers
            // ambiguous composer/Send lookups as well as stale DOM selectors, so
            // one visible UUID cannot monopolize every 1.5-second monitor poll.
            scheduleRetry(id)
            record("RETRY", "Failed internal-browser attempt paused for ${INSERT_RETRY_BACKOFF_MS / 1000}s · UUID=$id")
        }
        val retainedHandledIds = handled.takeLast(MAX_REMEMBERED_IDS)
        val handledAtPrunedAtKey = internalBrowserProfileStateKey(HANDLED_AT_PRUNED_AT_PREFIX, browserId)
        val handledAtPrefix = internalBrowserProfileStateKey(HANDLED_AT_PREFIX, browserId)
        val editor = prefs.edit()
        if (succeeded && shouldPrunePersistedHandledAtTimestamps(
                prefs.getLong(handledAtPrunedAtKey, 0L),
                completedAt
            )) {
            staleHandledAtPreferenceKeys(
                prefs.all,
                handledAtPrefix,
                retainedHandledIds.toHashSet()
            ).forEach(editor::remove)
            editor.putLong(handledAtPrunedAtKey, completedAt)
        }
        editor
            .putString(
                internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId),
                inFlight.entries.joinToString("\n") { "${it.key}|${it.value}" }
            )
            .putString(internalBrowserProfileStateKey(HANDLED_IDS_KEY, browserId), retainedHandledIds.joinToString("\n"))
            .apply()
        if (succeeded) {
            queuedContextCommands.removeAll { it.id == id }
            if (contextRecoveryNeedsCompaction && queuedContextCommands.isEmpty()) {
                compactProfileUuidStorageAfterNewChat(id)
                contextRecoveryNeedsCompaction = false
            }
        }
    }

    private fun notifyOwnerOnce(id: String, message: String) {
        val alreadyNotified = synchronized(HANDLED_LOCK) {
            id in readIds(internalBrowserProfileStateKey(NOTIFIED_IDS_KEY, browserId))
        }
        if (alreadyNotified) return
        // Notification IDs are stable, so a process restart between notify and
        // persistence replaces the same notification rather than duplicating it.
        notifyOwner(id, message)
        markNotified(id)
    }

    private fun markNotified(id: String): Boolean = synchronized(HANDLED_LOCK) {
        val notified = readIds(internalBrowserProfileStateKey(NOTIFIED_IDS_KEY, browserId))
        if (id in notified) false else {
            prefs.edit().putString(
                internalBrowserProfileStateKey(NOTIFIED_IDS_KEY, browserId),
                (notified + id).takeLast(MAX_REMEMBERED_IDS).joinToString("\n")
            ).apply()
            true
        }
    }

    private fun compactProfileUuidStorageAfterNewChat(keepId: String) = synchronized(HANDLED_LOCK) {
        val handledKey = internalBrowserProfileStateKey(HANDLED_IDS_KEY, browserId)
        val notifiedKey = internalBrowserProfileStateKey(NOTIFIED_IDS_KEY, browserId)
        val inFlightKey = internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId)
        val pendingSendIdsKey = internalBrowserProfileStateKey(PENDING_SEND_IDS_KEY, browserId)

        val handled = readIds(handledKey).filter { it == keepId }
        val notified = readIds(notifiedKey).filter { it == keepId }
        val inFlight = readInFlight().filterKeys { it == keepId }
        val pendingSendIds = readIds(pendingSendIdsKey).filter { it == keepId }

        val profilePrefixes = listOf(
            HANDLED_AT_PREFIX,
            RETRY_AFTER_PREFIX,
            PENDING_SEND_URL_PREFIX,
            PENDING_SEND_TEXT_PREFIX,
            PENDING_SEND_CONTEXT_RECOVERY_PREFIX,
            PENDING_SEND_CLICKED_PREFIX,
            PENDING_SEND_INSERTION_VERIFIED_PREFIX,
            PENDING_SEND_LEGACY_REINSERTED_PREFIX,
            CONTEXT_REPLAY_STARTED_PREFIX,
            CONTEXT_REPLAY_TEXT_PREFIX
        ).map { internalBrowserProfileStateKey(it, browserId) }

        synchronized(retryAfterLock) {
            val editor = prefs.edit()
                .putString(handledKey, handled.joinToString("\n"))
                .putString(notifiedKey, notified.joinToString("\n"))
                .putString(inFlightKey, inFlight.entries.joinToString("\n") { "${it.key}|${it.value}" })
                .putString(pendingSendIdsKey, pendingSendIds.joinToString("\n"))

            prefs.all.keys
                .filter { key -> profilePrefixes.any { prefix -> key.startsWith(prefix) && key.removePrefix(prefix) != keepId } }
                .forEach(editor::remove)
            editor.apply()

            retryAfterByCommand.keys.retainAll(setOf(keepId))
        }
        record(
            "UUID_STORAGE",
            "Confirmed new chat for profile=$browserId; removed historical UUID state and retained only the active UUID=$keepId"
        )
    }

    private fun readIds(key: String): List<String> =
        parsePersistedCommandIds(prefs.getString(key, "").orEmpty())

    private fun readInFlight(): Map<String, Long> =
        prefs.getString(internalBrowserProfileStateKey(IN_FLIGHT_IDS_KEY, browserId), "").orEmpty()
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
        const val QUEUED_MESSAGE_PREF_PREFIX = "workspace_queued_message_"
        const val DEFERRED_MAINTENANCE_COMMANDS_KEY = "internal_browser_deferred_maintenance_commands"
        const val CONTEXT_REPLAY_STARTED_PREFIX = "internal_browser_context_replay_started_"
        const val CONTEXT_REPLAY_TEXT_PREFIX = "internal_browser_context_replay_text_"
        const val CONTEXT_REPLAY_RETRY_ATTEMPTS = 2
        const val POLL_INTERVAL_MS = 1_500L
        const val MAX_POLL_INTERVAL_MS = 5_000L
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
        const val HANDLED_AT_PREFIX = "internal_browser_handled_at_"
        const val HANDLED_AT_PRUNED_AT_PREFIX = "internal_browser_handled_at_pruned_at"
        const val NOTIFIED_IDS_KEY = "internal_browser_notified_ids"
        const val IN_FLIGHT_IDS_KEY = "internal_browser_in_flight_ids"
        const val PENDING_SEND_IDS_KEY = "internal_browser_pending_send_ids"
        const val PENDING_SEND_URL_PREFIX = "internal_browser_pending_send_url_"
        const val PENDING_SEND_TEXT_PREFIX = "internal_browser_pending_send_text_"
        const val PENDING_SEND_CONTEXT_RECOVERY_PREFIX = "internal_browser_pending_send_context_recovery_"
        const val PENDING_SEND_CLICKED_PREFIX = "internal_browser_pending_send_clicked_"
        const val PENDING_SEND_INSERTION_VERIFIED_PREFIX = "internal_browser_pending_send_insertion_verified_"
        const val PENDING_SEND_LEGACY_REINSERTED_PREFIX = "internal_browser_pending_send_legacy_reinserted_"
        const val SEND_VERIFY_DELAY_MS = 600L
        const val SEND_VERIFY_ATTEMPTS = 10
        const val RETRY_AFTER_PREFIX = "internal_browser_retry_after_"
        const val RETRY_DEADLINE_PRUNED_AT_KEY = "internal_browser_retry_deadline_pruned_at"
        const val IN_FLIGHT_TTL_MS = 30_000L
        val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
        val RETRY_DEADLINE_PRUNE_LOCK = Any()
        val HANDLED_LOCK = Any()
    }
}
 
/**
 * Appends one diagnostic entry while retaining the same line filtering and
 * takeLast semantics as the former lineSequence/list implementation.
 *
 * Existing lines are tracked as ranges into the stored String, avoiding a
 * temporary String and List for every retained event. The appended entry is
 * intentionally treated as one entry even if its detail contains newlines,
 * matching the previous (existing + entry).takeLast(...).joinToString(...) flow.
 */
internal fun appendBoundedDiagnosticEvent(
    existing: String,
    appendedEntry: String,
    maxEntries: Int
): String {
    require(maxEntries >= 0) { "maxEntries must not be negative" }
    if (maxEntries == 0) return ""

    val capacity = maxEntries - 1
    val ranges = IntArray(capacity * 2)
    var retainedCount = 0
    var oldestSlot = 0

    fun retainNonBlankLine(start: Int, end: Int) {
        var nonBlank = false
        for (index in start until end) {
            if (!existing[index].isWhitespace()) {
                nonBlank = true
                break
            }
        }
        if (!nonBlank || capacity == 0) return

        val slot = if (retainedCount < capacity) {
            val available = (oldestSlot + retainedCount) % capacity
            retainedCount++
            available
        } else {
            val replaced = oldestSlot
            oldestSlot = (oldestSlot + 1) % capacity
            replaced
        }
        ranges[slot * 2] = start
        ranges[slot * 2 + 1] = end
    }

    var lineStart = 0
    var index = 0
    while (index < existing.length) {
        val character = existing[index]
        if (character == '\n' || character == '\r') {
            retainNonBlankLine(lineStart, index)
            if (character == '\r' && index + 1 < existing.length && existing[index + 1] == '\n') {
                index++
            }
            lineStart = index + 1
        }
        index++
    }
    retainNonBlankLine(lineStart, existing.length)

    val output = StringBuilder()
    for (offset in 0 until retainedCount) {
        if (offset > 0) output.append('\n')
        val slot = (oldestSlot + offset) % capacity
        output.append(existing, ranges[slot * 2], ranges[slot * 2 + 1])
    }
    if (retainedCount > 0) output.append('\n')
    output.append(appendedEntry)
    return output.toString()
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
        synchronized(this) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(STATUS_PREFIX + browserId, status)
                .putLong(STATUS_TIME_PREFIX + browserId, System.currentTimeMillis())
                .apply()
        }
    }

    fun readStatus(context: Context, browserId: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(STATUS_PREFIX + browserId, null)

    fun record(context: Context, browserId: String, stage: String, detail: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = EVENTS_PREFIX + browserId
        val stamp = java.text.DateFormat.getTimeInstance().format(java.util.Date())
        synchronized(this) {
            val next = appendBoundedDiagnosticEvent(
                prefs.getString(key, "").orEmpty(),
                "$stamp | $stage | $detail",
                MAX_EVENTS
            )
            prefs.edit().putString(key, next).apply()
        }
    }

    fun read(context: Context, browserId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(EVENTS_PREFIX + browserId, "").orEmpty()

    fun clear(context: Context, browserId: String) {
        synchronized(this) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(EVENTS_PREFIX + browserId).apply()
        }
    }

    /** Removes all persisted diagnostics for a profile being explicitly deleted. */
    fun clearProfile(context: Context, browserId: String) {
        synchronized(this) {
            val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            internalBrowserDiagnosticPreferenceKeys(browserId).forEach { key -> editor.remove(key) }
            editor.apply()
        }
    }
}