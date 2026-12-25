package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseArtifactPolicyTest {
    @Test
    fun releaseTagBindsExactVersionNameAndVersionCode() {
        val parsed = ReleaseArtifactPolicy.parseReleaseTag("v1.1.6+1000016")
        assertNotNull(parsed)
        assertEquals("1.1.6", parsed?.versionName)
        assertEquals(1000016L, parsed?.versionCode)
        assertNull(ReleaseArtifactPolicy.parseReleaseTag("v1.1.6"))
        assertEquals(1000015L, ReleaseArtifactPolicy.parseReleaseTag("v1.1.6+1000015")?.versionCode)
        assertFalse(ReleaseArtifactPolicy.releaseMetadataMatchesApk("1.1.6", 1000015L, "1.1.6", 1000016L))
        assertNull(ReleaseArtifactPolicy.parseReleaseTag("v1.1.6-rc.1+1000016"))
        assertNull(ReleaseArtifactPolicy.parseReleaseTag("v01.1.6+1000016"))
        assertNull(ReleaseArtifactPolicy.parseReleaseTag("v1.1.6+999999999999"))
    }

    @Test
    fun releaseMetadataMustExactlyMatchApkNameAndCode() {
        assertTrue(ReleaseArtifactPolicy.releaseMetadataMatchesApk("1.1.6", 1000016L, "1.1.6", 1000016L))
        assertFalse(ReleaseArtifactPolicy.releaseMetadataMatchesApk("1.1.6", 1000016L, "1.1.7", 1000016L))
        assertFalse(ReleaseArtifactPolicy.releaseMetadataMatchesApk("1.1.6", 1000016L, "1.1.6", 1000017L))
        assertFalse(ReleaseArtifactPolicy.releaseMetadataMatchesApk("1.1.6-rc.1", 1000016L, "1.1.6-rc.1", 1000016L))
    }

    @Test
    fun redirectResolutionIsBoundedAndRejectsUntrustedTargets() {
        val github = "https://github.com/eagleofthunderbolt-del/Shouter/releases/download/v1.1.6%2B1000016/Shouter.apk"
        assertEquals(
            "https://release-assets.githubusercontent.com/assets/abc",
            ReleaseArtifactPolicy.resolveRedirect(github, "https://release-assets.githubusercontent.com/assets/abc", 0, 5)
        )
        assertEquals(
            "https://release-assets.githubusercontent.com/assets/abc",
            ReleaseArtifactPolicy.resolveRedirect(github, "https://release-assets.githubusercontent.com/assets/abc", 4, 5)
        )
        assertNull(ReleaseArtifactPolicy.resolveRedirect(github, "https://evil.example/asset", 0, 5))
        assertNull(ReleaseArtifactPolicy.resolveRedirect(github, "http://release-assets.githubusercontent.com/asset", 0, 5))
        assertNull(ReleaseArtifactPolicy.resolveRedirect(github, "https://github.com/asset", 5, 5))
    }

    @Test
    fun versionComparisonRejectsMalformedAndPrereleaseVersions() {
        assertEquals(1, ReleaseArtifactPolicy.compareVersionNames("1.10.0", "1.9.9"))
        assertEquals(0, ReleaseArtifactPolicy.compareVersionNames("1.1.5", "1.1.5"))
        assertEquals(-1, ReleaseArtifactPolicy.compareVersionNames("1.1.4", "1.1.5"))
        assertNull(ReleaseArtifactPolicy.compareVersionNames("1.1.5-rc.1", "1.1.5"))
        assertNull(ReleaseArtifactPolicy.compareVersionNames("1.1.x", "1.1.5"))
    }

    @Test
    fun releaseDigestMustBeWellFormedSha256() {
        assertEquals("a".repeat(64), ReleaseArtifactPolicy.parseSha256Digest("sha256:" + "A".repeat(64)))
        assertNull(ReleaseArtifactPolicy.parseSha256Digest(null))
        assertNull(ReleaseArtifactPolicy.parseSha256Digest("sha1:" + "a".repeat(64)))
        assertNull(ReleaseArtifactPolicy.parseSha256Digest("sha256:abcd"))
    }

    @Test
    fun redirectsRequireHttpsAndExplicitGitHubHosts() {
        assertTrue(ReleaseArtifactPolicy.isAllowedHttpsUrl(
            "https://github.com/eagleofthunderbolt-del/Shouter/releases/download/v1.1.6%2B1000016/Shouter.apk",
            initialReleaseUrl = true
        ))
        assertTrue(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://release-assets.githubusercontent.com/assets/abc"))
        assertTrue(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://objects.githubusercontent.com/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("http://release-assets.githubusercontent.com/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://evil.example/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://github.com.evil.example/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://user@github.com/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://github.com:444/assets/abc"))
        assertFalse(ReleaseArtifactPolicy.isAllowedHttpsUrl("https://github.com/owner/repo/releases/download/v1/Shouter.apk", initialReleaseUrl = true))
    }

    @Test
    fun digestMismatchDetectsStagedFileMutation() {
        val expected = "a".repeat(64)
        val mutated = "b".repeat(64)
        assertTrue(ReleaseArtifactPolicy.digestMatches(expected, expected))
        assertFalse(ReleaseArtifactPolicy.digestMatches(expected, mutated))
    }

    @Test
    fun stagedApkMustStillMatchAllReleaseMetadataBeforeInstall() {
        val digest = "a".repeat(64)
        val signers = setOf("signer-sha256")
        fun valid(
            actualDigest: String = digest,
            actualVersionName: String = "1.1.6",
            actualVersionCode: Long = 1000016L,
            actualPackage: String = "com.shouter.app",
            actualSigners: Set<String> = signers
        ) = ReleaseArtifactPolicy.stagedArtifactMatches(
            expectedDigest = digest,
            actualDigest = actualDigest,
            expectedVersionName = "1.1.6",
            actualVersionName = actualVersionName,
            expectedVersionCode = 1000016L,
            actualVersionCode = actualVersionCode,
            expectedPackageName = "com.shouter.app",
            actualPackageName = actualPackage,
            expectedSignerDigests = signers,
            actualSignerDigests = actualSigners
        )

        assertTrue(valid())
        assertFalse(valid(actualDigest = "b".repeat(64)))
        assertFalse(valid(actualVersionName = "1.1.7"))
        assertFalse(valid(actualVersionCode = 1000017L))
        assertFalse(valid(actualPackage = "com.other.app"))
        assertFalse(valid(actualSigners = emptySet()))
        assertFalse(valid(actualSigners = setOf("different-signer")))
    }
}
