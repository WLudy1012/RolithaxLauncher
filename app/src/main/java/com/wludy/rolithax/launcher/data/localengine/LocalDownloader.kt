package com.wludy.rolithax.launcher.data.localengine

import com.wludy.rolithax.launcher.data.remote.readCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 通用下载器：流式下载到临时文件，完成长度和 SHA-256 校验后原子替换目标。
 */
object LocalDownloader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()
    private val redirectSafeClient = client.newBuilder().followRedirects(false).build()

    /** 下载 [url] 到 [target]，必须提供可信 SHA-256。 */
    suspend fun download(
        url: String,
        target: File,
        expectedSha256: String,
        allowedHosts: Set<String>? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadVerified(url, target, expectedSha256, "SHA-256", onProgress, allowedHosts = allowedHosts)

    suspend fun downloadVerified(
        url: String,
        target: File,
        expectedHash: String,
        algorithm: String,
        onProgress: (Float) -> Unit = {},
        allowedHosts: Set<String>? = null,
        maxBytes: Long? = null,
        followRedirects: Boolean = true,
        totalBytesHint: Long = 0,
    ): File = withContext(Dispatchers.IO) {
        require(maxBytes == null || maxBytes > 0) { "下载大小限制无效" }
        val expected = expectedHash.trim().lowercase()
        val expectedLength = when (algorithm.uppercase()) {
            "SHA-512" -> 128
            "SHA-256" -> 64
            "SHA-1" -> 40
            else -> throw IllegalArgumentException("不支持的摘要算法")
        }
        require(expected.length == expectedLength && expected.matches(Regex("[0-9a-f]+"))) { "缺少有效摘要，拒绝安装制品" }
        val requestUrl = Request.Builder().url(url).build().url
        if (allowedHosts != null) requireAllowedUrl(requestUrl, allowedHosts)
        val directory = requireNotNull(target.absoluteFile.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建下载目录" }
        require(!target.exists() || target.isFile) { "下载目标不是普通文件" }
        val partial = File.createTempFile(".rolithax-", ".part", directory)
        try {
            repeat(3) { attempt ->
                try {
                    readResponse(requestUrl, allowedHosts, followRedirects) { response ->
                        if (!response.isSuccessful) {
                            val retryable = response.code == 429 || response.code in 500..599
                            if (retryable) throw RetryableResponse(response.code)
                            throw IllegalStateException("HTTP ${response.code}")
                        }
                        val body = response.body ?: throw IllegalStateException("响应为空")
                        // CNB raw 等源可能以 chunked 返回（没有 Content-Length），用调用方给的提示值支撑进度与完整性检查
                        val declared = body.contentLength()
                        val total = if (declared > 0) declared else totalBytesHint
                        if (maxBytes != null && total > maxBytes) throw IllegalStateException("下载文件超过大小限制")
                        val digest = MessageDigest.getInstance(algorithm)
                        body.byteStream().use { input ->
                            partial.outputStream().use { output ->
                                val buf = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    ensureActive()
                                    val read = input.read(buf)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    val nextDone = done + read
                                    if (maxBytes != null && nextDone > maxBytes) throw IllegalStateException("下载文件超过大小限制")
                                    output.write(buf, 0, read)
                                    digest.update(buf, 0, read)
                                    done = nextDone
                                    if (total > 0) onProgress(done.toFloat() / total)
                                }
                                if (total > 0 && done != total) {
                                    throw IllegalStateException("下载内容不完整：期望 $total 字节，实际 $done 字节")
                                }
                            }
                        }
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        if (actual != expected) throw IllegalStateException("$algorithm 校验失败")
                    }
                    ensureActive()
                    check(partial.renameTo(target)) { "无法提交已校验制品，原文件已保留" }
                    return@withContext target
                } catch (error: RetryableResponse) {
                    if (attempt == 2) throw error
                    delay(500L * (attempt + 1))
                }
            }
            error("下载失败")
        } finally {
            partial.delete()
        }
    }

    /**
     * 探测远端文件长度（HEAD），供没有 Content-Length 的下载源（如 CNB raw 的 chunked 响应）
     * 推进进度与校验完整性。探测失败或长度无效返回 0。
     */
    suspend fun contentLength(url: String, allowedHosts: Set<String>? = null): Long =
        withContext(Dispatchers.IO) {
            runCatching {
                val requestUrl = Request.Builder().url(url).head().build().url
                if (allowedHosts != null) requireAllowedUrl(requestUrl, allowedHosts)
                readResponse(requestUrl, allowedHosts, head = true) {
                    if (!it.isSuccessful) return@readResponse 0L
                    it.header("Content-Length")?.toLongOrNull()?.takeIf { length -> length > 0 } ?: 0L
                }
            }.getOrElse {
                ensureActive()
                0L
            }
        }

    private class RetryableResponse(code: Int) : IllegalStateException("HTTP $code")

    private suspend fun <T : Any> readResponse(
        initialUrl: HttpUrl,
        allowedHosts: Set<String>?,
        followRedirects: Boolean = true,
        head: Boolean = false,
        read: (Response) -> T,
    ): T {
        val manualRedirects = followRedirects && allowedHosts != null
        val http = if (manualRedirects || !followRedirects) redirectSafeClient else client
        var url = initialUrl
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            val builder = Request.Builder().url(url)
            if (head) builder.head()
            val call = http.newCall(builder.build())
            var redirect: HttpUrl? = null
            val result = call.readCancellable { response ->
                if (manualRedirects && response.code in REDIRECT_CODES) {
                    val next = response.header("Location")?.let(response.request.url::resolve)
                    check(redirectCount < MAX_REDIRECTS && next != null) { "下载重定向无效或次数过多" }
                    requireAllowedUrl(next, requireNotNull(allowedHosts))
                    redirect = next
                    null
                } else read(response)
            }
            url = redirect ?: return requireNotNull(result)
        }
        error("下载重定向次数过多")
    }

    private fun requireAllowedUrl(url: HttpUrl, allowedHosts: Set<String>) {
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 &&
            allowedHosts.any { it.equals(url.host, ignoreCase = true) }) { "资源下载域名不受支持" }
    }

    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
}
