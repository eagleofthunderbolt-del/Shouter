package com.shouter.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Narrow, fixed-purpose maintenance operations callable from internal-browser commands.
 * No arbitrary URLs, shell commands, payloads, or free-form diagnostic history are accepted.
 */
internal object AgentMaintenanceCommands {
    data class MaintenanceResult(
        val message: String,
        val stagedApk: File? = null
    )

    private data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val downloadUrl: String
    )

    fun buildDiagnostics(context: Context, browserId: String): String {
        val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val profileDigest = sha256(browserId.toByteArray()).take(16)
        val events = InternalBrowserDiagnostics.read(context, browserId)
        val stages = events.lineSequence()
            .mapNotNull { line ->
                val parts = line.split('|', limit = 3)
                parts.getOrNull(1)?.trim()?.takeIf { it.matches(Regex("[A-Z_]{2,32}")) }
            }
            .filter { it in SAFE_EVENT_STAGES }
            .toList()
        val counts = stages.groupingBy { it }.eachCount().toSortedMap()
        val accessibilityEnabled = try {
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':').any { it.contains(context.packageName, ignoreCase = true) }
        } catch (_: Exception) { false }

        return buildString {
            appendLine("SHOUTER AGENT DIAGNOSTICS")
            appendLine("schema=1")
            appendLine("app_id=${context.packageName}")
            appendLine("version_name=${BuildConfig.VERSION_NAME}")
            appendLine("source_commit=${BuildConfig.SOURCE_COMMIT}")
            appendLine("version_code=${packageInfo.longVersionCodeCompat()}")
            appendLine("android_sdk=${Build.VERSION.SDK_INT}")
            appendLine("android_release=${Build.VERSION.RELEASE.take(24)}")
            appendLine("service_running=${prefs.getBoolean(ShouterState.SERVICE_RUNNING, false)}")
            appendLine("accessibility_enabled=$accessibilityEnabled")
            appendLine("shouter_enabled=${prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)}")
            appendLine("scan_count=${prefs.getLong(ShouterState.SCAN_COUNT, 0L)}")
            appendLine("command_count=${prefs.getLong(ShouterState.COMMAND_COUNT, 0L)}")
            appendLine("profile_fingerprint=$profileDigest")
            appendLine("internal_browser_event_count=${stages.size}")
            appendLine("internal_browser_stage_counts=${counts.entries.joinToString(",") { "${it.key}:${it.value}" }.ifBlank { "none" }}")
            appendLine("privacy=page_text_urls_credentials_cookies_and_free_form_history_excluded")
        }
    }

    fun checkForUpdate(context: Context): MaintenanceResult {
        val release = fetchLatestRelease()
        val installed = installedVersionCode(context)
        return MaintenanceResult(buildString {
            appendLine("SHOUTER UPDATE CHECK")
            val isNewer = release != null && compareVersion(release.versionName, BuildConfig.VERSION_NAME) > 0
            appendLine("status=${if (release == null) "NO_RELEASE" else if (isNewer) "UPDATE_AVAILABLE" else "CURRENT_OR_NEWER"}")
            appendLine("installed_version=${BuildConfig.VERSION_NAME} ($installed)")
            if (release != null) {
                appendLine("latest_tag=${release.tag.take(80)}")
                appendLine("latest_version=${release.versionName.take(80)}")
                appendLine("asset=Shouter.apk")
                appendLine("asset_source=official_github_release")
                appendLine("action=${if (isNewer) "run UpdateStage to download and verify; Android will request install confirmation" else "no newer semantic version detected"}")
            }
        })
    }

    fun downloadAndStageUpdate(context: Context): MaintenanceResult {
        val release = fetchLatestRelease()
            ?: return MaintenanceResult("SHOUTER UPDATE STAGE\nstatus=NO_UPDATE\ncode=release_or_asset_unavailable")
        val temporary = File(context.cacheDir, "shouter-update-${System.currentTimeMillis()}.part")
        val staged = File(context.cacheDir, "shouter-update.apk")
        try {
            val connection = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 90000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Shouter-Agent-Maintenance")
                instanceFollowRedirects = true
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("download_http_${connection.responseCode}")
                }
                connection.inputStream.use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_APK_BYTES) throw IllegalStateException("apk_too_large")
                            output.write(buffer, 0, count)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val archive = context.packageManager.getPackageArchiveInfo(temporary.absolutePath, flags)
                ?: throw IllegalStateException("download_not_valid_apk")
            if (archive.packageName != context.packageName) {
                throw IllegalStateException("package_identity_mismatch")
            }
            val installed = context.packageManager.getPackageInfo(context.packageName, flags)
            val installedCode = installed.longVersionCodeCompat()
            val downloadedCode = archive.longVersionCodeCompat()
            if (downloadedCode <= installedCode) {
                throw IllegalStateException("version_not_newer")
            }
            val installedSigners = signerDigests(installed)
            val downloadedSigners = signerDigests(archive)
            if (installedSigners.isEmpty() || downloadedSigners.isEmpty() ||
                installedSigners != downloadedSigners) {
                throw IllegalStateException("signer_continuity_check_failed")
            }
            if (staged.exists() && !staged.delete()) throw IllegalStateException("cannot_replace_staged_apk")
            if (!temporary.renameTo(staged)) throw IllegalStateException("cannot_finalize_staged_apk")
            val digest = sha256(staged.readBytes())
            return MaintenanceResult(
                buildString {
                    appendLine("SHOUTER UPDATE STAGE")
                    appendLine("status=STAGED_VERIFIED")
                    appendLine("version_code=$downloadedCode")
                    appendLine("version_name=${archive.versionName.orEmpty().take(80)}")
                    appendLine("package_identity=verified")
                    appendLine("signer_continuity=verified")
                    appendLine("sha256=$digest")
                    appendLine("install=Android system confirmation required")
                },
                staged
            )
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    fun openInstaller(context: Context, apk: File): String {
        if (!apk.isFile || apk.length() == 0L) return "staged_apk_missing"
        return try {
            if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                val settings = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settings)
                "install_permission_settings_opened"
            } else {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apk
                )
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(install)
                "android_installer_opened_confirmation_required"
            }
        } catch (error: Exception) {
            "installer_launch_failed_${error.javaClass.simpleName}"
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo? {
        val url = URL("https://api.github.com/repos/eagleofthunderbolt-del/Shouter/releases/latest")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "Shouter-Agent-Maintenance")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("release_api_http_${connection.responseCode}")
            }
            val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val tag = release.optString("tag_name")
            val asset = release.optJSONArray("assets") ?: return null
            val apk = (0 until asset.length()).map { asset.getJSONObject(it) }
                .firstOrNull { it.optString("name") == "Shouter.apk" } ?: return null
            val download = apk.optString("browser_download_url")
            if (!download.startsWith("https://github.com/eagleofthunderbolt-del/Shouter/releases/download/")) {
                throw IllegalStateException("untrusted_release_asset_url")
            }
            ReleaseInfo(tag, tag.removePrefix("v"), download)
        } finally {
            connection.disconnect()
        }
    }

    private fun compareVersion(first: String, second: String): Int {
        val left = first.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val right = second.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun installedVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCodeCompat()

    @Suppress("DEPRECATION")
    private fun PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        } ?: return emptySet()
        return signatures.map { sha256(it.toByteArray()) }.toSet()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val SAFE_EVENT_STAGES = setOf(
        "MONITOR", "INSPECT", "COMMAND_AUDIT", "COMMAND_STATE", "ACTION",
        "RETRY", "DUPLICATE", "FAILURE", "MAINTENANCE", "CHAT_SWITCH",
        "CONTEXT", "QUEUE_WAIT", "SEND_VERIFY", "SEND"
    )
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L
}
