package com.wludy.rolithax.launcher.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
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

    val currentVersion: String = System.getProperty("rolithax.version", "0.0.0")

    data class Update(
        val tag: String,
        val version: String,
        val notes: String,
        val url: String,
        val sha256: String,
        val size: Long,
    )

    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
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
        val request = HttpRequest.newBuilder(URI(endpoint))
            .timeout(Duration.ofSeconds(12))
            .header("Accept", accept)
            .header("User-Agent", "Rolithax-Launcher-Updater/1.0")
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        return parseRelease(response.body(), LINUX_ASSET)
    }

    /** 从 GitHub/CNB 的 Release JSON 提取 Linux 归档；字段缺失或预发布时返回 null。 */
    fun parseRelease(jsonText: String, assetName: String = LINUX_ASSET): Update? {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        if (root["draft"]?.jsonPrimitive?.content == "true") return null
        if (root["prerelease"]?.jsonPrimitive?.content == "true") return null
        val tag = root["tag_name"]?.jsonPrimitive?.content ?: return null
        val version = stableVersion(tag) ?: return null
        val notes = root["body"]?.jsonPrimitive?.content.orEmpty()
        val assets = root["assets"] as? JsonArray ?: return null
        val asset = assets.firstOrNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.content == assetName } as? JsonObject
            ?: return null
        val url = asset["browser_download_url"]?.jsonPrimitive?.content
            ?: asset["path"]?.jsonPrimitive?.content?.let { "https://cnb.cool$it" }
            ?: return null
        if (!url.startsWith("https://")) return null
        val hash = normalizeHash(asset["digest"]?.jsonPrimitive?.content)
            ?: normalizeHash(asset["hash_value"]?.jsonPrimitive?.content)
            ?: hashFromNotes(notes, assetName)
            ?: return null
        val size = asset["size"]?.jsonPrimitive?.content?.toLongOrNull()
            ?: asset["sizeInByte"]?.jsonPrimitive?.content?.toLongOrNull()
            ?: 0L
        return Update(tag, version, notes, url, hash, size)
    }

    fun stableVersion(tag: String): String? {
        val value = tag.trim().removePrefix("v").removePrefix("V")
        if (value.isEmpty() || !value.first().isDigit()) return null
        val dash = value.indexOf('-')
        if (dash > 0) {
            // Linux 稳定渠道不处理 Beta；-Force 只影响提示，不改变版本号
            if (!value.substring(dash + 1).equals("Force", ignoreCase = true)) return null
            return value.substring(0, dash)
        }
        return value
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
        return hash.takeIf { it.length == 64 && it.all { char -> char.isDigit() || char.lowercaseChar() in 'a'..'f' } }
            ?.lowercase()
    }

    private fun hashFromNotes(notes: String, assetName: String): String? =
        notes.lineSequence()
            .filter { it.contains(assetName) }
            .mapNotNull { line -> Regex("[0-9a-fA-F]{64}").find(line)?.value?.lowercase() }
            .firstOrNull()

    /** 下载并校验更新归档，保存在用户下载目录；返回文件路径。 */
    fun download(update: Update, onProgress: (Float) -> Unit = {}): File {
        val request = HttpRequest.newBuilder(URI(update.url))
            .timeout(Duration.ofMinutes(10))
            .header("User-Agent", "Rolithax-Launcher-Updater/1.0")
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() != 200) throw IllegalStateException("更新下载失败：HTTP ${response.statusCode()}")
        if (!response.uri().scheme.equals("https", ignoreCase = true)) throw IllegalStateException("更新地址不是 HTTPS")
        val home = System.getProperty("user.home")
        val directory = File(home, "Downloads").takeIf { it.isDirectory } ?: File(home)
        val target = File(directory, "RolithaxLauncher-${update.tag}-Linux.tar.gz")
        val partial = File(directory, "${target.name}.part")
        partial.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            response.body().use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        done += read
                        if (done > MAX_BYTES) throw IllegalStateException("更新归档大小异常")
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        if (update.size > 0) onProgress((done.toFloat() / update.size).coerceIn(0f, 1f))
                    }
                    if (update.size > 0 && done != update.size) throw IllegalStateException("下载内容不完整")
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(update.sha256, ignoreCase = true)) {
                throw IllegalStateException("更新归档 SHA-256 校验失败")
            }
            if (!partial.renameTo(target)) {
                target.delete()
                if (!partial.renameTo(target)) throw IllegalStateException("无法保存更新归档")
            }
            return target
        } catch (error: Throwable) {
            partial.delete()
            throw error
        }
    }
}
