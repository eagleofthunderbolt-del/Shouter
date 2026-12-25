package com.shouter.app

import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Strict release metadata rules. Release tags are v<versionName>+<versionCode>. */
internal object ReleaseArtifactPolicy {
    data class ReleaseVersion(val versionName: String, val versionCode: Long)

    private val versionNamePattern = Regex("^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")
    private val releaseTagPattern = Regex("^v(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\+([1-9][0-9]*)$")
    private val sha256Pattern = Regex("^[a-fA-F0-9]{64}$")
    private val redirectHosts = setOf(
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com"
    )

    fun parseVersionName(value: String): List<Long>? {
        val match = versionNamePattern.matchEntire(value) ?: return null
        return (1..3).map { match.groupValues[it].toLongOrNull() ?: return null }
    }

    fun parseReleaseTag(tag: String): ReleaseVersion? {
        val match = releaseTagPattern.matchEntire(tag) ?: return null
        val versionName = match.groupValues.slice(1..3).joinToString(".")
        if (parseVersionName(versionName) == null) return null
        val code = match.groupValues[4].toLongOrNull() ?: return null
        if (code <= 0L || code > Int.MAX_VALUE.toLong()) return null
        return ReleaseVersion(versionName, code)
    }

    fun releaseMetadataMatchesApk(
        releaseVersionName: String,
        releaseVersionCode: Long,
        apkVersionName: String,
        apkVersionCode: Long
    ): Boolean = parseVersionName(releaseVersionName) != null &&
        releaseVersionName == apkVersionName &&
        releaseVersionCode > 0L &&
        releaseVersionCode == apkVersionCode

    fun resolveRedirect(currentUrl: String, location: String, redirectCount: Int, maxRedirects: Int): String? {
        if (redirectCount >= maxRedirects) return null
        return try {
            val next = URL(URL(currentUrl), location)
            next.toExternalForm().takeIf { isAllowedHttpsUrl(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun compareVersionNames(first: String, second: String): Int? {
        val left = parseVersionName(first) ?: return null
        val right = parseVersionName(second) ?: return null
        for (index in 0..2) {
            val compared = left[index].compareTo(right[index])
            if (compared != 0) return compared
        }
        return 0
    }

    fun parseSha256Digest(value: String?): String? {
        if (value == null || !value.startsWith("sha256:")) return null
        val digest = value.removePrefix("sha256:")
        return digest.takeIf { sha256Pattern.matches(it) }?.lowercase(Locale.ROOT)
    }

    fun isAllowedHttpsUrl(raw: String, initialReleaseUrl: Boolean = false): Boolean {
        return try {
            val uri = URI(raw)
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            if (uri.scheme?.lowercase(Locale.ROOT) != "https") return false
            if (uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return false
            if (uri.rawFragment != null) return false
            if (host !in redirectHosts) return false
            if (initialReleaseUrl) {
                host == "github.com" &&
                    uri.rawPath.orEmpty().startsWith("/eagleofthunderbolt-del/Shouter/releases/download/")
            } else true
        } catch (_: Exception) {
            false
        }
    }

    fun digestMatches(expectedHex: String, actualHex: String): Boolean {
        if (!sha256Pattern.matches(expectedHex) || !sha256Pattern.matches(actualHex)) return false
        return MessageDigest.isEqual(
            expectedHex.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
            actualHex.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
        )
    }

    fun stagedArtifactMatches(
        expectedDigest: String,
        actualDigest: String,
        expectedVersionName: String,
        actualVersionName: String,
        expectedVersionCode: Long,
        actualVersionCode: Long,
        expectedPackageName: String,
        actualPackageName: String,
        expectedSignerDigests: Set<String>,
        actualSignerDigests: Set<String>
    ): Boolean {
        return digestMatches(expectedDigest, actualDigest) &&
            parseVersionName(expectedVersionName) != null &&
            actualVersionName == expectedVersionName &&
            expectedVersionCode > 0L &&
            actualVersionCode == expectedVersionCode &&
            actualPackageName == expectedPackageName &&
            expectedSignerDigests.isNotEmpty() &&
            expectedSignerDigests == actualSignerDigests
    }
}
