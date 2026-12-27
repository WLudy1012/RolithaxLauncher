package com.wludy.rolithax.launcher.data.remote

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509TrustManager

data class DaemonCertificateReview(val origin: String, val fingerprint: String, val changed: Boolean)

internal class DaemonCertificateFailure(val endpoint: String, cause: Throwable) :
    IOException("无法验证 Daemon 证书，请编辑连接并核对证书指纹", cause)

internal object DaemonTls {
    private val sha256 = Regex("[a-f0-9]{64}")

    private fun HttpUrl.origin(): String = newBuilder().encodedPath("/").build().toString().removeSuffix("/")
    private fun X509Certificate.fingerprint(): String = encoded.toByteString().sha256().hex()

    fun origin(endpoint: String): String? = pairingEndpoint(endpoint)?.takeIf { it.isHttps }?.origin()

    fun forEndpoints(certificates: Map<String, String>, endpoints: List<String>): Map<String, String> {
        val allowed = endpoints.mapNotNull(::origin).toSet()
        return certificates.filterKeys { it in allowed }
    }

    fun validate(certificates: Map<String, String>) {
        require(certificates.all { (key, value) -> origin(key) == key && sha256.matches(value) }) { "保存的证书指纹无效" }
    }

    fun isCertificateFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .take(16).any { it is SSLPeerUnverifiedException || it is SSLHandshakeException || it is CertificateException }

    fun configure(builder: OkHttpClient.Builder, endpoint: String, certificates: Map<String, String>) {
        val base = requireNotNull(pairingEndpoint(endpoint)) { "Daemon 地址无效" }
        builder.followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            if (url.scheme != base.scheme || url.host != base.host || url.port != base.port) {
                throw IOException("拒绝向其他地址发送 Daemon 请求")
            }
            chain.proceed(request)
        }
        if (!base.isHttps) return
        val expected = certificates[base.origin()] ?: return
        require(sha256.matches(expected)) { "证书指纹无效" }
        val manager = CertificatePolicy(expected)
        builder.sslSocketFactory(manager.socketFactory(), manager)
            .hostnameVerifier { host, session ->
                host == base.host && (session.peerCertificates.firstOrNull() as? X509Certificate)?.fingerprint() == expected
            }
    }

    fun review(endpoint: String, certificates: Map<String, String>): DaemonCertificateReview? {
        val origin = origin(endpoint) ?: return null
        val policy = CertificatePolicy(null)
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(6, TimeUnit.SECONDS)
            .sslSocketFactory(policy.socketFactory(), policy)
            .build()
        try {
            // 仅获取握手证书。没有预先核对过的指纹时，握手一定会终止。
            client.newCall(Request.Builder().url(origin).head().build()).execute().close()
        } catch (_: IOException) {
            val fingerprint = policy.presented ?: return null
            if (certificates[origin] != fingerprint) {
                return DaemonCertificateReview(origin, fingerprint, certificates.containsKey(origin))
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
        return null
    }

    private class CertificatePolicy(private val expected: String?) : X509TrustManager {
        var presented: String? = null
            private set

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("不支持客户端证书")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("缺少服务器证书")
            leaf.checkValidity()
            val actual = leaf.fingerprint()
            presented = actual
            if (expected == null || actual != expected) throw CertificateException("未经确认的服务器证书")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        fun socketFactory() = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(this@CertificatePolicy), null)
        }.socketFactory
    }
}
