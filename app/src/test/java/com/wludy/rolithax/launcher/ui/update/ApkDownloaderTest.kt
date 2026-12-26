package com.wludy.rolithax.launcher.ui.update

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkDownloaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val source = "https://github.com/example/update.apk"
    private val bytes = byteArrayOf(0x50, 0x4b, 3, 4) + ByteArray(8192) { it.toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            val local = chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build()
            chain.proceed(local)
        }.build()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    @Test fun acceptsVerifiedChunkedPackageAfterTrustedRedirect() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cnb.cool/path"))
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(bytes), 512))
        val progress = mutableListOf<Float?>()
        val file = ApkDownloader.download(folder.root, source, hash, http) { progress.add(it) }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(listOf(null, 1f), progress)
        assertEquals(1, folder.root.listFiles()?.size)
        assertEquals(2, server.requestCount)
    }

    @Test fun neverRequestsOrReportsUntrustedLocation() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.invalid/blocked?private=value"))
        val error = runCatching { ApkDownloader.download(folder.root, source, hash, http) {} }.exceptionOrNull()
        assertNotNull(error)
        assertFalse(error!!.message.orEmpty().contains("private"))
        assertEquals(1, server.requestCount)
        assertTrue(folder.root.listFiles().isNullOrEmpty())
    }

    @Test fun sizeAndDigestFailuresDoNotPublishAnApk() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Length", 400L * 1024 * 1024))
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(bytes)))
        for (digest in listOf(hash, "0".repeat(64), hash)) {
            val result = runCatching { ApkDownloader.download(folder.root, source, digest, http) {} }
            assertTrue(result.isFailure)
            assertTrue(folder.root.listFiles().isNullOrEmpty())
        }
    }

    @Test fun cancellationStopsBlockedNetworkRead() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { ApkDownloader.download(folder.root, source, hash, http) {} }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(folder.root.listFiles().isNullOrEmpty())
    }

    @Test fun cleanupOnlyExpiresOwnedFiles() {
        val name = "rolithax-update-784b2a7e-b4f1-4cdc-8126-93f30d5bd8e0.apk"
        val old = File(folder.root, name).apply { writeText("old") }
        val recent = File(folder.root, "$name.part").apply { writeText("current") }
        val other = File(folder.root, "rolithax-update-not-mine.apk").apply { writeText("other") }
        val now = System.currentTimeMillis()
        listOf(old, other).forEach { assertTrue(it.setLastModified(now - TimeUnit.DAYS.toMillis(3))) }
        ApkDownloader.cleanExpired(folder.root, now)
        assertFalse(old.exists())
        assertTrue(recent.isFile)
        assertTrue(other.isFile)
    }
}
