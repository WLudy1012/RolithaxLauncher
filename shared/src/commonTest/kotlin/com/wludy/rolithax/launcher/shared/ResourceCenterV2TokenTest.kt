package com.wludy.rolithax.launcher.shared

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TOKEN_ONE_BASE64 = "dG9rZW4tMQ=="
private const val TOKEN_TWO_BASE64 = "dG9rZW4tMg=="
private const val TOKEN_THREE_BASE64 = "dG9rZW4tMw=="
private const val TOKEN_FOUR_BASE64 = "dG9rZW4tNA=="
private const val MOCK_CF_TOKEN_BASE64 = "bW9jay1jZi10b2tlbi14eXo="

class ResourceCenterV2TokenTest {
    @Test
    fun publicTokenDecoderAcceptsWhitespaceAndPaddingButRejectsMalformedValues() {
        assertEquals("mock-cf-token-xyz", decodeCurseForgePublicToken(MOCK_CF_TOKEN_BASE64))
        assertEquals("mock-cf-token-xyz", decodeCurseForgePublicToken(" bW9jay1jZi10b2tlbi14eXo= "))
        assertEquals("mock-cf-token-xyz", decodeCurseForgePublicToken("bW9jay1j Zi10b2tl bi14eXo"))
        assertEquals("mock-cf-token-xyz", decodeCurseForgePublicToken("bW9jay1jZi10b2tlbi14eXo"))
        assertNull(decodeCurseForgePublicToken(null))
        assertNull(decodeCurseForgePublicToken(""))
        assertNull(decodeCurseForgePublicToken("   "))
        assertNull(decodeCurseForgePublicToken("!!!!"))
        assertNull(decodeCurseForgePublicToken("a"))
        assertNull(decodeCurseForgePublicToken("===="))
        assertNull(decodeCurseForgePublicToken("bW9j!j1jZi10b2tlbi14eXo="))
        assertNull(decodeCurseForgePublicToken("bW9j=Wj1j"))
    }

    @Test
    fun tokenSourceCachesForTwelveHoursRefreshesAfterExpiryAndInvalidation() = runTest {
        var now = 1_000_000L
        var fetches = 0
        val encoded = listOf(TOKEN_ONE_BASE64, TOKEN_TWO_BASE64, TOKEN_THREE_BASE64, TOKEN_FOUR_BASE64)
        val source = CurseForgeTokenSource(
            fetchRaw = { fetches++; encoded[fetches - 1] },
            clock = { now },
        )
        assertEquals("token-1", source.token())
        assertEquals("token-1", source.token())
        assertEquals(1, fetches)

        now += 12L * 60 * 60 * 1000 - 1
        assertEquals("token-1", source.token(), "12 小时内应复用缓存令牌")
        assertEquals(1, fetches)

        now += 1
        assertEquals("token-2", source.token(), "超过 12 小时应重新获取")
        assertEquals(2, fetches)

        source.invalidate("another-token")
        assertEquals("token-2", source.token(), "失效其他令牌不应影响当前缓存")
        source.invalidate("token-2")
        assertEquals("token-3", source.token())
        assertEquals(3, fetches)

        now += 12L * 60 * 60 * 1000
        source.invalidate()
        assertEquals("token-4", source.token())
        assertEquals(4, fetches)
    }

    @Test
    fun tokenSourceFailureBacksOffForThirtySecondsAndRecovers() = runTest {
        var now = 50_000L
        var fetches = 0
        var failing = true
        val source = CurseForgeTokenSource(
            fetchRaw = {
                fetches++
                if (failing) throw CurseForgeTokenFetchException("MSLAPI 令牌服务返回错误（code=500）") else TOKEN_ONE_BASE64
            },
            clock = { now },
        )
        val first = runCatching { source.token() }.exceptionOrNull()
        assertTrue(first is IllegalStateException, "实际为 $first")
        assertTrue(first.message.orEmpty().contains("CurseForge 公共令牌获取失败"), first.message)
        assertTrue(first.message.orEmpty().contains("code=500"), first.message)
        assertEquals(1, fetches)

        val second = runCatching { source.token() }.exceptionOrNull()
        assertTrue(second is IllegalStateException, "实际为 $second")
        assertEquals(first.message, second.message)
        assertEquals(1, fetches, "30 秒内应短路，不重复请求令牌服务")

        now += 30_000
        failing = false
        assertEquals("token-1", source.token())
        assertEquals(2, fetches)
        assertEquals("token-1", source.token())
        assertEquals(2, fetches)
    }

    @Test
    fun tokenSourceInvalidTokenResponseIsRejectedWithoutEchoingRawValue() = runTest {
        var fetches = 0
        val source = CurseForgeTokenSource(fetchRaw = { fetches++; "not-base64-raw-secret!!" })
        val error = runCatching { source.token() }.exceptionOrNull()
        assertTrue(error is IllegalStateException, "实际为 $error")
        val message = error.message.orEmpty()
        assertTrue(message.contains("CurseForge 公共令牌无效（解码失败或为空）"), message)
        assertTrue(!message.contains("not-base64-raw-secret"), message)
        assertEquals(1, fetches)
    }

    @Test
    fun tokenSourceSerializesConcurrentFetches() = runTest {
        var fetches = 0
        val source = CurseForgeTokenSource(
            fetchRaw = {
                fetches++
                TOKEN_ONE_BASE64
            },
        )
        val tokens = coroutineScope {
            (1..8).map { async { source.token() } }.awaitAll()
        }
        assertEquals(List(8) { "token-1" }, tokens)
        assertEquals(1, fetches, "并发 token() 只应触发一次令牌获取")
    }
}
