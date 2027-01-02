package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceBatch
import com.wludy.rolithax.launcher.data.resources.ResourceFilter
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.matchesVersion
import com.wludy.rolithax.launcher.data.resources.searchTotal
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private enum class CurseForgeRoute(val label: String, val baseUrl: String) {
    MIRROR("CurseForge 镜像", CURSEFORGE_MIRROR_BASE),
    OFFICIAL("CurseForge 官方 API ", CURSEFORGE_API_BASE),
}

/** 所有候选路由都明确返回 404：仅这种“确认无内容”场景允许调用方降级。 */
private class CurseForgeAllNotFound(message: String) : ResourceClientException(message)

private fun curseForgeHttpReason(route: CurseForgeRoute, status: Int): String = when (status) {
    401, 403 -> if (route == CurseForgeRoute.MIRROR) {
        "拒绝请求（HTTP $status），公共令牌可能已失效，请稍后重试"
    } else {
        "拒绝请求（HTTP $status），请稍后重试"
    }
    429 -> "请求频率过高（HTTP $status），请稍后再试"
    404 -> "未找到资源（HTTP 404）"
    in 500..599 -> "暂时不可用（HTTP $status），请稍后重试"
    else -> "请求失败（HTTP $status）"
}

/**
 * CurseForge 来源：不需要用户配置私有 Key。先用 MSLAPI 公共令牌走 MCIM 镜像，
 * 失败回退官方 API（同一公共令牌仅放 `x-api-key` 请求头，不写日志/错误文案）。
 * 公共令牌 401/403 时失效缓存，并用新令牌重试一次。
 * `mcim` 国内来源仅走 MCIM 镜像，不回退官方 API。
 */
internal class CurseForgeV2Remote(
    private val client: HttpClient,
    private val json: Json,
    private val tokens: CurseForgeTokenSource,
) {
    suspend fun search(
        query: String, gameVersion: String, loader: String, limit: Int, offset: Int, mirrorOnly: Boolean,
    ): ResourceBatch {
        if (offset >= CF_MAX_SEARCH_WINDOW) return ResourceBatch(emptyList(), 0, CF_MAX_SEARCH_WINDOW)
        val routes = if (mirrorOnly) listOf(CurseForgeRoute.MIRROR) else CurseForgeRoute.values().toList()
        val routeLabel = if (mirrorOnly) MCIM_CURSEFORGE_ROUTE_LABEL else null
        val pageSize = minOf(limit, CF_MAX_FILES_PAGE, CF_MAX_SEARCH_WINDOW - offset)
        val params = buildList {
            add("sortField" to "2")
            add("sortOrder" to "desc")
            add("gameId" to CF_MINECRAFT_GAME_ID.toString())
            add("classId" to CF_MODS_CLASS_ID.toString())
            query.trim().takeIf { it.isNotEmpty() }?.let { add("searchFilter" to it) }
            if (gameVersion.isNotBlank()) {
                add("gameVersion" to gameVersion)
                curseForgeLoaderId(loader)?.let { add("modLoaderType" to it.toString()) }
            }
            add("index" to offset.toString())
            add("pageSize" to pageSize.toString())
        }
        val body = withFallback(routes = routes, routeLabel = routeLabel, notFoundIsFinal = false) { route, token ->
            get(route, token, "mods/search", params, routeLabel)
        } as? JsonObject ?: throw ResourceClientException("${routeLabel ?: "CurseForge "}响应格式无效")
        val records = body.arrayValue("data") ?: throw ResourceClientException("CurseForge 未返回搜索结果")
        val total = searchTotal(body.objectValue("pagination")?.intValue("totalCount"), offset, records.size, pageSize)
        val projects = records.mapNotNull { (it as? JsonObject)?.let(::parseCurseForgeProject) }
        return ResourceBatch(projects, records.size, total.coerceAtMost(CF_MAX_SEARCH_WINDOW))
    }

    suspend fun project(projectId: String, includeDescription: Boolean): ResourceProject? {
        val id = projectId.trim().toIntOrNull()?.takeIf { it > 0 } ?: return null
        val body = try {
            // 详情是镜像可能缺项的场景：MCIM 404 只代表该镜像没有此项目，必须继续回退官方 API。
            withFallback(notFoundIsFinal = false) { route, token -> get(route, token, "mods/$id") }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: ResourceHttpException) {
            if (error.status == 404) return null
            throw error
        }
        val data = (body as? JsonObject)?.objectValue("data")
            ?: throw ResourceClientException("CurseForge 响应缺少项目数据")
        if (data.intValue("classId") != CF_MODS_CLASS_ID) return null
        val project = parseCurseForgeProject(data) ?: throw ResourceClientException("CurseForge 响应格式无效")
        if (!includeDescription) return project
        val description = try {
            withFallback(notFoundIsFinal = false) { route, token ->
                val descriptionBody = get(route, token, "mods/$id/description")
                ((descriptionBody as? JsonObject)?.get("data") as? JsonPrimitive)?.contentOrNull
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: CurseForgeAllNotFound) {
            // 只有两条路由都明确 404（确认没有介绍）才降级；5xx/网络失败必须抛给详情页重试。
            null
        }
        return project.copy(
            description = description?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_DESCRIPTION_CHARS),
        )
    }

    suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        if (filter.type != "mod") return emptyList()
        val id = projectId.trim().toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
        val versions = mutableListOf<ResourceVersion>()
        var offset = 0
        repeat(CF_MAX_FILE_PAGES) {
            val params = buildList {
                if (filter.gameVersion.isNotBlank()) {
                    add("gameVersion" to filter.gameVersion)
                    curseForgeLoaderId(filter.loader)?.let { add("modLoaderType" to it.toString()) }
                }
                add("index" to offset.toString())
                add("pageSize" to CF_MAX_FILES_PAGE.toString())
            }
            val body = withFallback(notFoundIsFinal = false) { route, token ->
                get(route, token, "mods/$id/files", params)
            } as? JsonObject ?: throw ResourceClientException("CurseForge 响应格式无效")
            val records = body.objects("data")
            versions += records.mapNotNull(::parseCurseForgeFile).filter(filter::matchesVersion)
            val pagination = body.objectValue("pagination")
            val resultCount = pagination?.intValue("resultCount")?.takeIf { it > 0 } ?: records.size
            val totalCount = pagination?.intValue("totalCount") ?: (offset + records.size)
            offset += resultCount
            if (records.isEmpty() || offset >= totalCount) return versions.distinctBy { it.id }
        }
        return versions.distinctBy { it.id }
    }

    private suspend fun get(
        route: CurseForgeRoute,
        token: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        routeLabel: String? = null,
    ): JsonElement = client.resourceGetJson(
        url = route.baseUrl + path,
        json = json,
        routeLabel = routeLabel ?: route.label,
        query = query,
        headers = mapOf("x-api-key" to token),
        reasonForStatus = { status -> curseForgeHttpReason(route, status) },
    )

    private suspend fun <T> withFallback(
        notFoundIsFinal: Boolean = true,
        routes: List<CurseForgeRoute> = CurseForgeRoute.values().toList(),
        routeLabel: String? = null,
        block: suspend (route: CurseForgeRoute, token: String) -> T,
    ): T {
        val failures = mutableListOf<String>()
        var token: String? = null
        var retriedWithFreshToken = false
        var sawNotFound = false
        var sawNonNotFoundFailure = false
        while (true) {
            val fetched = token ?: fetchToken(failures)?.also { token = it }
            if (fetched == null) {
                sawNonNotFoundFailure = true
                break
            }
            val current = fetched
            token = current
            var unauthorized = false
            for (route in routes) {
                try {
                    return block(route, current)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Throwable) {
                    if (error is ResourceHttpException && error.status == 404 && notFoundIsFinal) throw error
                    val status = (error as? ResourceHttpException)?.status
                    if (status == 404) sawNotFound = true else sawNonNotFoundFailure = true
                    if (status == 401 || status == 403) {
                        tokens.invalidate(current)
                        unauthorized = true
                    }
                    failures += error.message?.takeIf { it.isNotBlank() } ?: "${routeLabel ?: route.label}请求失败"
                }
            }
            if (!unauthorized || retriedWithFreshToken) break
            retriedWithFreshToken = true
            val fresh = fetchToken(failures)
            if (fresh == null) {
                sawNonNotFoundFailure = true
                break
            }
            if (fresh == current) break
            token = fresh
        }
        if (sawNotFound && !sawNonNotFoundFailure) {
            throw CurseForgeAllNotFound(
                failures.joinToString("；").ifEmpty { "${routeLabel ?: "CurseForge "}未找到资源（HTTP 404）" },
            )
        }
        throw ResourceClientException(failures.joinToString("；").ifEmpty { "${routeLabel ?: "CurseForge "}请求失败" })
    }

    private suspend fun fetchToken(failures: MutableList<String>): String? = try {
        tokens.token()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Throwable) {
        failures += error.message?.takeIf { it.isNotBlank() } ?: "CurseForge 公共令牌不可用"
        null
    }
}
