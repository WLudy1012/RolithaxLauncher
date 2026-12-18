package com.wludy.rolithax.launcher.shared

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.TimeSource

internal const val CURSEFORGE_PUBLIC_TOKEN_TTL_MILLIS = 12L * 60 * 60 * 1000
internal const val CURSEFORGE_PUBLIC_TOKEN_FAILURE_BACKOFF_MILLIS = 30L * 1000

private val monotonicOrigin = TimeSource.Monotonic.markNow()

private fun monotonicMillis(): Long = monotonicOrigin.elapsedNow().inWholeMilliseconds

internal class CurseForgeTokenFetchException(message: String) : Exception(message)

/**
 * MSLAPI 公共令牌：`GET /v4/software/cf_token` 的 `data` 是 Base64 文本，解码后仅作为
 * CurseForge 请求的 `x-api-key` 请求头发送。令牌只在内存缓存 12 小时；获取/解码失败只做
 * 30 秒短路，绝不缓存坏值；错误信息不包含原始响应或解码后的令牌。
 */
internal class CurseForgeTokenSource(
    private val fetchRaw: suspend () -> String?,
    private val clock: () -> Long = { monotonicMillis() },
    private val ttlMillis: Long = CURSEFORGE_PUBLIC_TOKEN_TTL_MILLIS,
    private val failureBackoffMillis: Long = CURSEFORGE_PUBLIC_TOKEN_FAILURE_BACKOFF_MILLIS,
) {
    private val mutex = Mutex()
    private var cachedToken: String? = null
    private var cachedAt: Long = 0L
    private var lastFailure: String? = null
    private var lastFailureAt: Long = 0L

    suspend fun token(): String = mutex.withLock {
        val now = clock()
        cachedToken?.let { cached ->
            if (now >= cachedAt && now - cachedAt < ttlMillis) return@withLock cached
        }
        lastFailure?.let { message ->
            if (now >= lastFailureAt && now - lastFailureAt < failureBackoffMillis) throw IllegalStateException(message)
        }
        val raw = try {
            fetchRaw()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val reason = (error as? CurseForgeTokenFetchException)?.message ?: "MSLAPI 令牌服务暂不可用，请稍后重试"
            throw rememberFailure("CurseForge 公共令牌获取失败：$reason", now)
        }
        val decoded = decodeCurseForgePublicToken(raw)
            ?: throw rememberFailure("CurseForge 公共令牌无效（解码失败或为空），请稍后重试", now)
        cachedToken = decoded
        cachedAt = now
        lastFailure = null
        lastFailureAt = 0L
        decoded
    }

    suspend fun invalidate(used: String? = null) {
        mutex.withLock {
            if (used == null || cachedToken == used) {
                cachedToken = null
                cachedAt = 0L
            }
        }
    }

    private fun rememberFailure(message: String, now: Long): IllegalStateException {
        lastFailure = message
        lastFailureAt = now
        return IllegalStateException(message)
    }
}

/** 调用 MSLAPI 获取 CurseForge 公共令牌（Base64 原文）；异常信息只描述原因，不回显响应体。 */
internal suspend fun fetchCurseForgePublicTokenRaw(client: HttpClient, json: Json): String {
    MslApiRateLimiter.awaitSlot()
    val body = try {
        client.resourceGetJson(
            url = MSLAPI_BASE + MSLAPI_CF_TOKEN_PATH,
            json = json,
            routeLabel = "MSLAPI ",
            reasonForStatus = { status -> "请求失败（HTTP $status）" },
        )
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        throw CurseForgeTokenFetchException("MSLAPI 令牌服务暂不可用，请检查网络后重试")
    }
    val root = body as? JsonObject ?: throw CurseForgeTokenFetchException("MSLAPI 令牌服务响应无效")
    val code = root.intValue("code")
    if (code != 200) throw CurseForgeTokenFetchException("MSLAPI 令牌服务返回错误（code=${code ?: "未知"}）")
    return root.stringValue("data")?.takeIf { it.isNotBlank() } ?: throw CurseForgeTokenFetchException("MSLAPI 未返回公共令牌")
}

internal fun decodeCurseForgePublicToken(raw: String?): String? {
    val compact = raw?.filterNot(Char::isWhitespace)?.takeIf { it.isNotEmpty() } ?: return null
    val padded = compact + "=".repeat((4 - compact.length % 4) % 4)
    val bytes = decodeBase64(padded) ?: return null
    return bytes.decodeToString().trim().takeIf { it.isNotEmpty() }
}

private fun base64Value(char: Char): Int = when (char) {
    in 'A'..'Z' -> char - 'A'
    in 'a'..'z' -> char - 'a' + 26
    in '0'..'9' -> char - '0' + 52
    '+' -> 62
    '/' -> 63
    else -> -1
}

internal fun decodeBase64(value: String): ByteArray? {
    if (value.isEmpty() || value.length % 4 != 0) return null
    val result = ByteArray(value.length / 4 * 3)
    var out = 0
    var index = 0
    while (index < value.length) {
        val c0 = value[index]
        val c1 = value[index + 1]
        val c2 = value[index + 2]
        val c3 = value[index + 3]
        val v0 = base64Value(c0)
        val v1 = base64Value(c1)
        if (v0 < 0 || v1 < 0) return null
        val lastBlock = index + 4 == value.length
        val pad2 = c2 == '='
        val pad3 = c3 == '='
        if ((pad2 || pad3) && !lastBlock) return null
        if (pad2 && !pad3) return null
        val v2 = if (pad2) 0 else base64Value(c2)
        val v3 = if (pad3) 0 else base64Value(c3)
        if (v2 < 0 || v3 < 0) return null
        val triple = (v0 shl 18) or (v1 shl 12) or (v2 shl 6) or v3
        result[out++] = (triple shr 16).toByte()
        if (!pad2) result[out++] = (triple shr 8).toByte()
        if (!pad3) result[out++] = triple.toByte()
        index += 4
    }
    return result.copyOf(out)
}
