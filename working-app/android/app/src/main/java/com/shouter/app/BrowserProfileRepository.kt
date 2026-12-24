package com.shouter.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import java.util.UUID

internal data class BrowserProfile(
    val id: String,
    val label: String,
    val lastUrl: String
)

internal data class AiChatbotSite(val name: String, val url: String, val description: String)

internal object AiChatbotCatalog {
    val sites = listOf(
        AiChatbotSite("ChatGPT", "https://chatgpt.com", "OpenAI"),
        AiChatbotSite("Claude", "https://claude.ai", "Anthropic"),
        AiChatbotSite("Gemini", "https://gemini.google.com", "Google"),
        AiChatbotSite("Microsoft Copilot", "https://copilot.microsoft.com", "Microsoft"),
        AiChatbotSite("DeepSeek", "https://chat.deepseek.com", "DeepSeek"),
        AiChatbotSite("Perplexity", "https://www.perplexity.ai", "AI search and answers"),
        AiChatbotSite("Grok", "https://grok.com", "xAI"),
        AiChatbotSite("Mistral Le Chat", "https://chat.mistral.ai", "Mistral AI"),
        AiChatbotSite("Qwen", "https://chat.qwen.ai", "Alibaba"),
        AiChatbotSite("Kimi", "https://www.kimi.com", "Moonshot AI"),
        AiChatbotSite("Meta AI", "https://www.meta.ai", "Meta"),
        AiChatbotSite("Poe", "https://poe.com", "Multiple AI models")
    )
}

/**
 * Stores Shouter's profile metadata. Website data itself belongs to the
 * corresponding AndroidX WebKit Profile, never to the default WebView profile.
 */
internal object BrowserProfileRepository {
    private const val PREFS = "shouter_browser_profiles"
    private const val IDS_KEY = "profile_ids"
    private const val LABEL_PREFIX = "label_"
    private const val URL_PREFIX = "url_"

    fun supportsIsolatedProfiles(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun profiles(context: Context): List<BrowserProfile> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return readIds(prefs).mapNotNull { id ->
            val label = prefs.getString(LABEL_PREFIX + id, null) ?: return@mapNotNull null
            BrowserProfile(id, label, prefs.getString(URL_PREFIX + id, "").orEmpty())
        }
    }

    fun find(context: Context, id: String): BrowserProfile? =
        profiles(context).firstOrNull { it.id == id }

    fun create(context: Context, label: String? = null, initialUrl: String = ""): BrowserProfile {
        check(supportsIsolatedProfiles()) {
            "This Android System WebView does not support isolated browser profiles. Update Android System WebView and try again."
        }
        val safeUrl = if (initialUrl.isBlank()) "" else normalizeWebUrl(initialUrl)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = readIds(prefs).toMutableList()
        val id = UUID.randomUUID().toString()
        val safeLabel = label?.trim()?.take(40)?.takeIf(String::isNotEmpty)
            ?: "Browser ${ids.size + 1}"
        val profile = BrowserProfile(id, safeLabel, safeUrl)
        ids.add(id)
        prefs.edit()
            .putString(IDS_KEY, ids.joinToString(","))
            .putString(LABEL_PREFIX + id, profile.label)
            .putString(URL_PREFIX + id, profile.lastUrl)
            .apply()
        return profile
    }

    fun normalizeWebUrl(raw: String): String {
        val entered = raw.trim()
        require(entered.isNotEmpty()) { "Enter a website address." }
        val candidate = if ("://" in entered) entered else "https://$entered"
        val uri = Uri.parse(candidate)
        require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) {
            "Only HTTP and HTTPS website addresses are supported."
        }
        require(!uri.host.isNullOrBlank()) { "Enter a valid website address, such as https://example.com." }
        require(candidate.length <= 4096) { "Website address is too long." }
        return candidate
    }

    fun rename(context: Context, id: String, label: String) {
        val cleaned = label.trim().take(40)
        require(cleaned.isNotEmpty()) { "Browser name cannot be empty." }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(LABEL_PREFIX + id, cleaned).apply()
    }

    fun saveLastUrl(context: Context, id: String, url: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(URL_PREFIX + id, url.take(4096)).apply()
    }

    /**
     * Flush the latest navigation state before the workspace goes into the
     * background or its Activity is destroyed. This is intentionally separate
     * from the non-blocking page callbacks above.
     */
    fun saveLastUrlDurably(context: Context, id: String, url: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(URL_PREFIX + id, url.take(4096)).commit()

    /**
     * Removes the profile from Shouter immediately. WebKit data deletion is best-effort:
     * a live renderer must never prevent the user's explicit Remove action.
     */
    fun delete(context: Context, id: String) {
        var webkitDeleted = false
        try {
            if (supportsIsolatedProfiles()) {
                ProfileStore.getInstance().deleteProfile(profileName(id))
                webkitDeleted = true
            }
        } catch (_: Exception) {
            // WebKit can reject deletion while a renderer is still releasing the profile.
        } finally {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = readIds(prefs).filterNot { it == id }
            prefs.edit()
                .putString(IDS_KEY, ids.joinToString(","))
                .remove(LABEL_PREFIX + id)
                .remove(URL_PREFIX + id)
                .commit()
        }

        if (!webkitDeleted) {
            // Give WebView's renderer teardown a moment, then retry data deletion once.
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { ProfileStore.getInstance().deleteProfile(profileName(id)) }
            }, 750L)
        }
    }

    fun profileName(id: String): String = "shouter-$id"

    private fun readIds(prefs: android.content.SharedPreferences): List<String> =
        prefs.getString(IDS_KEY, "").orEmpty()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
}
