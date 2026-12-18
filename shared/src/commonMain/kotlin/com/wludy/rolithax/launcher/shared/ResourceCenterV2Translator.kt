package com.wludy.rolithax.launcher.shared

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 资源简介中文翻译扩展点。实现失败时由 [ResourceCenterV2Client] 保留上游原文，不阻塞搜索/详情。
 * 传入 [NoopResourceSummaryTranslator] 可完全关闭翻译请求。
 */
interface ResourceSummaryTranslator {
    suspend fun translateModrinth(ids: List<String>): Map<String, String> = emptyMap()

    suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> = emptyMap()
}

object NoopResourceSummaryTranslator : ResourceSummaryTranslator

internal const val DEFAULT_TRANSLATION_TIMEOUT_MILLIS = 3_000L
private const val TRANSLATE_ROUTE_LABEL = "MCIM 翻译接口"

/**
 * MCIM 翻译接口（`POST https://mod.mcimirror.top/translate/...`）的默认实现。
 * 每次请求最多等待 [timeoutMillis]；超时、非 2xx、响应无效都返回空映射，调用方保留原文。
 * 该实现不拥有 [httpClient] 的生命周期：由创建它的 [ResourceCenterV2Client.close] 统一关闭。
 */
class McimResourceSummaryTranslator(
    private val httpClient: HttpClient,
    private val timeoutMillis: Long = DEFAULT_TRANSLATION_TIMEOUT_MILLIS,
) : ResourceSummaryTranslator {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun translateModrinth(ids: List<String>): Map<String, String> {
        val distinct = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val body = buildJsonObject {
            put("project_ids", buildJsonArray { distinct.forEach { add(it) } })
        }.toString()
        val items = request("translate/modrinth", body) ?: return emptyMap()
        return buildMap {
            for (item in items) {
                val id = (item.stringValue("project_id") ?: item.stringValue("projectId"))?.takeIf { it.isNotBlank() } ?: continue
                val translated = item.stringValue("translated")?.takeIf { it.isNotBlank() } ?: continue
                put(id, translated)
            }
        }
    }

    override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> {
        val distinct = ids.filter { it > 0 }.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val body = buildJsonObject {
            put("modids", buildJsonArray { distinct.forEach { add(it) } })
        }.toString()
        val items = request("translate/curseforge", body) ?: return emptyMap()
        return buildMap {
            for (item in items) {
                val id = (item.intValue("modid") ?: item.intValue("modId") ?: item.intValue("mod_id"))
                    ?.takeIf { it > 0 } ?: continue
                val translated = item.stringValue("translated")?.takeIf { it.isNotBlank() } ?: continue
                put(id, translated)
            }
        }
    }

    private suspend fun request(path: String, body: String): List<JsonObject>? = try {
        withTimeoutOrNull(timeoutMillis) {
            val element = httpClient.resourcePostJson(
                url = MCIM_BASE + path,
                body = body,
                json = json,
                routeLabel = TRANSLATE_ROUTE_LABEL,
            )
            (element as? JsonArray)?.mapNotNull { it as? JsonObject }
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        null
    }
}
