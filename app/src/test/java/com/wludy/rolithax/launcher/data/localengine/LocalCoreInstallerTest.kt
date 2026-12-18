package com.wludy.rolithax.launcher.data.localengine

import com.wludy.rolithax.launcher.data.InstanceRepository
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class LocalCoreInstallerTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun verifiedMirrorCompletesServerAndPreservesManualEula() = runBlocking {
        MockWebServer().use { http ->
            val content = "fixture core"
            val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) }
            http.enqueue(MockResponse().setBody("unverified"))
            http.enqueue(MockResponse().setBody(content))
            val sources = listOf("primary", "mirror").map { http.url("/$it").toString() to digest }
            val dir = files.newFolder("qa")
            val (jar, meta) = LocalCoreInstaller(InstanceRepository(), allowedHosts = null).installFromUrls(
                sources, "paper", "1.20.4", dir, LocalInstanceMeta(name = "QA"), agreeEula = false,
            ).getOrThrow()

            assertEquals(content, jar.readText())
            assertEquals("1.20.4", meta.coreVersion)
            assertTrue(dir.resolve(ServerFiles.META_NAME).isFile)
            assertTrue(dir.resolve(ServerFiles.EULA_NAME).readLines().contains("eula=false"))
            assertFalse(dir.resolve("server.jar.part").exists())
            assertEquals(2, http.requestCount)
        }
    }

    @Test
    fun untrustedCoreHostIsRejectedBeforeAnyRequest() = runBlocking {
        val dir = files.newFolder("blocked")
        val error = runCatching {
            LocalCoreInstaller(InstanceRepository()).installFromUrls(
                listOf("https://evil.example/core.jar" to "a".repeat(64)),
                "paper", "1.20.4", dir, LocalInstanceMeta(name = "QA"), agreeEula = false,
            ).getOrThrow()
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("域名不受支持"))
    }
}
