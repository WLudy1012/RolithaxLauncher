package com.wludy.rolithax.launcher.data.localengine

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class LocalDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var dir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dir = Files.createTempDirectory("local-downloader-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun payload(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun chunkedResponseUsesSizeHintForProgressAndCompletes() = runBlocking {
        // CNB raw 运行时归档是 chunked（没有 Content-Length）：进度与完整性检查要依赖调用方给的提示值
        val bytes = payload(64 * 1024)
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(bytes), 8 * 1024))
        val target = File(dir, "jre17-arm64.tar.xz")
        val progress = mutableListOf<Float>()

        LocalDownloader.downloadVerified(
            url = server.url("/runtimes/android/jre17-arm64.tar.xz").toString(),
            target = target,
            expectedHash = sha256(bytes),
            algorithm = "SHA-256",
            onProgress = { progress += it },
            totalBytesHint = bytes.size.toLong(),
        )

        assertArrayEquals(bytes, target.readBytes())
        assertTrue("进度应推进到接近 100%（实际 ${progress.lastOrNull()}）", (progress.lastOrNull() ?: 0f) > 0.99f)
    }

    @Test
    fun chunkedResponseShorterThanHintFailsIntegrityCheck() = runBlocking {
        val bytes = payload(1024)
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(bytes), 256))
        val target = File(dir, "short.tar.xz")

        try {
            LocalDownloader.downloadVerified(
                url = server.url("/short.tar.xz").toString(),
                target = target,
                expectedHash = sha256(bytes),
                algorithm = "SHA-256",
                totalBytesHint = 2048,
            )
            fail("实际长度小于提示值时应判定下载不完整")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("不完整"))
        }
        assertEquals(false, target.exists())
    }

    @Test
    fun contentLengthProbesWithHeadRequest() = runBlocking {
        server.enqueue(MockResponse().setBody("0123456789"))

        val length = LocalDownloader.contentLength(server.url("/runtimes/android/jre8-universal.tar.xz").toString())

        assertEquals(10L, length)
        assertEquals("HEAD", server.takeRequest().method)
    }

    @Test
    fun contentLengthReturnsZeroWhenProbeFails() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))

        assertEquals(0L, LocalDownloader.contentLength(server.url("/missing.tar.xz").toString()))
    }
}
