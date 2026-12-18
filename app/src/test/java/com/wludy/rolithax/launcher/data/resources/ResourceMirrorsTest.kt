package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceMirrorsTest {
    @Test
    fun allowedHostsCoverModrinthCurseForgeAndMirrors() {
        assertEquals("mod.mcimirror.top", ResourceMirrors.MCIM_HOST)
        assertEquals("v2.mirrors.mslmc.cn", ResourceMirrors.MSLMC_MIRROR_HOST)
        assertEquals(
            setOf(
                "cdn.modrinth.com",
                "cdn.modrinth.net",
                "edge.forgecdn.net",
                "mediafilez.forgecdn.net",
                "mod.mcimirror.top",
                "v2.mirrors.mslmc.cn",
            ),
            ResourceMirrors.ALLOWED_RESOURCE_DOWNLOAD_HOSTS,
        )
        assertTrue(ResourceMirrors.isAllowedDownloadHost("CDN.MODRINTH.COM"))
        assertTrue(ResourceMirrors.isAllowedDownloadHost("v2.mirrors.mslmc.cn"))
        assertFalse(ResourceMirrors.isAllowedDownloadHost("evil.example.com"))
    }

    @Test
    fun allowedDownloadUrlRequiresHttpsAllowedHostAndNoCredentials() {
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://cdn.modrinth.com/data/AANobbMI/versions/abc/mod.jar"))
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://cdn.modrinth.net/data/AANobbMI/versions/abc/mod.jar"))
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://edge.forgecdn.net/files/1234/567/mod.jar"))
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://mediafilez.forgecdn.net/files/1234/567/mod.jar"))
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://mod.mcimirror.top/data/AANobbMI/versions/abc/mod.jar"))
        assertTrue(ResourceMirrors.isAllowedDownloadUrl("https://v2.mirrors.mslmc.cn/resources/curseforge/1234/567/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("http://cdn.modrinth.com/data/AANobbMI/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("https://user:pass@cdn.modrinth.com/data/AANobbMI/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("https://cdn.modrinth.com:8443/data/AANobbMI/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("https://cdn.modrinth.com.evil.example/data/AANobbMI/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("https://cdn.modrinth.com@evil.example/data/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("https://evil.example/files/1/2/mod.jar"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl("not a url"))
        assertFalse(ResourceMirrors.isAllowedDownloadUrl(""))
    }

    @Test
    fun modrinthCandidatesPreferMcimThenMslmcThenOriginal() {
        val original = "https://cdn.modrinth.com/data/AANobbMI/versions/abc123/mod.jar"
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/data/AANobbMI/versions/abc123/mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/modrinth/AANobbMI/versions/abc123/mod.jar",
                original,
            ),
            ResourceMirrors.modrinthDownloadUrls(original),
        )
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/data/proj/versions/v1/My%20Mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/modrinth/proj/versions/v1/My%20Mod.jar",
                "https://cdn.modrinth.net/data/proj/versions/v1/My%20Mod.jar",
            ),
            ResourceMirrors.modrinthDownloadUrls("https://cdn.modrinth.net/data/proj/versions/v1/My%20Mod.jar"),
        )
    }

    @Test
    fun modrinthCandidatesPreserveQueryAndKeepStableDeduplicatedOrder() {
        val original = "https://cdn.modrinth.com/data/proj/versions/v1/mod.jar?download=1&mirror=0"
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/data/proj/versions/v1/mod.jar?download=1&mirror=0",
                "https://v2.mirrors.mslmc.cn/resources/modrinth/proj/versions/v1/mod.jar?download=1&mirror=0",
                original,
            ),
            ResourceMirrors.modrinthDownloadUrls(original),
        )
        // 路径中本身带 data 段也仍然只生成一次候选。
        val nested = "https://cdn.modrinth.com/data/data/x.jar"
        val candidates = ResourceMirrors.modrinthDownloadUrls(nested)
        assertEquals(3, candidates.size)
        assertEquals(candidates.distinct(), candidates)
        assertEquals(nested, candidates.last())
    }

    @Test
    fun modrinthCandidatesDoNotRewriteUnknownOrUnsafeUrls() {
        listOf(
            "https://cdn.modrinth.com/other/proj/mod.jar",
            "https://cdn.modrinth.com/data/",
            "https://cdn.modrinth.com/data/proj/",
            "https://cdn.modrinth.com/data/%2e%2e/secret.jar",
            "http://cdn.modrinth.com/data/proj/mod.jar",
            "https://cdn.modrinth.com:8443/data/proj/mod.jar",
            "https://user:pass@cdn.modrinth.com/data/proj/mod.jar",
            "https://cdn.modrinth.com.evil.example/data/proj/mod.jar",
            "https://mod.mcimirror.top/data/proj/mod.jar",
            "https://evil.example/data/proj/mod.jar",
        ).forEach { original ->
            assertEquals(original, ResourceMirrors.modrinthDownloadUrls(original).single())
        }
    }

    @Test
    fun curseForgeCandidatesUseOriginalPathSegmentsInStableOrder() {
        val original = "https://edge.forgecdn.net/files/1234/567/My%20Mod.jar"
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/files/1234/567/My%20Mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/curseforge/1234/567/My%20Mod.jar",
                original,
            ),
            ResourceMirrors.curseforgeDownloadUrls(original, 1234567L, "My Mod.jar"),
        )
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/files/1/350/mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/curseforge/1/350/mod.jar",
                "https://mediafilez.forgecdn.net/files/1/350/mod.jar",
            ),
            ResourceMirrors.curseforgeDownloadUrls("https://mediafilez.forgecdn.net/files/1/350/mod.jar", 0L, ""),
        )
        val candidates = ResourceMirrors.curseforgeDownloadUrls(original, 1234567L, "My Mod.jar")
        assertEquals(candidates.distinct(), candidates)
    }

    @Test
    fun curseForgeDirectUrlUsesRawRemainderWithoutZeroPadding() {
        assertEquals("https://edge.forgecdn.net/files/1234/567/mod.jar", ResourceMirrors.curseforgeDirectUrl(1234567L, "mod.jar"))
        assertEquals("https://edge.forgecdn.net/files/0/42/My%20Mod.jar", ResourceMirrors.curseforgeDirectUrl(42L, "My Mod.jar"))
        assertEquals("https://edge.forgecdn.net/files/7947/43/mod.jar", ResourceMirrors.curseforgeDirectUrl(7947043L, "mod.jar"))
        assertNull(ResourceMirrors.curseforgeDirectUrl(0L, "mod.jar"))
        assertNull(ResourceMirrors.curseforgeDirectUrl(42L, "../evil.jar"))
    }

    @Test
    fun curseForgeCandidatesBuildFromFileIdWhenOriginalIsMissing() {
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/files/1234/567/My%20Mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/curseforge/1234/567/My%20Mod.jar",
                "https://edge.forgecdn.net/files/1234/567/My%20Mod.jar",
            ),
            ResourceMirrors.curseforgeDownloadUrls(null, 1234567L, "My Mod.jar"),
        )
        assertEquals(
            listOf(
                "https://mod.mcimirror.top/files/0/42/mod.jar",
                "https://v2.mirrors.mslmc.cn/resources/curseforge/0/42/mod.jar",
                "https://edge.forgecdn.net/files/0/42/mod.jar",
            ),
            ResourceMirrors.curseforgeDownloadUrls("", 42L, "mod.jar"),
        )
        assertTrue(ResourceMirrors.curseforgeDownloadUrls("   ", 42L, "../evil.jar").isEmpty())
        assertTrue(ResourceMirrors.curseforgeDownloadUrls(null, 0L, "mod.jar").isEmpty())
        assertTrue(ResourceMirrors.curseforgeDownloadUrls(null, 42L, "").isEmpty())
    }

    @Test
    fun curseForgeCandidatesRejectUnsafeOrNonCanonicalInputs() {
        listOf(
            "../evil.jar",
            "dir/mod.jar",
            "dir\\mod.jar",
            "C:mod.jar",
            "mod.jar?x=1",
            "mod.jar#fragment",
            " mod.jar",
            "mod.jar ",
            "..",
            ".",
        ).forEach { name ->
            assertFalse("应拒绝不安全文件名：$name", ResourceMirrors.isSafeResourceFileName(name))
            assertTrue("不应由不安全文件名构造直链：$name", ResourceMirrors.curseforgeDownloadUrls(null, 42L, name).isEmpty())
        }
        assertTrue(ResourceMirrors.isSafeResourceFileName("My Mod-1.0+build 3.jar"))
        assertTrue(ResourceMirrors.isSafeResourceFileName("100%.jar"))

        // 原 URL 的路径不符合 /files/{a}/{b}/{name}，或含 query/fragment/非数字段/凭据，只返回原 URL 交给调用方拒绝。
        listOf(
            "https://edge.forgecdn.net/other/1/350/mod.jar",
            "https://edge.forgecdn.net/files/1/350/mod.jar?x=1",
            "https://edge.forgecdn.net/files/1/350/mod.jar#frag",
            "https://edge.forgecdn.net/files/1/350/",
            "https://edge.forgecdn.net/files/1/350/mod.jar/extra",
            "https://edge.forgecdn.net/files/a/350/mod.jar",
            "https://edge.forgecdn.net/files/1/350/%2e%2e%2fevil.jar",
            "http://edge.forgecdn.net/files/1/350/mod.jar",
            "https://edge.forgecdn.net:8443/files/1/350/mod.jar",
            "https://user@edge.forgecdn.net/files/1/350/mod.jar",
            "https://edge.forgecdn.net.evil.example/files/1/350/mod.jar",
            "https://cdn.modrinth.com/data/proj/mod.jar",
        ).forEach { original ->
            assertEquals(original, ResourceMirrors.curseforgeDownloadUrls(original, 0L, "").single())
        }

        // 合法原 URL 但调用方传入不安全文件名时不生成镜像，只保留原 URL 供白名单校验。
        val valid = "https://edge.forgecdn.net/files/1/350/mod.jar"
        assertEquals(listOf(valid), ResourceMirrors.curseforgeDownloadUrls(valid, 350L, "../evil.jar"))
    }

    @Test
    fun resourceDownloadUrlsDispatchesByHost() {
        val modrinth = "https://cdn.modrinth.com/data/proj/versions/v1/mod.jar"
        assertEquals(ResourceMirrors.modrinthDownloadUrls(modrinth), ResourceMirrors.resourceDownloadUrls(modrinth))

        val curseForge = "https://edge.forgecdn.net/files/1234/567/My%20Mod.jar"
        assertEquals(ResourceMirrors.curseforgeDownloadUrls(curseForge, 0L, ""), ResourceMirrors.resourceDownloadUrls(curseForge))

        assertEquals(listOf("https://evil.example/mod.jar"), ResourceMirrors.resourceDownloadUrls("https://evil.example/mod.jar"))
        assertEquals(
            listOf("https://mod.mcimirror.top/files/1234/567/My%20Mod.jar"),
            ResourceMirrors.resourceDownloadUrls("https://mod.mcimirror.top/files/1234/567/My%20Mod.jar"),
        )
    }
}
