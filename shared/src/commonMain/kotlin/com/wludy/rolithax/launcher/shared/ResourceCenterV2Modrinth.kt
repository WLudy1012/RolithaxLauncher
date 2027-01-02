package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceBatch
import com.wludy.rolithax.launcher.data.resources.ResourceFilter
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.matchesVersion
import com.wludy.rolithax.launcher.data.resources.resourceSearchLoaders
import com.wludy.rolithax.launcher.data.resources.searchTotal
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Modrinth 来源：官方 v3 优先，失败回退 MCIM v2 镜像（字段向下兼容，返回后本地过滤）。
 * `mcim` 国内来源只调用 [searchMirror]，不访问官方 API，也不回退官方。
 */
internal class ModrinthV2Remote(private val client: HttpClient, private val json: Json) {
    suspend fun search(
        type: String, query: String, gameVersion: String, loader: String, limit: Int, offset: Int, mirrorOnly: Boolean,
    ): ResourceBatch {
        val params = searchParams(type, query, gameVersion, loader, limit, offset)
        val body = if (mirrorOnly) searchAt(MODRINTH_MIRROR_BASE, MCIM_MODRINTH_ROUTE_LABEL, params)
        else withFallback { base, label -> searchAt(base, label, params) }
        val hits = body.arrayValue("hits") ?: throw ResourceClientException("Modrinth 未返回搜索结果")
        val projects = hits.mapNotNull { hit ->
            parseModrinthProject(hit as? JsonObject ?: return@mapNotNull null, fallbackType = type, includeDescription = false)
                ?.takeIf { it.id.isNotBlank() }
        }
        return ResourceBatch(projects, hits.size, searchTotal(body.intValue("total_hits"), offset, hits.size, limit))
    }

    private fun searchParams(
        type: String,
        query: String,
        gameVersion: String,
        loader: String,
        limit: Int,
        offset: Int,
    ): List<Pair<String, String>> = listOf(
        "query" to query,
        "limit" to limit.toString(),
        "offset" to offset.toString(),
        "facets" to buildModrinthSearchFacets(type, gameVersion, loader),
    )

    private suspend fun searchAt(
        base: String,
        routeLabel: String,
        params: List<Pair<String, String>>,
    ): JsonObject {
        return client.resourceGetJson(
            url = base + "search",
            json = json,
            routeLabel = routeLabel,
            query = params,
            reasonForStatus = ::modrinthHttpReason,
        ) as? JsonObject ?: throw ResourceClientException("${routeLabel}响应格式无效")
    }

    suspend fun project(projectId: String, typeHint: String?): ResourceProject {
        requireSafeModrinthId(projectId)
        return withFallback { base, routeLabel ->
            val body = client.resourceGetJson(
                url = base + "project/$projectId",
                json = json,
                routeLabel = routeLabel,
                reasonForStatus = ::modrinthHttpReason,
            ) as? JsonObject ?: throw ResourceClientException("${routeLabel}响应格式无效")
            parseModrinthProject(body, fallbackType = typeHint.orEmpty(), includeDescription = true)
                ?: throw ResourceClientException("${routeLabel}响应格式无效")
        }
    }

    suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> {
        requireSafeModrinthId(projectId)
        val loaders = resourceSearchLoaders(filter.type, filter.loader)
        val loaderFields = buildJsonObject {
            if (filter.gameVersion.isNotBlank()) put("game_versions", buildJsonArray { add(filter.gameVersion) })
            if (filter.type == "modpack" && loaders.isNotEmpty()) put("mrpack_loaders", buildJsonArray { loaders.forEach { add(it) } })
        }
        val params = buildList {
            if (loaderFields.isNotEmpty()) add("loader_fields" to loaderFields.toString())
            if (filter.type != "modpack" && loaders.isNotEmpty()) {
                add("loaders" to buildJsonArray { loaders.forEach { add(it) } }.toString())
            }
            add("include_changelog" to "false")
        }
        return withFallback { base, routeLabel ->
            val body = client.resourceGetJson(
                url = base + "project/$projectId/version",
                json = json,
                routeLabel = routeLabel,
                query = params,
                reasonForStatus = ::modrinthHttpReason,
            ) as? JsonArray ?: throw ResourceClientException("${routeLabel}响应格式无效")
            body.mapNotNull { element -> (element as? JsonObject)?.let { parseModrinthVersion(it, filter.type) } }
        }.filter(filter::matchesVersion).distinctBy { it.id }
    }

    suspend fun projectIdForVersion(versionId: String): String? {
        requireSafeModrinthId(versionId)
        return withFallback { base, routeLabel ->
            val body = client.resourceGetJson(
                url = base + "version/$versionId",
                json = json,
                routeLabel = routeLabel,
                reasonForStatus = ::modrinthHttpReason,
            ) as? JsonObject ?: throw ResourceClientException("${routeLabel}响应格式无效")
            body.stringValue("project_id")?.takeIf { it.isNotBlank() }
        }
    }

    private suspend fun <T> withFallback(fetch: suspend (base: String, routeLabel: String) -> T): T {
        var firstError: Throwable? = null
        try {
            return fetch(MODRINTH_API_BASE, "Modrinth 官方 API ")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            firstError = error
        }
        try {
            return fetch(MODRINTH_MIRROR_BASE, "Modrinth 镜像")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            val reason = error.message?.takeIf { it.isNotBlank() }
                ?: firstError?.message?.takeIf { it.isNotBlank() }
                ?: "请求失败"
            throw ResourceClientException("Modrinth 官方与镜像均不可用：$reason", error)
        }
    }
}

private fun modrinthHttpReason(status: Int): String = when (status) {
    401, 403 -> "请求被拒绝（HTTP $status），请稍后重试"
    429 -> "请求频率过高（HTTP $status），请稍后再试"
    404 -> "未找到资源（HTTP 404）"
    in 500..599 -> "暂时不可用（HTTP $status），请稍后重试"
    else -> "请求失败（HTTP $status）"
}
