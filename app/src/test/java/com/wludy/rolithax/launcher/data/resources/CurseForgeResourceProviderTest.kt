package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.Closeable

private const val PUBLIC_TOKEN = "public-token-abc123"
private const val PUBLIC_TOKEN_BASE64 = "cHVibGljLXRva2VuLWFiYzEyMw=="
private const val USER_KEY = "user-secret-key"

class CurseForgeResourceProviderTest {
    @Test
    fun searchPassesVersionLoaderAndPageToTheOfficialRoute() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(searchBody("Rail line")))
            val provider = CurseForgeResourceProvider(createApi(server)) { "fixture-key" }
            val page = provider.search(ResourceFilter("mod", "rail line", "1.21.4", "neoforge"), 20, 20, null)
            val request = server.takeRequest()
            val url = requireNotNull(request.requestUrl)
            assertEquals("/v1/mods/search", url.encodedPath)
            assertEquals("432", url.queryParameter("gameId"))
            assertEquals("6", url.queryParameter("classId"))
            assertEquals("rail line", url.queryParameter("searchFilter"))
            assertEquals("1.21.4", url.queryParameter("gameVersion"))
            assertEquals("6", url.queryParameter("modLoaderType"))
            assertEquals("20", url.queryParameter("index"))
            assertEquals("20", url.queryParameter("pageSize"))
            assertEquals(listOf("fixture-key"), request.headers.values("x-api-key"))
            assertEquals(24, page.totalHits)
            assertEquals(1, page.resultCount)
            val project = page.projects.single()
            assertEquals("31", project.id)
            assertEquals(listOf("neoforge"), project.loaders)
            assertEquals("example-mod", project.slug)
            assertEquals("curseforge", project.providerId)
            assertEquals("Rail line", project.summary)
            assertNull(project.description)
        }
    }

    @Test
    fun searchUsesPublicTokenAgainstMcimMirrorAndMergesTranslations() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(
                json(
                    """
                    {"data":[
                      {"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary","downloadCount":50,
                       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}]},
                      {"id":32,"classId":6,"name":"Second mod","slug":"second-mod","summary":"Original summary","downloadCount":7,
                       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}]}
                    ],"pagination":{"resultCount":2,"totalCount":24}}
                    """.trimIndent(),
                ),
            )
            val translatedIds = mutableListOf<List<Int>>()
            val translator = object : ResourceTranslator {
                override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> {
                    translatedIds += ids
                    return mapOf(31 to "中文简介", 32 to "  ")
                }
            }
            val provider = cluster.provider(translator = translator)
            val page = provider.search(ResourceFilter("mod", "rail line", "1.21.4", "neoforge"), 20, 20, null)

            val tokenRequest = cluster.msl.takeRequest()
            assertEquals("GET", tokenRequest.method)
            assertEquals("/v4/software/cf_token", tokenRequest.requestUrl?.encodedPath)
            val mirrorRequest = cluster.mirror.takeRequest()
            val url = requireNotNull(mirrorRequest.requestUrl)
            assertEquals("/curseforge/v1/mods/search", url.encodedPath)
            assertEquals("432", url.queryParameter("gameId"))
            assertEquals("6", url.queryParameter("classId"))
            assertEquals("rail line", url.queryParameter("searchFilter"))
            assertEquals("1.21.4", url.queryParameter("gameVersion"))
            assertEquals("6", url.queryParameter("modLoaderType"))
            assertEquals("20", url.queryParameter("index"))
            assertEquals("20", url.queryParameter("pageSize"))
            assertEquals(listOf(PUBLIC_TOKEN), mirrorRequest.headers.values("x-api-key"))
            assertEquals(1, cluster.msl.requestCount)
            assertEquals(0, cluster.official.requestCount)
            assertEquals(listOf(listOf(31, 32)), translatedIds)
            assertEquals(2, page.projects.size)
            assertEquals("中文简介", page.projects[0].summary)
            assertEquals("example-mod", page.projects[0].slug)
            assertEquals("curseforge", page.projects[0].providerId)
            assertEquals("Original summary", page.projects[1].summary)
            assertEquals(24, page.totalHits)
        }
    }

    @Test
    fun mirrorFailureFallsBackToOfficialWithSamePublicTokenAndCachesToken() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(503))
            cluster.official.enqueue(json(searchBody()))
            val provider = cluster.provider()
            val page = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("31", page.projects.single().id)

            val mirrorRequest = cluster.mirror.takeRequest()
            assertEquals("/curseforge/v1/mods/search", mirrorRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), mirrorRequest.headers.values("x-api-key"))
            val officialRequest = cluster.official.takeRequest()
            assertEquals("/v1/mods/search", officialRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), officialRequest.headers.values("x-api-key"))
            assertEquals(1, cluster.msl.requestCount)

            cluster.mirror.enqueue(json(searchBody("Second")))
            val second = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("Second", second.projects.single().summary)
            // 公共令牌在 12h 内复用：第二次调用不再访问 MSLAPI。
            assertEquals(1, cluster.msl.requestCount)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(1, cluster.official.requestCount)
        }
    }

    @Test
    fun configuredUserKeyStaysOnOfficialApiAndNeverReachesMirror() = runBlocking {
        Cluster().use { cluster ->
            cluster.official.enqueue(json(searchBody()))
            val provider = cluster.provider(userKey = { USER_KEY })
            val page = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("31", page.projects.single().id)
            val request = cluster.official.takeRequest()
            assertEquals("/v1/mods/search", request.requestUrl?.encodedPath)
            assertEquals(listOf(USER_KEY), request.headers.values("x-api-key"))
            assertEquals(0, cluster.mirror.requestCount)
            assertEquals(0, cluster.msl.requestCount)
        }
    }

    @Test
    fun userKeyOfficialFailureFallsBackToMirrorUsingPublicTokenNotUserKey() = runBlocking {
        Cluster().use { cluster ->
            cluster.official.enqueue(MockResponse().setResponseCode(401))
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(searchBody("Mirror summary")))
            val provider = cluster.provider(userKey = { USER_KEY })
            val page = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("Mirror summary", page.projects.single().summary)

            val officialRequest = cluster.official.takeRequest()
            assertEquals(listOf(USER_KEY), officialRequest.headers.values("x-api-key"))
            val mirrorRequest = cluster.mirror.takeRequest()
            assertEquals(listOf(PUBLIC_TOKEN), mirrorRequest.headers.values("x-api-key"))
            assertFalse(mirrorRequest.headers.values("x-api-key").contains(USER_KEY))
            assertEquals(1, cluster.msl.requestCount)
        }
    }

    @Test
    fun bothRoutesFailingReportsReadableErrorWithoutLeakingTokens() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(503))
            cluster.official.enqueue(MockResponse().setResponseCode(429))
            val provider = cluster.provider()
            val error = runCatching { provider.search(ResourceFilter("mod"), 20, 0, null) }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("CurseForge 镜像暂时不可用（HTTP 503）"))
            assertTrue(message, message.contains("CurseForge 官方 API 请求频率过高（HTTP 429）"))
            assertFalse(message, message.contains(PUBLIC_TOKEN))
            assertFalse(message, message.contains(PUBLIC_TOKEN_BASE64))
        }
    }

    @Test
    fun publicTokenEndpointFailureWithoutUserKeyIsReadable() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse(raw = "ignored", code = 500))
            val provider = cluster.provider()
            val error = runCatching { provider.search(ResourceFilter("mod"), 20, 0, null) }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("CurseForge 公共令牌获取失败"))
            assertTrue(message, message.contains("code=500"))
            assertEquals(0, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

    @Test
    fun invalidTokenResponseIsRejectedWithoutEchoingRawValue() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(json("""{"code":200,"message":"ok","data":"not-base64-secret-value"}"""))
            val provider = cluster.provider()
            val error = runCatching { provider.search(ResourceFilter("mod"), 20, 0, null) }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("CurseForge 公共令牌无效"))
            assertFalse(message, message.contains("not-base64-secret-value"))
            assertEquals(0, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

    @Test
    fun publicTokenIsDecodedCachedForTwelveHoursAndRefreshedAfterInvalidation() = runBlocking {
        var now = 1_000L
        var fetches = 0
        val source = CurseForgeTokenSource(
            fetchRaw = {
                fetches++
                PUBLIC_TOKEN_BASE64
            },
            clock = { now },
        )
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(1, fetches)
        now += 12L * 60 * 60 * 1000 - 1
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(1, fetches)
        now += 1
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(2, fetches)
        source.invalidate(PUBLIC_TOKEN)
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(3, fetches)
    }

    @Test
    fun publicTokenFetchIsSerializedUnderConcurrency() = runBlocking {
        var fetches = 0
        val source = CurseForgeTokenSource(fetchRaw = {
            fetches++
            delay(20)
            PUBLIC_TOKEN_BASE64
        })
        val values = coroutineScope { List(12) { async { source.token() } }.awaitAll() }
        assertEquals(List(12) { PUBLIC_TOKEN }, values)
        assertEquals(1, fetches)
    }

    @Test
    fun publicTokenFetchFailureUsesShortBackoffAndThenRecovers() = runBlocking {
        var now = 0L
        var fetches = 0
        val source = CurseForgeTokenSource(
            fetchRaw = {
                fetches++
                if (fetches == 1) throw CurseForgeTokenFetchException("MSLAPI 令牌服务暂不可用，请检查网络后重试")
                PUBLIC_TOKEN_BASE64
            },
            clock = { now },
        )
        val first = runCatching { source.token() }.exceptionOrNull()
        assertTrue(first?.message.orEmpty().contains("CurseForge 公共令牌获取失败"))
        val second = runCatching { source.token() }.exceptionOrNull()
        assertTrue(second is IllegalStateException)
        assertEquals(1, fetches)
        now += 30_000L
        assertEquals(PUBLIC_TOKEN, source.token())
        assertEquals(2, fetches)
    }

    @Test
    fun publicTokenDecoderAcceptsWhitespaceAndPaddingButRejectsMalformedValues() {
        assertEquals(PUBLIC_TOKEN, decodeCurseForgePublicToken(" $PUBLIC_TOKEN_BASE64 \n"))
        assertEquals(PUBLIC_TOKEN, decodeCurseForgePublicToken(PUBLIC_TOKEN_BASE64.trimEnd('=')))
        assertNull(decodeCurseForgePublicToken("not-base64"))
        assertNull(decodeCurseForgePublicToken("   "))
        assertNull(decodeCurseForgePublicToken(""))
        assertNull(decodeCurseForgePublicToken(null))
        assertNull(decodeCurseForgePublicToken("ICAg"))
    }

    @Test
    fun projectLoadsDescriptionSlugAndTranslatedSummaryFromMirror() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(json("""{"data":"<p>Hello <b>world</b></p>"}"""))
            val translator = object : ResourceTranslator {
                override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> = mapOf(31 to "中文简介")
            }
            val provider = cluster.provider(translator = translator)
            val project = requireNotNull(provider.project("31"))
            assertEquals("31", project.id)
            assertEquals("curseforge", project.providerId)
            assertEquals("example-mod", project.slug)
            assertEquals("<p>Hello <b>world</b></p>", project.description)
            assertEquals("中文简介", project.summary)
            assertEquals("Alice", project.author)
            assertEquals(listOf("neoforge"), project.loaders)
            assertEquals(1, cluster.msl.requestCount)
            assertEquals(0, cluster.official.requestCount)

            val projectRequest = cluster.mirror.takeRequest()
            assertEquals("/curseforge/v1/mods/31", projectRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), projectRequest.headers.values("x-api-key"))
            val descriptionRequest = cluster.mirror.takeRequest()
            assertEquals("/curseforge/v1/mods/31/description", descriptionRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), descriptionRequest.headers.values("x-api-key"))
        }
    }

    @Test
    fun projectDetailFallsBackToOfficialWhenMirrorReturns404() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            // 项目详情：MCIM 缺项返回 404，官方 API 有数据。
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            cluster.official.enqueue(json(projectBody()))
            // 描述：镜像同样 404，继续回退官方描述。
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            cluster.official.enqueue(json("""{"data":"<p>Official description</p>"}"""))

            val provider = cluster.provider()
            val project = requireNotNull(provider.project("31"))
            assertEquals("Example mod", project.name)
            assertEquals("English summary", project.summary)
            assertEquals("<p>Official description</p>", project.description)
            assertEquals("example-mod", project.slug)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(2, cluster.official.requestCount)
            assertEquals(1, cluster.msl.requestCount)

            val detailRequest = cluster.official.takeRequest()
            assertEquals("/v1/mods/31", detailRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), detailRequest.headers.values("x-api-key"))
            val descriptionRequest = cluster.official.takeRequest()
            assertEquals("/v1/mods/31/description", descriptionRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), descriptionRequest.headers.values("x-api-key"))
        }
    }

    @Test
    fun projectNotFoundOnlyAfterBothMirrorAndOfficialReturn404() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            cluster.official.enqueue(MockResponse().setResponseCode(404))
            val provider = cluster.provider()
            val error = runCatching { provider.project("404") }.exceptionOrNull()
            assertNotNull("两条路由均 404 时应抛错，避免详情静默降级为无介绍", error)
            assertTrue(error!!.message.orEmpty().contains("404"))
            assertEquals(1, cluster.mirror.requestCount)
            assertEquals(1, cluster.official.requestCount)
            assertEquals(1, cluster.msl.requestCount)
        }
    }

    @Test
    fun projectDescriptionFailureFallsBackToOfficialAndStillReturnsProject() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            cluster.official.enqueue(json("""{"data":"<p>Official description</p>"}"""))
            val provider = cluster.provider()
            val project = requireNotNull(provider.project("31"))
            assertEquals("<p>Official description</p>", project.description)
            assertEquals("English summary", project.summary)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(1, cluster.official.requestCount)
            val descriptionRequest = cluster.official.takeRequest()
            assertEquals("/v1/mods/31/description", descriptionRequest.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), descriptionRequest.headers.values("x-api-key"))
        }
    }

    @Test
    fun projectDescriptionServerErrorOnBothRoutesIsThrownForDetailRetry() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(MockResponse().setResponseCode(503))
            cluster.official.enqueue(MockResponse().setResponseCode(503))
            val provider = cluster.provider()
            val error = runCatching { provider.project("31") }.exceptionOrNull()
            assertNotNull("介绍双路由 5xx 不得静默降级为空介绍", error)
            val message = error!!.message.orEmpty()
            assertTrue(message, message.contains("503") || message.contains("暂时不可用"))
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(1, cluster.official.requestCount)
        }
    }

    @Test
    fun projectDescriptionConfirmedNotFoundOnBothRoutesDegradesToNull() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            cluster.official.enqueue(MockResponse().setResponseCode(404))
            val provider = cluster.provider()
            val project = requireNotNull(provider.project("31"))
            assertEquals("Example mod", project.name)
            assertNull(project.description)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(1, cluster.official.requestCount)
        }
    }

    @Test
    fun projectDescriptionEmptyDataOnMirrorIsConfirmedEmptyNotProviderFailure() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(json("""{"data":null}"""))
            val provider = cluster.provider()
            val project = requireNotNull(provider.project("31"))
            assertEquals("Example mod", project.name)
            assertNull(project.description)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

    @Test
    fun projectErrorsReportReadableFailureWithoutLeakingToken() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(403))
            cluster.official.enqueue(MockResponse().setResponseCode(403))
            val provider = cluster.provider()
            val error = runCatching { provider.project("31") }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("CurseForge 镜像拒绝请求（HTTP 403）"))
            assertTrue(message, message.contains("CurseForge 官方 API 拒绝请求（HTTP 403）"))
            assertFalse(message, message.contains(PUBLIC_TOKEN))
            assertFalse(message, message.contains(PUBLIC_TOKEN_BASE64))
        }
    }

    @Test
    fun versionsMapReleaseTypeDatesServerCompatibilityAndFallbackDownloadUrl() = runBlocking {
        val sha1 = "a".repeat(40)
        val body = """
            {"data":[
              {"id":1001,"displayName":"Mod 1.0","fileName":"mod-1.0.jar","downloadUrl":"https://edge.forgecdn.net/files/1/1/mod-1.0.jar","fileLength":100,"isAvailable":true,
               "gameVersions":["1.21.1","NeoForge","Client","Server","Java 21"],
               "hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":"2025-01-02T03:04:05Z","releaseType":1},
              {"id":1002,"displayName":"Mod 2.0","fileName":"mod-2.0.jar","downloadUrl":null,"fileLength":200,"isAvailable":true,
               "gameVersions":["1.21.1","Fabric","Client"],
               "hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":"2025-02-03T04:05:06Z","releaseType":2},
              {"id":1003,"displayName":"Mod 3.0","fileName":"mod-3.0.jar","downloadUrl":"https://mediafilez.forgecdn.net/files/1/3/mod-3.0.jar","fileLength":300,"isAvailable":true,
               "gameVersions":["1.20.1","Forge"],
               "hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":null,"releaseType":7},
              {"id":1004,"displayName":"Mod 4.0","fileName":"mod-4.0.jar","downloadUrl":"https://mod.mcimirror.top/files/1/4/mod-4.0.jar","fileLength":400,"isAvailable":true,
               "gameVersions":["1.20.1","Quilt","Server"],
               "hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":"2025-04-05T06:07:08Z","releaseType":3}
            ],"pagination":{"resultCount":4,"totalCount":4}}
        """.trimIndent()
        MockWebServer().use { server ->
            server.enqueue(json(body))
            val provider = CurseForgeResourceProvider(createApi(server)) { "fixture-key" }
            val versions = provider.versions("31", ResourceFilter("mod"))
            val request = server.takeRequest()
            val url = requireNotNull(request.requestUrl)
            assertEquals("/v1/mods/31/files", url.encodedPath)
            assertEquals("0", url.queryParameter("index"))
            assertEquals("50", url.queryParameter("pageSize"))
            assertNull(url.queryParameter("gameVersion"))
            assertNull(url.queryParameter("modLoaderType"))
            assertEquals(listOf("1001", "1002", "1003", "1004"), versions.map { it.id })

            val release = versions[0]
            assertEquals("release", release.releaseType)
            assertEquals("2025-01-02T03:04:05Z", release.publishedAt)
            assertTrue(release.serverCompatible)
            assertEquals(listOf("neoforge"), release.loaders)
            assertEquals(listOf("1.21.1"), release.gameVersions)
            assertEquals("https://edge.forgecdn.net/files/1/1/mod-1.0.jar", release.files.single().url)
            assertEquals("sha1:$sha1", release.files.single().sha512)
            assertEquals(100L, release.files.single().size)

            val clientOnly = versions[1]
            assertEquals("beta", clientOnly.releaseType)
            assertEquals("2025-02-03T04:05:06Z", clientOnly.publishedAt)
            assertFalse(clientOnly.serverCompatible)
            assertEquals(listOf("fabric"), clientOnly.loaders)
            assertEquals("https://edge.forgecdn.net/files/1/2/mod-2.0.jar", clientOnly.files.single().url)
            assertEquals(200L, clientOnly.files.single().size)

            val unknown = versions[2]
            assertNull(unknown.releaseType)
            assertNull(unknown.publishedAt)
            assertTrue(unknown.serverCompatible)
            assertEquals(listOf("forge"), unknown.loaders)
            assertEquals(listOf("1.20.1"), unknown.gameVersions)
            assertEquals("https://mediafilez.forgecdn.net/files/1/3/mod-3.0.jar", unknown.files.single().url)

            val serverTagged = versions[3]
            assertEquals("alpha", serverTagged.releaseType)
            assertTrue(serverTagged.serverCompatible)
            assertEquals(listOf("quilt"), serverTagged.loaders)
            assertEquals("https://mod.mcimirror.top/files/1/4/mod-4.0.jar", serverTagged.files.single().url)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun versionsFilterByGameVersionAndLoaderAndKeepPaging() = runBlocking {
        val sha1 = "b".repeat(40)
        fun file(id: Int, version: String, loader: String): String {
            val path = "${id / 1000}/${id % 1000}"
            return """{"id":$id,"displayName":"Mod $id","fileName":"mod-$id.jar","downloadUrl":"https://edge.forgecdn.net/files/$path/mod-$id.jar","fileLength":100,"isAvailable":true,"gameVersions":["$version","$loader","Server"],"hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":null,"releaseType":1}"""
        }
        MockWebServer().use { server ->
            server.enqueue(
                json(
                    """{"data":[${file(2001, "1.21.1", "NeoForge")},${file(2002, "1.21.1", "Fabric")},${file(2003, "1.20.1", "NeoForge")}],"pagination":{"resultCount":3,"totalCount":4}}""",
                ),
            )
            server.enqueue(
                json("""{"data":[${file(2004, "1.21.1", "NeoForge")}],"pagination":{"resultCount":1,"totalCount":4}}"""),
            )
            val provider = CurseForgeResourceProvider(createApi(server)) { "fixture-key" }
            val versions = provider.versions("31", ResourceFilter("mod", gameVersion = "1.21.1", loader = "neoforge"))
            assertEquals(listOf("2001", "2004"), versions.map { it.id })
            val first = server.takeRequest()
            assertEquals("1.21.1", first.requestUrl?.queryParameter("gameVersion"))
            assertEquals("6", first.requestUrl?.queryParameter("modLoaderType"))
            assertEquals("0", first.requestUrl?.queryParameter("index"))
            assertEquals("50", first.requestUrl?.queryParameter("pageSize"))
            val second = server.takeRequest()
            assertEquals("1.21.1", second.requestUrl?.queryParameter("gameVersion"))
            assertEquals("6", second.requestUrl?.queryParameter("modLoaderType"))
            assertEquals("3", second.requestUrl?.queryParameter("index"))
            assertEquals("50", second.requestUrl?.queryParameter("pageSize"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun fileDomainRequiresSafeMetadataAllowedHttpsHostAndVerifiedSha1() {
        val sha1 = "b".repeat(40)
        val file = CurseForgeFile(
            id = 350,
            displayName = "Mod 2.0",
            fileName = "mod.jar",
            downloadUrl = "https://edge.forgecdn.net/files/1/350/mod.jar",
            fileLength = 700,
            isAvailable = true,
            gameVersions = listOf("26.1", "NeoForge", "Java 25"),
            hashes = listOf(CurseForgeHash(1, sha1)),
            dependencies = listOf(
                CurseForgeDependency(12, 3),
                CurseForgeDependency(21, 5),
                CurseForgeDependency(22, 1),
                CurseForgeDependency(23, 6),
                CurseForgeDependency(24, 2),
                CurseForgeDependency(0, 3),
            ),
        )
        val version = requireNotNull(file.toDomain())
        assertEquals("sha1:$sha1", version.files.single().sha512)
        assertEquals(listOf("26.1"), version.gameVersions)
        assertEquals(listOf("neoforge"), version.loaders)
        assertEquals(
            listOf(
                ResourceDependency("12", null, "required"),
                ResourceDependency("21", null, "incompatible"),
                ResourceDependency("22", null, "embedded"),
                ResourceDependency("23", null, "embedded"),
                ResourceDependency("24", null, "optional"),
            ),
            version.dependencies,
        )

        // downloadUrl 缺失/空白时按 fileId 构造直链（350 -> files/0/350）。
        assertEquals(
            "https://edge.forgecdn.net/files/0/350/mod.jar",
            file.copy(downloadUrl = null).toDomain()?.files?.single()?.url,
        )
        assertEquals(
            "https://edge.forgecdn.net/files/0/350/mod.jar",
            file.copy(downloadUrl = "  ").toDomain()?.files?.single()?.url,
        )
        // 镜像地址（若上游返回）也属于允许的 CurseForge 下载主机。
        assertEquals(
            "https://mod.mcimirror.top/files/1/350/mod.jar",
            file.copy(downloadUrl = "https://mod.mcimirror.top/files/1/350/mod.jar").toDomain()?.files?.single()?.url,
        )
        assertEquals(
            "https://v2.mirrors.mslmc.cn/resources/curseforge/1/350/mod.jar",
            file.copy(downloadUrl = "https://v2.mirrors.mslmc.cn/resources/curseforge/1/350/mod.jar").toDomain()?.files?.single()?.url,
        )
        assertEquals(
            "https://mediafilez.forgecdn.net/files/1/350/mod.jar",
            file.copy(downloadUrl = "https://mediafilez.forgecdn.net/files/1/350/mod.jar").toDomain()?.files?.single()?.url,
        )

        // 不安全的域名/协议/端口/凭据一律拒绝，即使 fileId 能构造出合法直链。
        assertNull(file.copy(downloadUrl = "https://edge.forgecdn.net.example.org/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "http://edge.forgecdn.net/files/1/350/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "https://user@edge.forgecdn.net/files/1/350/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "https://edge.forgecdn.net:8443/files/1/350/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "https://cdn.modrinth.com/data/x/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "https://evil.example/files/1/350/mod.jar").toDomain())
        assertNull(file.copy(downloadUrl = "not a url").toDomain())

        // 缺失/错误 SHA-1 时 fail-closed。
        assertNull(file.copy(hashes = listOf(CurseForgeHash(2, "c".repeat(32)))).toDomain())
        assertNull(file.copy(hashes = emptyList()).toDomain())
        assertNull(file.copy(hashes = listOf(CurseForgeHash(1, "not-sha1"))).toDomain())
        assertNull(file.copy(hashes = listOf(CurseForgeHash(1, null))).toDomain())

        // 不安全或不符合 .jar 约束的文件名。
        assertNull(file.copy(fileName = "../evil.jar").toDomain())
        assertNull(file.copy(fileName = "dir/mod.jar").toDomain())
        assertNull(file.copy(fileName = "dir\\mod.jar").toDomain())
        assertNull(file.copy(fileName = "mod.zip").toDomain())
        assertNull(file.copy(fileName = "a:b.jar").toDomain())
        assertNull(file.copy(fileName = "a?b.jar").toDomain())
        assertNull(file.copy(fileName = "a#b.jar").toDomain())
        assertNull(file.copy(fileName = " mod.jar").toDomain())
        assertNull(file.copy(fileName = "  ").toDomain())
        assertNull(file.copy(downloadUrl = null, fileName = "../evil.jar").toDomain())

        // 其它无效元数据。
        assertNull(file.copy(fileLength = 0).toDomain())
        assertNull(file.copy(isAvailable = false).toDomain())
        assertNull(file.copy(id = 0).toDomain())
    }

    @Test
    fun searchKeepsOriginalSummaryWhenTranslationFailsOrIsBlank() = runBlocking {
        MockWebServer().use { server ->
            val body = """
                {"data":[
                  {"id":31,"classId":6,"name":"One","slug":"one","summary":"English one","downloadCount":1,"latestFilesIndexes":[]},
                  {"id":32,"classId":6,"name":"Two","slug":"two","summary":"English two","downloadCount":1,"latestFilesIndexes":[]}
                ],"pagination":{"resultCount":2,"totalCount":2}}
            """.trimIndent()
            server.enqueue(json(body))
            val requestedIds = mutableListOf<List<Int>>()
            val throwing = object : ResourceTranslator {
                override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> {
                    requestedIds += ids
                    throw IllegalStateException("translation offline")
                }
            }
            val fallingBack = CurseForgeResourceProvider(
                createApi(server),
                readUserKey = { "fixture-key" },
                translator = throwing,
            )
            val firstPage = fallingBack.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals(listOf("English one", "English two"), firstPage.projects.map { it.summary })
            assertEquals(listOf(listOf(31, 32)), requestedIds)

            server.enqueue(json(body))
            val partial = object : ResourceTranslator {
                override suspend fun translateCurseForge(ids: List<Int>): Map<Int, String> = mapOf(31 to " ", 32 to "中文二")
            }
            val partialProvider = CurseForgeResourceProvider(
                createApi(server),
                readUserKey = { "fixture-key" },
                translator = partial,
            )
            val secondPage = partialProvider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals(listOf("English one", "中文二"), secondPage.projects.map { it.summary })
        }
    }

    @Test
    fun searchIgnoresUnsupportedTypesAndBeyondWindowWithoutRequests() = runBlocking {
        Cluster().use { cluster ->
            val provider = cluster.provider()
            assertTrue(provider.search(ResourceFilter("modpack"), 20, 0, null).projects.isEmpty())
            assertTrue(provider.search(ResourceFilter("mod"), 20, 10_000, null).projects.isEmpty())
            assertTrue(provider.versions("31", ResourceFilter("modpack")).isEmpty())
            assertEquals(0, cluster.msl.requestCount)
            assertEquals(0, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

    @Test
    fun mirrorOnlyModeUsesPublicTokenMirrorOnlyAndNeverReadsUserKey() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(searchBody("Mirror only")))
            var userKeyReads = 0
            val provider = CurseForgeResourceProvider(
                api = cluster.officialApi,
                mirrorApi = cluster.mirrorApi,
                readUserKey = {
                    userKeyReads++
                    USER_KEY
                },
                publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(cluster.mslApi) }),
                mirrorOnly = true,
            )
            val page = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("Mirror only", page.projects.single().summary)
            val request = cluster.mirror.takeRequest()
            assertEquals("/curseforge/v1/mods/search", request.requestUrl?.encodedPath)
            assertEquals(listOf(PUBLIC_TOKEN), request.headers.values("x-api-key"))
            assertFalse(request.headers.values("x-api-key").contains(USER_KEY))
            assertEquals(1, cluster.msl.requestCount)
            assertEquals(0, cluster.official.requestCount)
            assertEquals(0, userKeyReads)
        }
    }

    @Test
    fun mirrorOnlyModeFailureDoesNotFallBackToOfficialOrLeakToken() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(503))
            val provider = CurseForgeResourceProvider(
                api = cluster.officialApi,
                mirrorApi = cluster.mirrorApi,
                readUserKey = { error("mirror-only 不得读取用户 Key") },
                publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(cluster.mslApi) }),
                mirrorOnly = true,
            )
            val error = runCatching { provider.search(ResourceFilter("mod"), 20, 0, null) }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("CurseForge 镜像暂时不可用（HTTP 503）"))
            assertFalse(message, message.contains(PUBLIC_TOKEN))
            assertFalse(message, message.contains(PUBLIC_TOKEN_BASE64))
            assertEquals(0, cluster.official.requestCount)
            assertEquals(1, cluster.mirror.requestCount)
        }
    }

    @Test
    fun mirrorOnlyModeInvalidatesTokenAfterUnauthorizedAndRefreshesNextRequest() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(MockResponse().setResponseCode(401))
            cluster.mirror.enqueue(json(searchBody("After refresh")))
            val provider = CurseForgeResourceProvider(
                api = cluster.officialApi,
                mirrorApi = cluster.mirrorApi,
                publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(cluster.mslApi) }),
                mirrorOnly = true,
            )
            val first = runCatching { provider.search(ResourceFilter("mod"), 20, 0, null) }.exceptionOrNull()
            assertTrue(first?.message.orEmpty(), first?.message.orEmpty().contains("HTTP 401"))
            val page = provider.search(ResourceFilter("mod"), 20, 0, null)
            assertEquals("After refresh", page.projects.single().summary)
            assertEquals(2, cluster.msl.requestCount)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

    @Test
    fun mirrorOnlyProjectDescription404DegradesToNullWithoutOfficialFallback() = runBlocking {
        Cluster().use { cluster ->
            cluster.msl.enqueue(tokenResponse())
            cluster.mirror.enqueue(json(projectBody()))
            cluster.mirror.enqueue(MockResponse().setResponseCode(404))
            val provider = CurseForgeResourceProvider(
                api = cluster.officialApi,
                mirrorApi = cluster.mirrorApi,
                readUserKey = { error("mirror-only 不得读取用户 Key") },
                publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(cluster.mslApi) }),
                mirrorOnly = true,
            )
            val project = requireNotNull(provider.project("31"))
            assertEquals("Example mod", project.name)
            assertNull(project.description)
            assertEquals(2, cluster.mirror.requestCount)
            assertEquals(0, cluster.official.requestCount)
        }
    }

}

private fun json(body: String): MockResponse = MockResponse()
    .setHeader("Content-Type", "application/json")
    .setBody(body)

private fun tokenResponse(raw: String = PUBLIC_TOKEN_BASE64, code: Int = 200): MockResponse =
    json("""{"code":$code,"message":"ok","data":"$raw"}""")

private fun searchBody(summary: String = "English summary"): String = """
    {"data":[
      {"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"$summary","downloadCount":50,
       "authors":[{"name":"Alice"}],"dateModified":"2025-01-02T03:04:05Z",
       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}]}
    ],"pagination":{"resultCount":1,"totalCount":24}}
""".trimIndent()

private fun projectBody(): String = """
    {"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary","downloadCount":50,
     "authors":[{"name":"Alice"}],"dateModified":"2025-01-02T03:04:05Z",
     "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}]}}
""".trimIndent()

private fun createApi(server: MockWebServer): CurseForgeApi = createApi(server, "/v1/")

private fun createApi(server: MockWebServer, basePath: String): CurseForgeApi = Retrofit.Builder()
    .baseUrl(server.url(basePath))
    .addConverterFactory(GsonConverterFactory.create())
    .build()
    .create(CurseForgeApi::class.java)

private class Cluster : Closeable {
    val msl = MockWebServer()
    val mirror = MockWebServer()
    val official = MockWebServer()
    val mslApi: MslServerCoreApi = Retrofit.Builder()
        .baseUrl(msl.url("/v4/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(MslServerCoreApi::class.java)
    val officialApi: CurseForgeApi = createApi(official, "/v1/")
    val mirrorApi: CurseForgeApi = createApi(mirror, "/curseforge/v1/")

    fun provider(
        userKey: suspend () -> String? = { null },
        translator: ResourceTranslator = NoopResourceTranslator,
    ): CurseForgeResourceProvider = CurseForgeResourceProvider(
        api = officialApi,
        mirrorApi = mirrorApi,
        readUserKey = userKey,
        publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(mslApi) }),
        translator = translator,
    )

    override fun close() {
        msl.shutdown()
        mirror.shutdown()
        official.shutdown()
    }
}
