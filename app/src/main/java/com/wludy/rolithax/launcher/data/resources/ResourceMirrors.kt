package com.wludy.rolithax.launcher.data.resources

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 资源下载镜像候选与主机白名单的唯一来源。
 *
 * 只对已知 CDN 的规范路径生成镜像地址；无法识别的地址原样返回，由调用方的主机白名单拒绝。
 * 所有候选都只指向固定主机，不把任意路径拼到镜像上。
 */
object ResourceMirrors {
    const val MCIM_HOST = "mod.mcimirror.top"
    const val MSLMC_MIRROR_HOST = "v2.mirrors.mslmc.cn"

    private const val MODRINTH_HOST = "cdn.modrinth.com"
    private const val MODRINTH_NET_HOST = "cdn.modrinth.net"
    private const val FORGECDN_HOST = "edge.forgecdn.net"
    private const val MEDIAFILEZ_HOST = "mediafilez.forgecdn.net"

    val MODRINTH_CDN_HOSTS: Set<String> = setOf(MODRINTH_HOST, MODRINTH_NET_HOST)
    val CURSEFORGE_CDN_HOSTS: Set<String> = setOf(FORGECDN_HOST, MEDIAFILEZ_HOST)
    val CURSEFORGE_DOWNLOAD_HOSTS: Set<String> = CURSEFORGE_CDN_HOSTS + setOf(MCIM_HOST, MSLMC_MIRROR_HOST)
    val ALLOWED_RESOURCE_DOWNLOAD_HOSTS: Set<String> = MODRINTH_CDN_HOSTS + CURSEFORGE_DOWNLOAD_HOSTS

    private val UNSAFE_FILE_NAME_CHARS = setOf('/', '\\', ':', '?', '#', '"', '<', '>', '|', '*')

    fun isAllowedDownloadHost(host: String): Boolean = host.lowercase() in ALLOWED_RESOURCE_DOWNLOAD_HOSTS

    /** 与 LocalDownloader 的主机校验保持一致：https、默认 443、无凭据、主机在白名单内。 */
    fun isAllowedDownloadUrl(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return isPlainHttps(url) && isAllowedDownloadHost(url.host)
    }

    /**
     * Modrinth CDN 文件 → [MCIM, MSLMC, 原 URL]。只处理 https://cdn.modrinth.com/data/... 与
     * https://cdn.modrinth.net/data/...；query 原样保留，其余地址只返回原 URL。
     */
    fun modrinthDownloadUrls(original: String): List<String> {
        val url = original.toHttpUrlOrNull() ?: return listOf(original)
        if (!isPlainHttps(url) || url.host !in MODRINTH_CDN_HOSTS) return listOf(original)
        val segments = url.pathSegments
        if (segments.firstOrNull() != "data" || segments.size < 2) return listOf(original)
        if (segments.drop(1).any { segment ->
                segment.isEmpty() || segment == "." || segment == ".." || '/' in segment || '\\' in segment ||
                    segment.any { isControlChar(it) }
            }
        ) {
            return listOf(original)
        }
        if (!url.encodedPath.startsWith("/data/")) return listOf(original)
        val path = url.encodedPath.removePrefix("/data/")
        if (path.isEmpty()) return listOf(original)
        val query = url.encodedQuery?.takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
        return listOf(
            "https://$MCIM_HOST/data/$path$query",
            "https://$MSLMC_MIRROR_HOST/resources/modrinth/$path$query",
            original,
        ).distinct()
    }

    /** 由 fileId 构造 CurseForge 官方直链：/files/{id/1000}/{id%1000 三位}/{fileName}。 */
    fun curseforgeDirectUrl(fileId: Long, fileName: String): String? {
        if (fileId <= 0 || !isSafeResourceFileName(fileName)) return null
        val (a, b) = curseForgePath(fileId)
        return urlFromSegments(FORGECDN_HOST, listOf("files", a, b, fileName))
    }

    /**
     * CurseForge 文件 → [MCIM, MSLMC, 原 URL]；original 为空时由 fileId + fileName 先构造直链。
     * 只解析 https://edge.forgecdn.net/files/{a}/{b}/{name} 与 mediafilez 同形路径；
     * 其它非空地址只返回原 URL，交由调用方的 http(s) 与主机白名单校验拒绝。
     */
    fun curseforgeDownloadUrls(original: String?, fileId: Long, fileName: String): List<String> {
        val raw = original?.takeIf(String::isNotBlank)
        if (raw == null) {
            if (fileId <= 0 || !isSafeResourceFileName(fileName)) return emptyList()
            val (a, b) = curseForgePath(fileId)
            return listOf(
                urlFromSegments(MCIM_HOST, listOf("files", a, b, fileName)),
                urlFromSegments(MSLMC_MIRROR_HOST, listOf("resources", "curseforge", a, b, fileName)),
                urlFromSegments(FORGECDN_HOST, listOf("files", a, b, fileName)),
            ).distinct()
        }
        val parsed = parseCurseForgeFileUrl(raw) ?: return listOf(raw)
        if (fileName.isNotBlank() && !isSafeResourceFileName(fileName)) return listOf(raw)
        return listOf(
            "https://$MCIM_HOST/files/${parsed.a}/${parsed.b}/${parsed.encodedName}",
            "https://$MSLMC_MIRROR_HOST/resources/curseforge/${parsed.a}/${parsed.b}/${parsed.encodedName}",
            raw,
        ).distinct()
    }

    /**
     * 按 URL 类型分发：CurseForge CDN 走 [curseforgeDownloadUrls]，其余走 [modrinthDownloadUrls]。
     * 非 Modrinth CDN 地址会原样返回，不会生成镜像候选。
     */
    fun resourceDownloadUrls(original: String, fileId: Long = 0, fileName: String = ""): List<String> {
        val url = original.toHttpUrlOrNull() ?: return listOf(original)
        return when (url.host.lowercase()) {
            in CURSEFORGE_CDN_HOSTS -> curseforgeDownloadUrls(
                original,
                fileId,
                fileName.ifBlank { url.pathSegments.lastOrNull().orEmpty() },
            )
            else -> modrinthDownloadUrls(original)
        }
    }

    internal fun isSafeResourceFileName(name: String): Boolean {
        if (name.isBlank() || name == "." || name == "..") return false
        if (name.first().isWhitespace() || name.last().isWhitespace()) return false
        return name.none { it in UNSAFE_FILE_NAME_CHARS || isControlChar(it) }
    }

    private data class CurseForgeFileUrl(val a: String, val b: String, val encodedName: String)

    private fun parseCurseForgeFileUrl(raw: String): CurseForgeFileUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!isPlainHttps(url) || url.host !in CURSEFORGE_CDN_HOSTS) return null
        if (!url.encodedQuery.isNullOrEmpty() || !url.encodedFragment.isNullOrEmpty()) return null
        val segments = url.pathSegments
        if (segments.size != 4 || segments[0] != "files") return null
        val a = segments[1]
        val b = segments[2]
        if (a.isEmpty() || b.isEmpty() || a.any { it !in '0'..'9' } || b.any { it !in '0'..'9' }) return null
        if (!isSafeResourceFileName(segments[3])) return null
        return CurseForgeFileUrl(a, b, url.encodedPathSegments[3])
    }

    private fun curseForgePath(fileId: Long): Pair<String, String> =
        (fileId / 1000).toString() to (fileId % 1000).toString().padStart(3, '0')

    private fun urlFromSegments(host: String, segments: List<String>): String =
        HttpUrl.Builder()
            .scheme("https")
            .host(host)
            .apply { segments.forEach { addPathSegment(it) } }
            .build()
            .toString()

    private fun isPlainHttps(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty()

    private fun isControlChar(char: Char): Boolean = char.code < 0x20 || char.code == 0x7f
}
