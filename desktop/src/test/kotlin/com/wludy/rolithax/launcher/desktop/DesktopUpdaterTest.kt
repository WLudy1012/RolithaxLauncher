package com.wludy.rolithax.launcher.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopUpdaterTest {

    private val hash = "a".repeat(64)

    private fun release(
        tag: String = "v1.9.2",
        prerelease: Boolean = false,
        draft: Boolean = false,
        body: String = "release notes",
        digest: String? = null,
        useCnbFields: Boolean = false,
    ) = if (useCnbFields) {
        """
        {"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"body":"$body",
         "assets":[{"name":"RolithaxLauncher-Linux.tar.gz","size":90000000,
                    "browser_download_url":"https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/$tag/RolithaxLauncher-Linux.tar.gz",
                    "hash_value":"$hash"}]}
        """.trimIndent()
    } else {
        """
        {"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"body":"$body",
         "assets":[{"name":"RolithaxLauncher-Linux.tar.gz","size":90000000,
                    "browser_download_url":"https://github.com/WLudy1012/RolithaxLauncher/releases/download/$tag/RolithaxLauncher-Linux.tar.gz",
                    "digest":"sha256:$hash"}]}
        """.trimIndent()
    }

    @Test
    fun parsesGithubReleaseWithDigest() {
        val update = DesktopUpdater.parseRelease(release())
        assertNotNull(update)
        assertEquals("v1.9.2", update.tag)
        assertEquals("1.9.2", update.version)
        assertEquals(hash, update.sha256)
        assertTrue(update.url.startsWith("https://github.com/"))
    }

    @Test
    fun parsesCnbReleaseWithHashValue() {
        val update = DesktopUpdater.parseRelease(release(useCnbFields = true))
        assertNotNull(update)
        assertEquals(hash, update.sha256)
        assertTrue(update.url.startsWith("https://cnb.cool/"))
    }

    @Test
    fun rejectsPrereleasesDraftsAndMissingHash() {
        assertNull(DesktopUpdater.parseRelease(release(tag = "v1.9.2-Beta", prerelease = true)))
        assertNull(DesktopUpdater.parseRelease(release(draft = true)))
        val withoutDigest = """
            {"tag_name":"v1.9.2","draft":false,"prerelease":false,
             "assets":[{"name":"RolithaxLauncher-Linux.tar.gz","size":1,
                        "browser_download_url":"https://github.com/x/y"}]}
        """.trimIndent()
        assertNull(DesktopUpdater.parseRelease(withoutDigest))
    }

    @Test
    fun fallsBackToReleaseNotesHashTable() {
        val body = "| `RolithaxLauncher-Linux.tar.gz` | `$hash` |"
        val update = DesktopUpdater.parseRelease(
            """
            {"tag_name":"v1.9.2","draft":false,"prerelease":false,"body":"$body",
             "assets":[{"name":"RolithaxLauncher-Linux.tar.gz","size":1,
                        "browser_download_url":"https://github.com/x/y"}]}
            """.trimIndent(),
        )
        assertNotNull(update)
        assertEquals(hash, update.sha256)
    }

    @Test
    fun stableVersionIgnoresBetaButKeepsForce() {
        assertNull(DesktopUpdater.stableVersion("v1.9.2-Beta"))
        assertEquals("1.9.2", DesktopUpdater.stableVersion("v1.9.2-Force"))
        assertEquals("1.9.2", DesktopUpdater.stableVersion("v1.9.2"))
    }

    @Test
    fun versionComparisonHandlesDifferentLengths() {
        assertTrue(DesktopUpdater.isNewerVersion("1.9.2", "1.9.1"))
        assertTrue(DesktopUpdater.isNewerVersion("1.10.0", "1.9.9"))
        assertFalse(DesktopUpdater.isNewerVersion("1.8.6", "1.9.2"))
        assertFalse(DesktopUpdater.isNewerVersion("1.9.2", "1.9.2"))
        assertTrue(DesktopUpdater.isNewerVersion("1.9.2.1", "1.9.2"))
    }

    @Test
    fun forceAndBetaCurrentVersionsAreNormalizedForComparison() {
        assertEquals("1.9.2", DesktopUpdater.normalizeCurrentVersion("1.9.2-Force"))
        assertEquals("1.9.2", DesktopUpdater.normalizeCurrentVersion("1.9.2"))
        assertEquals("1.9.3", DesktopUpdater.normalizeCurrentVersion("1.9.3-Beta"))
        assertEquals("1.9.2.1", DesktopUpdater.normalizeCurrentVersion("1.9.2.1"))
        assertEquals("0.0.0", DesktopUpdater.normalizeCurrentVersion("dev"))
        assertFalse(DesktopUpdater.isNewerVersion("1.9.2", DesktopUpdater.normalizeCurrentVersion("1.9.2-Force")))
    }

    @Test
    fun downloadUrisMustUseTrustedHttpsHosts() {
        assertTrue(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://github.com/a/b")))
        assertTrue(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://release-assets.githubusercontent.com/a")))
        assertTrue(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://asset.cnb.cool/a")))
        assertFalse(DesktopUpdater.isTrustedUpdateUri(java.net.URI("http://github.com/a")))
        assertFalse(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://evil.example/a")))
        assertFalse(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://evilcnb.cool/a")))
        assertFalse(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://github.com:8443/a")))
        assertFalse(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://api.github.com/a")))
        assertTrue(DesktopUpdater.isTrustedUpdateUri(java.net.URI("https://api.github.com/a"), metadata = true))
    }

    @Test
    fun unsafeTagIsRejected() {
        assertNull(DesktopUpdater.parseRelease(release(tag = "v1.9.2/../../evil")))
    }
}
