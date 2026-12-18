package com.wludy.rolithax.launcher.data.resources

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.RemoteMediator
import androidx.paging.PagingState
import androidx.paging.map
import androidx.room.withTransaction
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import retrofit2.HttpException

class ResourceRepository(
    private val database: ResourceDatabase,
    providers: List<ResourceProvider>,
    private val mslApi: MslServerCoreApi,
) {
    data class ResourceVersionsResult(
        val versions: List<ResourceVersion>,
        val error: Throwable? = null,
    )

    private val dao = database.resourceDao()
    private val gson = Gson()
    private val providerRegistry = providers.associateBy { it.id.lowercase() }
    private val resolver = ResourceResolver(object : ResourceCatalog {
        override suspend fun project(providerId: String, projectId: String): ResourceProject? =
            loadProject(providerId, projectId)

        override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> =
            versionsFor(project, filter.copy(providerId = providerId))

        override suspend fun projectIdForVersion(providerId: String, versionId: String): String? =
            this@ResourceRepository.projectIdForVersion(providerId, versionId)
    })

    @OptIn(ExperimentalPagingApi::class)
    fun projects(filter: ResourceFilter): Flow<PagingData<ResourceProject>> =
        Pager(
            config = PagingConfig(pageSize = PAGE_SIZE, initialLoadSize = PAGE_SIZE, enablePlaceholders = false),
            remoteMediator = ResourceRemoteMediator(database, providerFor(filter.providerId), filter),
            pagingSourceFactory = { dao.pagingSource(filter.key) },
        ).flow
            .mapEntities()

    suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> =
        versionsWithStatus(projectId, filter).versions

    suspend fun versionsWithStatus(projectId: String, filter: ResourceFilter): ResourceVersionsResult {
        val cacheProjectId = "${filter.providerId.lowercase()}:$projectId"
        val cached = dao.versions(cacheProjectId)
            .mapNotNull { runCatching { it.toDomain(gson) }.getOrNull() }
            .filter(filter::matchesVersion)
        return try {
            val parsed = providerFor(filter.providerId).versions(projectId, filter)
            dao.putVersions(parsed.map { it.toEntity(gson, cacheProjectId) })
            ResourceVersionsResult(parsed.filter(filter::matchesVersion))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            ResourceVersionsResult(cached, error)
        }
    }

    suspend fun project(projectId: String, providerId: String): ResourceProject? = try {
        providerFor(providerId).project(projectId)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }

    suspend fun loadProject(providerId: String, projectId: String): ResourceProject? =
        providerFor(providerId).project(projectId)

    suspend fun versionsFor(project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> {
        val providerId = project.providerId?.takeIf(String::isNotBlank) ?: filter.providerId
        return providerFor(providerId).versions(project.id, filter.copy(providerId = providerId))
            .filter(filter::matchesVersion)
            .distinctBy { it.id }
    }

    suspend fun resolveCart(
        entries: List<ResourceCartEntry>,
        gameVersion: String,
        loader: String,
    ): ResourceResolution = resolver.resolve(entries, gameVersion, loader)

    /** 详情页：按项目所属来源获取完整描述；网络异常向上抛出，由页面展示重试。 */
    suspend fun details(project: ResourceProject): ResourceProject {
        val providerId = project.providerId?.takeIf(String::isNotBlank) ?: error("资源来源缺失")
        val detail = providerFor(providerId).project(project.id)
            ?: return project.copy(providerId = providerId)
        return project.copy(
            name = detail.name.ifBlank { project.name },
            summary = detail.summary.ifBlank { project.summary },
            author = detail.author.ifBlank { project.author },
            iconUrl = detail.iconUrl ?: project.iconUrl,
            downloads = maxOf(detail.downloads, project.downloads),
            updatedAt = detail.updatedAt.ifBlank { project.updatedAt },
            type = detail.type.ifBlank { project.type },
            loaders = detail.loaders.ifEmpty { project.loaders },
            gameVersions = detail.gameVersions.ifEmpty { project.gameVersions },
            serverCompatible = detail.serverCompatible,
            clientCompatible = detail.clientCompatible,
            providerId = providerId,
            slug = detail.slug ?: project.slug,
            description = detail.description ?: project.description,
        )
    }

    /** 新流程只保存资源项目；具体版本在统一下载前自动解析。 */
    suspend fun addToCart(instanceKey: String, project: ResourceProject) {
        val source = project.providerId?.lowercase()?.takeIf(String::isNotBlank)
            ?: error("资源来源缺失，无法加入清单")
        providerFor(source)
        val id = "$source:${project.id}"
        val safeProject = project.copy(providerId = source)
        dao.putCartItem(
            ResourceCartEntity(
                projectId = id,
                instanceKey = instanceKey,
                provider = source,
                type = project.type,
                versionId = AUTO_VERSION_ID,
                projectJson = gson.toJson(safeProject),
                versionJson = gson.toJson(autoVersion()),
                addedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun removeFromCart(instanceKey: String, providerId: String, projectId: String) =
        dao.removeCartItem(instanceKey, "${providerId.lowercase()}:$projectId")

    suspend fun cart(instanceKey: String): List<ResourceCartEntry> = dao.cart(instanceKey).mapNotNull { row ->
        runCatching {
            ResourceCartEntry(
                gson.fromJson(row.projectJson, ResourceProject::class.java).copy(providerId = row.provider),
                gson.fromJson(row.versionJson, ResourceVersion::class.java),
                row.provider,
            )
        }.getOrNull()
    }

    fun autoVersion(): ResourceVersion = ResourceVersion(
        id = AUTO_VERSION_ID,
        name = "下载时自动解析",
        number = "自动解析",
        gameVersions = emptyList(),
        loaders = emptyList(),
        files = emptyList(),
        dependencies = emptyList(),
        serverCompatible = false,
    )

    suspend fun clearCart(instanceKey: String) = dao.clearCart(instanceKey)

    suspend fun projectIdForVersion(providerId: String, versionId: String): String? =
        providerFor(providerId).projectIdForVersion(versionId)

    private fun providerFor(providerId: String): ResourceProvider =
        providerRegistry[providerId.lowercase()] ?: error("尚未配置资源来源：$providerId")

    suspend fun mslApiServerCores(): List<ResourceProject> = runCatching {
        val data = mslApi.classify().data ?: throw IllegalStateException("MSLAPI 未返回核心列表")
        val root = data.asRootObject()
        val result = root.entrySet().flatMap { (group, value) ->
            value.asJsonArrayOrEmpty().mapNotNull { core ->
                core.takeIf(JsonElement::isJsonPrimitive)?.asString?.let { name ->
                    ResourceProject(
                        id = name,
                        name = name,
                        summary = group.toCoreLabel(),
                        author = "MSLAPI",
                        iconUrl = null,
                        downloads = 0,
                        updatedAt = "",
                        type = "core",
                        loaders = emptyList(),
                        gameVersions = emptyList(),
                        serverCompatible = true,
                    )
                }
            }
        }.distinctBy(ResourceProject::id)
        database.withTransaction {
            dao.clearItems(CORE_QUERY_KEY)
            dao.putItems(result.mapIndexed { index, project -> project.toEntity(CORE_QUERY_KEY, index) })
        }
        result
    }.getOrElse {
        database.withTransaction {
            dao.pagingSource(CORE_QUERY_KEY).load(
                androidx.paging.PagingSource.LoadParams.Refresh(null, 100, false),
            ).let { page ->
                (page as? androidx.paging.PagingSource.LoadResult.Page)?.data.orEmpty().map(ResourceItemEntity::toDomain)
            }
        }
    }

    suspend fun mslApiCoreVersions(core: String): List<String> = runCatching {
        val data = mslApi.gameVersion(core).data ?: return@runCatching emptyList()
        val root = data.asRootObject()
        root.getAsJsonArray("versions")?.mapNotNull { it.takeIf(JsonElement::isJsonPrimitive)?.asString }.orEmpty()
    }.getOrDefault(emptyList())

    private fun JsonElement.asRootObject(): JsonObject = when {
        isJsonObject -> asJsonObject
        isJsonArray -> asJsonArray.firstOrNull()?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: JsonObject()
        else -> JsonObject()
    }

    private fun JsonElement?.asJsonArrayOrEmpty(): JsonArray = this?.takeIf(JsonElement::isJsonArray)?.asJsonArray ?: JsonArray()

    private fun String.toCoreLabel(): String = when (this) {
        "pluginsCore" -> "插件服务端"
        "pluginsAndModsCore_Forge" -> "Forge 混合服务端"
        "pluginsAndModsCore_Fabric" -> "Fabric 混合服务端"
        "modsCore_Forge" -> "Forge / NeoForge 模组服务端"
        "modsCore_Fabric" -> "Fabric 模组服务端"
        "vanillaCore" -> "原版服务端"
        "bedrockCore" -> "基岩版服务端"
        "proxyCore" -> "代理核心"
        else -> "服务端核心"
    }

    companion object {
        const val PAGE_SIZE = 20
        const val CORE_QUERY_KEY = "mslapi:server-cores"
        const val AUTO_VERSION_ID = "__auto__"
    }
}

@OptIn(ExperimentalPagingApi::class)
private class ResourceRemoteMediator(
    private val database: ResourceDatabase,
    private val provider: ResourceProvider,
    private val filter: ResourceFilter,
) : RemoteMediator<Int, ResourceItemEntity>() {
    private val dao = database.resourceDao()

    override suspend fun initialize(): InitializeAction = InitializeAction.LAUNCH_INITIAL_REFRESH

    override suspend fun load(loadType: LoadType, state: PagingState<Int, ResourceItemEntity>): MediatorResult {
        return try {
            val sync = dao.syncInfo(filter.key)
            if (loadType == LoadType.APPEND && sync?.endReached == true) return MediatorResult.Success(true)
            var offset = if (loadType == LoadType.REFRESH) 0 else sync?.nextOffset ?: 0
            val etag = if (loadType == LoadType.REFRESH && sync?.endReached != false) sync?.etag else null
            var lastTag: String? = sync?.etag
            val refreshOffset = if (loadType == LoadType.REFRESH) maxOf(sync?.nextOffset ?: 0, state.config.initialLoadSize) else 0
            val desiredItems = if (loadType == LoadType.REFRESH) state.config.initialLoadSize else state.config.pageSize
            val maxAttempts = if (loadType == LoadType.REFRESH) {
                if (sync == null) MAX_INITIAL_SCAN_PAGES
                else maxOf(MAX_APPEND_SCAN_PAGES, refreshOffset / ResourceRepository.PAGE_SIZE + 2)
            } else MAX_APPEND_SCAN_PAGES
            var total = sync?.totalHits ?: 0
            var endReached = false
            val items = mutableListOf<ResourceItemEntity>()
            var rawFetched = 0
            var attempts = 0
            do {
                val page = provider.search(filter, ResourceRepository.PAGE_SIZE, offset, if (attempts == 0) etag else null)
                if (page.notModified) {
                    sync?.let { cached ->
                        dao.saveSyncInfo(cached.copy(syncedAt = System.currentTimeMillis()))
                    }
                    return MediatorResult.Success(sync?.endReached ?: true)
                }
                if (offset == 0) lastTag = page.etag ?: lastTag
                total = page.totalHits
                rawFetched = page.resultCount
                val pageItems = page.projects.filter { project ->
                    project.type == filter.type && (!filter.serverOnly || project.serverCompatible)
                }
                val start = if (loadType == LoadType.REFRESH) items.size else dao.itemCount(filter.key) + items.size
                items += pageItems.mapIndexed { index, project -> project.toEntity(filter.key, start + index) }
                offset += rawFetched
                endReached = rawFetched == 0 || offset >= total
                attempts++
            } while (!endReached && attempts < maxAttempts && (items.size < desiredItems || (loadType == LoadType.REFRESH && offset < refreshOffset)))

            database.withTransaction {
                if (loadType == LoadType.REFRESH) dao.clearItems(filter.key)
                dao.putItems(items)
                dao.saveSyncInfo(
                    ResourceSyncEntity(
                        queryKey = filter.key,
                        nextOffset = offset,
                        totalHits = total,
                        endReached = endReached,
                        syncedAt = System.currentTimeMillis(),
                        etag = lastTag,
                    ),
                )
            }
            MediatorResult.Success(endReached)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            MediatorResult.Error(error)
        }
    }

    companion object {
        private const val MAX_INITIAL_SCAN_PAGES = 20
        private const val MAX_APPEND_SCAN_PAGES = 5
    }
}

private fun Flow<PagingData<ResourceItemEntity>>.mapEntities(): Flow<PagingData<ResourceProject>> =
    map { data -> data.map { it.toDomain() } }

private fun ResourceProject.toEntity(queryKey: String, position: Int) = ResourceItemEntity(
    queryKey = queryKey,
    position = position,
    id = id,
    name = name,
    summary = summary,
    author = author,
    iconUrl = iconUrl,
    downloads = downloads,
    updatedAt = updatedAt,
    type = type,
    loaders = loaders.joinToString(","),
    gameVersions = gameVersions.joinToString(","),
    serverCompatible = serverCompatible,
    clientCompatible = clientCompatible,
    providerId = this.providerId ?: "modrinth",
)

private fun ResourceItemEntity.toDomain() = ResourceProject(
    id = id,
    name = name,
    summary = summary,
    author = author,
    iconUrl = iconUrl,
    downloads = downloads,
    updatedAt = updatedAt,
    type = type,
    loaders = loaders.split(',').filter(String::isNotBlank),
    gameVersions = gameVersions.split(',').filter(String::isNotBlank),
    serverCompatible = serverCompatible,
    clientCompatible = clientCompatible,
    providerId = this.providerId,
)

private fun parseVersion(json: JsonObject): ResourceVersion? {
    val id = json.get("id")?.takeIf(JsonElement::isJsonPrimitive)?.asString ?: return null
    val files = json.getAsJsonArray("files")?.mapNotNull { item ->
        val file = item.asJsonObject
        val hashes = file.getAsJsonObject("hashes")
        val sha512 = hashes?.get("sha512")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty()
        val sha256 = hashes?.get("sha256")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty()
        val url = file.get("url")?.takeIf(JsonElement::isJsonPrimitive)?.asString ?: return@mapNotNull null
        if (sha512.isBlank() && sha256.isBlank()) return@mapNotNull null
        ResourceFile(
            filename = file.get("filename")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty(),
            url = url,
            sha512 = if (sha512.isNotBlank()) "sha512:$sha512" else "sha256:$sha256",
            size = file.get("size")?.asLong ?: 0,
            primary = file.get("primary")?.asBoolean ?: false,
        )
    }.orEmpty()
    if (files.isEmpty()) return null
    val dependencies = json.getAsJsonArray("dependencies")?.mapNotNull { item ->
        val dependency = item.asJsonObject
        ResourceDependency(
            projectId = dependency.get("project_id")?.takeIf(JsonElement::isJsonPrimitive)?.asString,
            versionId = dependency.get("version_id")?.takeIf(JsonElement::isJsonPrimitive)?.asString,
            type = dependency.get("dependency_type")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty(),
        )
    }.orEmpty()
    val environment = json.get("server_side")?.takeIf(JsonElement::isJsonPrimitive)?.asString
    return ResourceVersion(
        id = id,
        name = json.get("name")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty(),
        number = json.get("version_number")?.takeIf(JsonElement::isJsonPrimitive)?.asString.orEmpty(),
        gameVersions = (json.getAsJsonArray("game_versions") ?: JsonArray()).mapNotNull { it.stringOrNull() },
        loaders = (json.getAsJsonArray("loaders") ?: JsonArray()).mapNotNull { it.stringOrNull() },
        files = files,
        dependencies = dependencies,
        serverCompatible = environment != "unsupported",
    )
}

private fun ResourceVersion.toEntity(gson: Gson, projectId: String) = ResourceVersionEntity(
    projectId = projectId,
    id = id,
    name = name,
    number = number,
    gameVersions = gson.toJson(gameVersions),
    loaders = gson.toJson(loaders),
    filesJson = gson.toJson(files),
    dependenciesJson = gson.toJson(dependencies),
    serverCompatible = serverCompatible,
)

private fun ResourceVersionEntity.toDomain(gson: Gson) = ResourceVersion(
    id = id,
    name = name,
    number = number,
    gameVersions = gson.fromJson(gameVersions, Array<String>::class.java)?.toList().orEmpty(),
    loaders = gson.fromJson(loaders, Array<String>::class.java)?.toList().orEmpty(),
    files = gson.fromJson(filesJson, Array<ResourceFile>::class.java)?.toList().orEmpty(),
    dependencies = gson.fromJson(dependenciesJson, Array<ResourceDependency>::class.java)?.toList().orEmpty(),
    serverCompatible = serverCompatible,
)

private fun JsonArray.asStringValues(): List<String> = mapNotNull(JsonElement::stringOrNull)

private fun JsonElement?.asStringValues(): List<String> =
    this?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull(JsonElement::stringOrNull).orEmpty()

private fun JsonElement?.stringOrNull(): String? =
    this?.takeIf { it.isJsonPrimitive }?.asString

private fun parseProject(json: JsonObject, fallbackType: String): ResourceProject {
    val environment = json.getAsJsonObject("project_loader_fields")?.get("environment")
        ?: json.get("environment")
    val env = environment.asStringValues().ifEmpty { environment.stringOrNull()?.let(::listOf).orEmpty() }
    val clientSide = json.get("client_side").asStringValues()
    val serverSide = json.get("server_side").asStringValues()
    val projectType = json.getAsJsonArray("project_types")?.firstOrNull()?.stringOrNull()
        ?: json.get("project_type").stringOrNull()
        ?: fallbackType
    return ResourceProject(
        id = json.get("project_id").stringOrNull() ?: json.get("id").stringOrNull().orEmpty(),
        name = json.get("name").stringOrNull() ?: json.get("title").stringOrNull().orEmpty(),
        summary = json.get("summary").stringOrNull() ?: json.get("description").stringOrNull().orEmpty(),
        author = json.get("author").stringOrNull().orEmpty(),
        iconUrl = json.get("icon_url").stringOrNull(),
        downloads = json.get("downloads")?.asLong ?: 0,
        updatedAt = json.get("date_modified").stringOrNull().orEmpty(),
        type = projectType,
        loaders = json.getAsJsonArray("loaders").asStringValues(),
        gameVersions = json.getAsJsonObject("project_loader_fields")?.getAsJsonArray("game_versions").asStringValues()
            .ifEmpty { json.getAsJsonArray("game_versions").asStringValues() },
        serverCompatible = "client_only" !in env && "unsupported" !in serverSide,
        clientCompatible = "server_only" !in env && "unsupported" !in clientSide,
    )
}
