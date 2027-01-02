package com.wludy.rolithax.launcher.data.resources

internal const val ALL_PROVIDERS_ID = "all"

class UnifiedResourceProvider(
    providers: List<ResourceProvider>,
    private val perProviderLimit: Int = 30,
) : ResourceProvider {
    override val id = ALL_PROVIDERS_ID
    private val sources = providers.filter { it.id != ALL_PROVIDERS_ID && it.id != MCIM_PROVIDER_ID }

    private fun activeProviders(type: String): List<ResourceProvider> = sources.filter { provider ->
        provider.id != CURSEFORGE_PROVIDER_ID || type == "mod"
    }

    override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage =
        searchPage(filter, limit, offset, etag, null)

    override suspend fun searchPage(
        filter: ResourceFilter, limit: Int, offset: Int, etag: String?, offsets: Map<String, Int>?,
    ): ResourceSearchPage {
        val active = activeProviders(filter.type).associateBy { it.id }
        val target = maxOf(limit, perProviderLimit).coerceAtMost(100)
        val cursors = offsets ?: active.keys.associateWith { offset }
        val result = mergeResourcePages(active.keys.toList(), cursors, { all, detail, cause ->
            val message = if (all) "所有资源来源均不可用" else "部分资源来源不可用，无法确认是否没有匹配资源"
            IllegalStateException("${message}：$detail", cause)
        }) { source, start ->
            val providerFilter = filter.copy(
                providerId = source,
                serverOnly = filter.serverOnly && source != CURSEFORGE_PROVIDER_ID,
            )
            val page = active.getValue(source).search(providerFilter, target, start, null)
            val matches = page.projects.filter {
                keepResourceForFilter(it, filter) && (source != CURSEFORGE_PROVIDER_ID || matchesCrossProviderFilter(it, filter))
            }
            ResourceBatch(matches, page.resultCount, page.totalHits)
        }
        val count = result.projects.size
        return ResourceSearchPage(
            projects = result.projects,
            totalHits = offset + count,
            resultCount = count,
            etag = null,
            nextOffsets = result.nextOffsets,
            unavailable = result.unavailable,
        )
    }

    override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> =
        throw UnsupportedOperationException("聚合来源请按项目所属来源查询版本")

    override suspend fun project(projectId: String): ResourceProject? =
        throw UnsupportedOperationException("聚合来源请按项目所属来源查询详情")

    override suspend fun projectIdForVersion(versionId: String): String? =
        throw UnsupportedOperationException("聚合来源请按项目所属来源反查版本")
}

private fun matchesCrossProviderFilter(project: ResourceProject, filter: ResourceFilter): Boolean {
    if (filter.gameVersion.isNotBlank() && project.gameVersions.isNotEmpty() && filter.gameVersion !in project.gameVersions) return false
    val accepted = resourceSearchLoaders(filter.type, filter.loader)
    if (accepted.isNotEmpty() && project.loaders.isNotEmpty() && project.loaders.none { it.lowercase() in accepted }) return false
    return true
}
