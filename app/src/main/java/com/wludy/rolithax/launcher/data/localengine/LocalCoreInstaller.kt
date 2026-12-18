package com.wludy.rolithax.launcher.data.localengine

import com.wludy.rolithax.launcher.data.AppLogger
import com.wludy.rolithax.launcher.data.InstanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 服务端核心安装器：对接 MSLAPI（v4 mirrors/download）取核心下载信息，
 * 下载到**实例目录并统一命名 `server.jar`**（同 daemon 约定），
 * 随后由 [ServerFiles] 补全实例其余文件（eula / server.properties / 名单 / 元数据）。
 */
internal class LocalCoreInstaller(
    private val repository: InstanceRepository,
    /** 生产固定为 MSLAPI 下载域名；仅允许单测显式传 null 使用本地 MockWebServer。 */
    private val allowedHosts: Set<String>? = CORE_DOWNLOAD_HOSTS,
) {

    /** 从 MSLAPI 获取可下载核心名（vanilla/插件服常用子集，需与 v4/mirrors 字段一致）。 */
    suspend fun fetchCoreNames(): List<String> =
        repository.serverCoreClassify().getOrNull()?.let { c ->
            (c.vanillaCore + c.pluginsCore + c.bedrockCore)
                .filter { it.isNotBlank() }
                .distinct()
                .take(20)
        } ?: emptyList()

    /** 获取某核心支持的游戏版本。 */
    suspend fun fetchVersions(core: String): List<String> =
        repository.serverCoreGameVersion(core).getOrNull()?.versions.orEmpty()

    /**
     * 下载核心到实例目录 [serverDir]/server.jar（含 SHA-256 校验），
     * 成功后按 daemon 流程补全实例文件，返回 (核心文件, 实例元数据)。
     */
    suspend fun installCore(
        core: String,
        version: String,
        build: String,
        serverDir: File,
        meta: LocalInstanceMeta,
        onProgress: (Float) -> Unit = {},
    ): Result<Pair<File, LocalInstanceMeta>> = runCatching {
        val info = repository.serverCoreDownloadInfo(core, version, build).getOrNull()
            ?: throw IllegalStateException("MSLAPI 未返回核心下载信息")
        val url = info.url.takeIf { it.isNotBlank() } ?: throw IllegalStateException("核心下载地址为空")
        val sha256 = info.sha256?.takeIf { it.isNotBlank() } ?:
            throw IllegalStateException("MSLAPI 未提供核心 SHA-256，拒绝安装")
        serverDir.mkdirs()
        val target = File(serverDir, ServerFiles.SERVER_JAR_NAME)
        withContext(Dispatchers.IO) {
            LocalDownloader.download(url, target, sha256, allowedHosts = allowedHosts) { onProgress(it) }
        }
        AppLogger.i(
            "LocalCore",
            "核心下载完成：$core $version → ${target.absolutePath}",
        )
        // 补全实例剩余文件（eula/server.properties/名单/目录/instance.json），模仿 daemon 创建流程
        val finalMeta = ServerFiles.complete(
            serverDir,
            meta.copy(core = core, coreVersion = version, coreBuild = build),
        ).getOrThrow()
        target to finalMeta
    }

    /**
     * 从已解析的下载地址 [url]（+ 可选 [sha256]）下载核心到 [serverDir]/server.jar，
     * 供创建向导「本机」目标复用 MSLAPI 核心选择器已拿到的下载信息（无需按 build 再解析一次）。
     */
    suspend fun installFromUrl(
        url: String,
        sha256: String,
        core: String,
        version: String,
        serverDir: File,
        meta: LocalInstanceMeta,
        onProgress: (Float) -> Unit = {},
    ): Result<Pair<File, LocalInstanceMeta>> = runCatching {
        if (url.isBlank()) throw IllegalStateException("核心下载地址为空")
        if (sha256.isBlank()) throw IllegalStateException("核心 SHA-256 为空，拒绝安装")
        serverDir.mkdirs()
        val target = File(serverDir, ServerFiles.SERVER_JAR_NAME)
        withContext(Dispatchers.IO) {
            LocalDownloader.download(url, target, sha256, allowedHosts = allowedHosts) { onProgress(it) }
        }
        AppLogger.i("LocalCore", "核心下载完成（URL）：$core $version → ${target.absolutePath}")
        val finalMeta = ServerFiles.complete(
            serverDir,
            meta.copy(core = core, coreVersion = version),
        ).getOrThrow()
        target to finalMeta
    }

    suspend fun installFromUrls(
        urls: List<Pair<String, String>>,
        core: String,
        version: String,
        serverDir: File,
        meta: LocalInstanceMeta,
        agreeEula: Boolean,
        onProgress: (Float) -> Unit = {},
    ): Result<Pair<File, LocalInstanceMeta>> = runCatching {
        val candidates = urls.filter { it.first.isNotBlank() && it.second.isNotBlank() }
        require(candidates.isNotEmpty()) { "核心下载地址或 SHA-256 为空，拒绝安装" }
        val target = File(serverDir, ServerFiles.SERVER_JAR_NAME)
        serverDir.mkdirs()
        for ((index, candidate) in candidates.withIndex()) {
            val (url, sha) = candidate
            try {
                LocalDownloader.download(url, target, sha, allowedHosts = allowedHosts) { progress ->
                    onProgress((index + progress) / candidates.size)
                }
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (index == candidates.lastIndex) throw error
                AppLogger.w("LocalCore", "核心下载源失败，尝试下一个", error)
            }
        }
        val finalMeta = ServerFiles.complete(serverDir, meta.copy(core = core, coreVersion = version), agreeEula).getOrThrow()
        target to finalMeta
    }
}

/** MSLAPI 公开/鉴权核心下载域名；核心安装不允许任意 CDN 或用户提供的地址。 */
private val CORE_DOWNLOAD_HOSTS = setOf("file-ovo.mslmc.cn", "file.mslmc.cn")
