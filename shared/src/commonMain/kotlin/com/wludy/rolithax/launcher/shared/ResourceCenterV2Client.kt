package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceCatalog
import com.wludy.rolithax.launcher.data.resources.ResourceFilter
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceResults
import com.wludy.rolithax.launcher.data.resources.mergeKey
import com.wludy.rolithax.launcher.data.resources.mergeResourcePages
import com.wludy.rolithax.launcher.data.resources.ResourceResolution
import com.wludy.rolithax.launcher.data.resources.ResourceResolver
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

/**
 * 资源中心 v2 的共享 KMP 客户端（Desktop / Windows 复用）。
 *
 * - [search]：Modrinth 官方 v3 → MCIM v2 镜像回退；CurseForge 走 MSLAPI 公共令牌 +
 *   MCIM 镜像 → 官方回退。[searchPage] 按来源独立翻页，去重后交替合并。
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
        if (limit <= 0) return emptyList()
        val window = limit.coerceIn(AGGREGATE_PER_PROVIDER_LIMIT, MAX_SEARCH_LIMIT)
        return searchPage(query, type, gameVersion, loader, providerId, window, serverOnly)
            .projects.take(limit.coerceAtMost(MAX_SEARCH_LIMIT))
    }

    suspend fun searchPage(
        query: String,
        type: String,
        gameVersion: String = "",
        loader: String = "",
        providerId: String = PROVIDER_ALL,
        limit: Int = 30,
        serverOnly: Boolean = false,
        offsets: Map<String, Int>? = null,
    ): ResourceResults {
        val kind = type.trim().lowercase()
        val provider = providerId.trim().lowercase().ifEmpty { PROVIDER_ALL }
        require(kind in SUPPORTED_RESOURCE_TYPES) { "不支持的资源类型：$type" }
        require(provider in SUPPORTED_PROVIDER_IDS) { "不支持的资源来源：$providerId" }
        require(limit in 1..MAX_SEARCH_LIMIT)
        val mirror = provider == PROVIDER_MCIM
        val sources = buildList {
            if (provider != PROVIDER_CURSEFORGE) add(PROVIDER_MODRINTH)
            if (provider != PROVIDER_MODRINTH && kind == "mod") add(PROVIDER_CURSEFORGE)
        }
        return mergeResourcePages(sources, offsets, { all, detail, cause ->
            if (provider == PROVIDER_MODRINTH || provider == PROVIDER_CURSEFORGE) cause
            else {
                val label = when {
                    mirror && all -> "MCIM 国内镜像不可用"
                    mirror -> "部分 MCIM 国内镜像来源不可用，无法确认是否没有匹配资源"
                    all -> "所有资源来源均不可用"
                    else -> "部分资源来源不可用，无法确认是否没有匹配资源"
                }
                ResourceClientException("${label}：$detail", cause)
            }
        }) { source, offset ->
            val batch = when (source) {
                PROVIDER_MODRINTH -> modrinth.search(kind, query, gameVersion, loader, limit, offset, mirror)
                else -> curseForge.search(query, gameVersion, loader, limit, offset, mirror)
            }
            val matches = batch.projects.filter { project ->
                (!serverOnly || project.serverCompatible || source == PROVIDER_CURSEFORGE) &&
                    matchesResourceSearchFilter(project, kind, gameVersion, loader)
            }.distinctBy(ResourceProject::mergeKey)
            batch.copy(projects = if (source == PROVIDER_MODRINTH) translateModrinth(matches) else translateCurseForge(matches))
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
