package com.wludy.rolithax.launcher.data

import com.wludy.rolithax.launcher.data.remote.ApiClient
import com.wludy.rolithax.launcher.data.remote.CnbReleaseSource
import com.wludy.rolithax.launcher.data.remote.GitHubRelease
import com.wludy.rolithax.launcher.data.remote.GitHubReleaseAsset
import kotlinx.coroutines.CancellationException

/**
 * 应用更新信息（由 GitHub / CNB Release 元数据解析而来）。
 */
data class AppUpdateInfo(
    /** 展示用版本标识。 */
    val version: String,
    /** Release 介绍（更新内容）。 */
    val notes: String,
    /** APK 下载直链。 */
    val downloadUrl: String,
    /** APK 文件名。 */
    val apkName: String,
    /** APK 大小（字节）。 */
    val apkSize: Long,
    /** APK 的可信 SHA-256；缺失时拒绝安装。 */
    val sha256: String? = null,
    /** 是否为测试版（tag 带 -Beta 后缀）。 */
    val beta: Boolean = false,
    /**
     * 是否强制更新：任一高于当前版本的 release tag 带 -Force 后缀，
     * 或其说明含"强制更新"标记（旧版兼容）时为 true。
     */
    val forceUpdate: Boolean = false,
    /**
     * CNB（cnb.cool）镜像下载直链（稳定/测试渠道）。CNB 是大陆网络的首选下载源，
     * 但 CNB 与 GitHub 各自构建、同名资产字节不同，必须使用各自发布的摘要：
     * 只有 [cnbSha256] 非空时才允许尝试该地址，下载失败时回退 [downloadUrl]（GitHub）。
     * 为 null 时仅使用 GitHub。
     */
    val cnbUrl: String? = null,
    /** CNB 镜像 zip 资产的 SHA-256；与 [cnbUrl] 成对使用，缺失则不尝试 CNB。 */
    val cnbSha256: String? = null,
    /** CNB 镜像资产大小（字节），仅用于展示。 */
    val cnbSize: Long = 0,
    /** 镜像对应的原始 tag，仅用于内部回查 CNB 摘要。 */
    val cnbTag: String? = null,
    /** 历史 Release 同时提供两种 APK 时使用的精简版直链。 */
    val liteUrl: String? = null,
    /** 精简版 APK 大小（字节）。 */
    val liteSize: Long = 0,
    /** 精简版 APK 的可信 SHA-256（GitHub 源）；缺失时拒绝安装。 */
    val liteSha256: String? = null,
    /** 精简版 CNB 镜像直链。 */
    val liteCnbUrl: String? = null,
    /** 精简版 CNB 镜像资产的 SHA-256；与 [liteCnbUrl] 成对使用。 */
    val liteCnbSha256: String? = null,
    /** 历史 APK 是否内嵌 JRE。 */
    val embeddedJre: Boolean = false,
) {
    /** 该 Release 是否同时提供精简版。 */
    val hasLiteVariant: Boolean get() = !liteUrl.isNullOrBlank()
}

/** CNB Release 资产下载地址前缀（形如 .../-/releases/download/v1.5/app-release.apk）。 */
private const val CNB_RELEASE_DOWNLOAD_BASE = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/download"

/** 内嵌 JRE 运行时的包体积下限（arm64 运行时约 36MB，远大于无 JRE 的 ~10MB）。 */
private const val EMBEDDED_JRE_MIN_BYTES = 30L * 1024 * 1024

private const val APK_NAME = "RolithaxLauncher.apk"
private const val APK_FULL_NAME = "app-release.apk"
private const val APK_LITE_NAME = "app-release-lite.apk"

/** CNB 回退路径单次检查最多请求的标签页数量（旧版本用户也不必逐页回溯全部历史）。 */
private const val MAX_CNB_PAGE_FETCHES = 5

/** 单个 release 的解析结果（内部使用）。 */
private data class ParsedRelease(
    val tag: ParsedTag,
    val release: GitHubRelease,
)

/** tag 解析结果：语义化版本 + Beta/Force 后缀 + 原始 tag 名（用于拼 CNB 地址）。 */
private data class ParsedTag(
    val version: String,
    val beta: Boolean,
    val force: Boolean,
    val rawTag: String? = null,
)

/**
 * 检查应用更新：优先查询 GitHub Release 列表，不可达时回退 CNB 镜像元数据，
 * 按更新渠道过滤，与当前版本比较，返回更新信息（无更新时返回 null）。
 *
 * 两个元数据源都不可用时返回失败（Result.failure），不猜测版本、不跳过校验。
 */
class UpdateRepository(
    private val githubReleases: suspend () -> List<GitHubRelease> = { ApiClient.buildGitHubReleaseApi().releases() },
    private val cnbTags: suspend () -> List<String> = { CnbReleaseSource.fetchTags() },
    private val cnbRelease: suspend (String) -> GitHubRelease? = { tag -> CnbReleaseSource.fetchRelease(tag) },
) {

    /** 检查是否有新版本。currentVersion 形如 "1.2.16"。 */
    suspend fun checkLatest(currentVersion: String, channel: UpdateChannel): Result<AppUpdateInfo?> = try {
        Result.success(computeUpdate(currentVersion, channel))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun computeUpdate(currentVersion: String, channel: UpdateChannel): AppUpdateInfo? {
        val fromGitHub = attempt { githubReleases() }
        if (fromGitHub != null) {
            val update = parseUpdate(fromGitHub, currentVersion, channel) ?: return null
            return enrichCnbMirror(update)
        }
        AppLogger.i("Update", "GitHub Release 元数据不可达，回退 CNB 元数据源")
        return parseUpdateFromCnb(currentVersion, channel)
    }

    /**
     * GitHub 元数据可用时补查 CNB 镜像摘要。
     *
     * CNB 与 GitHub 各自构建同一个 tag，同名资产字节不同、摘要也不同。拿 GitHub 的
     * SHA-256 去校验 CNB 文件必然失败（会白白下载一遍再回退），因此只有查到 CNB
     * 自己的摘要才启用镜像地址；查不到就清空镜像字段，只走 GitHub。
     */
    private suspend fun enrichCnbMirror(update: AppUpdateInfo): AppUpdateInfo {
        val cleared = update.copy(cnbUrl = null, cnbSha256 = null, liteCnbUrl = null, liteCnbSha256 = null)
        val tag = update.cnbTag?.takeIf { it.isNotBlank() } ?: return cleared
        val release = attempt { cnbRelease(tag) } ?: return cleared

        val full = mirrorAsset(release, update.apkName)
        val fullSha = mirrorSha256(full)
        val liteName = update.liteUrl?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val lite = if (update.hasLiteVariant) mirrorAsset(release, liteName) else null
        val liteSha = mirrorSha256(lite)
        return update.copy(
            cnbUrl = if (fullSha != null) "$CNB_RELEASE_DOWNLOAD_BASE/$tag/${update.apkName}" else null,
            cnbSha256 = fullSha,
            cnbSize = full?.size ?: 0,
            liteCnbUrl = if (liteSha != null && liteName != null) "$CNB_RELEASE_DOWNLOAD_BASE/$tag/$liteName" else null,
            liteCnbSha256 = liteSha,
        )
    }

    private fun mirrorAsset(release: GitHubRelease, name: String?): GitHubReleaseAsset? =
        name?.takeIf { it.isNotBlank() }
            ?.let { wanted -> release.assets.firstOrNull { it.name.equals(wanted, ignoreCase = true) } }

    private fun mirrorSha256(asset: GitHubReleaseAsset?): String? =
        asset?.digest
            ?.removePrefix("sha256:")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }

    /** 元数据源失败返回 null（触发回退或跳过该版本）；协程取消必须继续向上传播。 */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** 从 Release 列表解析更新信息；无更新时返回 null。 */
    private fun parseUpdate(
        releases: List<GitHubRelease>,
        currentVersion: String,
        channel: UpdateChannel,
    ): AppUpdateInfo? {
        val parsed = releases
            .mapNotNull { release ->
                val tag = parseTag(release.tagName) ?: return@mapNotNull null
                if (release.prerelease && !tag.beta) return@mapNotNull null
                if (pickApkAssets(release).first == null) return@mapNotNull null
                ParsedRelease(tag, release)
            }

        // 渠道过滤：稳定渠道只出稳定版；测试渠道稳定+测试都出
        val candidates = if (channel == UpdateChannel.BETA) {
            parsed
        } else {
            parsed.filter { !it.tag.beta }
        }

        val newest = candidates
            .sortedWith { a, b -> compareVersions(b.tag.version, a.tag.version) }
            .firstOrNull() ?: return null
        if (compareVersions(newest.tag.version, currentVersion) <= 0) return null

        // 强制判定：任一高于当前版本的 release 带 Force 后缀或说明含"强制更新"（旧版兼容）
        val forceUpdate = candidates.any { p ->
            compareVersions(p.tag.version, currentVersion) > 0 &&
                (p.tag.force || p.release.body.orEmpty().contains("强制更新", ignoreCase = true))
        }

        return buildUpdateInfo(newest.tag, newest.release, forceUpdate)
    }

    /**
     * CNB 回退路径：tag 列表来自 git ref 通告，逐个标签页取 release 元数据。
     *
     * 页面上限按「请求次数」计算而不是「成功次数」：页面结构变化或网络失败时
     * 每次请求都会失败，若只统计成功次数，就会把全部历史 tag 都请求一遍。
     *
     * 失败关闭：候选页全部取不到（网络/5xx/解析异常）时抛出，让检查结果显示失败，
     * 而不是把「元数据源不可用」误报成「已是最新版本」。
     *
     * 强制判定用 tag 后缀覆盖全部候选（与 GitHub 路径的列表语义一致），
     * 「说明含强制更新」的旧版兼容只覆盖实际取到页面的最新 release。
     */
    private suspend fun parseUpdateFromCnb(currentVersion: String, channel: UpdateChannel): AppUpdateInfo? {
        val parsed = cnbTags().mapNotNull { raw -> parseTag(raw)?.let { it.copy(rawTag = raw) } }
        val candidates = if (channel == UpdateChannel.BETA) {
            parsed
        } else {
            parsed.filter { !it.beta }
        }
        val sorted = candidates.sortedWith { a, b -> compareVersions(b.version, a.version) }
        val forcedByTag = candidates.any { compareVersions(it.version, currentVersion) > 0 && it.force }
        var fetches = 0
        var lastError: Throwable? = null
        for (entry in sorted) {
            if (compareVersions(entry.version, currentVersion) <= 0) break
            if (fetches >= MAX_CNB_PAGE_FETCHES) break
            val rawTag = entry.rawTag?.takeIf { it.isNotBlank() } ?: continue
            fetches++
            val release = try {
                cnbRelease(rawTag)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                null
            }
            if (release == null) continue
            // 稳定渠道不允许预发布版本：tag 后缀不一定可靠时以 Release 标记兜底
            if (release.prerelease && channel != UpdateChannel.BETA) continue
            val forceUpdate = forcedByTag || release.body.orEmpty().contains("强制更新", ignoreCase = true)
            val info = buildUpdateInfo(entry, release, forceUpdate) ?: continue
            // CNB 路径的元数据与制品同源：直接使用本次解析出的摘要作为镜像摘要
            return info.copy(
                cnbSha256 = info.sha256,
                cnbSize = info.apkSize,
                liteCnbSha256 = info.liteSha256,
            )
        }
        lastError?.let { throw IllegalStateException("CNB 元数据不可用：${it.message ?: "未知错误"}", it) }
        return null
    }

    /** 组装更新信息；release 不带可用 APK 资产时返回 null（调用方继续尝试更早的版本）。 */
    private fun buildUpdateInfo(tag: ParsedTag, release: GitHubRelease, forceUpdate: Boolean): AppUpdateInfo? {
        val (primary, lite) = pickApkAssets(release)
        val url = primary?.browserDownloadUrl ?: return null
        val apkName = primary.name ?: return null
        val rawTag = tag.rawTag?.takeIf { it.isNotBlank() }
        return AppUpdateInfo(
            version = tag.version,
            notes = release.body.orEmpty(),
            downloadUrl = url,
            apkName = apkName,
            apkSize = primary.size,
            sha256 = assetSha256(primary, release.body),
            beta = tag.beta,
            forceUpdate = forceUpdate,
            // 以体积判断是否内嵌 JRE：当前统一包约 15MB、历史完整包约 50MB、精简包约 12MB。
            // 不按文件名排除，避免以后统一包重新内嵌 JRE 时误报。
            embeddedJre = primary.size >= EMBEDDED_JRE_MIN_BYTES,
            // 镜像地址先占位；GitHub 路径由 enrichCnbMirror 回查 CNB 摘要后启用或清空
            cnbUrl = rawTag?.let { "$CNB_RELEASE_DOWNLOAD_BASE/$it/$apkName" },
            cnbTag = rawTag,
            liteUrl = lite?.browserDownloadUrl,
            liteSize = lite?.size ?: 0,
            liteSha256 = lite?.let { assetSha256(it, release.body) },
            liteCnbUrl = if (lite != null && rawTag != null) {
                "$CNB_RELEASE_DOWNLOAD_BASE/$rawTag/${lite.name ?: APK_LITE_NAME}"
            } else {
                null
            },
        )
    }

    private fun parseAssetSha256(body: String?, assetName: String?): String? {
        if (body.isNullOrBlank() || assetName.isNullOrBlank()) return null
        val filename = Regex("(?i)(?<![\\w.-])${Regex.escape(assetName)}(?![\\w.-])")
        val digest = Regex("(?i)\\b[0-9a-f]{64}\\b")
        return body.lineSequence()
            .filter { filename.containsMatchIn(it) }
            .firstNotNullOfOrNull { digest.find(it)?.value?.lowercase() }
    }

    private fun assetSha256(asset: GitHubReleaseAsset, body: String?): String? {
        val digest = asset.digest?.removePrefix("sha256:")?.trim()?.lowercase()
        return digest?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            ?: parseAssetSha256(body, asset.name)
    }

    private fun pickApkAssets(
        release: GitHubRelease,
    ): Pair<GitHubReleaseAsset?, GitHubReleaseAsset?> {
        val apks = release.assets.filter {
            it.name?.endsWith(".apk", ignoreCase = true) == true && !it.browserDownloadUrl.isNullOrBlank()
        }
        apks.firstOrNull { it.name.equals(APK_NAME, ignoreCase = true) }?.let { return it to null }
        val lite = apks.firstOrNull { it.name.equals(APK_LITE_NAME, ignoreCase = true) }
        val full = apks.firstOrNull { it.name.equals(APK_FULL_NAME, ignoreCase = true) }
            ?: apks.filter { it !== lite }.maxByOrNull { it.size }
        return if (full == null) lite to null else full to lite
    }

    /**
     * 解析 tag 为 (版本号, 是否预发布, 是否强制版, 原始 tag)。支持 v 前缀与 `-Beta`/`-Force` 后缀。
     *
     * 后缀判定：`-Force` 是强制更新的稳定版；其余任何非空后缀（`-Beta`、`-Beta1`、`-rc1`）
     * 一律按预发布处理，避免非标准预发布 tag 被当作稳定版推给所有用户。
     */
    private fun parseTag(tagName: String?): ParsedTag? {
        val raw = tagName?.trim()?.removePrefix("v") ?: return null
        if (raw.isBlank()) return null
        // 非数字开头的 tag（如 dev / nightly）不属于语义化版本，稳定/测试渠道一律跳过
        if (raw.firstOrNull()?.isDigit() != true) return null
        val dash = raw.lastIndexOf('-')
        val suffix = if (dash > 0) raw.substring(dash + 1).lowercase() else null
        val version = if (suffix != null) raw.substring(0, dash).trim() else raw
        if (version.isBlank()) return null
        val force = suffix == "force"
        val beta = suffix != null && !force
        return ParsedTag(version, beta, force, tagName)
    }

    /** 语义化版本比较："1.10.0" > "1.9.9"。返回正数表示 a 更新。 */
    private fun compareVersions(a: String, b: String): Int {
        val pa = Regex("\\d+").findAll(a).take(4).mapNotNull { it.value.toIntOrNull() }.toList()
        val pb = Regex("\\d+").findAll(b).take(4).mapNotNull { it.value.toIntOrNull() }.toList()
        val max = maxOf(pa.size, pb.size)
        for (i in 0 until max) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}
