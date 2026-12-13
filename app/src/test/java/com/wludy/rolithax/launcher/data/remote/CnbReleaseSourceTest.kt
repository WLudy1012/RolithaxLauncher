package com.wludy.rolithax.launcher.data.remote

import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CnbReleaseSourceTest {

    @Test
    fun parsesTagRefsFromGitRefAdvertisement() {
        val text = listOf(
            "001e# service=git-upload-pack",
            "0000",
            "003edf9af4ad9fae4f8714da322bfb1aa9373ec68a21 refs/tags/v1.0.0",
            "004215588f5a4a9ae4f3b918f02ea308e0f69def78f9 refs/tags/v1.2.10^{}",
            "0044930c90dc57897f70adbcd4184c363a005ce2951e refs/tags/v1.2.14-Beta",
            "003fbfbb8e1e17a06e28a2b0a3a06e7fd8bd97f2f31 refs/heads/main",
            "0000",
        ).joinToString("\n")

        val tags = CnbReleaseSource.parseRefAdvertisement(text)

        assertEquals(listOf("v1.0.0", "v1.2.10", "v1.2.14-Beta"), tags)
    }

    @Test
    fun extractsNextDataScriptBody() {
        val html = """<html><body><script id="__NEXT_DATA__" type="application/json">{"a":1}</script></body></html>"""

        val json = CnbReleaseSource.extractNextData(html)

        assertEquals("{\"a\":1}", json)
    }

    @Test
    fun extractNextDataReturnsNullWhenAbsent() {
        assertNull(CnbReleaseSource.extractNextData("<html><body>no data</body></html>"))
    }

    @Test
    fun mapsReleasePayloadWithExactSizeAndDigest() {
        val json = """
            {"props":{"pageProps":{"releasesDetailData":{"release":{
              "tagRef":"refs/tags/v1.8.0",
              "title":"v1.8.0",
              "body":"# notes\n| `app-release.apk` | 48 MB | `539ac5268fd189817c3dbfa19d1672ec56b103db5e66785c61600e4930406454` |",
              "isPrerelease":false,
              "publishedAt":"2026-10-18T05:41:07Z",
              "assets":[
                {"name":"app-release.apk","path":"/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release.apk","hashAlgo":"sha256","hashValue":"539ac5268fd189817c3dbfa19d1672ec56b103db5e66785c61600e4930406454","sizeInByte":50058089},
                {"name":"app-release-lite.apk","path":"/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release-lite.apk","hashAlgo":"sha256","hashValue":"5e0fce4f19fcba8eec32051010ab5622f7e9481f2de4b42af8cda7094c0eb179","sizeInByte":11991596}
              ]
            }}}}}
        """.trimIndent()

        val release = CnbReleaseSource.parseReleasePayload(json, "v1.8.0")

        requireNotNull(release)
        assertEquals("v1.8.0", release.tagName)
        assertEquals(false, release.prerelease)
        assertTrue(release.body.orEmpty().contains("app-release.apk"))
        val full = release.assets.first { it.name == "app-release.apk" }
        assertEquals("https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.0/app-release.apk", full.browserDownloadUrl)
        assertEquals(50058089L, full.size)
        assertEquals("sha256:539ac5268fd189817c3dbfa19d1672ec56b103db5e66785c61600e4930406454", full.digest)
    }

    @Test
    fun releasePayloadWithoutReleaseOrAssetsYieldsNull() {
        val empty = """{"props":{"pageProps":{"releasesDetailData":{"release":null}}}}"""
        val noAssets = """{"props":{"pageProps":{"releasesDetailData":{"release":{"tagRef":"refs/tags/v1.8.0"}}}}}"""
        val garbage = "not-json"

        assertNull(CnbReleaseSource.parseReleasePayload(empty, "v1.8.0"))
        assertNull(CnbReleaseSource.parseReleasePayload(garbage, "v1.8.0"))
        val mapped = CnbReleaseSource.parseReleasePayload(noAssets, "v1.8.0")
        requireNotNull(mapped)
        assertTrue(mapped.assets.isEmpty())
        assertEquals("v1.8.0", mapped.tagName)
    }

    @Test
    fun draftReleasePayloadIsRejectedEvenWithAssets() {
        val draft = """
            {"props":{"pageProps":{"releasesDetailData":{"release":{
              "tagRef":"refs/tags/v1.9.0",
              "isDraft":true,
              "assets":[
                {"name":"RolithaxLauncher.apk","path":"/WLudy/RolithaxLauncher/-/releases/download/v1.9.0/RolithaxLauncher.apk","sizeInByte":14648206}
              ]
            }}}}}
        """.trimIndent()

        assertNull(CnbReleaseSource.parseReleasePayload(draft, "v1.9.0"))
    }

    @Test
    fun readCappedReadsBodiesShorterThanLimit() {
        // 回归：okio 的 readUtf8(byteCount) 是精确读取，正文不足上限时曾抛 EOFException，
        // 导致 CNB 元数据回退 100% 失效。
        val body = """{"tag_name":"v1.8.6"}""".toResponseBody(null)

        assertEquals("""{"tag_name":"v1.8.6"}""", CnbReleaseSource.readCapped(body, 4L * 1024 * 1024))
    }

    @Test
    fun readCappedRejectsDeclaredOversize() {
        val body = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = 10L
            override fun source(): BufferedSource = Buffer().writeUtf8("0123456789")
        }

        try {
            CnbReleaseSource.readCapped(body, 5)
            fail("声明长度超过上限时应失败")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("响应过大"))
        }
    }

    @Test
    fun readCappedRejectsStreamingOversizeWithoutContentLength() {
        val body = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source(): BufferedSource = Buffer().writeUtf8("0123456789")
        }

        try {
            CnbReleaseSource.readCapped(body, 5)
            fail("实际内容超过上限时应失败")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("响应过大"))
        }
    }

    @Test
    fun parsesReleaseJsonPayload() {
        val json = """
            {
              "id":"2126691122225373184",
              "tag_name":"v1.8.6",
              "name":"v1.8.6",
              "body":"# notes",
              "draft":false,
              "prerelease":false,
              "is_latest":true,
              "published_at":"2026-11-28T14:54:10Z",
              "assets":[
                {"name":"RolithaxLauncher.apk","path":"/WLudy/RolithaxLauncher/-/releases/download/v1.8.6/RolithaxLauncher.apk","browser_download_url":"https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.6/RolithaxLauncher.apk","hash_value":"ea43f910b48ee6e40587dbf225b9285447f014eb23ae34e109bfe4c86f1a382e","size":14648206}
              ]
            }
        """.trimIndent()

        val release = requireNotNull(CnbReleaseSource.parseReleaseJson(json, "v1.8.6"))

        assertEquals("v1.8.6", release.tagName)
        assertEquals(false, release.prerelease)
        val apk = release.assets.single()
        assertEquals("RolithaxLauncher.apk", apk.name)
        assertEquals(14_648_206L, apk.size)
        assertEquals("sha256:ea43f910b48ee6e40587dbf225b9285447f014eb23ae34e109bfe4c86f1a382e", apk.digest)
        assertEquals(
            "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download/v1.8.6/RolithaxLauncher.apk",
            apk.browserDownloadUrl,
        )
    }

    @Test
    fun draftJsonReleaseIsRejected() {
        val json = """
            {"tag_name":"v1.9.0","draft":true,
             "assets":[{"name":"RolithaxLauncher.apk","path":"/WLudy/RolithaxLauncher/-/releases/download/v1.9.0/RolithaxLauncher.apk","size":14648206}]}
        """.trimIndent()

        assertNull(CnbReleaseSource.parseReleaseJson(json, "v1.9.0"))
    }
}
