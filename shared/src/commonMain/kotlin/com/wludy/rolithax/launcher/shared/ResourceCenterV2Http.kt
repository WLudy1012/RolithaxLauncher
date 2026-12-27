package com.wludy.rolithax.launcher.shared

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.core.readBytes
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

internal const val RESOURCE_USER_AGENT = "Rolithax-Launcher (https://github.com/WLudy1012/RolithaxLauncher)"
internal const val MODRINTH_API_BASE = "https://api.modrinth.com/v3/"
internal const val MODRINTH_MIRROR_BASE = "https://mod.mcimirror.top/modrinth/v2/"
internal const val CURSEFORGE_API_BASE = "https://api.curseforge.com/v1/"
internal const val CURSEFORGE_MIRROR_BASE = "https://mod.mcimirror.top/curseforge/v1/"
internal const val MCIM_BASE = "https://mod.mcimirror.top/"
internal const val MCIM_MODRINTH_ROUTE_LABEL = "MCIM Modrinth 镜像"
internal const val MCIM_CURSEFORGE_ROUTE_LABEL = "MCIM CurseForge 镜像"
internal const val MSLAPI_BASE = "https://api.mslmc.cn/v4/"
internal const val MSLAPI_CF_TOKEN_PATH = "software/cf_token"

internal const val MAX_RESOURCE_RESPONSE_BYTES = 8L * 1024 * 1024
internal const val MAX_TRANSLATION_RESPONSE_BYTES = 512L * 1024
internal const val MAX_DESCRIPTION_CHARS = 60_000

/** 资源中心 v2 面向调用方的可读异常；文案不包含任何令牌或上游原始响应。 */
internal open class ResourceClientException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class ResourceHttpException(val status: Int, message: String) : ResourceClientException(message)

internal suspend fun HttpClient.resourceGetJson(
    url: String,
    json: Json,
    routeLabel: String,
    query: List<Pair<String, String>> = emptyList(),
    headers: Map<String, String> = emptyMap(),
    reasonForStatus: (Int) -> String = { defaultHttpReason(it) },
    maxBytes: Long = MAX_RESOURCE_RESPONSE_BYTES,
): JsonElement = try {
    prepareGet(url) {
        applyResourceHeaders(headers)
        query.forEach { (key, value) -> parameter(key, value) }
    }.execute { response ->
        readResourceResponse(response, json, routeLabel, reasonForStatus, maxBytes)
    }
} catch (cancel: CancellationException) {
    throw cancel
} catch (error: ResourceClientException) {
    throw error
} catch (error: Throwable) {
    throw ResourceClientException("${routeLabel}网络连接失败，请检查网络后重试", error)
}

internal suspend fun HttpClient.resourcePostJson(
    url: String,
    body: String,
    json: Json,
    routeLabel: String,
    maxBytes: Long = MAX_TRANSLATION_RESPONSE_BYTES,
): JsonElement = try {
    preparePost(url) {
        applyResourceHeaders(emptyMap())
        contentType(ContentType.Application.Json)
        setBody(body)
    }.execute { response ->
        readResourceResponse(response, json, routeLabel, { defaultHttpReason(it) }, maxBytes)
    }
} catch (cancel: CancellationException) {
    throw cancel
} catch (error: ResourceClientException) {
    throw error
} catch (error: Throwable) {
    throw ResourceClientException("${routeLabel}网络连接失败，请检查网络后重试", error)
}

private fun HttpRequestBuilder.applyResourceHeaders(extra: Map<String, String>) {
    header("User-Agent", RESOURCE_USER_AGENT)
    header("Accept", "application/json")
    extra.forEach { (key, value) -> header(key, value) }
}

private suspend fun readResourceResponse(
    response: HttpResponse,
    json: Json,
    routeLabel: String,
    reasonForStatus: (Int) -> String,
    maxBytes: Long,
): JsonElement {
    if (!response.status.isSuccess()) {
        throw ResourceHttpException(response.status.value, "$routeLabel${reasonForStatus(response.status.value)}")
    }
    val bytes = response.bodyAsChannel().readRemaining(maxBytes + 1).readBytes()
    if (bytes.size > maxBytes) throw ResourceClientException("${routeLabel}响应过大")
    return try {
        json.parseToJsonElement(bytes.decodeToString())
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        throw ResourceClientException("${routeLabel}响应格式无效")
    }
}

internal fun defaultHttpReason(status: Int): String = when (status) {
    401, 403 -> "拒绝请求（HTTP $status），请稍后重试"
    429 -> "请求频率过高（HTTP $status），请稍后再试"
    404 -> "未找到资源（HTTP 404）"
    in 500..599 -> "暂时不可用（HTTP $status），请稍后重试"
    else -> "请求失败（HTTP $status）"
}
