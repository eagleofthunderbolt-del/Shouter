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
    data class StagedApk(
        val file: File,
        val expectedSha256: String,
        val versionName: String,
        val versionCode: Long,
        val packageName: String,
        val signerDigests: Set<String>
    )

    data class MaintenanceResult(
        val message: String,
        val stagedApk: StagedApk? = null
    )

    private data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val versionCode: Long,
        val downloadUrl: String,
        val sha256: String
    )

    fun buildDiagnostics(context: Context, browserId: String): String {
        val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val profileDigest = sha256(browserId.toByteArray())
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
            appendLine("profile_fingerprint=${profileDigest.take(16)}")
            appendLine("internal_browser_event_count=${stages.size}")
            appendLine("internal_browser_stage_counts=${counts.entries.joinToString(",") { "${it.key}:${it.value}" }.ifBlank { "none" }}")
            appendLine("privacy=page_text_urls_credentials_cookies_and_free_form_history_excluded")
        }
    }

    fun checkForUpdate(context: Context): MaintenanceResult {
        val release = fetchLatestRelease()
        val installedCode = installedVersionCode(context)
        val versionComparison = ReleaseArtifactPolicy.compareVersionNames(
            release.versionName,
            BuildConfig.VERSION_NAME
        ) ?: throw IllegalStateException("installed_version_name_invalid")
        val isNewer = versionComparison > 0 && release.versionCode > installedCode
        return MaintenanceResult(buildString {
            appendLine("SHOUTER UPDATE CHECK")
            appendLine("status=${if (isNewer) "UPDATE_AVAILABLE" else "CURRENT_OR_NEWER"}")
            appendLine("installed_version=${BuildConfig.VERSION_NAME} ($installedCode)")
            appendLine("latest_tag=${release.tag}")
            appendLine("latest_version=${release.versionName} (${release.versionCode})")
            appendLine("asset=Shouter.apk")
            appendLine("asset_source=official_github_release")
            appendLine("asset_digest=sha256_verified_metadata_required")
            appendLine("action=${if (isNewer) "run UpdateStage to download and verify; Android will request install confirmation" else "no strictly newer version and version code detected"}")
        })
    }

    fun downloadAndStageUpdate(context: Context): MaintenanceResult {
        val release = fetchLatestRelease()
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        val installedCode = installed.longVersionCodeCompat()
        val versionComparison = ReleaseArtifactPolicy.compareVersionNames(
            release.versionName,
            BuildConfig.VERSION_NAME
        ) ?: throw IllegalStateException("installed_version_name_invalid")
        if (versionComparison <= 0 || release.versionCode <= installedCode) {
            return MaintenanceResult(
                "SHOUTER UPDATE STAGE\nstatus=NO_UPDATE\ncode=release_version_or_code_not_newer"
            )
        }

        val temporary = File(context.cacheDir, "shouter-update-${System.currentTimeMillis()}.part")
        val staged = File(context.cacheDir, "shouter-update.apk")
        try {
            val downloadedDigest = downloadReleaseAsset(
                release.downloadUrl,
                temporary,
                release.sha256
            )
            val flags = if (Build.VERSION.SDK_INT >= 28) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archive = context.packageManager.getPackageArchiveInfo(temporary.absolutePath, flags)
                ?: throw IllegalStateException("download_not_valid_apk")
            if (archive.packageName != context.packageName) {
                throw IllegalStateException("package_identity_mismatch")
            }
            if (archive.versionName != release.versionName) {
                throw IllegalStateException("release_tag_apk_version_name_mismatch")
            }
            val downloadedCode = archive.longVersionCodeCompat()
            if (downloadedCode != release.versionCode) {
                throw IllegalStateException("release_tag_apk_version_code_mismatch")
            }
            if (downloadedCode <= installedCode) {
                throw IllegalStateException("version_not_newer")
            }
            val installedSigners = signerDigests(installed)
            val downloadedSigners = signerDigests(archive)
            if (installedSigners.isEmpty() || downloadedSigners.isEmpty() ||
                installedSigners != downloadedSigners) {
                throw IllegalStateException("signer_continuity_check_failed")
            }
            if (!ReleaseArtifactPolicy.digestMatches(release.sha256, downloadedDigest)) {
                throw IllegalStateException("release_asset_digest_mismatch")
            }
            if (staged.exists() && !staged.delete()) {
                throw IllegalStateException("cannot_replace_staged_apk")
            }
            if (!temporary.renameTo(staged)) {
                throw IllegalStateException("cannot_finalize_staged_apk")
            }
            val finalDigest = sha256(staged)
            if (!ReleaseArtifactPolicy.digestMatches(release.sha256, finalDigest)) {
                staged.delete()
                throw IllegalStateException("staged_apk_digest_mismatch")
            }
            return MaintenanceResult(
                buildString {
                    appendLine("SHOUTER UPDATE STAGE")
                    appendLine("status=STAGED_VERIFIED")
                    appendLine("release_tag=${release.tag}")
                    appendLine("version_code=$downloadedCode")
                    appendLine("version_name=${archive.versionName.orEmpty()}")
                    appendLine("package_identity=verified")
                    appendLine("signer_continuity=verified")
                    appendLine("sha256=$finalDigest")
                    appendLine("release_asset_digest=verified")
                    appendLine("install=Android system confirmation required")
                },
                StagedApk(
                    file = staged,
                    expectedSha256 = release.sha256,
                    versionName = release.versionName,
                    versionCode = release.versionCode,
                    packageName = context.packageName,
                    signerDigests = downloadedSigners
                )
            )
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    /** Re-verify the exact staged bytes and APK identity immediately before opening Android's installer. */
    fun openInstaller(context: Context, stagedApk: StagedApk): String {
        val apk = stagedApk.file
        if (!apk.isFile || apk.length() <= 0L || apk.length() > MAX_APK_BYTES) {
            return "staged_apk_missing_or_invalid_size"
        }
        val actualDigest = try { sha256(apk) } catch (_: Exception) { return "staged_apk_digest_unavailable" }
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: return "staged_apk_invalid_at_install"
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val actualSigners = signerDigests(archive)
        val installedSigners = signerDigests(installed)
        val valid = ReleaseArtifactPolicy.stagedArtifactMatches(
            expectedDigest = stagedApk.expectedSha256,
            actualDigest = actualDigest,
            expectedVersionName = stagedApk.versionName,
            actualVersionName = archive.versionName.orEmpty(),
            expectedVersionCode = stagedApk.versionCode,
            actualVersionCode = archive.longVersionCodeCompat(),
            expectedPackageName = stagedApk.packageName,
            actualPackageName = archive.packageName.orEmpty(),
            expectedSignerDigests = stagedApk.signerDigests,
            actualSignerDigests = actualSigners
        ) && stagedApk.packageName == context.packageName &&
            installedSigners.isNotEmpty() && actualSigners == installedSigners &&
            archive.longVersionCodeCompat() > installed.longVersionCodeCompat()
        if (!valid) return "staged_apk_revalidation_failed"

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

    private fun fetchLatestRelease(): ReleaseInfo {
        val url = URL("https://api.github.com/repos/eagleofthunderbolt-del/Shouter/releases/latest")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = "GET"
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "Shouter-Agent-Maintenance")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("release_api_http_${connection.responseCode}")
            }
            val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (release.optBoolean("draft", true) || release.optBoolean("prerelease", true)) {
                throw IllegalStateException("release_not_stable")
            }
            val tag = release.optString("tag_name")
            val parsedTag = ReleaseArtifactPolicy.parseReleaseTag(tag)
                ?: throw IllegalStateException("release_tag_invalid_or_unbound")
            val assets = release.optJSONArray("assets")
                ?: throw IllegalStateException("release_assets_missing")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == "Shouter.apk" }
                ?: throw IllegalStateException("release_apk_asset_missing")
            if (apk.optString("state") != "uploaded") {
                throw IllegalStateException("release_apk_asset_not_uploaded")
            }
            val digest = ReleaseArtifactPolicy.parseSha256Digest(apk.optString("digest").takeIf { it.isNotBlank() })
                ?: throw IllegalStateException("release_apk_digest_missing_or_invalid")
            val download = apk.optString("browser_download_url")
            if (!ReleaseArtifactPolicy.isAllowedHttpsUrl(download, initialReleaseUrl = true)) {
                throw IllegalStateException("untrusted_release_asset_url")
            }
            ReleaseInfo(
                tag = tag,
                versionName = parsedTag.versionName,
                versionCode = parsedTag.versionCode,
                downloadUrl = download,
                sha256 = digest
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadReleaseAsset(
        initialUrl: String,
        destination: File,
        expectedDigest: String
    ): String {
        var current = URL(initialUrl)
        repeat(MAX_REDIRECTS + 1) { hop ->
            val currentText = current.toExternalForm()
            if (!ReleaseArtifactPolicy.isAllowedHttpsUrl(
                    currentText,
                    initialReleaseUrl = hop == 0
                )) {
                throw IllegalStateException("release_asset_redirect_host_rejected")
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 90000
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Shouter-Agent-Maintenance")
            }
            try {
                val status = connection.responseCode
                if (status in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("release_asset_redirect_without_location")
                    if (hop >= MAX_REDIRECTS) {
                        throw IllegalStateException("release_asset_too_many_redirects")
                    }
                    val next = URL(current, location)
                    if (!ReleaseArtifactPolicy.isAllowedHttpsUrl(next.toExternalForm())) {
                        throw IllegalStateException("release_asset_redirect_host_rejected")
                    }
                    current = next
                } else {
                    if (status != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("download_http_$status")
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    connection.inputStream.use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_APK_BYTES) {
                                    throw IllegalStateException("apk_too_large")
                                }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!ReleaseArtifactPolicy.digestMatches(expectedDigest, actual)) {
                        destination.delete()
                        throw IllegalStateException("release_asset_digest_mismatch")
                    }
                    return actual
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("release_asset_redirect_exhausted")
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

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private val SAFE_EVENT_STAGES = setOf(
        "MONITOR", "INSPECT", "COMMAND_AUDIT", "COMMAND_STATE", "ACTION",
        "RETRY", "DUPLICATE", "FAILURE", "MAINTENANCE", "CHAT_SWITCH",
        "CONTEXT", "QUEUE_WAIT", "SEND_VERIFY", "SEND"
    )
    private val REDIRECT_CODES = setOf(
        HttpURLConnection.HTTP_MOVED_PERM,
        HttpURLConnection.HTTP_MOVED_TEMP,
        HttpURLConnection.HTTP_SEE_OTHER,
        307,
        308
    )
    private const val MAX_REDIRECTS = 5
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L
}
