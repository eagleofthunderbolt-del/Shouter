package com.shouter.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class DiagnosticDelivery { SENT, QUEUED }

/** Explicit Discord diagnostics delivery with encrypted webhook storage and a durable local retry queue. */
internal object DiscordDiagnostics {
    private const val PREFS = "shouter_discord_diagnostics"
    private const val WEBHOOK = "encrypted_webhook"
    private const val PENDING_REPORT = "pending_report"
    private const val PENDING_COMMAND = "pending_command"
    private const val KEY_ALIAS = "shouter_discord_diagnostics_key"
    private const val MAX_REPORT_CHARS = 100_000
    private val lock = Any()
    @Volatile private var sending = false

    fun saveWebhookUrl(context: Context, raw: String) {
        val value = raw.trim()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (value.isEmpty()) {
            prefs.edit().remove(WEBHOOK).apply()
            return
        }
        require(isValidWebhook(value)) {
            "Use a Discord HTTPS webhook URL from discord.com/api/webhooks/."
        }
        prefs.edit().putString(WEBHOOK, encrypt(value)).apply()
    }

    fun send(
        context: Context,
        commandId: String,
        onQueued: () -> Unit = {},
        completion: (DiagnosticDelivery) -> Unit
    ) {
        val appContext = context.applicationContext
        Thread {
            val report = runCatching { buildReport(appContext) }.getOrElse { error ->
                "SHOUTER DIAGNOSTICS\nReport generation failed: ${error.javaClass.simpleName}\n"
            }
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            synchronized(lock) {
                val previous = prefs.getString(PENDING_REPORT, "").orEmpty()
                val combined = if (previous.isBlank()) report else {
                    (previous + "\n\n===== LATEST DIAGNOSTIC REQUEST $commandId =====\n" + report)
                        .takeLast(MAX_REPORT_CHARS)
                }
                prefs.edit()
                    .putString(PENDING_REPORT, combined)
                    .putString(PENDING_COMMAND, commandId)
                    .commit()
            }
            Handler(Looper.getMainLooper()).post { onQueued() }
            sendPending(appContext, completion)
        }.start()
    }

    fun retryPending(context: Context) = sendPending(context, null)

    private fun sendPending(context: Context, completion: ((DiagnosticDelivery) -> Unit)?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (sending) {
                completion?.let { Handler(Looper.getMainLooper()).post { it(DiagnosticDelivery.QUEUED) } }
                return
            }
            if (prefs.getString(PENDING_REPORT, "").isNullOrBlank()) {
                completion?.let { Handler(Looper.getMainLooper()).post { it(DiagnosticDelivery.SENT) } }
                return
            }
            sending = true
        }

        Thread {
            var result = DiagnosticDelivery.QUEUED
            var snapshot: String? = null
            try {
                val webhook = readWebhook(context)
                val report = prefs.getString(PENDING_REPORT, "").orEmpty()
                if (webhook.isNotBlank() && report.isNotBlank()) {
                    snapshot = report
                    postReport(webhook, report, prefs.getString(PENDING_COMMAND, "unknown").orEmpty())
                    result = DiagnosticDelivery.SENT
                    synchronized(lock) {
                        if (prefs.getString(PENDING_REPORT, "") == snapshot) {
                            prefs.edit().remove(PENDING_REPORT).remove(PENDING_COMMAND).commit()
                        }
                    }
                }
            } catch (_: Exception) {
                // Keep the report locally. Never log the webhook or server response.
                result = DiagnosticDelivery.QUEUED
            } finally {
                synchronized(lock) { sending = false }
                Handler(Looper.getMainLooper()).post {
                    completion?.invoke(result)
                    if (result == DiagnosticDelivery.SENT &&
                        prefs.getString(PENDING_REPORT, "").orEmpty().isNotBlank()) {
                        sendPending(context, null)
                    }
                }
            }
        }.start()
    }

    private fun buildReport(context: Context): String {
        val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return buildString {
            appendLine("SHOUTER DIAGNOSTICS")
            appendLine("Generated: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date()))
            @Suppress("DEPRECATION")
            val appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
            appendLine("App version: " + appVersion)
            appendLine("Device: " + Build.MANUFACTURER + " " + Build.MODEL)
            appendLine("Android: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
            appendLine("Battery optimization ignored: " + power.isIgnoringBatteryOptimizations(context.packageName))
            appendLine("Service running: " + prefs.getBoolean(ShouterState.SERVICE_RUNNING, false))
            appendLine("Shouter enabled: " + prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true))
            appendLine("Accessibility events: " + prefs.getLong(ShouterState.SCAN_COUNT, 0L))
            appendLine("Commands detected: " + prefs.getLong(ShouterState.COMMAND_COUNT, 0L))
            appendLine("Last observed app: " + prefs.getString(ShouterState.LAST_EVENT_APP, "None"))
            appendLine("Last command: " + prefs.getString(ShouterState.LAST_COMMAND, "None"))
            appendLine("Last action: " + prefs.getString(ShouterState.LAST_ACTION, "None"))
            appendLine()
            appendLine("=== EXTERNAL APP UI INSPECTIONS ===")
            listOf("com.openai.chatgpt", "com.android.chrome", "mark.via.gp").forEach { app ->
                appendLine("--- $app ---")
                appendLine(prefs.getString(ShouterState.UI_INSPECTION_PREFIX + app, null)
                    ?.takeLast(12_000) ?: "No inspection captured.")
            }
            appendLine()
            appendLine("=== INTERNAL BROWSER DIAGNOSTICS ===")
            val profiles = BrowserProfileRepository.profiles(context)
            if (profiles.isEmpty()) appendLine("No internal browser profiles.")
            profiles.forEach { profile ->
                appendLine("--- Browser profile ${profile.id} ---")
                appendLine(sanitize(InternalBrowserDiagnostics.read(context, profile.id)))
            }
            appendLine()
            appendLine("=== ACCESSIBILITY DIAGNOSTICS ===")
            appendLine(sanitize(ShouterDiagnostics.read(context)))
        }.takeLast(MAX_REPORT_CHARS)
    }

    /** Keep event names, command UUIDs, retry states, timings, and failure reasons; omit DOM/text dumps. */
    private fun sanitize(raw: String): String {
        val output = StringBuilder()
        var skippingDetailBlock = false
        val timestamp = Regex("^\\d{1,2}:\\d{2}:\\d{2}\\s*\\|")
        raw.lineSequence().forEach { original ->
            val line = original.trimEnd()
            if (timestamp.containsMatchIn(line)) skippingDetailBlock = false
            if (skippingDetailBlock && !timestamp.containsMatchIn(line)) return@forEach
            if (line.contains("CONTEXT_DOM", true)) {
                output.appendLine("[Context DOM detail omitted]")
                skippingDetailBlock = true
                return@forEach
            }
            if (line.contains("composerAudit", true) ||
                line.contains("candidateSummary", true) ||
                line.contains("selectorResolution=", true) ||
                line.contains("COMPOSER_READINESS", true) ||
                line.contains("COMPOSER_FAILURE_AUDIT", true)) {
                val header = line.substringBefore("composerAudit")
                    .substringBefore("candidateSummary").trim()
                if (header.isNotBlank()) output.appendLine(header + " [DOM detail omitted]")
                skippingDetailBlock = true
                return@forEach
            }
            var safe = line.replace(
                Regex("(?i)(visible banner text:)\\s*.*"),
                "$1 [redacted]"
            )
            safe = safe.replace(
                Regex("(?i)(previous|current)=([a-f0-9-]{16,})"),
                "$1=[conversation-id-redacted]"
            )
            safe = safe.replace(Regex("https?://[^\\s|]+")) { match ->
                runCatching {
                    val uri = Uri.parse(match.value)
                    (uri.scheme ?: "https") + "://" + (uri.host ?: "redacted") + "/[path-redacted]"
                }.getOrDefault("[url-redacted]")
            }
            if (safe.isNotBlank()) output.appendLine(safe)
        }
        return output.toString().takeLast(MAX_REPORT_CHARS)
    }

    private fun isValidWebhook(value: String): Boolean = try {
        val uri = Uri.parse(value)
        uri.scheme.equals("https", true) &&
            uri.host.equals("discord.com", true) &&
            Regex("^/api/webhooks/[0-9]+/[A-Za-z0-9._-]+/?$").matches(uri.path.orEmpty())
    } catch (_: Exception) { false }

    private fun postReport(webhook: String, report: String, commandId: String) {
        val boundary = "ShouterBoundary" + java.util.UUID.randomUUID().toString().replace("-", "")
        val connection = (URL(webhook).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            instanceFollowRedirects = false
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            val payload = JSONObject()
                .put("content", "Shouter diagnostic report · command UUID $commandId")
                .put("allowed_mentions", JSONObject().put("parse", JSONArray()))
                .toString()
            connection.outputStream.use { stream ->
                val crlf = "\r\n"
                fun write(value: String) = stream.write(value.toByteArray(StandardCharsets.UTF_8))
                fun quoted(value: String) = 34.toChar() + value + 34.toChar()
                write("--$boundary$crlf")
                write("Content-Disposition: form-data; name=" + quoted("payload_json") + crlf)
                write("Content-Type: application/json; charset=utf-8" + crlf + crlf)
                write(payload + crlf)
                write("--$boundary$crlf")
                write("Content-Disposition: form-data; name=" + quoted("files[0]") +
                    "; filename=" + quoted("shouter-diagnostics.txt") + crlf)
                write("Content-Type: text/plain; charset=utf-8" + crlf + crlf)
                stream.write(report.toByteArray(StandardCharsets.UTF_8))
                write(crlf + "--$boundary--" + crlf)
            }
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Discord returned HTTP $code")
        } finally {
            connection.disconnect()
        }
    }

    private fun readWebhook(context: Context): String = runCatching {
        val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(WEBHOOK, "").orEmpty()
        if (encrypted.isBlank()) "" else decrypt(encrypted)
    }.getOrDefault("")

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val packed = Base64.decode(value, Base64.NO_WRAP)
        require(packed.size > 12) { "Invalid encrypted webhook value." }
        val iv = packed.copyOfRange(0, 12)
        val ciphertext = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
    }
}
