package com.wludy.rolithax.launcher.data.resources

import android.content.Context
import com.google.gson.Gson
import com.wludy.rolithax.launcher.data.ServerRef
import com.wludy.rolithax.launcher.data.localengine.LocalDownloader
import com.wludy.rolithax.launcher.data.localengine.LocalInstanceAccess
import com.wludy.rolithax.launcher.data.localengine.LocalInstanceStore
import com.wludy.rolithax.launcher.data.localengine.LocalServerRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

class LocalResourceInstaller {
    suspend fun install(
        context: Context,
        target: ServerRef,
        entries: List<ResourceCartEntry>,
        onProgress: (Float, String) -> Unit,
    ): List<String> = withContext(Dispatchers.IO) {
        require(target.isLocal) { "本机安装目标无效" }
        require(entries.isNotEmpty()) { "购物清单为空" }
        LocalInstanceAccess.write(target.instanceId) {
            installReserved(context, target, entries, onProgress)
        }
    }

    private suspend fun installReserved(
        context: Context,
        target: ServerRef,
        entries: List<ResourceCartEntry>,
        onProgress: (Float, String) -> Unit,
    ): List<String> {
        if (LocalServerRuntime.isRunningOrStarting(target.instanceId)) {
            throw IllegalStateException("实例正在运行，请先停止服务端再安装资源")
        }
        val root = LocalInstanceStore.resolve(context, target.instanceId)?.second
            ?: throw IllegalStateException("本机实例不存在")
        val installed = installInto(root) { stage, files ->
            entries.forEachIndexed { itemIndex, entry ->
                currentCoroutineContext().ensureActive()
                val file = entry.version.files.firstOrNull { it.primary } ?: entry.version.files.first()
                val staged = File(stage, "package-$itemIndex")
                download(file, staged, maxBytes = if (entry.project.type == "modpack") MAX_MODPACK_ARCHIVE_BYTES else MAX_PACK_BYTES) { progress ->
                    onProgress(((itemIndex + progress) / entries.size).coerceIn(0f, 1f), "下载 ${entry.project.name}")
                }
                require(file.size <= 0 || staged.length() == file.size) { "${entry.project.name} 文件长度校验失败" }
                if (entry.project.type == "modpack") {
                    val contents = File(stage, "contents-$itemIndex")
                    check(contents.mkdir()) { "无法创建整合包临时目录" }
                    expandModpack(staged, contents, files)
                } else {
                    files += PendingFile(staged, destination(entry.project.type, file.filename, entry, root), false)
                }
            }
        }
        onProgress(1f, "安装完成")
        return installed
    }

    internal suspend fun installInto(
        directory: File,
        prepare: suspend (File, MutableList<PendingFile>) -> Unit,
    ): List<String> {
        val root = directory.canonicalFile
        val stage = File(root, ".rolithax-install-${UUID.randomUUID()}")
        check(stage.mkdir()) { "无法创建安装临时目录" }
        val files = mutableListOf<PendingFile>()
        val committed = mutableListOf<CommittedFile>()
        var preserveStage = false
        try {
            prepare(stage, files)
            currentCoroutineContext().ensureActive()
            val seen = mutableSetOf<String>()
            for (file in files) {
                val relative = safeRelative(file.relativeTarget)
                require(seen.add(relative.lowercase())) { "购物清单中的多个资源将覆盖同一文件：$relative" }
            }
            commit(root, stage, files, committed)
            return committed.map { it.target.relativeTo(root).path.replace(File.separatorChar, '/') }
        } catch (error: Throwable) {
            preserveStage = !rollback(committed)
            if (preserveStage) throw IllegalStateException("安装失败且未能完整恢复，备份保留在实例临时目录", error)
            throw error
        } finally {
            if (!preserveStage) stage.deleteRecursively()
        }
    }

    private suspend fun download(
        file: ResourceFile,
        target: File,
        maxBytes: Long? = null,
        onProgress: (Float) -> Unit = {},
    ) {
        require(maxBytes == null || file.size <= 0 || file.size <= maxBytes) { "资源文件超过大小限制" }
        val (algorithm, hash) = file.sha512.split(':', limit = 2).let {
            if (it.size == 2) it[0].uppercase().replace("SHA", "SHA-") to it[1]
            else "SHA-512" to it.first()
        }
        downloadWithFallback(
            candidates = ResourceMirrors.resourceDownloadUrls(file.url, fileName = file.filename),
            target = target,
            hash = hash,
            algorithm = algorithm,
            label = file.filename.ifBlank { "资源文件" },
            expectedSize = file.size,
            maxBytes = maxBytes,
            onProgress = onProgress,
        )
    }

    /**
     * 按候选顺序逐个尝试镜像/原件：每个候选独立校验主机白名单，流式下载后必须同时通过摘要与
     * 期望长度校验才算成功；全部失败时抛出带文件名和最后原因的清晰错误（不回显 URL 查询串）。
     */
    private suspend fun downloadWithFallback(
        candidates: List<String>,
        target: File,
        hash: String,
        algorithm: String,
        label: String,
        expectedSize: Long = 0,
        maxBytes: Long? = null,
        onProgress: (Float) -> Unit = {},
    ) {
        val urls = candidates.distinct()
        require(urls.isNotEmpty()) { "资源文件缺少下载地址：$label" }
        var lastError: Throwable? = null
        urls.forEachIndexed { index, url ->
            try {
                requireAllowedUrl(url)
                LocalDownloader.downloadVerified(
                    url,
                    target,
                    hash,
                    algorithm,
                    onProgress,
                    allowedHosts = ResourceMirrors.ALLOWED_RESOURCE_DOWNLOAD_HOSTS,
                    maxBytes = listOfNotNull(maxBytes, expectedSize.takeIf { it > 0 }).minOrNull(),
                    totalBytesHint = expectedSize,
                )
                require(expectedSize <= 0 || target.length() == expectedSize) { "文件长度校验失败" }
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                target.delete()
                if (index < urls.lastIndex) onProgress(0f)
            }
        }
        throw IllegalStateException(
            "下载失败：$label（已尝试 ${urls.size} 个来源，最后原因：${lastError?.message?.takeIf(String::isNotBlank) ?: "未知错误"}）",
            lastError,
        )
    }

    private fun destination(type: String, filename: String, entry: ResourceCartEntry, root: File): String {
        val leaf = safeLeaf(filename)
        return when (type) {
            "mod" -> "mods/$leaf"
            "plugin" -> "plugins/$leaf"
            "datapack" -> "${safeRelative(resolveDatapackWorldName(root))}/datapacks/$leaf"
            else -> throw IllegalArgumentException("暂不支持安装资源类型：$type")
        }
    }

    internal suspend fun expandModpack(archive: File, stage: File, output: MutableList<PendingFile>) {
        ZipFile(archive).use { zip ->
            val index = zip.getEntry("modrinth.index.json") ?: throw IllegalArgumentException("整合包清单损坏")
            require(index.size in 1..4L * 1024 * 1024) { "整合包清单大小无效" }
            val manifest = zip.getInputStream(index).bufferedReader().use { Gson().fromJson(it, PackManifest::class.java) }
            require(manifest.files.size <= MAX_PACK_ENTRIES) { "整合包文件数量过多" }
            var unpacked = 0L
            manifest.files.forEachIndexed { fileIndex, item ->
                currentCoroutineContext().ensureActive()
                if (item.env?.server == "unsupported") return@forEachIndexed
                require(item.downloads.isNotEmpty()) { "整合包文件缺少下载地址：${item.path}" }
                val relative = safeRelative(item.path)
                val staged = File(stage, "pack-file-$fileIndex")
                val (algorithm, hash) = item.hashes.entries.firstOrNull { it.key in SUPPORTED_HASHES }
                    ?.let { (key, value) -> algorithmFor(key) to value }
                    ?: throw IllegalArgumentException("整合包文件缺少可用摘要：${item.path}")
                val remainingBytes = MAX_PACK_BYTES - unpacked
                require(item.fileSize <= 0 || item.fileSize <= remainingBytes) { "整合包总数据超出限制" }
                val downloadLimit = item.fileSize.takeIf { it > 0 } ?: remainingBytes
                val candidates = item.downloads.flatMap { url ->
                    ResourceMirrors.resourceDownloadUrls(url)
                }.distinct()
                downloadWithFallback(
                    candidates = candidates,
                    target = staged,
                    hash = hash,
                    algorithm = algorithm,
                    label = item.path,
                    expectedSize = item.fileSize,
                    maxBytes = downloadLimit,
                )
                require(item.fileSize <= 0 || staged.length() == item.fileSize) { "整合包文件长度不符：${item.path}" }
                require(staged.length() <= MAX_PACK_BYTES - unpacked) { "整合包总数据超出限制" }
                unpacked += staged.length()
                require(unpacked <= MAX_PACK_BYTES) { "整合包下载内容超过限制" }
                output += PendingFile(staged, relative, false)
            }

            val overrides = linkedMapOf<String, java.util.zip.ZipEntry>()
            var entryCount = 0
            for (prefix in listOf("overrides/", "server-overrides/")) {
                val layer = mutableSetOf<String>()
                for (entry in zip.entries()) {
                    currentCoroutineContext().ensureActive()
                    if (entry.isDirectory || !entry.name.startsWith(prefix)) continue
                    require(++entryCount <= MAX_OVERRIDE_ENTRIES) { "整合包 override 文件数量超出限制" }
                    val key = safeRelative(entry.name.removePrefix(prefix)).lowercase()
                    require(layer.add(key)) { "整合包中有重复的配置文件：$key" }
                    overrides[key] = entry
                }
            }
            var overrideBytes = 0L
            overrides.values.forEachIndexed { overrideIndex, item ->
                currentCoroutineContext().ensureActive()
                if (item.size >= 0) {
                    require(item.size <= MAX_OVERRIDE_FILE_BYTES) { "整合包 override 单文件超出限制" }
                    require(item.size <= MAX_OVERRIDE_TOTAL_BYTES - overrideBytes) { "整合包 override 总解压数据超出限制" }
                }
                val relative = safeRelative(item.name.substringAfter('/'))
                val staged = File(stage, "override-$overrideIndex")
                zip.getInputStream(item).use { input -> staged.outputStream().use { outputStream ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_OVERRIDE_FILE_BYTES) { "整合包 override 单文件超出限制" }
                        require(count.toLong() <= MAX_OVERRIDE_TOTAL_BYTES - overrideBytes) { "整合包 override 总解压数据超出限制" }
                        overrideBytes += count
                        outputStream.write(buffer, 0, count)
                    }
                } }
                require(item.size < 0 || staged.length() == item.size) { "整合包 override 文件长度不匹配" }
                output += PendingFile(staged, relative, true)
            }
        }
    }

    private suspend fun commit(root: File, stage: File, files: List<PendingFile>, committed: MutableList<CommittedFile>) {
        files.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            val target = File(root, safeRelative(item.relativeTarget))
            require(target == target.canonicalFile && !target.startsWith(stage)) { "安装路径无效" }
            require(item.staged.isFile && item.staged.canonicalFile.startsWith(stage)) { "待安装文件不存在" }
            require(!target.exists() || target.isFile) { "安装目标不是普通文件：${item.relativeTarget}" }
            if (item.preserveExisting && target.exists()) return@forEachIndexed
            val parent = requireNotNull(target.parentFile)
            check(parent.isDirectory || parent.mkdirs()) { "无法创建安装目录：${item.relativeTarget}" }
            val backup = if (target.exists()) File(stage, "backup-$index").also {
                check(target.renameTo(it)) { "无法备份目标文件：${item.relativeTarget}" }
            } else null
            val change = CommittedFile(target, backup)
            committed += change
            check(item.staged.renameTo(target)) { "无法提交已校验文件：${item.relativeTarget}" }
            change.installed = true
        }
    }

    private fun rollback(files: List<CommittedFile>): Boolean {
        var restored = true
        files.asReversed().forEach { file ->
            try {
                if (file.installed && file.target.exists() && (!file.target.isFile || !file.target.delete())) throw IllegalStateException("无法移除新文件")
                if (file.backup != null && (file.target.exists() || !file.backup.renameTo(file.target))) throw IllegalStateException("无法恢复备份文件")
            } catch (_: Throwable) {
                restored = false
            }
        }
        return restored
    }

    private fun safeLeaf(value: String): String {
        val normalized = value.replace('\\', '/')
        require('/' !in normalized && normalized.isNotBlank() && normalized != "." && normalized != "..") { "文件名无效" }
        return normalized
    }

    private fun safeRelative(value: String): String {
        val normalized = value.replace('\\', '/')
        val parts = normalized.split('/')
        require(normalized.isNotBlank() && ':' !in normalized && parts.none { it.isBlank() || it == "." || it == ".." }) { "资源路径无效" }
        return parts.joinToString(File.separator)
    }

    private fun requireAllowedUrl(value: String) {
        require(ResourceMirrors.isAllowedDownloadUrl(value)) { "资源下载域名不受支持" }
    }

    private fun algorithmFor(name: String): String = when (name.lowercase()) {
        "sha512" -> "SHA-512"
        "sha256" -> "SHA-256"
        "sha1" -> "SHA-1"
        else -> error("不支持的摘要算法")
    }

    internal data class PendingFile(val staged: File, val relativeTarget: String, val preserveExisting: Boolean)
    private data class CommittedFile(val target: File, val backup: File?, var installed: Boolean = false)
    private data class PackManifest(val files: List<PackFile> = emptyList())
    private data class PackFile(
        val path: String = "",
        val hashes: Map<String, String> = emptyMap(),
        val downloads: List<String> = emptyList(),
        val fileSize: Long = 0,
        val env: PackEnvironment? = null,
    )
    private data class PackEnvironment(val server: String? = null)

    companion object {
        private val SUPPORTED_HASHES = setOf("sha512", "sha256", "sha1")
        private const val MAX_PACK_ENTRIES = 10_000
        private const val MAX_PACK_BYTES = 4L * 1024 * 1024 * 1024
        private const val MAX_MODPACK_ARCHIVE_BYTES = 512L * 1024 * 1024
        private const val MAX_OVERRIDE_ENTRIES = 10_000
        private const val MAX_OVERRIDE_FILE_BYTES = 512L * 1024 * 1024
        private const val MAX_OVERRIDE_TOTAL_BYTES = 1024L * 1024 * 1024
    }
}

/**
 * 数据包目标世界：以实例根目录实际 server.properties 的 level-name 为准（应用内编辑器可修改），
 * 缺失/空白时回退 instance.json 的 levelName，最后回退 world。避免把数据包装进旧默认 world。
 */
internal fun resolveDatapackWorldName(root: File): String {
    val configured = runCatching {
        val properties = File(root, "server.properties")
        if (!properties.isFile) return@runCatching null
        properties.readLines().asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) null else line.substring(0, separator).trim() to line.substring(separator + 1).trim()
            }
            .firstOrNull { it.first == "level-name" }
            ?.second
            ?.takeIf(String::isNotBlank)
    }.getOrNull()
    if (configured != null) return configured
    val meta = runCatching { com.wludy.rolithax.launcher.data.localengine.ServerFiles.readMeta(root) }.getOrNull()
    return meta?.levelName?.trim()?.takeIf(String::isNotBlank) ?: "world"
}
