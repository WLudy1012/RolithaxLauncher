package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal const val ALL_PROVIDERS_ID = "all"

/**
 * 聚合 canonical 来源 Modrinth / CurseForge 搜索：并行取首批结果、按 slug/名称去重并交替排序，
 * 让不同来源都有机会出现在前面。分页采用一次性首批窗口，避免两个独立游标拼页错位。
 *
 * 两个来源内部已各自带 MCIM 镜像回退；MCIM 国内镜像只作为独立来源供用户显式选择，不参与
 * “全部来源”聚合：它返回的项目已归属 modrinth / curseforge，纳入聚合会重复请求镜像，也会与
 * 桌面/共享端“all 只聚合两个 canonical 来源”的行为不一致。
 */
class UnifiedResourceProvider(
    providers: List<ResourceProvider>,
    private val perProviderLimit: Int = 30,
) : ResourceProvider {
    override val id = ALL_PROVIDERS_ID
    private val sources = providers.filter { it.id != ALL_PROVIDERS_ID && it.id != MCIM_PROVIDER_ID }

    private fun activeProviders(type: String): List<ResourceProvider> = sources.filter { provider ->
        provider.id != CURSEFORGE_PROVIDER_ID || type == "mod"
    }

    override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage {
        if (offset > 0) return ResourceSearchPage(emptyList(), 0, 0, null)
        val active = activeProviders(filter.type)
        if (active.isEmpty()) return ResourceSearchPage(emptyList(), 0, 0, null)
        val target = maxOf(limit, perProviderLimit).coerceAtMost(100)
        val errors = mutableListOf<Pair<String, Throwable>>()
        val pages = coroutineScope {
            active.map { provider ->
                async {
                    try {
                        val providerFilter = filter.copy(
                            providerId = provider.id,
                            serverOnly = filter.serverOnly && provider.id != CURSEFORGE_PROVIDER_ID,
                        )
                        val page = provider.search(providerFilter, target, 0, null)
                        if (provider.id == CURSEFORGE_PROVIDER_ID) {
                            page.copy(projects = page.projects.filter { matchesCrossProviderFilter(it, filter) })
                        } else {
                            page
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Throwable) {
                        synchronized(errors) { errors += provider.id to error }
                        ResourceSearchPage(emptyList(), 0, 0, null)
                    }
                }
            }.awaitAll()
        }
        if (pages.all { it.projects.isEmpty() } && errors.isNotEmpty()) {
            val detail = errors.joinToString("；") { (providerId, error) ->
                val label = when (providerId) {
                    CURSEFORGE_PROVIDER_ID -> "CurseForge"
                    "modrinth" -> "Modrinth"
                    else -> providerId
                }
                "$label：${error.message?.takeIf(String::isNotBlank) ?: "网络错误"}"
            }
            if (errors.size == active.size) {
                throw IllegalStateException("所有资源来源均不可用：$detail", errors.first().second)
            }
            // 一个来源失败、另一个成功但为空：不能把来源故障误报成“没有匹配资源”。
            throw IllegalStateException("部分资源来源不可用，无法确认是否没有匹配资源：$detail", errors.first().second)
        }
        val merged = mutableListOf<ResourceProject>()
        val seen = mutableSetOf<String>()
        val maxSize = pages.maxOfOrNull { it.projects.size } ?: 0
        for (index in 0 until maxSize) {
            for (page in pages) {
                val project = page.projects.getOrNull(index) ?: continue
                val key = projectDedupeKey(project)
                if (seen.add(key)) merged += project
            }
        }
        val limited = merged.take(target)
        return ResourceSearchPage(
            projects = limited,
            totalHits = limited.size,
            resultCount = limited.size,
            etag = null,
        )
    }

    override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> =
        throw UnsupportedOperationException("聚合来源请按项目所属来源查询版本")

    override suspend fun project(projectId: String): ResourceProject? =
        throw UnsupportedOperationException("聚合来源请按项目所属来源查询详情")

    override suspend fun projectIdForVersion(versionId: String): String? =
        throw UnsupportedOperationException("聚合来源请按项目所属来源反查版本")
}

internal fun projectDedupeKey(project: ResourceProject): String {
    val slug = project.slug?.trim()?.lowercase().orEmpty()
    if (slug.isNotEmpty()) return "slug:$slug"
    val normalized = project.name.lowercase().filter(Char::isLetterOrDigit)
    return if (normalized.isNotEmpty()) "name:$normalized" else "${project.providerId.orEmpty()}:${project.id.lowercase()}"
}

private fun matchesCrossProviderFilter(project: ResourceProject, filter: ResourceFilter): Boolean {
    if (filter.gameVersion.isNotBlank() && project.gameVersions.isNotEmpty() && filter.gameVersion !in project.gameVersions) return false
    val accepted = resourceSearchLoaders(filter.type, filter.loader)
    if (accepted.isNotEmpty() && project.loaders.isNotEmpty() && project.loaders.none { it.lowercase() in accepted }) return false
    return true
}
