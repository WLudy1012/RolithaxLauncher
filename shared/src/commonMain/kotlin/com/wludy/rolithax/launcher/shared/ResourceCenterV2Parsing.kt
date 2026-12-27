package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceDependency
import com.wludy.rolithax.launcher.data.resources.ResourceFile
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.resourceSearchLoaders
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal const val MODRINTH_PROVIDER_ID = "modrinth"
internal const val CURSEFORGE_PROVIDER_ID = "curseforge"
internal const val MCIM_PROVIDER_ID = "mcim"
internal const val ALL_PROVIDERS_ID = "all"
internal const val AGGREGATE_PER_PROVIDER_LIMIT = 30
internal const val MAX_SEARCH_LIMIT = 100
internal const val CF_MODS_CLASS_ID = 6
internal const val CF_MINECRAFT_GAME_ID = 432
internal const val CF_MAX_FILES_PAGE = 50
internal const val CF_MAX_FILE_PAGES = 10

internal val SUPPORTED_RESOURCE_TYPES = setOf("mod", "plugin", "modpack", "datapack")
internal val SUPPORTED_PROVIDER_IDS = setOf(ALL_PROVIDERS_ID, MODRINTH_PROVIDER_ID, CURSEFORGE_PROVIDER_ID, MCIM_PROVIDER_ID)

// ---------------------------------------------------------------------------
// JSON 小工具
// ---------------------------------------------------------------------------

internal fun JsonElement?.stringValues(): List<String> = when (this) {
    null -> emptyList()
    is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    is JsonPrimitive -> listOfNotNull(contentOrNull)
    else -> emptyList()
}

internal fun JsonObject.stringValue(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.longValue(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.intValue(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.booleanValue(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.objectValue(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arrayValue(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.objects(key: String): List<JsonObject> = arrayValue(key)?.mapNotNull { it as? JsonObject }.orEmpty()
internal fun JsonObject.strings(key: String): List<String> = this[key].stringValues()

// ---------------------------------------------------------------------------
// 搜索聚合与详情合并共用规则
// ---------------------------------------------------------------------------

internal fun matchesResourceSearchFilter(project: ResourceProject, type: String, gameVersion: String, loader: String): Boolean {
    if (project.type != type) return false
    if (gameVersion.isNotBlank() && project.gameVersions.isNotEmpty() && gameVersion !in project.gameVersions) return false
    val accepted = resourceSearchLoaders(type, loader)
    if (accepted.isNotEmpty() && project.loaders.isNotEmpty() && project.loaders.none { it.lowercase() in accepted }) return false
    return true
}

internal fun projectDedupeKey(project: ResourceProject): String {
    val slug = project.slug?.trim()?.lowercase().orEmpty()
    if (slug.isNotEmpty()) return "slug:$slug"
    val normalized = project.name.lowercase().filter(Char::isLetterOrDigit)
    return if (normalized.isNotEmpty()) "name:$normalized" else "${project.providerId.orEmpty()}:${project.id.lowercase()}"
}

/**
 * 合并列表摘要与详情响应。列表分类就是用户浏览/加入时的目标分类；详情接口对多类型项目
 * （如 mod+plugin）无法知道上下文，不能把 plugin 覆盖为 mod，否则安装器会把插件放进 mods/。
 */
internal fun mergeResourceDetail(project: ResourceProject, detail: ResourceProject, providerId: String): ResourceProject =
    project.copy(
        name = detail.name.ifBlank { project.name },
        summary = detail.summary.ifBlank { project.summary },
        author = detail.author.ifBlank { project.author },
        iconUrl = detail.iconUrl ?: project.iconUrl,
        downloads = maxOf(detail.downloads, project.downloads),
        updatedAt = detail.updatedAt.ifBlank { project.updatedAt },
        type = project.type.ifBlank { detail.type },
        loaders = detail.loaders.ifEmpty { project.loaders },
        gameVersions = detail.gameVersions.ifEmpty { project.gameVersions },
        serverCompatible = detail.serverCompatible,
        clientCompatible = detail.clientCompatible,
        providerId = providerId,
        slug = detail.slug ?: project.slug,
        description = detail.description ?: project.description,
    )

// ---------------------------------------------------------------------------
// Modrinth：官方 v3 与 MCIM v2 镜像字段兼容解析
// ---------------------------------------------------------------------------

private val MOD_PROJECT_LOADERS = setOf(
    "fabric", "forge", "neoforge", "quilt", "liteloader", "rift", "babric", "legacy-fabric", "ornithe",
)
private val PLUGIN_PROJECT_LOADERS = setOf(
    "bukkit", "folia", "sponge", "velocity", "bungeecord", "paper", "purpur", "spigot", "waterfall",
)
private val KNOWN_PROJECT_LOADERS = MOD_PROJECT_LOADERS + PLUGIN_PROJECT_LOADERS
private val CLIENT_ONLY_ENVIRONMENTS = setOf("client_only", "singleplayer_only")
private val SERVER_ONLY_ENVIRONMENTS = setOf("server_only", "dedicated_server_only")

private fun JsonObject.loaderValues(field: String): List<String> =
    objectValue("project_loader_fields")?.let { fields -> fields[field].stringValues() }.orEmpty()
        .ifEmpty { strings(field) }

private fun JsonObject.resourceLoaders(type: String): List<String> {
    val loaders = strings("loaders")
    return if (type == "modpack") {
        loaderValues("mrpack_loaders").ifEmpty { loaders.filterNot { it.equals("mrpack", ignoreCase = true) } }
    } else {
        loaders
    }
}

private fun JsonObject.supportsServer(): Boolean =
    !loaderValues("environment").map { it.trim().lowercase() }.allWhenPresent { it in CLIENT_ONLY_ENVIRONMENTS } &&
        !strings("server_side").map { it.trim().lowercase() }.allWhenPresent { it == "unsupported" }

private fun JsonObject.supportsClient(): Boolean =
    !loaderValues("environment").map { it.trim().lowercase() }.allWhenPresent { it in SERVER_ONLY_ENVIRONMENTS } &&
        !strings("client_side").map { it.trim().lowercase() }.allWhenPresent { it == "unsupported" }

private inline fun List<String>.allWhenPresent(predicate: (String) -> Boolean): Boolean = isNotEmpty() && all(predicate)

internal fun buildModrinthSearchFacets(type: String, gameVersion: String, loader: String): String {
    val facets = buildJsonArray {
        add(buildJsonArray { add("project_types:$type") })
        if (gameVersion.isNotBlank()) add(buildJsonArray { add("game_versions:$gameVersion") })
        val loaders = resourceSearchLoaders(type, loader)
        if (loaders.isNotEmpty()) {
            val field = if (type == "modpack") "mrpack_loaders" else "loaders"
            add(buildJsonArray { loaders.forEach { add("$field:$it") } })
        }
    }
    return facets.toString()
}

/**
 * 兼容 Modrinth v3（project_types/project_loader_fields/description 长文+summary 短文）与
 * MCIM v2 镜像（project_type/all_project_types/versions/categories/body 长文+description 短文）。
 * [fallbackType] 是列表筛选分类或解析器类型提示，多类型项目优先保留它。
 */
internal fun parseModrinthProject(json: JsonObject, fallbackType: String, includeDescription: Boolean): ResourceProject? {
    val id = json.stringValue("project_id")?.takeIf { it.isNotBlank() }
        ?: json.stringValue("id")?.takeIf { it.isNotBlank() }
        ?: return null
    val name = json.stringValue("name") ?: json.stringValue("title").orEmpty()
    val projectTypes = json.strings("project_types")
        .ifEmpty { json.strings("all_project_types") }
        .ifEmpty { listOfNotNull(json.stringValue("project_type")) }
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .distinct()
    val rawLoaders = json.resourceLoaders(if ("modpack" in projectTypes) "modpack" else "mod").ifEmpty {
        json.strings("categories").filter { it.trim().lowercase() in KNOWN_PROJECT_LOADERS }
    }
    val hasModLoader = rawLoaders.any { it.trim().lowercase() in MOD_PROJECT_LOADERS }
    val hasPluginLoader = rawLoaders.any { it.trim().lowercase() in PLUGIN_PROJECT_LOADERS }
    val inferredType = when {
        projectTypes.size == 1 -> projectTypes.first()
        projectTypes.containsAll(listOf("mod", "plugin")) && hasPluginLoader && !hasModLoader -> "plugin"
        projectTypes.containsAll(listOf("mod", "plugin")) && hasModLoader && !hasPluginLoader -> "mod"
        else -> null
    }
    val requestedType = fallbackType.trim().lowercase().takeIf { it in projectTypes }
    val projectType = requestedType ?: inferredType ?: projectTypes.firstOrNull() ?: fallbackType.trim().lowercase()
    val directLoaders = json.resourceLoaders(projectType)
    val inferredLoaders = json.strings("categories").filter { it.trim().lowercase() in KNOWN_PROJECT_LOADERS }
    val loaders = directLoaders.ifEmpty { inferredLoaders }.distinctBy { it.lowercase() }
    val gameVersions = json.loaderValues("game_versions").ifEmpty { json.strings("versions") }.distinct()
    val rawSummary = json.stringValue("summary")
    val rawDescription = json.stringValue("description")
    val body = json.stringValue("body")
    val summary = rawSummary ?: rawDescription.orEmpty()
    val description = if (includeDescription) {
        // v2 详情：body=长文、description=简介；v3 详情：description=长文、summary=简介、无 body。
        val detailed = when {
            body != null && body.isNotBlank() -> body
            rawSummary != null -> rawDescription?.takeIf { it.isNotBlank() }
            json.containsKey("project_types") -> rawDescription?.takeIf { it.isNotBlank() }
            else -> null
        }
        detailed?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION_CHARS)
    } else {
        null
    }
    return ResourceProject(
        id = id,
        name = name,
        summary = summary,
        author = json.stringValue("author").orEmpty(),
        iconUrl = json.stringValue("icon_url")?.takeIf { it.isNotBlank() },
        downloads = json.longValue("downloads") ?: 0L,
        updatedAt = json.stringValue("date_modified")?.takeIf { it.isNotBlank() } ?: json.stringValue("updated").orEmpty(),
        type = projectType,
        loaders = loaders,
        gameVersions = gameVersions,
        serverCompatible = json.supportsServer(),
        clientCompatible = json.supportsClient(),
        providerId = MODRINTH_PROVIDER_ID,
        slug = json.stringValue("slug")?.takeIf { it.isNotBlank() },
        description = description,
    )
}

internal fun parseModrinthVersion(json: JsonObject, type: String): ResourceVersion? {
    val id = json.stringValue("id")?.takeIf { it.isNotBlank() } ?: return null
    val files = json.objects("files").mapNotNull { file ->
        val hashes = file.objectValue("hashes")
        val sha512 = hashes?.stringValue("sha512").orEmpty()
        val sha256 = hashes?.stringValue("sha256").orEmpty()
        val sha1 = hashes?.stringValue("sha1").orEmpty()
        val url = file.stringValue("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val digest = when {
            sha512.isNotBlank() -> "sha512:$sha512"
            sha256.isNotBlank() -> "sha256:$sha256"
            sha1.isNotBlank() -> "sha1:$sha1"
            else -> return@mapNotNull null
        }
        ResourceFile(
            filename = file.stringValue("filename").orEmpty(),
            url = url,
            sha512 = digest,
            size = file.longValue("size") ?: 0L,
            primary = file.booleanValue("primary") ?: false,
        )
    }
    if (files.isEmpty()) return null
    val dependencies = json.objects("dependencies").mapNotNull { dependency ->
        val projectId = dependency.stringValue("project_id")?.takeIf { it.isNotBlank() }
        val versionId = dependency.stringValue("version_id")?.takeIf { it.isNotBlank() }
        val dependencyType = dependency.stringValue("dependency_type")?.takeIf { it.isNotBlank() }
        if (projectId == null && versionId == null && dependencyType == null) return@mapNotNull null
        ResourceDependency(projectId = projectId, versionId = versionId, type = dependencyType.orEmpty())
    }
    return ResourceVersion(
        id = id,
        name = json.stringValue("name").orEmpty(),
        number = json.stringValue("version_number").orEmpty(),
        gameVersions = json.loaderValues("game_versions").ifEmpty { json.strings("versions") }.distinct(),
        loaders = json.resourceLoaders(type),
        files = files,
        dependencies = dependencies,
        serverCompatible = json.supportsServer(),
        publishedAt = json.stringValue("date_published")?.takeIf { it.isNotBlank() },
        releaseType = json.stringValue("version_type")?.takeIf { it.isNotBlank() },
    )
}

private val SAFE_MODRINTH_ID = Regex("[A-Za-z0-9_-]+")

internal fun requireSafeModrinthId(id: String) {
    require(SAFE_MODRINTH_ID.matches(id)) { "Modrinth 资源标识无效" }
}

// ---------------------------------------------------------------------------
// CurseForge：项目、文件与下载地址字段映射
// ---------------------------------------------------------------------------

private val CF_LOADER_IDS = mapOf("forge" to 1, "liteloader" to 3, "fabric" to 4, "quilt" to 5, "neoforge" to 6)
private val CF_SHA1_REGEX = Regex("[a-fA-F0-9]{40}")
private val CF_RELEASE_VERSION_REGEX = Regex("(?:[ab])?\\d+\\.\\d+(?:\\.\\d+)?(?:[- ].+)?|\\d{2}w\\d{2}[a-z]")
private val CURSEFORGE_DOWNLOAD_HOSTS = setOf(
    "edge.forgecdn.net",
    "mediafilez.forgecdn.net",
    "mod.mcimirror.top",
    "v2.mirrors.mslmc.cn",
)
private val UNSAFE_FILE_NAME_CHARS = setOf('/', '\\', ':', '?', '#', '"', '<', '>', '|', '*')

internal fun curseForgeLoaderId(loader: String): Int? = CF_LOADER_IDS[loader.trim().lowercase()]

internal fun curseForgeLoaderName(id: Int?): String? = CF_LOADER_IDS.entries.firstOrNull { it.value == id }?.key

internal fun curseForgeFileTagsServerCompatible(tags: List<String>): Boolean {
    val hasServerTag = tags.any { it.equals("Server", ignoreCase = true) }
    val hasClientTag = tags.any { it.equals("Client", ignoreCase = true) }
    return !hasClientTag || hasServerTag
}

internal fun isSafeResourceFileName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == "..") return false
    if (name.first().isWhitespace() || name.last().isWhitespace()) return false
    return name.none { it in UNSAFE_FILE_NAME_CHARS || it.code < 0x20 || it.code == 0x7f }
}

/** 由 fileId 构造 CurseForge 官方直链：/files/{id/1000}/{id%1000}/{fileName}（余数不补零）。 */
internal fun curseForgeDirectDownloadUrl(fileId: Long, fileName: String): String? {
    if (fileId <= 0 || !isSafeResourceFileName(fileName)) return null
    return "https://edge.forgecdn.net/files/${fileId / 1000}/${fileId % 1000}/$fileName"
}

/** 只接受白名单主机上的无凭据、默认端口的 HTTPS 地址。 */
internal fun isAllowedCurseForgeDownloadUrl(value: String): Boolean {
    if (!value.startsWith("https://", ignoreCase = true)) return false
    val authority = value.substring("https://".length)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    if (authority.isEmpty()) return false
    if (authority.any { it == '@' || it == ':' || it == '\\' || it.isWhitespace() }) return false
    return authority.lowercase() in CURSEFORGE_DOWNLOAD_HOSTS
}

private fun curseForgeDownloadUrl(raw: String?, fileId: Long, fileName: String): String? {
    val candidate = raw?.trim()?.takeIf { it.isNotEmpty() }
        ?: curseForgeDirectDownloadUrl(fileId, fileName)
        ?: return null
    return candidate.takeIf(::isAllowedCurseForgeDownloadUrl)
}

internal fun parseCurseForgeProject(json: JsonObject): ResourceProject? {
    val id = json.intValue("id")?.takeIf { it > 0 } ?: return null
    if (json.intValue("classId") != CF_MODS_CLASS_ID) return null
    val name = json.stringValue("name")?.takeIf { it.isNotBlank() } ?: return null
    val indexes = json.objects("latestFilesIndexes")
    val latestFiles = json.objects("latestFiles")
    val authors = json.objects("authors")
    val logo = json.objectValue("logo")
    return ResourceProject(
        id = id.toString(),
        name = name,
        summary = json.stringValue("summary").orEmpty(),
        author = authors.firstOrNull()?.stringValue("name").orEmpty(),
        iconUrl = logo?.stringValue("thumbnailUrl")?.takeIf { it.isNotBlank() },
        downloads = json.longValue("downloadCount") ?: 0L,
        updatedAt = json.stringValue("dateModified").orEmpty(),
        type = "mod",
        loaders = indexes.mapNotNull { curseForgeLoaderName(it.intValue("modLoader")) }.distinct(),
        gameVersions = indexes.mapNotNull { it.stringValue("gameVersion")?.takeIf(String::isNotBlank) }.distinct(),
        // 搜索结果 latestFiles 带 Client/Server 标签：全部为仅客户端时，适配服务端过滤即可剔除。
        // 无 latestFiles/无标签时保持未知兼容（true），最终由版本级标签与解析器决定。
        serverCompatible = if (latestFiles.isEmpty()) true else latestFiles.any {
            curseForgeFileTagsServerCompatible(it.strings("gameVersions"))
        },
        clientCompatible = true,
        providerId = CURSEFORGE_PROVIDER_ID,
        slug = json.stringValue("slug")?.takeIf { it.isNotBlank() },
        description = null,
    )
}

internal fun parseCurseForgeFile(json: JsonObject): ResourceVersion? {
    val id = json.intValue("id")?.takeIf { it > 0 } ?: return null
    val fileLength = json.longValue("fileLength")?.takeIf { it > 0 } ?: return null
    if (json.booleanValue("isAvailable") == false) return null
    val fileName = json.stringValue("fileName")
        ?.takeIf { it.endsWith(".jar", ignoreCase = true) && isSafeResourceFileName(it) }
        ?: return null
    val url = curseForgeDownloadUrl(json.stringValue("downloadUrl"), id.toLong(), fileName) ?: return null
    val hash = json.objects("hashes").firstNotNullOfOrNull { digest ->
        digest.stringValue("value")?.takeIf { digest.intValue("algo") == 1 && CF_SHA1_REGEX.matches(it) }
    } ?: return null
    val tags = json.strings("gameVersions")
    val displayName = json.stringValue("displayName")?.takeIf { it.isNotBlank() }
    val dependencies = json.objects("dependencies").mapNotNull { dependency ->
        val modId = dependency.intValue("modId")?.takeIf { it > 0 } ?: return@mapNotNull null
        val type = when (dependency.intValue("relationType")) {
            3 -> "required"
            5 -> "incompatible"
            1, 6 -> "embedded"
            else -> "optional"
        }
        ResourceDependency(projectId = modId.toString(), versionId = null, type = type)
    }
    return ResourceVersion(
        id = id.toString(),
        name = displayName ?: fileName,
        number = displayName ?: fileName,
        gameVersions = tags.filter { CF_RELEASE_VERSION_REGEX.matches(it) }.distinct(),
        loaders = tags.map { it.trim().lowercase() }.filter { it in CF_LOADER_IDS }.distinct(),
        files = listOf(ResourceFile(fileName, url, "sha1:$hash", fileLength, primary = true)),
        dependencies = dependencies,
        serverCompatible = curseForgeFileTagsServerCompatible(tags),
        publishedAt = json.stringValue("fileDate")?.takeIf { it.isNotBlank() },
        releaseType = when (json.intValue("releaseType")) {
            1 -> "release"
            2 -> "beta"
            3 -> "alpha"
            else -> null
        },
    )
}
