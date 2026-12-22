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
    val type: String,
    val selector: String,
    val enabled: Boolean,
    val editable: Boolean,
    val contentEditable: Boolean,
    val href: String
)

internal data class BrowserPageModel(
    val title: String,
    val url: String,
    val visibleText: String,
    val controls: List<BrowserControl>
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
          const selectorList = 'button,[role="button"],a,input,textarea,select,[contenteditable="true"],[role="textbox"]';
          const controls = Array.from(document.querySelectorAll(selectorList))
            .filter(visible).slice(0, 120).map(el => ({
              tag: el.tagName.toLowerCase(),
              role: el.getAttribute('role') || '',
              label: (el.getAttribute('aria-label') || el.innerText || el.value ||
                el.getAttribute('title') || el.textContent || '').trim().slice(0, 180),
              placeholder: el.getAttribute('placeholder') || '',
              type: el.getAttribute('type') || '',
              selector: selectorFor(el),
              enabled: !el.disabled && el.getAttribute('aria-disabled') !== 'true',
              editable: el.isContentEditable || el.tagName === 'INPUT' ||
                el.tagName === 'TEXTAREA' || el.getAttribute('role') === 'textbox',
              contentEditable: !!el.isContentEditable,
              href: el.href || ''
            }));
          return JSON.stringify({
            title: document.title || '',
            url: location.href,
            visibleText: (document.body && document.body.innerText || '').slice(0, 16000),
            controls: controls
          });
        })()
    """.trimIndent()

    fun inspect(webView: WebView, callback: (BrowserPageModel?) -> Unit) {
        webView.evaluateJavascript(snapshotScript) { raw ->
            callback(parseSnapshot(raw))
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

    fun enterText(webView: WebView, selector: String, value: String, callback: (Boolean) -> Unit) {
        val quotedSelector = JSONObject.quote(selector)
        val quotedValue = JSONObject.quote(value)
        val script = """
            (function() {
              const el = document.querySelector($quotedSelector);
              if (!el || !el.isConnected || el.disabled ||
                  el.getAttribute('aria-disabled') === 'true' ||
                  el.getClientRects().length === 0) return false;

              const expected = $quotedValue;
              const normalize = (text) => (text || '').replace(/\\s+/g, ' ').trim();
              const isTextControl = el.tagName === 'INPUT' || el.tagName === 'TEXTAREA';
              const isEditable = el.isContentEditable ||
                el.getAttribute('contenteditable') === 'true' ||
                el.getAttribute('role') === 'textbox';

              if (!isTextControl && !isEditable) return false;
              el.focus();

              if (isTextControl) {
                const proto = el.tagName === 'TEXTAREA'
                  ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                const setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                setter.call(el, expected);
                const event = typeof InputEvent === 'function'
                  ? new InputEvent('input', { bubbles: true, inputType: 'insertText', data: expected })
                  : new Event('input', { bubbles: true });
                el.dispatchEvent(event);
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return normalize(el.value).includes(normalize(expected));
              }

              // ChatGPT and other modern chat composers may expose a textbox
              // role on a DIV rather than a native input. Use the editing
              // command first so framework-managed editors receive native
              // beforeinput/input events instead of a silent DOM mutation.
              if (!el.isContentEditable) el.setAttribute('contenteditable', 'true');
              try {
                const selection = window.getSelection();
                const range = document.createRange();
                range.selectNodeContents(el);
                selection.removeAllRanges();
                selection.addRange(range);
                document.execCommand('insertText', false, expected);
              } catch (_) {}

              const readEditableText = () => el.innerText || el.textContent || '';
              if (!normalize(readEditableText()).includes(normalize(expected))) {
                // Fallback for WebView/editor combinations that do not support
                // execCommand('insertText'). Replace the composer contents and
                // dispatch an InputEvent so observers can update their state.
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
                const event = typeof InputEvent === 'function'
                  ? new InputEvent('input', { bubbles: true, inputType: 'insertText', data: expected })
                  : new Event('input', { bubbles: true });
                el.dispatchEvent(event);
              }
              el.dispatchEvent(new Event('change', { bubbles: true }));
              return normalize(readEditableText()).includes(normalize(expected));
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) { callback(it == "true") }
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
                            type = item.optString("type"),
                            selector = item.optString("selector"),
                            enabled = item.optBoolean("enabled", false),
                            editable = item.optBoolean("editable", false),
                            contentEditable = item.optBoolean("contentEditable", false),
                            href = item.optString("href")
                        )
                    )
                }
            }
            BrowserPageModel(
                title = root.optString("title"),
                url = root.optString("url"),
                visibleText = root.optString("visibleText"),
                controls = controls
            )
        } catch (_: Exception) {
            null
        }
    }
}
