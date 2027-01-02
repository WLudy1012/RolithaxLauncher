package com.wludy.rolithax.launcher.data.resources

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import retrofit2.HttpException

data class ResourceSearchPage(
    val projects: List<ResourceProject>,
    val totalHits: Int,
    val resultCount: Int,
    val etag: String?,
    val notModified: Boolean = false,
    val nextOffsets: Map<String, Int>? = null,
    val unavailable: List<String> = emptyList(),
)

interface ResourceProvider {
    val id: String
    suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage
    suspend fun searchPage(
        filter: ResourceFilter, limit: Int, offset: Int, etag: String?, offsets: Map<String, Int>?,
    ): ResourceSearchPage = search(filter, limit, offset, etag)
    suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion>
    suspend fun project(projectId: String): ResourceProject?
    /** 可选类型上下文（mod/plugin/...）；多类型项目详情解析时优先采用。 */
    suspend fun project(projectId: String, typeHint: String?): ResourceProject? = project(projectId)
    suspend fun projectIdForVersion(versionId: String): String?
}

internal class ModrinthResourceProvider(
    private val api: ModrinthApi,
    private val mirror: ModrinthApi? = null,
    private val translator: ResourceTranslator = NoopResourceTranslator,
) : ResourceProvider {
    override val id = "modrinth"

    override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage {
        return try {
            searchOnce(api, filter, limit, offset, etag)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (first: Throwable) {
            val fallback = mirror ?: throw first
            try {
                searchOnce(fallback, filter, limit, offset, null)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (second: Throwable) {
                throw IllegalStateException("Modrinth 官方与镜像均不可用：${second.message ?: first.message ?: "请求失败"}", second)
            }
        }
    }

    private suspend fun searchOnce(
        source: ModrinthApi,
        filter: ResourceFilter,
        limit: Int,
        offset: Int,
        etag: String?,
    ): ResourceSearchPage {
        val response = source.search(
            query = filter.query,
            limit = limit,
            offset = offset,
            facets = searchFacets(filter),
            etag = etag,
        )
        if (response.code() == 304) return ResourceSearchPage(emptyList(), 0, 0, response.headers()["ETag"], true)
        if (!response.isSuccessful) throw HttpException(response)
        val body = response.body() ?: throw IllegalStateException("Modrinth 响应为空")
        val hits = body.getAsJsonArray("hits") ?: JsonArray()
        var projects = hits.mapNotNull { hit ->
            runCatching { parseProject(hit.asJsonObject, filter.type, "modrinth") }.getOrNull()?.takeIf { it.id.isNotBlank() }
        }.filter { matchesSearchFilter(it, filter) }
        if (projects.isNotEmpty()) {
            val translations = runCatching { translator.translateModrinth(projects.map { it.id }) }.getOrDefault(emptyMap())
            projects = projects.map { project ->
                translations[project.id]?.takeIf(String::isNotBlank)?.let { project.copy(summary = it) } ?: project
            }
        }
        return ResourceSearchPage(
            projects = projects,
            totalHits = searchTotal(body.get("total_hits")?.asInt, offset, hits.size(), limit),
            resultCount = hits.size(),
            etag = response.headers()["ETag"],
        )
    }

    override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        return withMirror { source -> versionsOnce(source, projectId, filter) }
            .filter(filter::matchesVersion)
            .distinctBy { it.id }
    }

    private suspend fun versionsOnce(api: ModrinthApi, projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        val loaders = resourceSearchLoaders(filter.type, filter.loader)
        val loaderFields = JsonObject().apply {
            if (filter.gameVersion.isNotBlank()) add("game_versions", listOf(filter.gameVersion).toJsonArray())
            if (filter.type == "modpack" && loaders.isNotEmpty()) add("mrpack_loaders", loaders.toJsonArray())
        }
        val response = api.versions(
            id = projectId,
            loaderFields = loaderFields.takeIf { it.size() > 0 }?.toString(),
            loaders = loaders.takeIf { filter.type != "modpack" && it.isNotEmpty() }?.toJsonArray()?.toString(),
        )
        if (!response.isSuccessful) throw HttpException(response)
        return response.body().orEmpty().mapNotNull { parseVersion(it, filter.type) }
    }

    override suspend fun project(projectId: String): ResourceProject? = project(projectId, null)

    override suspend fun project(projectId: String, typeHint: String?): ResourceProject? {
        val project = withMirror { source ->
            val response = source.project(projectId)
            if (!response.isSuccessful) throw HttpException(response)
            response.body()?.let { parseProject(it, typeHint.orEmpty(), "modrinth", includeDescription = true) }
        } ?: return null
        val translations = runCatching { translator.translateModrinth(listOf(project.id)) }.getOrDefault(emptyMap())
        val translated = translations[project.id]?.takeIf(String::isNotBlank) ?: return project
        return project.copy(summary = translated)
    }

    override suspend fun projectIdForVersion(versionId: String): String? {
        return withMirror { source ->
            val response = source.version(versionId)
            if (!response.isSuccessful) throw HttpException(response)
            response.body()?.get("project_id").stringOrNull()
        }
    }

    private suspend fun <T> withMirror(call: suspend (ModrinthApi) -> T): T {
        try {
            return call(api)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (first: Throwable) {
            val fallback = mirror ?: throw first
            try {
                return call(fallback)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (second: Throwable) {
                throw IllegalStateException("Modrinth 官方与镜像均不可用：${second.message ?: first.message ?: "请求失败"}", second)
            }
        }
    }
}

private fun matchesSearchFilter(project: ResourceProject, filter: ResourceFilter): Boolean {
    if (filter.type != project.type) return false
    if (filter.gameVersion.isNotBlank() && project.gameVersions.isNotEmpty() && filter.gameVersion !in project.gameVersions) return false
    val accepted = resourceSearchLoaders(filter.type, filter.loader)
    if (accepted.isNotEmpty() && project.loaders.isNotEmpty() && project.loaders.none { it.lowercase() in accepted }) return false
    return true
}

private fun parseVersion(json: JsonObject, type: String): ResourceVersion? {
    val id = json.get("id")?.takeIf(JsonElement::isJsonPrimitive)?.asString ?: return null
    val files = json.getAsJsonArray("files")?.mapNotNull { item ->
        val file = item.asJsonObject
        val hashes = file.getAsJsonObject("hashes")
        val sha512 = hashes?.get("sha512")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty()
        val sha256 = hashes?.get("sha256")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty()
        val sha1 = hashes?.get("sha1")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty()
        val url = file.get("url")?.takeIf(JsonElement::isJsonPrimitive)?.asString ?: return@mapNotNull null
        val digest = when {
            sha512.isNotBlank() -> "sha512:$sha512"
            sha256.isNotBlank() -> "sha256:$sha256"
            sha1.isNotBlank() -> "sha1:$sha1"
            else -> return@mapNotNull null
        }
        ResourceFile(
            filename = file.get("filename")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty(),
            url = url,
            sha512 = digest,
            size = file.get("size")?.asLong ?: 0,
            primary = file.get("primary")?.asBoolean ?: false,
        )
    }.orEmpty()
    if (files.isEmpty()) return null
    val dependencies = json.getAsJsonArray("dependencies")?.mapNotNull { item ->
        val dependency = item.asJsonObject
        ResourceDependency(
            projectId = dependency.get("project_id").stringOrNull(),
            versionId = dependency.get("version_id").stringOrNull(),
            type = dependency.get("dependency_type").stringOrNull().orEmpty(),
        )
    }.orEmpty()
    return ResourceVersion(
        id = id,
        name = json.get("name").stringOrNull().orEmpty(),
        number = json.get("version_number").stringOrNull().orEmpty(),
        gameVersions = json.loaderValues("game_versions"),
        loaders = json.resourceLoaders(type),
        files = files,
        dependencies = dependencies,
        serverCompatible = json.supportsServer(),
        publishedAt = json.get("date_published").stringOrNull(),
        releaseType = json.get("version_type").stringOrNull(),
    )
}

internal fun searchFacets(filter: ResourceFilter): String {
    val facets = JsonArray()
    facets.add(listOf("project_types:${filter.type}").toJsonArray())
    if (filter.gameVersion.isNotBlank()) facets.add(listOf("game_versions:${filter.gameVersion}").toJsonArray())
    val loaders = resourceSearchLoaders(filter.type, filter.loader)
    if (loaders.isNotEmpty()) {
        val field = if (filter.type == "modpack") "mrpack_loaders" else "loaders"
        facets.add(loaders.map { "$field:$it" }.toJsonArray())
    }
    return facets.toString()
}

private fun parseProject(
    json: JsonObject,
    fallbackType: String,
    providerId: String,
    includeDescription: Boolean = false,
): ResourceProject {
    val env = json.loaderValues("environment")
    val clientSide = json.get("client_side").asStringValues()
    val projectTypes = json.getAsJsonArray("project_types").asStringValues()
        .ifEmpty { json.getAsJsonArray("all_project_types").asStringValues() }
        .ifEmpty { listOfNotNull(json.get("project_type").stringOrNull()) }
    val rawLoaders = json.resourceLoaders(if ("modpack" in projectTypes) "modpack" else "mod").ifEmpty {
        json.getAsJsonArray("categories").asStringValues().filter { it.lowercase() in KNOWN_PROJECT_LOADERS }
    }
    val hasModLoader = rawLoaders.any { it.lowercase() in MOD_PROJECT_LOADERS }
    val hasPluginLoader = rawLoaders.any { it.lowercase() in PLUGIN_PROJECT_LOADERS }
    val inferredType = when {
        projectTypes.size == 1 -> projectTypes.first()
        projectTypes.containsAll(listOf("mod", "plugin")) && hasPluginLoader && !hasModLoader -> "plugin"
        projectTypes.containsAll(listOf("mod", "plugin")) && hasModLoader && !hasPluginLoader -> "mod"
        else -> null
    }
    val requestedType = fallbackType.takeIf { it in projectTypes }
    val projectType = requestedType ?: inferredType ?: projectTypes.firstOrNull() ?: fallbackType
    val directLoaders = json.resourceLoaders(projectType)
    val inferredLoaders = json.getAsJsonArray("categories").asStringValues()
        .filter { it.lowercase() in KNOWN_PROJECT_LOADERS }
    val loaders = directLoaders.ifEmpty { inferredLoaders }.distinct()
    val gameVersions = json.loaderValues("game_versions").ifEmpty { json.getAsJsonArray("versions").asStringValues() }
    val rawSummary = json.get("summary").stringOrNull()
    val rawDescription = json.get("description").stringOrNull()
    val body = json.get("body").stringOrNull()
    val summary = rawSummary ?: rawDescription.orEmpty()
    val description = if (includeDescription) {
        // v2 详情：body=长文、description=简介；v3 详情：description=长文、summary=简介、无 body。
        val detailed = body?.takeIf(String::isNotBlank)
            ?: rawSummary?.let { rawDescription?.takeIf(String::isNotBlank) }
        detailed?.trim()?.takeIf(String::isNotBlank)?.take(MAX_DESCRIPTION_CHARS)
    } else null
    return ResourceProject(
        id = json.get("project_id").stringOrNull() ?: json.get("id").stringOrNull().orEmpty(),
        name = json.get("name").stringOrNull() ?: json.get("title").stringOrNull().orEmpty(),
        summary = summary,
        author = json.get("author").stringOrNull().orEmpty(),
        iconUrl = json.get("icon_url").stringOrNull(),
        downloads = json.get("downloads")?.asLong ?: 0,
        updatedAt = json.get("date_modified").stringOrNull().orEmpty(),
        type = projectType,
        loaders = loaders,
        gameVersions = gameVersions,
        serverCompatible = json.supportsServer(),
        clientCompatible = !env.allWhenPresent { it in SERVER_ONLY_ENVIRONMENTS } &&
            !clientSide.allWhenPresent { it == "unsupported" },
        providerId = providerId,
        slug = json.get("slug").stringOrNull(),
        description = description,
    )
}

private const val MAX_DESCRIPTION_CHARS = 60_000
private val MOD_PROJECT_LOADERS = setOf(
    "fabric", "forge", "neoforge", "quilt", "liteloader", "rift", "babric", "legacy-fabric", "ornithe",
)
private val PLUGIN_PROJECT_LOADERS = setOf(
    "bukkit", "folia", "sponge", "velocity", "bungeecord", "paper", "purpur", "spigot", "waterfall",
)
private val KNOWN_PROJECT_LOADERS = setOf(
    "fabric", "forge", "neoforge", "quilt", "liteloader", "rift", "babric", "legacy-fabric", "ornithe",
    "bukkit", "folia", "sponge", "velocity", "bungeecord", "paper", "purpur", "spigot", "waterfall",
)

private val CLIENT_ONLY_ENVIRONMENTS = setOf("client_only", "singleplayer_only")
private val SERVER_ONLY_ENVIRONMENTS = setOf("server_only", "dedicated_server_only")

private fun JsonObject.supportsServer(): Boolean =
    !loaderValues("environment").allWhenPresent { it in CLIENT_ONLY_ENVIRONMENTS } &&
        !get("server_side").asStringValues().allWhenPresent { it == "unsupported" }

private fun JsonObject.loaderValues(field: String): List<String> =
    getAsJsonObject("project_loader_fields")?.get(field).asStringValues().ifEmpty { get(field).asStringValues() }

private fun JsonObject.resourceLoaders(type: String): List<String> {
    val loaders = get("loaders").asStringValues()
    return if (type == "modpack") loaderValues("mrpack_loaders").ifEmpty { loaders.filterNot { it == "mrpack" } } else loaders
}

private inline fun List<String>.allWhenPresent(predicate: (String) -> Boolean): Boolean = isNotEmpty() && all(predicate)

private fun List<String>.toJsonArray(): JsonArray = JsonArray(size).also { values -> forEach { values.add(it) } }

private fun JsonArray?.asStringValues(): List<String> = this?.mapNotNull(JsonElement::stringOrNull).orEmpty()

private fun JsonElement?.asStringValues(): List<String> = when {
    this == null -> emptyList()
    isJsonArray -> asJsonArray.mapNotNull(JsonElement::stringOrNull)
    isJsonPrimitive -> listOf(asString)
    else -> emptyList()
}

private fun JsonElement?.stringOrNull(): String? = this?.takeIf(JsonElement::isJsonPrimitive)?.asString
