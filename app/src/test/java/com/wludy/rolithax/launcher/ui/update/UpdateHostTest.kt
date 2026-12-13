package com.wludy.rolithax.launcher.ui.update

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateHostTest {
    @Test
    fun cnbReleaseAndItsAssetRedirectAreTrusted() {
        assertTrue(isTrustedUpdateHost("cnb.cool"))
        assertTrue(isTrustedUpdateHost("asset.cnb.cool"))
        assertTrue(isTrustedUpdateHost("ASSET.CNB.COOL"))
    }

    @Test
    fun githubHostsAreTrusted() {
        assertTrue(isTrustedUpdateHost("github.com"))
        assertTrue(isTrustedUpdateHost("release-assets.githubusercontent.com"))
    }

    @Test
    fun lookalikeAndEmptyHostsAreRejected() {
        assertFalse(isTrustedUpdateHost("evilcnb.cool"))
        assertFalse(isTrustedUpdateHost("cnb.cool.evil.com"))
        assertFalse(isTrustedUpdateHost("raw.githubusercontent.com"))
        assertFalse(isTrustedUpdateHost(""))
        assertFalse(isTrustedUpdateHost(null))
    }

    @Test
    fun updateDownloadUrlRequiresHttpsTrustedHostAndDefaultPort() {
        assertNotNull(trustedUpdateUrl("https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.6/RolithaxLauncher.apk".toHttpUrlOrNull()))
        assertNotNull(trustedUpdateUrl("https://asset.cnb.cool/assets/t/token".toHttpUrlOrNull()))
        assertNotNull(trustedUpdateUrl("https://github.com/WLudy1012/RolithaxLauncher/releases/download/v1.8.6/RolithaxLauncher.apk".toHttpUrlOrNull()))
    }

    @Test
    fun updateDownloadUrlRejectsUnsafeTargets() {
        // 非 HTTPS、非默认端口、带内嵌凭据、白名单外域名都必须拒绝
        assertNull(trustedUpdateUrl("http://cnb.cool/x.apk".toHttpUrlOrNull()))
        assertNull(trustedUpdateUrl("https://cnb.cool:8443/x.apk".toHttpUrlOrNull()))
        assertNull(trustedUpdateUrl("https://user:pass@cnb.cool/x.apk".toHttpUrlOrNull()))
        assertNull(trustedUpdateUrl("https://evil.com/x.apk".toHttpUrlOrNull()))
        assertNull(trustedUpdateUrl(null))
    }
}
