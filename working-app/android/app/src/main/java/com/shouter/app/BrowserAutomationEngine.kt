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
    val type: String,
    val selector: String,
    val enabled: Boolean,
    val editable: Boolean,
    val contentEditable: Boolean,
    val href: String,
    val top: Double,
    val inContextPanel: Boolean
)

internal data class BrowserPageModel(
    val title: String,
    val url: String,
    val visibleText: String,
    val controls: List<BrowserControl>,
    val contextDebug: String,
    val documentReadyState: String,
    val pageBusy: Boolean,
    val composerAudit: String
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
          const selectorList = 'button,[role="button"],[role="menuitem"],[role="link"],a,[tabindex]:not([tabindex="-1"]),[onclick],input,textarea,select,[contenteditable="true"],[role="textbox"],[aria-label*="new chat" i],[title*="new chat" i],[data-testid*="new-chat" i]';
          const candidates = Array.from(document.querySelectorAll(selectorList)).filter(visible);
          const isNewChatCandidate = (el) => {
            const label = [
              el.getAttribute('aria-label'), el.getAttribute('title'),
              el.getAttribute('data-testid'), el.innerText, el.textContent
            ].filter(Boolean).join(' ').toLowerCase().replace(/[^a-z0-9]+/g, ' ');
            return /new chat/.test(label);
          };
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
            // Use the DOM ancestry itself: the New Chat control belongs to the
            // context panel when a nearby, non-page-level ancestor contains the
            // context-limit notice. No renamed labels or global-nav guessing.
            const ownLabel = normalizedControlLabel(el);
            if (!/new chat/.test(ownLabel)) return false;
            let node = el.parentElement;
            for (let depth = 0; node && node !== document.body && depth < 8; depth++, node = node.parentElement) {
              const text = (node.innerText || node.textContent || '').toLowerCase().replace(/\s+/g, ' ');
              const isContextNotice =
                /context window|maximum context|maximum length|conversation.{0,35}(too long|limit)|chat.{0,25}(too long|limit)|start a new chat|new chat to continue|continue.{0,20}new chat|keep talking by starting/.test(text);
              if (isContextNotice && text.length <= 1800) return true;
            }
            return false;
          };
          const prioritized = candidates.filter(isNewChatCandidate);
          const prioritizedSet = new Set(prioritized);
          const ordered = prioritized.concat(candidates.filter(el => !prioritizedSet.has(el)));
          const controls = Array.from(new Set(ordered)).slice(0, 320).map(el => ({
              tag: el.tagName.toLowerCase(),
              role: el.getAttribute('role') || '',
              // Prefer the human-facing accessible/text label. data-testid is
              // only a fallback because it often contains implementation names
              // such as "new-chat-button" rather than the visible action label.
              label: [
                el.getAttribute('aria-label'), el.getAttribute('title'),
                el.innerText, el.value, el.textContent, el.getAttribute('data-testid')
              ].filter(Boolean).join(' ').trim().slice(0, 220),
              placeholder: el.getAttribute('placeholder') || '',
              value: (el.value || (el.isContentEditable ? el.innerText : '') || '').trim().slice(0, 4000),
              type: el.getAttribute('type') || '',
              selector: selectorFor(el),
              enabled: !el.disabled && el.getAttribute('aria-disabled') !== 'true',
              editable: el.isContentEditable || el.tagName === 'INPUT' ||
                el.tagName === 'TEXTAREA' || el.getAttribute('role') === 'textbox',
              contentEditable: !!el.isContentEditable,
              href: el.href || '',
              top: el.getBoundingClientRect().top,
              inContextPanel: contextPanelFor(el)
            }));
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
              ...rows].join('\n').slice(0, 3600);
          })();
          const documentReadyState = document.readyState || 'unknown';
          const pageBusy = document.readyState !== 'complete' ||
            document.querySelectorAll('[aria-busy="true"]').length > 0;
          // Capture evidence around the actual context-limit notice. This is
          // diagnostic-only: it never clicks or changes page elements.
          const contextDebug = (() => {
            const phrase = /context window|maximum context|maximum length|conversation.{0,35}(too long|limit)|chat.{0,25}(too long|limit)|start a new chat|context.{0,25}(full|exceeded)/i;
            const all = Array.from(document.querySelectorAll('body *')).filter(visible);
            const notice = all
              .map(el => ({ el, text: (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim() }))
              .filter(x => x.text.length >= 12 && x.text.length <= 1200 && phrase.test(x.text))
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
          return JSON.stringify({
            title: document.title || '',
            url: location.href,
            visibleText: (document.body && document.body.innerText || '').slice(0, 16000),
            controls: controls,
            contextDebug: contextDebug,
            documentReadyState: documentReadyState,
            pageBusy: pageBusy,
            composerAudit: composerAudit
          });
        })()
    """.trimIndent()

    fun inspect(webView: WebView, callback: (BrowserPageModel?) -> Unit) {
        webView.evaluateJavascript(snapshotScript) { raw ->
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
            else click(webView, contextAction.selector, callback)
        }
    }

    fun click(webView: WebView, selector: String, callback: (Boolean) -> Unit) {
        val quoted = JSONObject.quote(selector)
        val script = """
            (function() {
              const el = document.querySelector($quoted);
              if (!el || !el.isConnected || el.disabled ||
                  el.getAttribute('aria-disabled') === 'true' ||
                  el.getClientRects().length === 0) return false;
              el.click();
              return true;
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) { callback(it == "true") }
    }

    data class TextEntryResult(val inserted: Boolean, val reason: String)

    fun enterText(
        webView: WebView,
        selector: String,
        value: String,
        callback: (TextEntryResult) -> Unit
    ) {
        val quotedSelector = JSONObject.quote(selector)
        val quotedValue = JSONObject.quote(value)
        val script = """
            (function() {
              const fail = (reason) => 'fail:' + reason;
              // A structural selector can match several duplicate composer nodes.
              // querySelector() would pick the first one, which may be a hidden stale editor.
              // Resolve every match at insertion time and use a currently visible, enabled editor.
              const matches = Array.from(document.querySelectorAll($quotedSelector));
              if (matches.length === 0) return fail('target_missing_or_stale');
              const isUsableComposer = (candidate) => {
                if (!candidate || !candidate.isConnected || candidate.disabled ||
                    candidate.getAttribute('aria-disabled') === 'true') return false;
                const isTextControl = candidate.tagName === 'INPUT' || candidate.tagName === 'TEXTAREA';
                const isEditable = candidate.isContentEditable ||
                  candidate.getAttribute('contenteditable') === 'true' ||
                  candidate.getAttribute('contenteditable') === 'plaintext-only' ||
                  candidate.getAttribute('role') === 'textbox';
                if (!isTextControl && !isEditable) return false;
                const style = window.getComputedStyle(candidate);
                const rect = candidate.getBoundingClientRect();
                return style.display !== 'none' && style.visibility !== 'hidden' &&
                  Number(style.opacity || 1) > 0 && rect.width > 0 && rect.height > 0 &&
                  candidate.getClientRects().length > 0;
              };
              const usable = matches.filter(isUsableComposer);
              if (usable.length === 0) {
                const connected = matches.filter(candidate => candidate && candidate.isConnected);
                return fail(connected.length > 0 ? 'target_not_visible' : 'target_missing_or_stale');
              }
              // Prefer the largest visible editor when a page exposes more than one
              // visible match (for example, a compact overlay plus the main composer).
              usable.sort((a, b) => {
                const ar = a.getBoundingClientRect();
                const br = b.getBoundingClientRect();
                return (br.width * br.height) - (ar.width * ar.height);
              });
              const el = usable[0];

              const expected = $quotedValue;
              const normalize = (text) => (text || '').replace(/\s+/g, ' ').trim();
              const isTextControl = el.tagName === 'INPUT' || el.tagName === 'TEXTAREA';
              const isEditable = el.isContentEditable ||
                el.getAttribute('contenteditable') === 'true' ||
                el.getAttribute('contenteditable') === 'plaintext-only' ||
                el.getAttribute('role') === 'textbox';
              if (!isTextControl && !isEditable) return fail('unsupported_element');
              el.focus();

              if (isTextControl) {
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
                  return normalize(el.value).includes(normalize(expected)) ? 'ok:native_control' : fail('native_value_verification_failed');
                } catch (_) {
                  return fail('native_control_exception');
                }
              }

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
              if (!normalize(readEditableText()).includes(normalize(expected))) {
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
                el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
              } else {
                // Some embedded editors listen at a shadow boundary.
                el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
              }
              el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
              return normalize(readEditableText()).includes(normalize(expected))
                ? 'ok:contenteditable_dom'
                : fail('contenteditable_verification_failed');
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) { raw ->
            val result = try {
                JSONTokener(raw ?: "").nextValue() as? String
            } catch (_: Exception) { null }
            val status = result.orEmpty()
            callback(
                if (status.startsWith("ok:")) TextEntryResult(true, status.removePrefix("ok:"))
                else TextEntryResult(false, status.removePrefix("fail:").ifBlank { "javascript_result_unreadable" })
            )
        }
    }

    fun scroll(webView: WebView, deltaY: Int, callback: (Boolean) -> Unit = {}) {
        val script = "window.scrollBy({top:$deltaY,left:0,behavior:'smooth'}); true;"
        webView.evaluateJavascript(script) { callback(it == "true") }
    }

    private fun parseSnapshot(raw: String?): BrowserPageModel? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            val decoded = JSONTokener(raw).nextValue() as? String ?: return null
            val root = JSONObject(decoded)
            val array: JSONArray = root.optJSONArray("controls") ?: JSONArray()
            val controls = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    add(
                        BrowserControl(
                            tag = item.optString("tag"),
                            role = item.optString("role"),
                            label = item.optString("label"),
                            placeholder = item.optString("placeholder"),
                            value = item.optString("value"),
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
                composerAudit = root.optString("composerAudit")
            )
        } catch (_: Exception) {
            null
        }
    }
}
