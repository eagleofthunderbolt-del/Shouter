package com.shouter.app

import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class BrowserControl(
    val tag: String,
    val role: String,
    val label: String,
    val placeholder: String,
    val value: String,
    val valueReadable: Boolean = false,
    val type: String,
    val selector: String,
    val enabled: Boolean,
    val editable: Boolean,
    val contentEditable: Boolean,
    val href: String,
    val top: Double,
    val inContextPanel: Boolean,
    val ariaLabel: String = "",
    val title: String = "",
    val id: String = "",
    val name: String = "",
    val dataTestId: String = "",
    val tagName: String = tag,
    val inputType: String = type,
    val contenteditableAttribute: String = "",
    val composerRootSelector: String = "",
    val submissionScopeSelector: String = "",
    val isSendControl: Boolean = false,
    val isVisible: Boolean = false,
    val submissionScopeKind: String = ""
)

internal data class BrowserPageModel(
    val title: String,
    val url: String,
    val visibleText: String,
    val controls: List<BrowserControl>,
    val contextDebug: String,
    val documentReadyState: String,
    val pageBusy: Boolean,
    val composerAudit: String,
    val documentIdentity: String = ""
)

/**
 * The internal browser's native automation surface.
 *
 * It reads and operates on the page DOM through WebView.evaluateJavascript.
 * It deliberately does not register an Android accessibility service or expose
 * a JavaScript-to-native interface to website code.
 */
internal object BrowserAutomationEngine {
    private val snapshotScript = """
        (function() {
          const documentIdentity = (() => {
            const key = '__shouterDocumentIdentity';
            if (!Object.prototype.hasOwnProperty.call(window, key)) {
              const bytes = new Uint8Array(16);
              if (window.crypto && window.crypto.getRandomValues) {
                window.crypto.getRandomValues(bytes);
              } else {
                for (let index = 0; index < bytes.length; index++) bytes[index] = Math.floor(Math.random() * 256);
              }
              Object.defineProperty(window, key, {
                value: Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join(''),
                configurable: false, enumerable: false, writable: false
              });
            }
            return window[key];
          })();
          const visible = (el) => {
            if (!el || !el.isConnected) return false;
            const style = window.getComputedStyle(el);
            const rect = el.getBoundingClientRect();
            return style.display !== 'none' && style.visibility !== 'hidden' &&
              Number(style.opacity || 1) > 0 && rect.width > 0 && rect.height > 0;
          };
          const selectorFor = (el) => {
            if (el.id) return '#' + CSS.escape(el.id);
            const parts = [];
            let node = el;
            while (node && node.nodeType === 1 && node !== document.body && parts.length < 8) {
              let part = node.tagName.toLowerCase();
              const sameTag = Array.from(node.parentElement ? node.parentElement.children : [])
                .filter(sibling => sibling.tagName === node.tagName);
              if (sameTag.length > 1) part += ':nth-of-type(' + (sameTag.indexOf(node) + 1) + ')';
              parts.unshift(part);
              node = node.parentElement;
            }
            return parts.join(' > ');
          };
          const selectorList = 'button,[role="button"],[role="menuitem"],[role="link"],a,[tabindex]:not([tabindex="-1"]),[onclick],input,textarea,select,[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"],[aria-label*="new chat" i],[title*="new chat" i],[data-testid*="new-chat" i]';
          const isNewChatCandidate = (el) => {
            const label = [
              el.getAttribute('aria-label'), el.getAttribute('title'),
              el.getAttribute('data-testid'), el.innerText, el.textContent
            ].filter(Boolean).join(' ').toLowerCase().replace(/[^a-z0-9]+/g, ' ');
            return /new chat/.test(label);
          };
          // querySelectorAll returns unique elements in document order. Retain only
          // enough references to produce the first 320 controls after New Chat priority.
          // Continue evaluating every visible candidate so priority classification is
          // unchanged, but avoid materializing every control and multiple full arrays.
          const collectControlCandidates = (elements, isVisible, isNewChatCandidate) => {
            const prioritized = [];
            const ordinary = [];
            for (let index = 0; index < elements.length; index++) {
              const element = elements[index];
              if (!isVisible(element)) continue;
              if (isNewChatCandidate(element)) {
                if (prioritized.length < 320) {
                  prioritized.push(element);
                  if (prioritized.length === 320) ordinary.length = 0;
                }
              } else if (prioritized.length < 320 && ordinary.length < 320) {
                ordinary.push(element);
              }
            }
            return prioritized.concat(ordinary.slice(0, Math.max(0, 320 - prioritized.length)));
          };
          const candidates = collectControlCandidates(
            document.querySelectorAll(selectorList), visible, isNewChatCandidate
          );
          const normalizedControlLabel = (el) => {
            // Keep every available label source. An aria-label such as "Continue"
            // must not hide visible button text or a useful test id.
            const raw = [
              el.getAttribute('aria-label'), el.getAttribute('title'),
              el.innerText, el.value, el.textContent, el.getAttribute('data-testid')
            ].filter(Boolean).join(' ');
            return raw.toLowerCase().replace(/[^a-z0-9]+/g, ' ').replace(/\s+/g, ' ').trim();
          };
          const contextPanelFor = (el) => {
            // Only count New Chat controls inside the actual context notice
            // container. A page-level ancestor may contain both the notice and
            // the global header, which must not be mistaken for a panel action.
            const ownLabel = normalizedControlLabel(el);
            if (!/new chat/.test(ownLabel)) return false;
            let node = el.parentElement;
            for (let depth = 0; node && node !== document.body && depth < 8; depth++, node = node.parentElement) {
              if (!node.matches('aside,[role="alert"],[role="status"]')) continue;
              const text = (node.innerText || node.textContent || '').toLowerCase().replace(/\s+/g, ' ');
              const isContextNotice =
                /context window|maximum context|maximum length|conversation.{0,35}(too long|limit)|chat.{0,25}(too long|limit)|start a new chat|new chat to continue|continue.{0,20}new chat|keep talking by starting/.test(text);
              return isContextNotice && text.length <= 1800;
            }
            return false;
          };
          const logicalComposerRoot = (candidate) => {
            if (candidate.tagName === 'INPUT' || candidate.tagName === 'TEXTAREA') return candidate;
            let root = candidate;
            let ancestor = candidate.parentElement;
            while (ancestor && ancestor !== document.body) {
              if (ancestor.matches('[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]')) root = ancestor;
              ancestor = ancestor.parentElement;
            }
            return root;
          };
          const stableComposerIdentity = (candidate) => {
            const fields = [candidate.getAttribute('aria-label'), candidate.getAttribute('placeholder'),
              candidate.getAttribute('title'), candidate.id, candidate.getAttribute('name'),
              candidate.getAttribute('data-testid')].filter(Boolean).join(' ').toLowerCase();
            const identifiers = [candidate.id, candidate.getAttribute('name'), candidate.getAttribute('data-testid')]
              .filter(Boolean).join(' ').toLowerCase();
            const tag = candidate.tagName;
            const inputType = (candidate.getAttribute('type') || '').toLowerCase();
            const contenteditable = (candidate.getAttribute('contenteditable') || '').toLowerCase();
            const role = (candidate.getAttribute('role') || '').toLowerCase();
            const supportedEditable = contenteditable === 'true' || contenteditable === 'plaintext-only' ||
              candidate.isContentEditable || role === 'textbox' || tag === 'TEXTAREA' ||
              (tag === 'INPUT' && (!inputType || inputType === 'text'));
            if (!supportedEditable || role === 'searchbox' || (tag === 'INPUT' && inputType === 'search')) return false;
            if (/(^|[^a-z0-9])search([^a-z0-9]|$)/.test(fields)) return false;
            return /(^|[^a-z0-9])(message|prompt|reply|ask|chat)([^a-z0-9]|$)/.test(fields) ||
              /(^|[-_])(composer|chat-input|message-input|prompt-input)([-_]|$)/.test(identifiers);
          };
          const composerRoots = Array.from(document.querySelectorAll(
            'textarea,input,[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]'
          )).map(logicalComposerRoot).filter((root, index, roots) =>
            visible(root) && stableComposerIdentity(root) && roots.indexOf(root) === index);
          const sendControls = Array.from(document.querySelectorAll('button,[role="button"]')).filter(button => {
            if (!visible(button) || button.disabled || button.getAttribute('aria-disabled') === 'true') return false;
            const accessibleSignals = [
              button.getAttribute('aria-label'), button.getAttribute('title'),
              button.innerText, button.textContent
            ].filter(Boolean).map(value => value.trim().toLowerCase());
            const stableSignals = [
              button.id, button.getAttribute('name'), button.getAttribute('data-testid')
            ].filter(Boolean).map(value => value.trim().toLowerCase());
            const stopOrCancel = accessibleSignals.some(value =>
              /(^|[^a-z0-9])(stop|cancel)([^a-z0-9]|$)/.test(value));
            if (stopOrCancel) return false;
            const isSendLabel = accessibleSignals.some(value =>
              ['send', 'send message', 'send prompt', 'submit'].includes(value));
            const hasSendIdentity = stableSignals.some(value =>
              /(^|[^a-z0-9])(send|submit)([^a-z0-9]|$)/.test(value));
            return isSendLabel || hasSendIdentity ||
              (button.getAttribute('type') || '').toLowerCase() === 'submit';
          });
          // Associate a composer and its Send control only when their nearest
          // common ancestor contains exactly one of each. Page-wide uniqueness
          // and vertical proximity are deliberately insufficient.
          const submissionScopeFor = (target) => {
            const resolveForm = (form) => {
              if (!form || form === document.body || form.tagName !== 'FORM') return null;
              const composers = composerRoots.filter(root => form.contains(root) || root.form === form);
              const sends = sendControls.filter(button => form.contains(button) || button.form === form);
              if (composers.length === 1 && sends.length === 1) {
                return { selector: selectorFor(form), kind: 'form' };
              }
              return null;
            };
            // Form-associated controls can live outside the form subtree.
            // Respect their actual .form owner instead of common ancestry.
            const associatedForm = target.form || (target.closest ? target.closest('form') : null);
            const ownedFormScope = resolveForm(associatedForm);
            if (ownedFormScope) return ownedFormScope;

            let node = target;
            while (node && node !== document.body) {
              if (node.tagName === 'FORM') {
                const formScope = resolveForm(node);
                if (formScope) return formScope;
              }
              const ariaLabel = (node.getAttribute('aria-label') || '').toLowerCase();
              // A matching id/testid alone can describe a broad wrapper that
              // also contains an unrelated sibling Send button. Require an
              // explicit accessible group relationship for non-form scopes.
              const isComposerContainer =
                node.getAttribute('role') === 'group' &&
                /(?:message|chat)\\s+composer|composer/.test(ariaLabel);
              if (isComposerContainer) {
                const composers = composerRoots.filter(root => node.contains(root));
                const sends = sendControls.filter(button => node.contains(button));
                if (composers.length === 1 && sends.length === 1) {
                  return { selector: selectorFor(node), kind: 'composer-container' };
                }
                // Do not climb to a broader labelled wrapper when the nearest
                // explicit composer boundary does not own both controls.
                return { selector: '', kind: '' };
              }
              node = node.parentElement;
            }
            return { selector: '', kind: '' };
          };
          const controls = candidates.map(el => {
            const editable = el.isContentEditable || el.getAttribute('contenteditable') === 'plaintext-only' ||
              el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.getAttribute('role') === 'textbox';
            // Collapse nested contenteditable/textbox descendants to their outer
            // logical host. Native INPUT/TEXTAREA controls remain their own host.
            let composerRoot = el;
            if (editable && el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') {
              let ancestor = el.parentElement;
              while (ancestor && ancestor !== document.body) {
                if (ancestor.matches('[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]')) {
                  composerRoot = ancestor;
                }
                ancestor = ancestor.parentElement;
              }
            }
            const identity = editable ? composerRoot : el;
            const submissionScope = submissionScopeFor(identity);
            return {
              tag: identity.tagName.toLowerCase(),
              tagName: identity.tagName.toLowerCase(),
              role: identity.getAttribute('role') || '',
              ariaLabel: identity.getAttribute('aria-label') || '',
              title: identity.getAttribute('title') || '',
              id: identity.id || '',
              name: identity.getAttribute('name') || '',
              dataTestId: identity.getAttribute('data-testid') || '',
              inputType: identity.getAttribute('type') || '',
              contenteditableAttribute: identity.getAttribute('contenteditable') || '',
              composerRootSelector: editable ? selectorFor(composerRoot) : '',
              submissionScopeSelector: submissionScope.selector,
              submissionScopeKind: submissionScope.kind,
              isSendControl: sendControls.includes(el),
              // Human-facing label is retained for diagnostics and button matching only.
              label: [el.getAttribute('aria-label'), el.getAttribute('title'),
                el.innerText, el.value, el.textContent, el.getAttribute('data-testid')]
                .filter(Boolean).join(' ').trim().slice(0, 220),
              placeholder: identity.getAttribute('placeholder') || '',
              valueReadable: typeof identity.value === 'string' ||
                ((identity.isContentEditable || identity.getAttribute('contenteditable') === 'plaintext-only' ||
                  identity.getAttribute('role') === 'textbox') && typeof identity.innerText === 'string'),
              value: (typeof identity.value === 'string' ? identity.value :
                ((identity.isContentEditable || identity.getAttribute('contenteditable') === 'plaintext-only' ||
                  identity.getAttribute('role') === 'textbox') && typeof identity.innerText === 'string'
                  ? identity.innerText : '')).trim().slice(0, 4000),
              type: identity.getAttribute('type') || '',
              selector: selectorFor(identity),
              enabled: !identity.disabled && identity.getAttribute('aria-disabled') !== 'true',
              isVisible: visible(identity),
              editable: identity.isContentEditable || identity.getAttribute('contenteditable') === 'plaintext-only' ||
                identity.tagName === 'INPUT' || identity.tagName === 'TEXTAREA' || identity.getAttribute('role') === 'textbox',
              contentEditable: identity.isContentEditable || identity.getAttribute('contenteditable') === 'plaintext-only',
              href: el.href || '',
              top: el.getBoundingClientRect().top,
              inContextPanel: contextPanelFor(el)
            };
          });
          // Capture composer candidates independently of the visible-control list.
          // Hidden and zero-sized candidates matter when a conversation is still rendering.
          const composerAudit = (() => {
            const selector = 'textarea,input,[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]';
            const nodes = Array.from(document.querySelectorAll(selector)).slice(0, 20);
            const rows = nodes.map((el, index) => {
              const style = window.getComputedStyle(el);
              const rect = el.getBoundingClientRect();
              const label = [el.getAttribute('aria-label'), el.getAttribute('placeholder'),
                el.getAttribute('title'), el.getAttribute('data-testid')]
                .filter(Boolean).join(' ').replace(/\s+/g, ' ').trim().slice(0, 120);
              const visible = !!el.isConnected && style.display !== 'none' &&
                style.visibility !== 'hidden' && Number(style.opacity || 1) > 0 &&
                rect.width > 0 && rect.height > 0;
              return 'CANDIDATE index=' + index + ' tag=' + el.tagName.toLowerCase() +
                ' role=' + (el.getAttribute('role') || '') +
                ' label=' + label + ' contenteditable=' + (el.getAttribute('contenteditable') || '') +
                ' connected=' + !!el.isConnected + ' visible=' + visible +
                ' rect=' + [Math.round(rect.x), Math.round(rect.y), Math.round(rect.width), Math.round(rect.height)].join(',') +
                ' disabled=' + (!!el.disabled || el.getAttribute('aria-disabled') === 'true') +
                ' selector=' + selectorFor(el);
            });
            return ['composer_candidate_count=' + nodes.length,
              'document_ready_state=' + document.readyState,
              'document_visibility=' + document.visibilityState,
              'aria_busy_count=' + document.querySelectorAll('[aria-busy="true"]').length,
              'visible_aria_busy_count=' + Array.from(document.querySelectorAll('[aria-busy="true"]')).filter(visible).length,
              ...rows].join('\n').slice(0, 3600);
          })();
          const documentReadyState = document.readyState || 'unknown';
          // Diagnostic only. Composer readiness, not page-wide activity, gates insertion.
          const pageBusy = document.readyState !== 'complete' ||
            document.querySelectorAll('[aria-busy="true"]').length > 0;
          // Capture evidence around the actual context-limit notice. This is
          // diagnostic-only: it never clicks or changes page elements.
          const fullBodyText = document.body && document.body.innerText || '';
          const bodyText = fullBodyText.slice(0, 16000);
          // Commands are appended to the end of AI responses. Keep scanning the
          // full loaded body, but retain only lines that actually contain a marker.
          // The previous split/filter path allocated an array and a string per line
          // across the entire conversation on every recurring snapshot poll.
          const commandLinesBeyondVisiblePrefix = (fullText, visiblePrefix) => {
            const visibleCommandLines = new Set();
            const collectCommandLines = (text, onLine) => {
              const markerPattern = /\/\/Shouter-/ig;
              let previousLineStart = -1;
              let match;
              while ((match = markerPattern.exec(text)) !== null) {
                const lineStart = text.lastIndexOf('\n', match.index - 1) + 1;
                if (lineStart === previousLineStart) continue;
                previousLineStart = lineStart;
                const newlineIndex = text.indexOf('\n', match.index);
                const hasNewline = newlineIndex !== -1;
                const lineEnd = hasNewline ? newlineIndex : text.length;
                let line = text.slice(lineStart, lineEnd);
                // split(/\r?\n/) strips CR only when an LF delimiter follows it.
                if (hasNewline && line.endsWith('\r')) line = line.slice(0, -1);
                onLine(line);
              }
            };
            collectCommandLines(visiblePrefix, line => visibleCommandLines.add(line));
            const commands = [];
            collectCommandLines(fullText, line => {
              if (!visibleCommandLines.has(line)) commands.push(line);
            });
            return commands;
          };
          const commandLines = commandLinesBeyondVisiblePrefix(fullBodyText, bodyText);
          const commandScanText = commandLines.join('\n');
          const scanText = commandScanText ? bodyText + '\n' + commandScanText : bodyText;
          // Keep the routine snapshot cheap. The old implementation walked every
          // visible node in the entire page on every 1.5-second monitor poll.
          // Context diagnostics only need the semantic alert containers that the
          // context-panel selector itself accepts.
          const contextDebug = (() => {
            const phrase = /context window|maximum context|maximum length|conversation.{0,35}(too long|limit)|chat.{0,25}(too long|limit)|start a new chat|context.{0,25}(full|exceeded)/i;
            const notice = Array.from(document.querySelectorAll('aside,[role="alert"],[role="status"]'))
              .filter(visible)
              .map(el => ({ el, text: (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim() }))
              .filter(x => x.text.length >= 12 && x.text.length <= 1800 && phrase.test(x.text))
              .sort((a, b) => a.text.length - b.text.length)[0];
            if (!notice) return 'context_notice_element=not_found';
            const lines = ['NOTICE text=' + notice.text.slice(0, 180)];
            let root = notice.el;
            for (let depth = 0; root && root !== document.body && depth < 5; depth++, root = root.parentElement) {
              lines.push('ANCESTOR depth=' + depth + ' tag=' + root.tagName.toLowerCase() +
                ' role=' + (root.getAttribute('role') || '') +
                ' class=' + String(root.className || '').slice(0, 100) +
                ' testid=' + (root.getAttribute('data-testid') || ''));
              const actions = Array.from(root.querySelectorAll(
                'button,a,[role],[tabindex],[onclick],input,svg'
              )).filter(visible).slice(0, 35);
              for (const el of actions) {
                const label = [
                  el.getAttribute('aria-label'), el.getAttribute('title'),
                  el.innerText, el.value, el.textContent
                ].filter(Boolean).join(' ').replace(/\s+/g, ' ').trim().slice(0, 120);
                const r = el.getBoundingClientRect();
                lines.push('ACTION tag=' + el.tagName.toLowerCase() +
                  ' role=' + (el.getAttribute('role') || '') +
                  ' type=' + (el.getAttribute('type') || '') +
                  ' disabled=' + (!!el.disabled || el.getAttribute('aria-disabled') === 'true') +
                  ' tabindex=' + (el.getAttribute('tabindex') || '') +
                  ' onclick=' + el.hasAttribute('onclick') +
                  ' aria=' + (el.getAttribute('aria-label') || '').slice(0, 80) +
                  ' title=' + (el.getAttribute('title') || '').slice(0, 80) +
                  ' testid=' + (el.getAttribute('data-testid') || '').slice(0, 80) +
                  ' text=' + label +
                  ' selector=' + selectorFor(el) +
                  ' rect=' + [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)].join(','));
              }
            }
            return lines.join('\n').slice(0, 6500);
          })();
          return {
            title: document.title || '',
            url: location.href,
            visibleText: scanText,
            controls: controls,
            contextDebug: contextDebug,
            documentReadyState: documentReadyState,
            pageBusy: pageBusy,
            composerAudit: composerAudit,
            documentIdentity: documentIdentity
          };
        })()
    """.trimIndent()

    private fun evaluateJavascriptSafely(
        webView: WebView,
        script: String,
        callback: (String?) -> Unit
    ) {
        deliverWebViewEvaluation(
            evaluate = { resultCallback ->
                webView.evaluateJavascript(script) { raw -> resultCallback(raw) }
            },
            callback = callback
        )
    }

    fun inspect(webView: WebView, callback: (BrowserPageModel?) -> Unit) {
        evaluateJavascriptSafely(webView, snapshotScript) { raw ->
            callback(parseSnapshot(raw))
        }
    }

    fun clickContextNewChat(webView: WebView, callback: (Boolean) -> Unit) {
        // Re-inspect immediately before acting so a stale Understand snapshot
        // cannot redirect the click to ChatGPT's global New Conversation control.
        inspect(webView) { page ->
            val contextActions = page?.controls.orEmpty().filter { control ->
                val label = listOf(control.label, control.placeholder)
                    .filter { it.isNotBlank() }.joinToString(" ")
                    .lowercase().replace(Regex("[^a-z0-9]+"), " ").replace(Regex("\\s+"), " ").trim()
                control.inContextPanel &&
                    label.contains("new chat") &&
                    control.enabled
            }
            val contextAction = contextActions.singleOrNull()
            if (contextAction == null) callback(false)
            else click(webView, contextAction.selector, callback = callback)
        }
    }

    fun click(
        webView: WebView,
        selector: String,
        expectedDocumentIdentity: String? = null,
        callback: (Boolean) -> Unit
    ) {
        val quoted = JSONObject.quote(selector)
        val script = """
            (function() {
              const matches = Array.from(document.querySelectorAll($quoted));
              const el = matches.find(candidate => {
                if (!candidate.isConnected || candidate.disabled ||
                    candidate.getAttribute('aria-disabled') === 'true') return false;
                const style = window.getComputedStyle(candidate);
                const rect = candidate.getBoundingClientRect();
                return style.display !== 'none' && style.visibility !== 'hidden' &&
                  Number(style.opacity || 1) > 0 && rect.width > 0 && rect.height > 0;
              });
              if (!el) return false;
              el.click();
              return true;
            })()
        """.trimIndent()
        val guardedScript = expectedDocumentIdentity?.let { expected ->
            script.replace(
                "const matches = Array.from(document.querySelectorAll($quoted));",
                "if (window.__shouterDocumentIdentity !== ${JSONObject.quote(expected)}) return false;\nconst matches = Array.from(document.querySelectorAll($quoted));"
            )
        } ?: script
        evaluateJavascriptSafely(webView, guardedScript) { callback(it == "true") }
    }

    data class TextEntryResult(
        val inserted: Boolean,
        val reason: String,
        val focusAcquired: Boolean? = null
    )

    internal fun parseTextEntryResult(raw: String?): TextEntryResult {
        // evaluateJavascript returns a JSON-encoded string. Reject null, undefined,
        // bare tokens, and malformed values before asking JSONTokener to decode.
        val encoded = raw?.trim()?.takeIf {
            it.length >= 2 && it.first() == '"' && it.last() == '"'
        } ?: return TextEntryResult(
            false,
            when (raw?.trim()) {
                null -> "javascript_callback_null"
                "" -> "javascript_callback_blank"
                "null" -> "javascript_returned_null"
                "undefined" -> "javascript_returned_undefined"
                else -> "javascript_result_not_json_string"
            }
        )
        val status = try {
            JSONTokener(encoded).nextValue() as? String
        } catch (_: Exception) { null }
        if (status == null) return TextEntryResult(false, "javascript_result_invalid_json")
        val fields = status.split('|')
        val outcome = fields.firstOrNull().orEmpty()
        val focusAcquired = fields.firstOrNull { it.startsWith("focus=") }
            ?.substringAfter("=")
            ?.let { it == "1" }
        return if (outcome.startsWith("ok:")) {
            TextEntryResult(true, outcome.removePrefix("ok:"), focusAcquired)
        } else {
            TextEntryResult(
                false,
                outcome.removePrefix("fail:").ifBlank { "javascript_result_empty_status" },
                focusAcquired
            )
        }
    }

    fun enterText(
        webView: WebView,
        selector: String,
        value: String,
        preferVisibleMatch: Boolean = false,
        expectedDocumentIdentity: String? = null,
        callback: (TextEntryResult) -> Unit
    ) {
        val quotedSelector = JSONObject.quote(selector)
        val quotedValue = JSONObject.quote(value)
        val targetResolution = if (preferVisibleMatch) {
            """
              // The selector came from a previous snapshot and can resolve to
              // a different React node after ChatGPT changes composer layout.
              // Resolve the live, visible semantic composer at insertion time.
              const visible = (candidate) => {
                if (!candidate.isConnected || candidate.disabled ||
                    candidate.getAttribute('aria-disabled') === 'true') return false;
                const style = window.getComputedStyle(candidate);
                const rect = candidate.getBoundingClientRect();
                return style.display !== 'none' && style.visibility !== 'hidden' &&
                  Number(style.opacity || 1) > 0 && rect.width > 0 && rect.height > 0;
              };
              let el = null;
              if (location.hostname.toLowerCase() === 'chatgpt.com' || location.hostname.toLowerCase().endsWith('.chatgpt.com')) {
                const editableRootFor = (candidate) => {
                  if (candidate.tagName === 'INPUT' || candidate.tagName === 'TEXTAREA') return candidate;
                  let root = candidate;
                  let ancestor = candidate.parentElement;
                  while (ancestor && ancestor !== document.body) {
                    if (ancestor.matches('[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]')) {
                      root = ancestor;
                    }
                    ancestor = ancestor.parentElement;
                  }
                  return root;
                };
                const stableComposerIdentity = (candidate) => {
                  const fields = [candidate.getAttribute('aria-label'), candidate.getAttribute('placeholder'),
                    candidate.getAttribute('title'), candidate.id, candidate.getAttribute('name'),
                    candidate.getAttribute('data-testid')].filter(Boolean).join(' ').toLowerCase();
                  const identifiers = [candidate.id, candidate.getAttribute('name'), candidate.getAttribute('data-testid')]
                    .filter(Boolean).join(' ').toLowerCase();
                  const inputType = (candidate.getAttribute('type') || '').toLowerCase();
                  const contenteditable = (candidate.getAttribute('contenteditable') || '').toLowerCase();
                  const supportedEditable = contenteditable === 'true' || contenteditable === 'plaintext-only' ||
                    candidate.isContentEditable || candidate.getAttribute('role') === 'textbox' ||
                    candidate.tagName === 'TEXTAREA' ||
                    (candidate.tagName === 'INPUT' && (!inputType || inputType === 'text'));
                  if (!supportedEditable || /(^|[^a-z0-9])search([^a-z0-9]|$)/.test(fields) ||
                      candidate.getAttribute('role') === 'searchbox' ||
                      (candidate.tagName === 'INPUT' && inputType === 'search')) return false;
                  return /(^|[^a-z0-9])(message|prompt|reply|ask|chat)([^a-z0-9]|$)/.test(fields) ||
                    /(^|[-_])(composer|chat-input|message-input|prompt-input)([-_]|$)/.test(identifiers);
                };
                // This script runs in a separate evaluateJavascript call from snapshotScript.
                // Do not call snapshotScript's local selectorFor() here: it is not in scope.
                // DOM object identity also deduplicates nested editable descendants without
                // depending on a generated CSS selector being unique or available.
                const logicalComposers = new Set();
                Array.from(document.querySelectorAll(
                  'textarea,input,[contenteditable="true"],[contenteditable="plaintext-only"],[role="textbox"]'
                )).forEach(candidate => {
                  const root = editableRootFor(candidate);
                  if (!visible(root) || root.disabled || root.getAttribute('aria-disabled') === 'true') return;
                  const editable = root.isContentEditable || root.getAttribute('contenteditable') === 'true' ||
                    root.getAttribute('contenteditable') === 'plaintext-only' || root.getAttribute('role') === 'textbox' ||
                    root.tagName === 'INPUT' || root.tagName === 'TEXTAREA';
                  if (!editable || !stableComposerIdentity(root)) return;
                  logicalComposers.add(root);
                });
                const editableCandidates = Array.from(logicalComposers);
                if (editableCandidates.length !== 1) {
                  return fail(editableCandidates.length === 0
                    ? 'live_composer_not_found'
                    : 'ambiguous_live_composer');
                }
                el = editableCandidates[0];
              } else {
                const matches = Array.from(document.querySelectorAll($quotedSelector));
                if (matches.length === 0) return fail('target_missing_or_stale');
                el = matches.find(visible);
                if (!el) return fail('target_not_visible');
              }
            """.trimIndent()
        } else {
            "const el = document.querySelector($quotedSelector);"
        }
        val script = """
            (function() {
              let stage = 'target_resolution';
              let focusAcquired = false;
              const fail = (reason) => 'fail:' + reason + '|stage=' + stage + '|focus=' + (focusAcquired ? '1' : '0');
              try {
                $targetResolution
              stage = 'target_validation';
              if (!el) return fail('target_missing_or_stale');
              if (el.disabled || el.getAttribute('aria-disabled') === 'true') return fail('target_disabled');
              if (el.getClientRects().length === 0) return fail('target_not_visible');

              const expected = $quotedValue;
              const normalize = (text) => (text || '').replace(/\s+/g, ' ').trim();
              const isTextControl = el.tagName === 'INPUT' || el.tagName === 'TEXTAREA';
              const isEditable = el.isContentEditable ||
                el.getAttribute('contenteditable') === 'true' ||
                el.getAttribute('contenteditable') === 'plaintext-only' ||
                el.getAttribute('role') === 'textbox';
              if (!isTextControl && !isEditable) return fail('unsupported_element');
              stage = 'focus';
              el.focus({ preventScroll: true });
              if (document.activeElement !== el && !el.contains(document.activeElement)) {
                return fail('focus_not_acquired');
              }
              focusAcquired = true;

              if (isTextControl) {
                stage = 'insertion';
                try {
                  const proto = el.tagName === 'TEXTAREA'
                    ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                  const descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (!descriptor || !descriptor.set) return fail('native_value_setter_missing');
                  descriptor.set.call(el, expected);
                  const event = typeof InputEvent === 'function'
                    ? new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: expected })
                    : new Event('input', { bubbles: true });
                  el.dispatchEvent(event);
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  stage = 'verification';
                  return normalize(el.value) === normalize(expected)
                    ? 'ok:native_control|stage=verified|focus=1'
                    : fail('native_value_verification_failed');
                } catch (_) {
                  return fail('native_control_exception');
                }
              }

              stage = 'insertion';
              // Prefer the browser editing command so framework-managed editors
              // receive a real editing operation rather than only a DOM mutation.
              if (!el.isContentEditable) el.setAttribute('contenteditable', 'true');
              try {
                el.focus();
                const selection = window.getSelection();
                const range = document.createRange();
                range.selectNodeContents(el);
                selection.removeAllRanges();
                selection.addRange(range);
                document.execCommand('insertText', false, expected);
              } catch (_) {}

              const readEditableText = () => el.innerText || el.textContent || '';
              if (normalize(readEditableText()) !== normalize(expected)) {
                try {
                  const range = document.createRange();
                  range.selectNodeContents(el);
                  range.deleteContents();
                  range.insertNode(document.createTextNode(expected));
                  const selection = window.getSelection();
                  selection.removeAllRanges();
                  const caret = document.createRange();
                  caret.selectNodeContents(el);
                  caret.collapse(false);
                  selection.addRange(caret);
                } catch (_) {
                  return fail('contenteditable_dom_insertion_failed');
                }
                const inputEvent = typeof InputEvent === 'function'
                  ? new InputEvent('input', {
                      bubbles: true, composed: true, inputType: 'insertText', data: expected
                    })
                  : new Event('input', { bubbles: true, composed: true });
                el.dispatchEvent(inputEvent);
              } else {
                // Some embedded editors listen at a shadow boundary. Preserve
                // inputType/data so framework-managed editors can consume the edit.
                const inputEvent = typeof InputEvent === 'function'
                  ? new InputEvent('input', {
                      bubbles: true, composed: true, inputType: 'insertText', data: expected
                    })
                  : new Event('input', { bubbles: true, composed: true });
                el.dispatchEvent(inputEvent);
              }
              el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
              stage = 'verification';
              return normalize(readEditableText()) === normalize(expected)
                ? 'ok:contenteditable_dom|stage=verified|focus=1'
                : fail('contenteditable_verification_failed');
              } catch (error) {
                const name = error && error.name ? String(error.name).slice(0, 40) : 'Error';
                return fail('javascript_exception_' + name);
              }
            })()
        """.trimIndent()
        val guardedScript = expectedDocumentIdentity?.let { expected ->
            script.replace(
                "const expected = $quotedValue;",
                "if (window.__shouterDocumentIdentity !== ${JSONObject.quote(expected)}) return fail('document_identity_mismatch');\nconst expected = $quotedValue;"
            )
        } ?: script
        evaluateJavascriptSafely(webView, guardedScript) { raw ->
            callback(parseTextEntryResult(raw))
        }
    }

    fun scroll(webView: WebView, deltaY: Int, callback: (Boolean) -> Unit = {}) {
        val script = "window.scrollBy({top:$deltaY,left:0,behavior:'smooth'}); true;"
        evaluateJavascriptSafely(webView, script) { callback(it == "true") }
    }

    private fun parseSnapshot(raw: String?): BrowserPageModel? {
        val root = parseBrowserSnapshotRoot(raw) ?: return null
        return try {
            val array: JSONArray = root.optJSONArray("controls") ?: JSONArray()
            val controls = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    add(
                        BrowserControl(
                            tag = item.optString("tag"),
                            role = item.optString("role"),
                            label = item.optString("label"),
                            ariaLabel = item.optString("ariaLabel"),
                            title = item.optString("title"),
                            id = item.optString("id"),
                            name = item.optString("name"),
                            dataTestId = item.optString("dataTestId"),
                            tagName = item.optString("tagName", item.optString("tag")),
                            inputType = item.optString("inputType", item.optString("type")),
                            contenteditableAttribute = item.optString("contenteditableAttribute"),
                            composerRootSelector = item.optString("composerRootSelector"),
                            submissionScopeSelector = item.optString("submissionScopeSelector"),
                            submissionScopeKind = item.optString("submissionScopeKind"),
                            isSendControl = item.optBoolean("isSendControl", false),
                            isVisible = item.optBoolean("isVisible", false),
                            placeholder = item.optString("placeholder"),
                            value = item.optString("value"),
                            valueReadable = item.optBoolean("valueReadable", false),
                            type = item.optString("type"),
                            selector = item.optString("selector"),
                            enabled = item.optBoolean("enabled", false),
                            editable = item.optBoolean("editable", false),
                            contentEditable = item.optBoolean("contentEditable", false),
                            href = item.optString("href"),
                            top = item.optDouble("top", Double.MAX_VALUE),
                            inContextPanel = item.optBoolean("inContextPanel", false)
                        )
                    )
                }
            }
            BrowserPageModel(
                title = root.optString("title"),
                url = root.optString("url"),
                visibleText = root.optString("visibleText"),
                controls = controls,
                contextDebug = root.optString("contextDebug"),
                documentReadyState = root.optString("documentReadyState", "unknown"),
                pageBusy = root.optBoolean("pageBusy", false),
                composerAudit = root.optString("composerAudit"),
                documentIdentity = root.optString("documentIdentity")
            )
        } catch (_: Exception) {
            null
        }
    }
}
