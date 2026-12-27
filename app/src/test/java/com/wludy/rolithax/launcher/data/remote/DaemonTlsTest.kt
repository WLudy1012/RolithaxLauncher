package com.wludy.rolithax.launcher.data.remote

import com.google.gson.Gson
import com.wludy.rolithax.launcher.data.DaemonConfig
import com.wludy.rolithax.launcher.data.DaemonRegistry
import com.wludy.rolithax.launcher.data.validateDaemonRecords
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class DaemonTlsTest {
    private fun server(cert: HeldCertificate) = MockWebServer().apply {
        val credentials = HandshakeCertificates.Builder().heldCertificate(cert).build()
        useHttps(credentials.sslSocketFactory(), false)
        start()
    }

    @Test
    fun untrustedDaemonNeedsExactApprovalBeforeReceivingCredentials() = runBlocking {
        val certificate = HeldCertificate.Builder().commonName("local-test").build()
        server(certificate).use { server ->
            val registry = DaemonRegistry()
            val url = server.url("/daemon/").toString()
            val config = DaemonConfig(baseUrl = url, apiKey = "fixture")
            try {
                val first = runCatching { registry.verifyConnection(config) }.exceptionOrNull()
                assertTrue(first?.javaClass?.name, first is DaemonCertificateFailure)
                val review = requireNotNull(DaemonTls.review(url, emptyMap()))
                assertEquals(server.url("/").toString().removeSuffix("/"), review.origin)
                assertEquals(certificate.certificate.encoded.toByteString().sha256().hex(), review.fingerprint)
                assertEquals(0, server.requestCount)

                val approved = config.copy(trustedCertificates = mapOf(review.origin to review.fingerprint))
                server.enqueue(MockResponse().setBody("""{"code":200,"data":{"version":"test"}}"""))
                assertTrue(registry.verifyConnection(approved).result.isSuccess)
                assertEquals("fixture", server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("x-api-key"))
                assertEquals(1, server.requestCount)
            } finally {
                registry.close()
            }
        }
    }

    @Test
    fun changedCertificateOrDifferentPortDoesNotReuseTrust() = runBlocking {
        val certificate = HeldCertificate.Builder().commonName("new").build()
        server(certificate).use { server ->
            val registry = DaemonRegistry()
            try {
                val url = server.url("/").toString()
                val origin = requireNotNull(DaemonTls.origin(url))
                val trusted = mapOf(origin to "0".repeat(64))
                val review = requireNotNull(DaemonTls.review(url, trusted))
                assertTrue(review.changed)
                val otherPort = if (server.port == 8443) 8444 else 8443
                val other = server.url("/").newBuilder().port(otherPort).build().toString().removeSuffix("/")
                for (pins in listOf(trusted, mapOf(other to review.fingerprint))) {
                    val config = DaemonConfig(baseUrl = url, apiKey = "fixture", trustedCertificates = pins)
                    assertTrue(runCatching { registry.verifyConnection(config) }.exceptionOrNull() is DaemonCertificateFailure)
                }
                assertEquals(0, server.requestCount)
            } finally {
                registry.close()
            }
        }
    }

    @Test
    fun expiredCertificateCannotBeApproved() {
        val expired = HeldCertificate.Builder().commonName("expired").validityInterval(0L, 60_000L).build()
        server(expired).use { server ->
            assertNull(DaemonTls.review(server.url("/").toString(), emptyMap()))
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun daemonClientRejectsAbsoluteRequestsForOtherOrigins() {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                val client = ApiClient.buildDaemonConnection(first.url("/").toString(), "fixture").client
                try {
                    second.enqueue(MockResponse().setResponseCode(200))
                    val request = Request.Builder().url(second.url("/")).build()
                    assertTrue(runCatching { client.newCall(request).execute().close() }.isFailure)
                    assertEquals(0, second.requestCount)
                } finally {
                    client.connectionPool.evictAll()
                    client.dispatcher.executorService.shutdown()
                }
            }
        }
    }

    @Test
    fun oldRecordsUseSystemTrustAndEditedAddressesDropUnusedApprovals() {
        val old = Gson().fromJson("""{"id":"a","baseUrl":"https://host.test"}""", DaemonConfig::class.java)
        validateDaemonRecords(listOf(old))
        assertTrue(old.trustedCertificates.isEmpty())
        assertNull(DaemonTls.origin("http://host.test"))
        assertNull(DaemonTls.origin("https://username@host.test"))
        val map = mapOf("https://host.test" to "a".repeat(64), "https://other.test" to "b".repeat(64))
        val kept = DaemonTls.forEndpoints(map, listOf("https://HOST.test:443/base", "http://other.test"))
        assertEquals(setOf("https://host.test"), kept.keys)
        assertTrue(runCatching { DaemonTls.validate(mapOf("https://host.test" to "invalid")) }.isFailure)
    }
}
