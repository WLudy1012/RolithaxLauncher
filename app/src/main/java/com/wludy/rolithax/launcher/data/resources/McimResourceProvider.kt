package com.wludy.rolithax.launcher.data.resources

import android.content.Context
import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.CancellationException

internal const val MCIM_PROVIDER_ID = "mcim"
internal val MCIM_RESOURCE_TYPES = setOf("mod", "plugin", "modpack", "datapack")

/**
 * MCIM 国内镜像来源：搜索只走国内 MCIM 接口，不访问官方 API、不读取个人 CurseForge Key。
 *
 * - mod：聚合 Modrinth v2 镜像与 CurseForge v1 镜像（CurseForge 仅 mod，且只使用 MSLAPI 公共令牌）；
 * - plugin / modpack / datapack：只查 Modrinth v2 镜像。
 *
 * 返回项目的 providerId 保持规范化为 `modrinth` / `curseforge`，因此详情、版本、购物清单与安装
 * 均由既有 canonical provider 链处理；本类的 project/versions 仅作为按 id 分派的兜底入口。
 */
internal class McimResourceProvider(
    private val modrinth: ResourceProvider,
    private val curseforge: ResourceProvider? = null,
) : ResourceProvider {
    override val id = MCIM_PROVIDER_ID

    /** mod 的聚合复用既有“全部来源”去重/交替排序/失败语义，只是两个底座都换成 MCIM 镜像。 */
    private val modAggregate = curseforge?.let { UnifiedResourceProvider(listOf(modrinth, it)) }

    override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage =
        searchPage(filter, limit, offset, etag, null)

    override suspend fun searchPage(
        filter: ResourceFilter, limit: Int, offset: Int, etag: String?, offsets: Map<String, Int>?,
    ): ResourceSearchPage {
        if (filter.type !in MCIM_RESOURCE_TYPES) return ResourceSearchPage(emptyList(), 0, 0, null)
        return mcimCall {
            val aggregate = modAggregate
            if (filter.type == "mod" && aggregate != null) {
                aggregate.searchPage(filter, limit, offset, etag, offsets)
            } else {
                modrinth.search(filter.copy(providerId = "modrinth"), limit, offset, etag)
            }
        }
    }

    override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        val source = mirrorFor(projectId, filter) ?: return emptyList()
        return mcimCall { source.versions(projectId, filter) }
    }

    override suspend fun project(projectId: String): ResourceProject? = project(projectId, null)

    override suspend fun project(projectId: String, typeHint: String?): ResourceProject? {
        val source = mirrorFor(projectId, null) ?: return null
        return mcimCall { source.project(projectId, typeHint) }
    }

    override suspend fun projectIdForVersion(versionId: String): String? =
        mcimCall { modrinth.projectIdForVersion(versionId) }

    /** CurseForge 项目 id 恒为纯数字且只支持 mod；其余 id 交给 Modrinth 镜像。 */
    private fun mirrorFor(projectId: String, filter: ResourceFilter?): ResourceProvider? {
        val cf = curseforge ?: return modrinth
        val numericId = projectId.toLongOrNull()?.let { it > 0 } == true
        if (!numericId) return modrinth
        if (filter != null && filter.type != "mod") return null
        return cf
    }

    private suspend fun <T> mcimCall(block: suspend () -> T): T = try {
        block()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Throwable) {
        throw IllegalStateException(
            "MCIM 国内镜像不可用：${error.message?.takeIf(String::isNotBlank) ?: "请求失败"}",
            error,
        )
    }

    companion object {
        fun create(
            context: Context,
            mslApi: MslServerCoreApi,
            translator: ResourceTranslator = ResourceTranslatorFactory.create(),
            tokenSource: CurseForgeTokenSource? = null,
            mirrorApi: ModrinthApi? = null,
        ): McimResourceProvider = McimResourceProvider(
            // 与 canonical Modrinth provider 共用同一个镜像 API（其 OkHttp Cache 只能由单实例持有）。
            modrinth = ModrinthResourceProvider(mirrorApi ?: ModrinthApiFactory.createMirror(context), translator = translator),
            curseforge = CurseForgeResourceProvider.createMirrorOnly(mslApi, translator, tokenSource),
        )
    }
}
