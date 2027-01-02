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

        override suspend fun project(providerId: String, projectId: String, typeHint: String?): ResourceProject? =
            loadProject(providerId, projectId, typeHint)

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

    suspend fun loadProject(providerId: String, projectId: String, typeHint: String? = null): ResourceProject? =
        providerFor(providerId).project(projectId, typeHint)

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
            ?: error("未找到资源详情（${project.name.ifBlank { project.id }}）")
        return mergeProjectDetail(project, detail, providerId)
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

/**
 * 合并列表摘要与详情响应。列表分类就是用户浏览/加入时的目标分类；详情接口对多类型项目
 * （如 mod+plugin）无法知道上下文，不能把 plugin 覆盖为 mod，否则安装器会把插件放进 mods/。
 */
internal fun mergeProjectDetail(project: ResourceProject, detail: ResourceProject, providerId: String): ResourceProject =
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

/**
 * 列表/聚合后的本地过滤。CurseForge 的项目级 serverCompatible 只是 latestFiles 近似值，
 * “适配服务端”不能据此隐藏 CF 项目；最终在解析阶段按文件级 Client/Server 标签判断。
 */
internal fun keepResourceForFilter(project: ResourceProject, filter: ResourceFilter): Boolean =
    project.type == filter.type &&
        (!filter.serverOnly || project.serverCompatible || project.providerId.equals(CURSEFORGE_PROVIDER_ID, ignoreCase = true))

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
            if (loadType == LoadType.PREPEND) return MediatorResult.Success(true)
            val sync = dao.syncInfo(filter.key)
            val refresh = loadType == LoadType.REFRESH
            if (!refresh && sync?.endReached == true) return MediatorResult.Success(true)
            val resume = !refresh || (sync?.endReached == false && dao.itemCount(filter.key) == 0)
            var offset = if (resume) sync?.nextOffset ?: 0 else 0
            var offsets = if (resume) sync?.sourceOffsets?.let { encoded ->
                com.google.gson.JsonParser.parseString(encoded).asJsonObject.entrySet().associate { it.key to it.value.asInt }
            } else null
            var lastTag = if (resume) sync?.etag else null
            val etag = sync?.takeIf { !resume && it.endReached && it.nextOffset <= ResourceRepository.PAGE_SIZE }?.etag
            val maxAttempts = if (refresh) MAX_INITIAL_SCAN_PAGES else MAX_APPEND_SCAN_PAGES
            val seen = ResourceIndex()
            val cached = if (refresh) emptyList() else dao.cachedKeys(filter.key)
            cached.forEach { seen.add(it.providerId, it.id, it.slug, it.name) }
            val items = mutableListOf<ResourceItemEntity>()
            var attempts = 0
            var total: Int
            var endReached: Boolean
            do {
                val page = provider.searchPage(
                    filter, ResourceRepository.PAGE_SIZE, offset, if (attempts == 0) etag else null, offsets,
                )
                if (page.notModified) {
                    sync?.let { dao.saveSyncInfo(it.copy(syncedAt = System.currentTimeMillis())) }
                    return MediatorResult.Success(sync?.endReached ?: true)
                }
                if (attempts == 0 && !resume) lastTag = page.etag
                for (project in page.projects) {
                    if (keepResourceForFilter(project, filter) && seen.add(project)) {
                        items += project.toEntity(filter.key, cached.size + items.size)
                    }
                }
                offsets = page.nextOffsets
                offset = if (offsets == null) offset + page.resultCount else cached.size + items.size
                total = if (offsets == null) page.totalHits else offset
                endReached = offsets?.isEmpty() ?: (page.resultCount == 0 || offset >= total)
                attempts++
            } while (!endReached && attempts < maxAttempts && items.isEmpty())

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
                        sourceOffsets = offsets?.let { values ->
                            JsonObject().apply { values.forEach { (source, next) -> addProperty(source, next) } }.toString()
                        },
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
    slug = this.slug,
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
    slug = this.slug,
)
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
