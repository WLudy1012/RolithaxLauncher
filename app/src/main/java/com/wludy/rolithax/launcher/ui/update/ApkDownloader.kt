package com.wludy.rolithax.launcher.ui.update

import com.wludy.rolithax.launcher.data.remote.ApiClient
import com.wludy.rolithax.launcher.data.remote.readCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object ApkDownloader {
    private const val MAX_BYTES = 320L * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private val redirects = setOf(301, 302, 303, 307, 308)
    private val generatedName = Regex("rolithax-update-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.apk(?:\\.part)?")
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    internal fun cleanExpired(directory: File, now: Long = System.currentTimeMillis()) {
        val cutoff = now - TimeUnit.DAYS.toMillis(2)
        directory.listFiles()?.forEach {
            if (generatedName.matches(it.name) && it.isFile && it.lastModified() in 1L until cutoff) it.delete()
        }
    }

    suspend fun download(
        directory: File,
        url: String,
        sha256: String,
        http: OkHttpClient = client,
        progress: (Float?) -> Unit,
    ): File {
        require(!http.followRedirects && !http.followSslRedirects)
        var current = trustedUpdateUrl(url.toHttpUrlOrNull()) ?: error("下载地址不受信任")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 APK 下载目录" }
        cleanExpired(directory)
        val context = currentCoroutineContext()
        repeat(MAX_REDIRECTS + 1) { count ->
            val request = Request.Builder().url(current).header("User-Agent", ApiClient.USER_AGENT).build()
            val result = http.newCall(request).readCancellable { response ->
                if (response.code in redirects) {
                    check(count < MAX_REDIRECTS) { "下载跳转次数过多" }
                    current = trustedUpdateUrl(response.header("Location")?.let(current::resolve))
                        ?: error("下载跳转地址不受信任")
                    return@readCancellable null
                }
                check(response.code == 200) { "更新下载失败（HTTP ${response.code}）" }
                val body = response.body ?: error("响应为空")
                val total = body.contentLength()
                check(total != 0L && total <= MAX_BYTES) { "APK 大小异常" }
                progress(if (total > 0) 0f else null)
                val target = File(directory, "rolithax-update-${UUID.randomUUID()}.apk")
                val partial = File(directory, "${target.name}.part")
                val digest = MessageDigest.getInstance("SHA-256")
                check(partial.createNewFile()) { "无法创建临时文件" }
                try {
                    val input = body.byteStream()
                    var done = 0L
                    var last = 0f
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            context.ensureActive()
                            val countRead = input.read(buffer)
                            if (countRead < 0) break
                            if (countRead == 0) continue
                            done += countRead
                            check(done <= MAX_BYTES && (total < 0 || done <= total)) { "APK 大小异常" }
                            output.write(buffer, 0, countRead)
                            digest.update(buffer, 0, countRead)
                            if (done < total && done.toFloat() / total - last >= 0.005f) {
                                last = done.toFloat() / total
                                progress(last)
                            }
                        }
                    }
                    check(done > 0 && (total < 0 || done == total)) { "下载内容不完整" }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    check(actual.equals(sha256, ignoreCase = true)) { "APK SHA-256 校验失败" }
                    check(hasZipMagic(partial)) { "下载内容不是有效的 APK" }
                    context.ensureActive()
                    check(!target.exists() && partial.renameTo(target)) { "无法保存已校验的 APK" }
                    progress(1f)
                    target
                } finally {
                    partial.delete()
                }
            }
            if (result != null) return result
        }
        error("下载跳转次数过多")
    }

    private fun hasZipMagic(file: File): Boolean = runCatching {
        val magic = ByteArray(4)
        java.io.FileInputStream(file).use { it.read(magic) }
        magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() && magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()
    }.getOrDefault(false)
}

private val TRUSTED_UPDATE_HOSTS = setOf(
    "github.com",
    "www.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)

/**
 * 更新 APK 允许的下载域名，防止任意主机拉起安装。
 * CNB 的 Release 链接会 302 到 asset.cnb.cool，因此 cnb.cool 及其子域都要放行；
 * 只匹配精确域名或 `.cnb.cool` 后缀，避免 evilcnb.cool 之类的相似域名。
 */
internal fun isTrustedUpdateHost(host: String?): Boolean {
    val h = host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return h in TRUSTED_UPDATE_HOSTS || h == "cnb.cool" || h.endsWith(".cnb.cool")
}

/**
 * 更新下载地址校验：白名单域名 + HTTPS + 默认 443 端口 + 不带内嵌凭据。
 * 与 [isTrustedUpdateHost] 一起构成「每次重定向后校验」的落点；不合法的地址返回 null。
 */
internal fun trustedUpdateUrl(url: HttpUrl?): HttpUrl? = url?.takeIf {
    it.isHttps &&
        it.port == 443 &&
        it.username.isEmpty() &&
        it.password.isEmpty() &&
        isTrustedUpdateHost(it.host)
}
