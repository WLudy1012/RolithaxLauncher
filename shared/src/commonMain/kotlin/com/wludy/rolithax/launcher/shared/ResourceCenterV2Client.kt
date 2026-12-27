package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceCatalog
import com.wludy.rolithax.launcher.data.resources.ResourceFilter
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.data.resources.ResourceResolver
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json

/**
 * 资源中心 v2 的共享 KMP 客户端（Desktop / Windows 复用）。
 *
 * - [search]：Modrinth 官方 v3 → MCIM v2 镜像回退；CurseForge 走 MSLAPI 公共令牌 +
 *   MCIM 镜像 → 官方回退；`all` 并行取两来源首批窗口（30）后按 slug/规范化名称去重并交替合并。
 *   `mcim`（MCIM 国内镜像）只走国内镜像接口：Modrinth v2 镜像（mod/plugin/modpack/datapack）+
 *   CurseForge v1 镜像（仅 mod，沿用 MSLAPI 公共令牌），不访问官方 API、不回退官方搜索；结果仍按
 *   `modrinth`/`curseforge` 归源，详情、版本、解析与安装复用既有 canonical 链路。
 *   `all` 仍只聚合 Modrinth 与 CurseForge 两个 canonical 来源（二者内部已含 MCIM 镜像回退），
 *   不额外并入 `mcim`；需要只走国内接口搜索时请显式选择 `mcim`。
 *   返回 [ResourceProject] 已带 providerId/slug/type/loaders/gameVersions/serverCompatible/clientCompatible。
 * - [detail]：拉取完整详情（正文最长 60_000 字符）并与列表项合并；保留列表分类（typeHint），
 *   多类型（mod+plugin）项目不会被详情结果改回 mod。失败抛异常，由调用方展示重试。
 * - [resolve]：用共享 [ResourceResolver] 自动选择版本、补齐必需依赖、检测冲突并回溯；
 *   阻断时 `entries` 为空且 `issues` 至少一条 BLOCKING；成功时 `entries` 顺序为根项目后接依赖。
 * - [close]：关闭内部 HttpClient（由 `httpClient.config` 派生，与调用方共享引擎）。
 *
 * [translator] 为空时默认启用 [McimResourceSummaryTranslator]（3 秒超时，失败保留原文）；
 * 传入 [NoopResourceSummaryTranslator] 可关闭翻译请求。构造后客户端不依赖 Android/JVM API。
 */
class ResourceCenterV2Client(
    httpClient: HttpClient,
    translator: ResourceSummaryTranslator? = null,
) {
    private val client = httpClient.config {
        followRedirects = false
        expectSuccess = false
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val summaryTranslator: ResourceSummaryTranslator = translator ?: McimResourceSummaryTranslator(client)
    private val modrinth = ModrinthV2Remote(client, json)
    private val curseForge: CurseForgeV2Remote
    private val resolver: ResourceResolver

    init {
        val tokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicTokenRaw(client, json) })
        curseForge = CurseForgeV2Remote(client, json, tokens)
        resolver = ResourceResolver(RemoteResourceCatalog(this))
    }

    fun close() {
        client.close()
    }

    /**
     * 搜索资源项目。
     *
     * @param type mod / plugin / modpack / datapack；CurseForge 仅支持 mod，其它类型只查询 Modrinth。
     * @param providerId all（默认）/ modrinth / curseforge / mcim。
     * @param limit 最终返回数量上限（默认 30，最大 100）；聚合时每个来源先取 max(limit, 30) 条候选。
     * @param serverOnly 为 true 时只保留 `serverCompatible` 的项目。
     */
    suspend fun search(
        query: String,
        type: String,
        gameVersion: String = "",
        loader: String = "",
        providerId: String = "all",
        limit: Int = 30,
        serverOnly: Boolean = false,
    ): List<ResourceProject> {
        val normalizedType = type.trim().lowercase()
        require(normalizedType in SUPPORTED_RESOURCE_TYPES) { "不支持的资源类型：$type" }
        val normalizedProvider = providerId.trim().lowercase().ifEmpty { ALL_PROVIDERS_ID }
        require(normalizedProvider in SUPPORTED_PROVIDER_IDS) { "不支持的资源来源：$providerId" }
        if (limit <= 0) return emptyList()
        val window = maxOf(limit.coerceAtMost(MAX_SEARCH_LIMIT), AGGREGATE_PER_PROVIDER_LIMIT).coerceAtMost(MAX_SEARCH_LIMIT)
        val predicate: (ResourceProject) -> Boolean = { project ->
            // CF 项目级 serverCompatible 仅来自 latestFiles 近似值；不能据此在搜索阶段隐藏项目，
            // 最终由解析器按文件级 Client/Server 标签判断并回溯。
            val serverAllowed = !serverOnly || project.serverCompatible ||
                project.providerId.equals(CURSEFORGE_PROVIDER_ID, ignoreCase = true)
            matchesResourceSearchFilter(project, normalizedType, gameVersion, loader) &&
                serverAllowed
        }
        return when (normalizedProvider) {
            MODRINTH_PROVIDER_ID -> {
                val projects = modrinth.search(normalizedType, query, gameVersion, loader, window)
                    .filter(predicate)
                    .distinctBy(::projectDedupeKey)
                translateModrinth(projects).take(limit)
            }
            CURSEFORGE_PROVIDER_ID -> {
                if (normalizedType != "mod") return emptyList()
                val projects = curseForge.search(query, gameVersion, loader, window)
                    .filter(predicate)
                    .distinctBy(::projectDedupeKey)
                translateCurseForge(projects).take(limit)
            }
            MCIM_PROVIDER_ID -> {
                val sources = buildList {
                    add(
                        SearchSource(MODRINTH_PROVIDER_ID, "Modrinth") {
                            modrinth.searchMirror(normalizedType, query, gameVersion, loader, window)
                        },
                    )
                    // CurseForge 镜像仅支持 mod；plugin/modpack/datapack 只查 Modrinth v2 镜像。
                    if (normalizedType == "mod") {
                        add(
                            SearchSource(CURSEFORGE_PROVIDER_ID, "CurseForge") {
                                curseForge.searchMirror(query, gameVersion, loader, window)
                            },
                        )
                    }
                }
                aggregateSearch(
                    sources = sources,
                    limit = limit,
                    predicate = predicate,
                    allFailedPrefix = "MCIM 国内镜像不可用",
                    partialFailedPrefix = "部分 MCIM 国内镜像来源不可用，无法确认是否没有匹配资源",
                )
            }
            else -> searchAll(normalizedType, query, gameVersion, loader, window, limit, predicate)
        }
    }

    /**
     * 拉取资源完整详情并合并到 [project]。保留列表分类；失败（网络/非 2xx/未知来源）抛异常。
     * CurseForge 描述接口失败时降级为保留已有 summary 与空 description，不阻断详情。
     */
    suspend fun detail(project: ResourceProject): ResourceProject {
        val providerId = project.providerId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?: throw ResourceClientException("资源来源缺失")
        val detail = when (providerId) {
            MODRINTH_PROVIDER_ID -> {
                val loaded = modrinth.project(project.id, typeHint = project.type.takeIf { it.isNotBlank() })
                translateModrinth(listOf(loaded)).firstOrNull() ?: loaded
            }
            CURSEFORGE_PROVIDER_ID -> {
                val loaded = curseForge.project(project.id, includeDescription = true)
                    ?: throw ResourceClientException("未找到 CurseForge 资源（${project.id}）")
                translateCurseForge(listOf(loaded)).firstOrNull() ?: loaded
            }
            else -> throw ResourceClientException("不支持的资源来源：$providerId")
        }
        return mergeResourceDetail(project, detail, providerId)
    }

    /**
     * 按目标实例自动解析购物清单。输入条目的 `version` 仅作占位，会被忽略；
     * 成功时返回真实版本条目（根项目按输入顺序，后接依赖首次发现顺序），
     * 失败/阻断时 `entries` 为空且 `issues` 至少含一条 BLOCKING。
     */
    suspend fun resolve(cart: List<ResourceCartEntry>, gameVersion: String, loader: String): ResourceResolution =
        resolver.resolve(cart, gameVersion, loader)

    // ---- 供解析器目录与内部调用；调用方不需要直接使用 ----

    internal suspend fun loadProject(providerId: String, projectId: String, typeHint: String?): ResourceProject? {
        val provider = providerId.trim().lowercase()
        return when (provider) {
            MODRINTH_PROVIDER_ID -> {
                val loaded = modrinth.project(projectId, typeHint)
                translateModrinth(listOf(loaded)).firstOrNull() ?: loaded
            }
            CURSEFORGE_PROVIDER_ID -> curseForge.project(projectId, includeDescription = true)
                ?.let { loaded -> translateCurseForge(listOf(loaded)).firstOrNull() ?: loaded }
            else -> throw ResourceClientException("不支持的资源来源：${provider.ifEmpty { "未知" }}")
        }
    }

    internal suspend fun loadVersions(
        providerId: String,
        project: ResourceProject,
        filter: ResourceFilter,
    ): List<ResourceVersion> {
        val provider = providerId.trim().lowercase().ifEmpty { project.providerId.orEmpty().trim().lowercase() }
        return when (provider) {
            MODRINTH_PROVIDER_ID -> modrinth.versions(project.id, filter)
            CURSEFORGE_PROVIDER_ID -> curseForge.versions(project.id, filter)
            else -> throw ResourceClientException("不支持的资源来源：${provider.ifEmpty { "未知" }}")
        }
    }

    internal suspend fun lookupProjectIdForVersion(providerId: String, versionId: String): String? =
        when (providerId.trim().lowercase()) {
            MODRINTH_PROVIDER_ID -> modrinth.projectIdForVersion(versionId)
            CURSEFORGE_PROVIDER_ID -> null
            else -> throw ResourceClientException("不支持的资源来源：$providerId")
        }

    private suspend fun searchAll(
        type: String,
        query: String,
        gameVersion: String,
        loader: String,
        window: Int,
        limit: Int,
        predicate: (ResourceProject) -> Boolean,
    ): List<ResourceProject> {
        val sources = buildList {
            add(
                SearchSource(MODRINTH_PROVIDER_ID, "Modrinth") {
                    modrinth.search(type, query, gameVersion, loader, window)
                },
            )
            if (type == "mod") {
                add(
                    SearchSource(CURSEFORGE_PROVIDER_ID, "CurseForge") {
                        curseForge.search(query, gameVersion, loader, window)
                    },
                )
            }
        }
        return aggregateSearch(
            sources = sources,
            limit = limit,
            predicate = predicate,
            allFailedPrefix = "所有资源来源均不可用",
            partialFailedPrefix = "部分资源来源不可用，无法确认是否没有匹配资源",
        )
    }

    /**
     * 并行拉取各来源首批窗口，按 slug/规范化名称去重后交替合并。
     * 仅当成功来源没有任何命中且存在失败来源时抛错，避免把来源故障误报成“没有匹配资源”。
     */
    private suspend fun aggregateSearch(
        sources: List<SearchSource>,
        limit: Int,
        predicate: (ResourceProject) -> Boolean,
        allFailedPrefix: String,
        partialFailedPrefix: String,
    ): List<ResourceProject> {
        val outcomes = coroutineScope {
            sources.map { source ->
                async {
                    try {
                        val projects = source.fetch().filter(predicate).distinctBy(::projectDedupeKey)
                        SearchOutcome(source.provider, source.label, projects, null)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Throwable) {
                        SearchOutcome(source.provider, source.label, emptyList(), error)
                    }
                }
            }.awaitAll()
        }
        val failed = outcomes.filter { it.error != null }
        if (outcomes.all { it.projects.isEmpty() } && failed.isNotEmpty()) {
            val detail = failed.joinToString("；") { outcome ->
                val label = outcome.label.ifBlank { outcome.provider }
                "$label：${outcome.error?.message?.takeIf(String::isNotBlank) ?: "请求失败"}"
            }
            if (failed.size == outcomes.size) {
                throw ResourceClientException("$allFailedPrefix：$detail", failed.first().error)
            }
            // 一个来源失败、另一个成功但为空：不能把来源故障误报成“没有匹配资源”。
            throw ResourceClientException("$partialFailedPrefix：$detail", failed.first().error)
        }
        val translated = outcomes.map { outcome ->
            when (outcome.provider) {
                MODRINTH_PROVIDER_ID -> translateModrinth(outcome.projects)
                else -> translateCurseForge(outcome.projects)
            }
        }
        val merged = mutableListOf<ResourceProject>()
        val seen = mutableSetOf<String>()
        val maxSize = translated.maxOfOrNull { it.size } ?: 0
        for (index in 0 until maxSize) {
            for (projects in translated) {
                val project = projects.getOrNull(index) ?: continue
                if (seen.add(projectDedupeKey(project))) merged += project
            }
        }
        return merged.take(limit)
    }

    private suspend fun translateModrinth(projects: List<ResourceProject>): List<ResourceProject> {
        if (projects.isEmpty()) return projects
        val ids = projects.map { it.id }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return projects
        val translations = try {
            summaryTranslator.translateModrinth(ids)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyMap()
        }
        if (translations.isEmpty()) return projects
        return projects.map { project ->
            translations[project.id]?.takeIf { it.isNotBlank() }?.let { project.copy(summary = it) } ?: project
        }
    }

    private suspend fun translateCurseForge(projects: List<ResourceProject>): List<ResourceProject> {
        if (projects.isEmpty()) return projects
        val ids = projects.mapNotNull { it.id.toIntOrNull()?.takeIf { id -> id > 0 } }.distinct()
        if (ids.isEmpty()) return projects
        val translations = try {
            summaryTranslator.translateCurseForge(ids)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyMap()
        }
        if (translations.isEmpty()) return projects
        return projects.map { project ->
            project.id.toIntOrNull()?.let(translations::get)?.takeIf { it.isNotBlank() }
                ?.let { project.copy(summary = it) } ?: project
        }
    }

    companion object {
        const val PROVIDER_ALL = ALL_PROVIDERS_ID
        const val PROVIDER_MODRINTH = MODRINTH_PROVIDER_ID
        const val PROVIDER_CURSEFORGE = CURSEFORGE_PROVIDER_ID
        const val PROVIDER_MCIM = MCIM_PROVIDER_ID

        /** 购物清单占位版本：解析时会被忽略并替换为自动选择的真实版本。 */
        fun autoVersion(): ResourceVersion = ResourceVersion(
            id = "__auto__",
            name = "下载时自动解析",
            number = "自动解析",
            gameVersions = emptyList(),
            loaders = emptyList(),
            files = emptyList(),
            dependencies = emptyList(),
            serverCompatible = false,
        )
    }
}

private class SearchSource(
    val provider: String,
    val label: String,
    val fetch: suspend () -> List<ResourceProject>,
)

private data class SearchOutcome(
    val provider: String,
    val label: String,
    val projects: List<ResourceProject>,
    val error: Throwable?,
)

private class RemoteResourceCatalog(private val client: ResourceCenterV2Client) : ResourceCatalog {
    override suspend fun project(providerId: String, projectId: String): ResourceProject? =
        client.loadProject(providerId, projectId, null)

    override suspend fun project(providerId: String, projectId: String, typeHint: String?): ResourceProject? =
        client.loadProject(providerId, projectId, typeHint)

    override suspend fun versions(
        providerId: String,
        project: ResourceProject,
        filter: ResourceFilter,
    ): List<ResourceVersion> = client.loadVersions(providerId, project, filter)

    override suspend fun projectIdForVersion(providerId: String, versionId: String): String? =
        client.lookupProjectIdForVersion(providerId, versionId)
}
