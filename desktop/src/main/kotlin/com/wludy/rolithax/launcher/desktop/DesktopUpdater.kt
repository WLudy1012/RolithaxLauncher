package com.wludy.rolithax.launcher.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Timer
import kotlin.concurrent.schedule
import java.time.Duration

/**
 * Linux 桌面端的自动更新检查与下载。
 *
 * 只做「检查 + 下载并校验 + 打开下载位置」：Linux 发行包是用户自行解压的 tar.gz，
 * 运行中的进程无法安全地原地替换整个安装目录，因此不自动覆盖文件。解压替换仍是
 * 用户的一次显式操作，但版本发现与下载全部自动完成。
 */
object DesktopUpdater {

    private const val GITHUB_LATEST = "https://api.github.com/repos/WLudy1012/RolithaxLauncher/releases/latest"
    private const val CNB_LATEST = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/latest"
    private const val LINUX_ASSET = "RolithaxLauncher-Linux.tar.gz"
    private const val MAX_BYTES = 320L * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val MAX_METADATA_BYTES = 2 * 1024 * 1024
    private const val USER_AGENT = "Rolithax-Launcher-Updater/1.0"
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val DOWNLOAD_HOSTS = setOf(
        "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "cnb.cool",
    )
    private val METADATA_HOSTS = DOWNLOAD_HOSTS + "api.github.com"

    val currentVersion: String = normalizeCurrentVersion(System.getProperty("rolithax.version", "0.0.0"))

    data class Update(
        val tag: String,
        val version: String,
        val notes: String,
        val url: String,
        val sha256: String,
        val size: Long,
    )

    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(12))
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    fun checkForUpdate(): Update? {
        if (currentVersion == "0.0.0") return null
        val candidate = runCatching { fetchRelease(GITHUB_LATEST, "application/vnd.github+json") }.getOrNull()
            ?: runCatching { fetchRelease(CNB_LATEST, "application/json") }.getOrNull()
            ?: return null
        return if (isNewerVersion(candidate.version, currentVersion)) candidate else null
    }

    private fun fetchRelease(endpoint: String, accept: String): Update? {
        val response = sendAllowed(URI(endpoint), Duration.ofSeconds(12), accept, metadata = true)
        return response.body().withDeadline(12_000) { input ->
            if (response.statusCode() != 200) return@withDeadline null
            val bytes = input.readNBytes(MAX_METADATA_BYTES + 1)
            if (bytes.size > MAX_METADATA_BYTES) return@withDeadline null
            parseRelease(bytes.decodeToString(), LINUX_ASSET)
        }
    }

    /**
     * 逐跳跟随重定向，并在发出请求前校验每一跳都是白名单内的 HTTPS 443 地址。
     * 返回的 HttpResponse 由调用方负责关闭 body。
     */
    private fun sendAllowed(
        uri: URI,
        timeout: Duration,
        accept: String? = null,
        metadata: Boolean = false,
    ): HttpResponse<java.io.InputStream> {
        var current = uri
        var redirects = 0
        while (true) {
            if (!isTrustedUpdateUri(current, metadata))
                throw IllegalStateException("更新地址不受信任：${current.host ?: current}")
            val builder = HttpRequest.newBuilder(current)
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .GET()
            if (accept != null) builder.header("Accept", accept)
            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
            if (response.statusCode() !in REDIRECT_CODES) return response
            val location = response.headers().firstValue("Location").orElse(null)
            response.body().close()
            if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS)
                throw IllegalStateException("更新重定向无效或次数过多")
            current = current.resolve(location)
            redirects++
        }
    }

    internal fun isTrustedUpdateUri(uri: URI, metadata: Boolean = false): Boolean {
        val host = uri.host?.trim()?.lowercase() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val hosts = if (metadata) METADATA_HOSTS else DOWNLOAD_HOSTS
        return host in hosts || host.endsWith(".cnb.cool")
    }

    /** 当前版本可能带 -Force（或误装 Beta）；比较前统一取数字版本，避免把同一版本当成更新。 */
    internal fun normalizeCurrentVersion(value: String): String {
        val trimmed = value.trim().removePrefix("v").removePrefix("V")
        if (trimmed == "0.0.0") return trimmed
        val numeric = trimmed.substringBefore('-').trim()
        return numeric.takeIf { it.matches(Regex("\\d+(\\.\\d+){1,3}")) } ?: "0.0.0"
    }

    private fun JsonObject.field(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    /** 从 GitHub/CNB 的 Release JSON 提取 Linux 归档；字段缺失或预发布时返回 null。 */
    fun parseRelease(jsonText: String, assetName: String = LINUX_ASSET): Update? {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        if (root.field("draft") == "true") return null
        if (root.field("prerelease") == "true") return null
        val tag = root.field("tag_name") ?: return null
        if (!tag.matches(Regex("[A-Za-z0-9][A-Za-z0-9.+-]*"))) return null
        val version = stableVersion(tag) ?: return null
        val notes = root.field("body").orEmpty()
        val assets = root["assets"] as? JsonArray ?: return null
        val asset = assets.firstOrNull { (it as? JsonObject)?.field("name") == assetName } as? JsonObject
            ?: return null
        val url = asset.field("browser_download_url")?.takeIf(String::isNotBlank)
            ?: asset.field("path")?.takeIf { it.startsWith("/") }?.let { "https://cnb.cool$it" }
            ?: return null
        if (!isTrustedUpdateUri(runCatching { URI(url) }.getOrNull() ?: return null)) return null
        val hash = normalizeHash(asset.field("digest"))
            ?: normalizeHash(asset.field("hash_value"))
            ?: hashFromNotes(notes, assetName)
            ?: return null
        val size = asset.field("size")?.toLongOrNull()
            ?: asset.field("sizeInByte")?.toLongOrNull()
            ?: 0L
        if (size !in 0..MAX_BYTES) return null
        return Update(tag, version, notes, url, hash, size)
    }

    fun stableVersion(tag: String): String? {
        val value = tag.trim().replaceFirst(Regex("^[vV]"), "")
        val numeric = value.substringBefore('-')
        if ('-' in value && !value.substringAfter('-').equals("Force", ignoreCase = true)) return null
        val parts = numeric.split('.')
        if (parts.size !in 2..4 || parts.any { it.toIntOrNull() == null || it.any { char -> char !in '0'..'9' } }) return null
        return numeric
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val left = numbers(candidate)
        val right = numbers(current)
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun numbers(version: String) = version.split('.').map { it.toIntOrNull() ?: 0 }

    private fun normalizeHash(value: String?): String? {
        val hash = value?.trim()?.removePrefix("sha256:") ?: return null
        return hash.takeIf { it.length == 64 && it.all { char -> char in '0'..'9' || char.lowercaseChar() in 'a'..'f' } }
            ?.lowercase()
    }

    private fun hashFromNotes(notes: String, assetName: String): String? =
        notes.lineSequence()
            .filter { it.contains(assetName) }
            .mapNotNull { line -> Regex("[0-9a-fA-F]{64}").find(line)?.value?.lowercase() }
            .firstOrNull()

    /** 下载并校验更新归档，保存在用户下载目录；返回文件路径。 */
    fun download(update: Update, onProgress: (Float) -> Unit = {}): File {
        val uri = runCatching { URI(update.url) }.getOrNull()
            ?: throw IllegalStateException("更新地址无效")
        if (!isTrustedUpdateUri(uri)) throw IllegalStateException("更新地址不受信任")
        val home = System.getProperty("user.home")
        val directory = File(home, "Downloads").takeIf { it.isDirectory } ?: File(home)
        val response = sendAllowed(uri, Duration.ofMinutes(10))
        return response.body().withDeadline(600_000) { input ->
            check(response.statusCode() == 200) { "更新下载失败（HTTP ${response.statusCode()}）" }
            val length = response.headers().firstValueAsLong("Content-Length").orElse(-1L)
            check(length <= MAX_BYTES && (length < 0 || update.size == 0L || length == update.size)) { "更新归档大小异常" }
            storeVerified(update, input, directory, onProgress)
        }
    }

    private fun <T> InputStream.withDeadline(timeoutMs: Long, read: (InputStream) -> T): T = use { input ->
        val timer = Timer("rolithax-update-timeout", true)
        try {
            timer.schedule(timeoutMs) { runCatching { input.close() } }
            read(input)
        } finally {
            timer.cancel()
        }
    }

    internal fun storeVerified(
        update: Update,
        input: InputStream,
        directory: File,
        onProgress: (Float) -> Unit = {},
    ): File {
        require(stableVersion(update.tag) == update.version && update.size in 0..MAX_BYTES) { "更新信息无效" }
        val target = File(directory, "RolithaxLauncher-${update.tag}-Linux.tar.gz")
        val digest = MessageDigest.getInstance("SHA-256")
        val partial = Files.createTempFile(directory.toPath(), ".rolithax-update-", ".part")
        try {
            var done = 0L
            var lastProgress = 0f
            Files.newOutputStream(partial).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    done += read
                    check(done <= MAX_BYTES && (update.size == 0L || done <= update.size)) { "更新归档大小异常" }
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    if (done < update.size && done.toFloat() / update.size - lastProgress >= 0.005f) {
                        lastProgress = done.toFloat() / update.size
                        onProgress(lastProgress)
                    }
                }
            }
            check(done > 0 && (update.size == 0L || done == update.size)) { "下载内容不完整" }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(update.sha256, ignoreCase = true)) { "更新归档 SHA-256 校验失败" }
            check(!target.isDirectory) { "同名目录已存在" }
            try {
                Files.move(partial, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(partial, target.toPath())
            }
            onProgress(1f)
            return target
        } finally {
            Files.deleteIfExists(partial)
        }
    }
}
