package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceDependency
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val FAKE_CF_TOKEN = "mock-cf-token-xyz"
private const val FAKE_CF_TOKEN_BASE64 = "bW9jay1jZi10b2tlbi14eXo="
private const val ROTATED_CF_TOKEN = "rotated-cf-token-2"
private const val ROTATED_CF_TOKEN_BASE64 = "cm90YXRlZC1jZi10b2tlbi0y"

class ResourceCenterV2ClientTest {
    @Test
    fun curseForgeSearchUsesPublicTokenThroughMirrorAndMapsProjectFields() = runTest {
        var tokenCalls = 0
        val searchRequests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" && request.url.encodedPath == "/v4/software/cf_token" -> {
                    tokenCalls++
                    respond("""{"code":200,"message":"ok","data":"$FAKE_CF_TOKEN_BASE64"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> {
                    searchRequests += request
                    respond(curseForgeSearchBody())
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "curseforge")
            assertEquals(listOf("31", "32"), projects.map { it.id })
            val first = projects[0]
            assertEquals("Example mod", first.name)
            assertEquals("English summary", first.summary)
            assertEquals("Alice", first.author)
            assertEquals("https://cdn.example/logo.png", first.iconUrl)
            assertEquals(50L, first.downloads)
            assertEquals("2025-01-02T03:04:05Z", first.updatedAt)
            assertEquals("mod", first.type)
            assertEquals(listOf("neoforge", "fabric"), first.loaders)
            assertEquals(listOf("1.21.4"), first.gameVersions)
            assertTrue(first.serverCompatible)
            assertTrue(first.clientCompatible)
            assertEquals("curseforge", first.providerId)
            assertEquals("example-mod", first.slug)
            assertNull(first.description)
            val second = projects[1]
            assertEquals("client-only", second.slug)
            assertFalse(second.serverCompatible, "Client only latestFiles 应判定为服务端不兼容")

            val request = searchRequests.single()
            assertEquals("GET", request.method.value)
            assertEquals(FAKE_CF_TOKEN, request.headers["x-api-key"])
            assertEquals("2", request.url.parameters["sortField"])
            assertEquals("desc", request.url.parameters["sortOrder"])
            assertEquals("432", request.url.parameters["gameId"])
            assertEquals("6", request.url.parameters["classId"])
            assertEquals("rail line", request.url.parameters["searchFilter"])
            assertEquals("1.21.4", request.url.parameters["gameVersion"])
            assertEquals("6", request.url.parameters["modLoaderType"])
            assertEquals("0", request.url.parameters["index"])
            assertEquals("30", request.url.parameters["pageSize"])
            assertFalse(request.headers["x-api-key"].orEmpty().contains("Bearer"))

            // 12 小时内复用公共令牌：第二次搜索不再访问 MSLAPI。
            assertEquals(2, client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "curseforge").size)
            assertEquals(1, tokenCalls)
            assertEquals(2, searchRequests.size)

            // CurseForge 返回结果按请求的加载器再本地过滤一次（避免镜像忽略 modLoaderType）。
            val fabricOnly = client.search("rail line", "mod", "1.21.4", "fabric", providerId = "curseforge")
            assertEquals(listOf("31"), fabricOnly.map { it.id })
            assertEquals("4", searchRequests.last().url.parameters["modLoaderType"])

            // CF 项目级 serverCompatible 只是 latestFiles 近似值，搜索阶段不能据此隐藏；留给解析器按文件级标签判断。
            val serverOnly = client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "curseforge", serverOnly = true)
            assertEquals(listOf("31", "32"), serverOnly.map { it.id })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeSearchFallsBackToOfficialWithSamePublicToken() = runTest {
        var tokenCalls = 0
        val mirrorRequests = mutableListOf<HttpRequestData>()
        val officialRequests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> {
                    tokenCalls++
                    respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> {
                    mirrorRequests += request
                    respond("", HttpStatusCode.ServiceUnavailable)
                }
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/search" -> {
                    officialRequests += request
                    respond(curseForgeSearchBody())
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("", "mod", gameVersion = "1.21.4", loader = "neoforge", providerId = "curseforge")
            assertEquals(listOf("31", "32"), projects.map { it.id })
            assertEquals(1, tokenCalls)
            assertEquals(FAKE_CF_TOKEN, mirrorRequests.single().headers["x-api-key"])
            assertEquals(FAKE_CF_TOKEN, officialRequests.single().headers["x-api-key"])
            assertEquals("6", officialRequests.single().url.parameters["modLoaderType"])
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeTokenFailureIsReadableAndUnauthorizedTokenIsRotated() = runTest {
        val failingHttp = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":500,"message":"upstream error","data":"$FAKE_CF_TOKEN_BASE64"}""")
                else -> error("Unexpected request: ${request.url}")
            }
        })
        val failingClient = ResourceCenterV2Client(failingHttp, NoopResourceSummaryTranslator)
        try {
            val error = assertFailsWith<ResourceClientException> { failingClient.search("", "mod", providerId = "curseforge") }
            val message = error.message.orEmpty()
            assertTrue(message.contains("CurseForge 公共令牌获取失败"), message)
            assertTrue(message.contains("code=500"), message)
            assertFalse(message.contains(FAKE_CF_TOKEN), message)
            assertFalse(message.contains(FAKE_CF_TOKEN_BASE64), message)
        } finally {
            failingClient.close()
            failingHttp.close()
        }

        var tokenCalls = 0
        var mirrorCalls = 0
        var officialCalls = 0
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> {
                    val encoded = if (tokenCalls == 0) FAKE_CF_TOKEN_BASE64 else ROTATED_CF_TOKEN_BASE64
                    tokenCalls++
                    respond("""{"code":200,"data":"$encoded"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> {
                    mirrorCalls++
                    if (request.headers["x-api-key"] == ROTATED_CF_TOKEN) {
                        respond(curseForgeSearchBody())
                    } else {
                        respond("", HttpStatusCode.Unauthorized)
                    }
                }
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/search" -> {
                    officialCalls++
                    respond("", HttpStatusCode.Unauthorized)
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("", "mod", providerId = "curseforge")
            assertEquals("31", projects.first().id)
            assertEquals(2, tokenCalls, "401 后公共令牌应失效并重新获取")
            assertEquals(2, mirrorCalls, "拿到新令牌后应重试镜像一次")
            assertEquals(1, officialCalls)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeDetailFallsBackForDescriptionAndTruncatesLongText() = runTest {
        val longDescription = "<p>" + "x".repeat(70_000) + "</p>"
        val detailRequests = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            detailRequests += "${request.url.host}${request.url.encodedPath}"
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31" -> respond(
                    """{"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary","downloadCount":50,
                        "authors":[{"name":"Alice"}],"logo":{"thumbnailUrl":"https://cdn.example/detail-logo.png"},
                        "dateModified":"2025-02-02T00:00:00Z","latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
                        "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]}}""",
                )
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31/description" ->
                    respond("", HttpStatusCode.NotFound)
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/31/description" ->
                    respond("""{"data":"$longDescription"}""")
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = ResourceProject(
                id = "31",
                name = "List name",
                summary = "List summary",
                author = "List author",
                iconUrl = "https://cdn.example/list-logo.png",
                downloads = 10,
                updatedAt = "2025-01-01",
                type = "mod",
                loaders = listOf("fabric"),
                gameVersions = listOf("1.21.4"),
                serverCompatible = true,
                providerId = "curseforge",
                slug = "example-mod",
            )
            val detail = client.detail(listItem)
            assertEquals("mod", detail.type)
            assertEquals("Example mod", detail.name)
            assertEquals("English summary", detail.summary)
            assertEquals("Alice", detail.author)
            assertEquals("https://cdn.example/detail-logo.png", detail.iconUrl)
            assertEquals(50L, detail.downloads)
            assertEquals("2025-02-02T00:00:00Z", detail.updatedAt)
            assertEquals("example-mod", detail.slug)
            assertEquals("curseforge", detail.providerId)
            assertEquals(60_000, detail.description?.length)
            assertTrue(detail.description.orEmpty().startsWith("<p>xxx"))
            assertTrue(detailRequests.contains("api.curseforge.com/v1/mods/31/description"))
            assertFalse(detailRequests.any { it.contains("api.curseforge.com/v1/mods/31") && !it.endsWith("/description") })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeDetailFallsBackToOfficialWhenMirrorProjectAndDescriptionReturn404() = runTest {
        val requests = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            val key = "${request.url.host}${request.url.encodedPath}"
            requests += key
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" -> respond("", HttpStatusCode.NotFound)
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/31" -> respond(
                    """{"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary",
                        "downloadCount":50,"authors":[{"name":"Alice"}],"logo":{"thumbnailUrl":"https://cdn.example/detail-logo.png"},
                        "dateModified":"2025-02-02T00:00:00Z","latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
                        "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]}}""",
                )
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/31/description" ->
                    respond("""{"data":"<p>Official description</p>"}""")
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = ResourceProject(
                id = "31", name = "List name", summary = "List summary", author = "List author", iconUrl = null,
                downloads = 10, updatedAt = "2025-01-01", type = "mod", loaders = listOf("neoforge"),
                gameVersions = listOf("1.21.4"), serverCompatible = true, providerId = "curseforge", slug = "example-mod",
            )
            val detail = client.detail(listItem)
            assertEquals("Example mod", detail.name)
            assertEquals("English summary", detail.summary)
            assertEquals("<p>Official description</p>", detail.description)
            assertEquals("example-mod", detail.slug)
            assertEquals("curseforge", detail.providerId)
            // 镜像的项目详情与描述都 404 后，均应继续回退官方 API，而不是提前失败或静默丢弃介绍。
            assertTrue(requests.contains("mod.mcimirror.top/curseforge/v1/mods/31"))
            assertTrue(requests.contains("mod.mcimirror.top/curseforge/v1/mods/31/description"))
            assertTrue(requests.contains("api.curseforge.com/v1/mods/31"))
            assertTrue(requests.contains("api.curseforge.com/v1/mods/31/description"))
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeDetailDescriptionBothRoutesServerErrorIsThrownForRetry() = runTest {
        val requests = mutableListOf<String>()
        val projectJson = """{"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary",
            "downloadCount":50,"authors":[{"name":"Alice"}],"dateModified":"2025-02-02T00:00:00Z",
            "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
            "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]}}"""
        val http = HttpClient(MockEngine { request ->
            val key = "${request.url.host}${request.url.encodedPath}"
            requests += key
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                key == "mod.mcimirror.top/curseforge/v1/mods/31" -> respond(projectJson)
                key == "mod.mcimirror.top/curseforge/v1/mods/31/description" -> respond("", HttpStatusCode.ServiceUnavailable)
                key == "api.curseforge.com/v1/mods/31/description" -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = ResourceProject(
                id = "31", name = "List name", summary = "List summary", author = "List author", iconUrl = null,
                downloads = 10, updatedAt = "2025-01-01", type = "mod", loaders = listOf("neoforge"),
                gameVersions = listOf("1.21.4"), serverCompatible = true, providerId = "curseforge", slug = "example-mod",
            )
            val error = assertFailsWith<ResourceClientException> { client.detail(listItem) }
            assertTrue(error.message.orEmpty().contains("503"), "介绍双路由 503 不得被静默吞掉：${error.message}")
            assertTrue(requests.contains("mod.mcimirror.top/curseforge/v1/mods/31/description"))
            assertTrue(requests.contains("api.curseforge.com/v1/mods/31/description"))
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun curseForgeDetailDescriptionConfirmedNotFoundOnBothRoutesDegradesToNull() = runTest {
        val projectJson = """{"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary",
            "downloadCount":50,"authors":[{"name":"Alice"}],"dateModified":"2025-02-02T00:00:00Z",
            "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
            "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]}}"""
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31" -> respond(projectJson)
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath.endsWith("/description") ->
                    respond("", HttpStatusCode.NotFound)
                request.url.host == "api.curseforge.com" && request.url.encodedPath.endsWith("/description") ->
                    respond("", HttpStatusCode.NotFound)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = ResourceProject(
                id = "31", name = "List name", summary = "List summary", author = "List author", iconUrl = null,
                downloads = 10, updatedAt = "2025-01-01", type = "mod", loaders = listOf("neoforge"),
                gameVersions = listOf("1.21.4"), serverCompatible = true, providerId = "curseforge", slug = "example-mod",
            )
            val detail = client.detail(listItem)
            assertEquals("Example mod", detail.name)
            assertEquals(null, detail.description)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun modrinthSearchFallsBackToV2MirrorFiltersLocallyAndDeduplicates() = runTest {
        val hosts = mutableListOf<String>()
        var mirrorFacets = ""
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/search" ->
                    respond("", HttpStatusCode.ServiceUnavailable)
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" -> {
                    mirrorFacets = request.url.parameters["facets"].orEmpty()
                    respond(modrinthV2PluginHits())
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("essentials", "plugin", "1.21.1", "paper", providerId = "modrinth")
            assertEquals(listOf("P1", "P2", "P5"), projects.map { it.id })
            assertTrue(projects.all { it.providerId == "modrinth" && it.type == "plugin" })
            val first = projects[0]
            assertEquals("EssentialsX", first.name)
            assertEquals("essentialsx", first.slug)
            assertEquals("Essential plugin suite", first.summary)
            assertEquals("mdcfe", first.author)
            assertEquals(1000L, first.downloads)
            assertEquals("https://cdn.modrinth.com/icon.webp", first.iconUrl)
            assertTrue("paper" in first.loaders)
            assertTrue("bukkit" in first.loaders)
            assertEquals(listOf("1.21.1"), first.gameVersions)
            assertTrue(first.serverCompatible)
            assertFalse(first.clientCompatible, "client_side=unsupported 应判定为客户端不兼容")
            assertNull(first.description)

            val second = projects[1]
            assertEquals("luckperms", second.slug)
            assertTrue(second.serverCompatible)
            assertFalse(second.clientCompatible)
            val clientOnly = projects[2]
            assertEquals("client-mod", clientOnly.slug)
            assertFalse(clientOnly.serverCompatible, "client_only 环境应判定为服务端不兼容")

            assertEquals("api.modrinth.com", hosts.first())
            assertTrue(hosts.contains("mod.mcimirror.top"))
            assertTrue(mirrorFacets.contains("project_types:plugin"), mirrorFacets)
            assertTrue(mirrorFacets.contains("game_versions:1.21.1"), mirrorFacets)
            assertTrue(mirrorFacets.contains("loaders:paper"), mirrorFacets)
            assertTrue(mirrorFacets.contains("loaders:spigot"), mirrorFacets)
            assertTrue(mirrorFacets.contains("loaders:bukkit"), mirrorFacets)

            val serverOnly = client.search(
                "essentials", "plugin", "1.21.1", "paper", providerId = "modrinth", serverOnly = true,
            )
            assertEquals(listOf("P1", "P2"), serverOnly.map { it.id })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun aggregateSearchInterleavesAndDeduplicatesAcrossProviders() = runTest {
        var modrinthSearches = 0
        var curseForgeSearches = 0
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/search" -> {
                    modrinthSearches++
                    assertEquals("30", request.url.parameters["limit"])
                    respond(modrinthV3ModHits())
                }
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> {
                    curseForgeSearches++
                    assertEquals("30", request.url.parameters["pageSize"])
                    assertEquals("4", request.url.parameters["modLoaderType"])
                    assertEquals("1.21.1", request.url.parameters["gameVersion"])
                    respond(curseForgeAggregateHits())
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("sodium", "mod", "1.21.1", "fabric", providerId = "all")
            assertEquals(listOf("Sodium", "Iris Shaders", "JEI"), projects.map { it.name })
            assertEquals(listOf("modrinth", "modrinth", "curseforge"), projects.map { it.providerId })
            assertEquals(listOf("sodium", "iris", "jei"), projects.map { it.slug })
            assertEquals(1, modrinthSearches)
            assertEquals(1, curseForgeSearches)

            // plugin 只查询 Modrinth，不向 CurseForge 发请求。
            val plugins = client.search("", "plugin", "1.21.1", "paper", providerId = "all")
            assertTrue(plugins.isEmpty())
            assertEquals(2, modrinthSearches)
            assertEquals(1, curseForgeSearches)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun aggregateSearchKeepsWorkingSourceAndFailsWhenAllSourcesFail() = runTest {
        val bothDown = HttpClient(MockEngine { request ->
            when (request.url.host) {
                "api.modrinth.com" -> respond("", HttpStatusCode.ServiceUnavailable)
                "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                "mod.mcimirror.top", "api.curseforge.com" -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val bothDownClient = ResourceCenterV2Client(bothDown, NoopResourceSummaryTranslator)
        try {
            val error = assertFailsWith<ResourceClientException> {
                bothDownClient.search("sodium", "mod", providerId = "all")
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("所有资源来源均不可用"), message)
            assertTrue(message.contains("Modrinth 官方与镜像均不可用"), message)
            assertTrue(message.contains("CurseForge 镜像暂时不可用（HTTP 503）"), message)
            assertTrue(message.contains("CurseForge 官方 API 暂时不可用（HTTP 503）"), message)
            assertFalse(message.contains(FAKE_CF_TOKEN), message)
            assertFalse(message.contains(FAKE_CF_TOKEN_BASE64), message)
        } finally {
            bothDownClient.close()
            bothDown.close()
        }

        val oneDown = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" -> respond(modrinthV3ModHits())
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" || request.url.host == "api.curseforge.com" ->
                    respond("", HttpStatusCode.BadGateway)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val oneDownClient = ResourceCenterV2Client(oneDown, NoopResourceSummaryTranslator)
        try {
            val projects = oneDownClient.search("sodium", "mod", "1.21.1", "fabric", providerId = "all")
            assertEquals(listOf("AANobbMI", "YL57xq9U"), projects.map { it.id })
        } finally {
            oneDownClient.close()
            oneDown.close()
        }
    }

    @Test
    fun aggregateSearchFailsLoudlyWhenOneSourceFailsAndOtherHasNoHits() = runTest {
        val http = HttpClient(MockEngine { request ->
            when (request.url.host) {
                "api.modrinth.com" -> respond("""{"hits":[]}""")
                "api.mslmc.cn", "mod.mcimirror.top", "api.curseforge.com" ->
                    respond("", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val error = assertFailsWith<ResourceClientException> {
                client.search("nothing-matches", "mod", "1.21.1", "fabric", providerId = "all")
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("部分资源来源不可用"), message)
            assertTrue(message.contains("CurseForge"), message)
            assertTrue(message.contains("无法确认是否没有匹配资源"), message)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun cancellationIsPropagatedInsteadOfBeingWrapped() = runTest {
        val http = HttpClient(MockEngine { request ->
            throw CancellationException("cancelled by test: ${request.url}")
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val error = runCatching {
                client.search("", "mod", providerId = "modrinth")
            }.exceptionOrNull()
            assertTrue(error is CancellationException, "取消应原样透传，实际为 $error")
            assertTrue(
                error?.message.orEmpty().startsWith("cancelled by test: https://api.modrinth.com/v3/search"),
                error?.message,
            )
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun detailUsesTypeHintForMixedProjectsAndParsesV3AndV2DescriptionShapes() = runTest {
        val listItem = ResourceProject(
            id = "NpvuJQoq",
            name = "ViaBackwards",
            summary = "List summary",
            author = "List author",
            iconUrl = "https://cdn.example/list-icon.png",
            downloads = 10,
            updatedAt = "2025-01-01",
            type = "plugin",
            loaders = listOf("paper"),
            gameVersions = listOf("1.21.1"),
            serverCompatible = true,
            providerId = "modrinth",
            slug = "viabackwards",
        )
        val v3Body = """{"id":"NpvuJQoq","project_types":["mod","plugin"],"slug":"viabackwards","title":"ViaBackwards",
            "summary":"Short summary","description":"# Long description\nDetails","author":"ViaVersion",
            "downloads":120,"icon_url":"https://cdn.example/detail-icon.png","categories":["fabric","paper","velocity"],
            "loaders":["fabric","paper","velocity"],"game_versions":["1.21.1"],"environment":["server_only"],
            "server_side":"required","client_side":"unsupported","date_modified":"2025-02-01T00:00:00Z"}"""
        val v2Body = """{"id":"NpvuJQoq","project_type":"mod","all_project_types":["mod","plugin"],"slug":"viabackwards",
            "title":"ViaBackwards","description":"Mirror summary","body":"# Mirror body\nLong","author":"Mirror author",
            "downloads":5,"icon_url":"https://cdn.example/mirror-icon.png","categories":["fabric","paper"],
            "versions":["1.21.1"],"environment":["server_only"],"server_side":"required","client_side":"unsupported",
            "date_modified":"2025-03-01T00:00:00Z"}"""
        var officialCalls = 0
        var mirrorCalls = 0
        var officialDown = false
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/NpvuJQoq" -> {
                    officialCalls++
                    if (officialDown) respond("", HttpStatusCode.ServiceUnavailable) else respond(v3Body)
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/project/NpvuJQoq" -> {
                    mirrorCalls++
                    respond(v2Body)
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val translator = object : ResourceSummaryTranslator {
            override suspend fun translateModrinth(ids: List<String>): Map<String, String> =
                ids.associateWith { "中文简介" }
        }
        val client = ResourceCenterV2Client(http, translator)
        try {
            val v3 = client.detail(listItem)
            assertEquals("plugin", v3.type, "列表分类是 plugin，详情不能覆盖为 mod")
            assertEquals("中文简介", v3.summary)
            assertEquals("# Long description\nDetails", v3.description)
            assertEquals("ViaVersion", v3.author)
            assertEquals("https://cdn.example/detail-icon.png", v3.iconUrl)
            assertEquals(120L, v3.downloads)
            assertEquals("2025-02-01T00:00:00Z", v3.updatedAt)
            assertEquals("viabackwards", v3.slug)
            assertEquals("modrinth", v3.providerId)
            assertTrue("paper" in v3.loaders)
            assertTrue("fabric" in v3.loaders)
            assertEquals(listOf("1.21.1"), v3.gameVersions)
            assertTrue(v3.serverCompatible)
            assertFalse(v3.clientCompatible)
            assertEquals(1, officialCalls)
            assertEquals(0, mirrorCalls)

            // 第二次请求官方失败，回退 v2 镜像详情：description=短简介、body=长文。
            officialDown = true
            val v2 = client.detail(listItem)
            assertEquals("plugin", v2.type, "v2 镜像详情同样不能覆盖列表分类")
            assertEquals("中文简介", v2.summary)
            assertEquals("# Mirror body\nLong", v2.description)
            assertEquals("Mirror author", v2.author)
            assertEquals("https://cdn.example/mirror-icon.png", v2.iconUrl)
            assertEquals(10L, v2.downloads)
            assertEquals("2025-03-01T00:00:00Z", v2.updatedAt)
            assertEquals("viabackwards", v2.slug)
            assertEquals(2, officialCalls)
            assertEquals(1, mirrorCalls)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun detailFailureIsThrownForUiRetry() = runTest {
        val http = HttpClient(MockEngine { request ->
            when (request.url.host) {
                "api.modrinth.com", "mod.mcimirror.top" -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val project = ResourceProject(
                id = "P1", name = "P1", summary = "", author = "", iconUrl = null, downloads = 0, updatedAt = "",
                type = "mod", loaders = emptyList(), gameVersions = emptyList(), serverCompatible = true,
                providerId = "modrinth",
            )
            val error = assertFailsWith<ResourceClientException> { client.detail(project) }
            assertTrue(error.message.orEmpty().contains("Modrinth 官方与镜像均不可用"), error.message)
            val unknown = assertFailsWith<ResourceClientException> { client.detail(project.copy(providerId = "unknown")) }
            assertTrue(unknown.message.orEmpty().contains("不支持的资源来源"), unknown.message)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveAddsRequiredDependencyAndSelectsNewestCompatibleRelease() = runTest {
        val sha = "a".repeat(128)
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/parent/version" -> {
                    assertEquals("[\"fabric\"]", request.url.parameters["loaders"])
                    assertTrue(
                        request.url.parameters["loader_fields"].orEmpty().contains("\"game_versions\":[\"1.21.1\"]"),
                        request.url.parameters["loader_fields"],
                    )
                    respond(
                        """[
                          ${modrinthVersionJson("parent-2.0", "2.0.0", "2025-02-01T00:00:00Z", deps = listOf(depJson("lib")), sha512 = sha)},
                          ${modrinthVersionJson("parent-1.0", "1.0.0", "2025-01-01T00:00:00Z", sha512 = sha)}
                        ]""",
                    )
                }
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/lib/version" ->
                    respond("""[${modrinthVersionJson("lib-1.0", "1.0.0", "2025-01-01T00:00:00Z", sha512 = sha)}]""")
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/lib" -> respond(
                    """{"id":"lib","project_types":["mod"],"slug":"library","title":"Library","summary":"Lib summary",
                       "description":"Lib body","author":"LibAuthor","downloads":5,"icon_url":"https://cdn.example/lib.png",
                       "categories":["fabric"],"loaders":["fabric"],"game_versions":["1.21.1"],
                       "environment":["client_and_server"],"server_side":"required","client_side":"required",
                       "date_modified":"2025-01-01T00:00:00Z"}""",
                )
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val root = cartProject("parent", name = "Parent")
            val placeholder = placeholderVersion()
            val result = client.resolve(listOf(ResourceCartEntry(root, placeholder, "modrinth")), "1.21.1", "fabric")
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            assertEquals(listOf("parent", "lib"), result.entries.map { it.project.id })
            assertEquals(listOf("parent-2.0", "lib-1.0"), result.entries.map { it.version.id })
            assertEquals(listOf("modrinth", "modrinth"), result.entries.map { it.providerId })
            assertTrue(result.entries.none { it.version === placeholder }, "结果不能复用占位版本")
            val dependency = result.entries[1]
            assertEquals("Library", dependency.project.name)
            assertEquals("library", dependency.project.slug)
            assertEquals("mod", dependency.project.type)
            assertEquals("https://cdn.example/lib.png", dependency.project.iconUrl)
            assertTrue(dependency.project.serverCompatible)
            assertEquals(listOf("fabric"), dependency.version.loaders)
            assertEquals("sha512:$sha", result.entries[0].version.files.single().sha512)
            assertTrue(
                result.issues.any { it.severity == ResourceIssue.Severity.INFO && it.message.contains("已自动加入必需依赖：Library") },
                result.issues.joinToString { it.message },
            )
            assertTrue(
                result.issues.any {
                    it.severity == ResourceIssue.Severity.INFO &&
                        it.message.contains("Parent 自动选择版本 2.0.0（fabric/1.21.1）")
                },
                result.issues.joinToString { it.message },
            )
            assertFalse(result.issues.any { it.severity == ResourceIssue.Severity.WARNING })
            assertFalse(result.issues.any { it.severity == ResourceIssue.Severity.BLOCKING })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveBacktracksWhenNewestVersionConflictsOnFixedDependency() = runTest {
        val sha = "b".repeat(128)
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/A/version" -> respond(
                    """[
                      ${modrinthVersionJson("A2", "2.0.0", "2025-02-01T00:00:00Z", deps = listOf(depJson("B", "B1")), sha512 = sha)},
                      ${modrinthVersionJson("A1", "1.0.0", "2025-01-01T00:00:00Z", deps = listOf(depJson("B", "B2")), sha512 = sha)}
                    ]""",
                )
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/B/version" -> respond(
                    """[
                      ${modrinthVersionJson("B2", "2.0.0", "2025-02-01T00:00:00Z", sha512 = sha)},
                      ${modrinthVersionJson("B1", "1.0.0", "2025-01-01T00:00:00Z", sha512 = sha)}
                    ]""",
                )
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/C/version" -> respond(
                    """[${modrinthVersionJson("C1", "1.0.0", "2025-01-01T00:00:00Z", deps = listOf(depJson("B", "B2")), sha512 = sha)}]""",
                )
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val result = client.resolve(listOf(cartEntry("A"), cartEntry("B"), cartEntry("C")), "1.21.1", "fabric")
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            assertEquals(listOf("A", "B", "C"), result.entries.map { it.project.id })
            assertEquals(listOf("A1", "B2", "C1"), result.entries.map { it.version.id })
            assertTrue(
                result.issues.any {
                    it.severity == ResourceIssue.Severity.INFO &&
                        it.message.contains("A 的最新兼容版本不可用，已回退选择版本 1.0.0（fabric/1.21.1）")
                },
                result.issues.joinToString { it.message },
            )
            assertFalse(result.issues.any { it.severity == ResourceIssue.Severity.BLOCKING })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveBlocksMissingTargetMetadataBeforeAnyNetworkRequest() = runTest {
        var requests = 0
        val http = HttpClient(MockEngine { request ->
            requests++
            error("Unexpected request: ${request.url}")
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val cart = listOf(cartEntry("A"))
            val noVersion = client.resolve(cart, "", "fabric")
            assertTrue(noVersion.blocked)
            assertTrue(noVersion.entries.isEmpty())
            assertTrue(
                noVersion.issues.any {
                    it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("目标实例缺少 Minecraft 版本信息")
                },
                noVersion.issues.joinToString { it.message },
            )
            val noLoader = client.resolve(cart, "1.21.1", "")
            assertTrue(noLoader.blocked)
            assertTrue(noLoader.entries.isEmpty())
            assertTrue(
                noLoader.issues.any {
                    it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("缺少加载器信息")
                },
                noLoader.issues.joinToString { it.message },
            )
            assertEquals(0, requests)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveFallsBackToModrinthV2VersionsAndParsesLegacyFields() = runTest {
        val sha = "c".repeat(128)
        val hosts = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            when {
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/P/version" ->
                    respond("", HttpStatusCode.ServiceUnavailable)
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/project/P/version" -> respond(
                    """[
                      ${modrinthVersionJson("v-release", "1.2.0", "2025-02-01T00:00:00Z", sha512 = sha)},
                      ${modrinthVersionJson("v-beta", "2.0.0-beta", "2026-01-01T00:00:00Z", releaseType = "beta", sha512 = sha)},
                      ${modrinthVersionJson("v-forge", "3.0.0", "2027-01-01T00:00:00Z", loaders = listOf("forge"), sha512 = sha)},
                      ${modrinthVersionJson("v-old", "0.9.0", "2024-01-01T00:00:00Z", sha512 = sha)}
                    ]""",
                )
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val result = client.resolve(listOf(cartEntry("P")), "1.21.1", "fabric")
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            val entry = result.entries.single()
            assertEquals("v-release", entry.version.id)
            assertEquals("Version 1.2.0", entry.version.name)
            assertEquals("1.2.0", entry.version.number)
            assertEquals("release", entry.version.releaseType)
            assertEquals("2025-02-01T00:00:00Z", entry.version.publishedAt)
            assertEquals(listOf("1.21.1"), entry.version.gameVersions)
            assertEquals(listOf("fabric"), entry.version.loaders)
            val file = entry.version.files.single()
            assertEquals("v-release.jar", file.filename)
            assertEquals("https://cdn.modrinth.com/data/v-release/v-release.jar", file.url)
            assertEquals("sha512:$sha", file.sha512)
            assertEquals(10L, file.size)
            assertTrue(file.primary)
            assertTrue(entry.version.dependencies.isEmpty())
            assertEquals(listOf("api.modrinth.com", "mod.mcimirror.top"), hosts)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveFallsBackToOfficialCurseForgeFilesAndMapsVersionFields() = runTest {
        val sha1 = "a".repeat(40)
        var tokenCalls = 0
        val mirrorRequests = mutableListOf<HttpRequestData>()
        val officialRequests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine { request ->
            when {
                request.url.host == "api.mslmc.cn" -> {
                    tokenCalls++
                    respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31/files" -> {
                    mirrorRequests += request
                    respond("", HttpStatusCode.ServiceUnavailable)
                }
                request.url.host == "api.curseforge.com" && request.url.encodedPath == "/v1/mods/31/files" -> {
                    officialRequests += request
                    respond(
                        """{"data":[
                          {"id":1001,"displayName":"Mod 1.0","fileName":"mod-1.0.jar","downloadUrl":"https://edge.forgecdn.net/files/1/1/mod-1.0.jar","fileLength":100,"isAvailable":true,
                           "gameVersions":["1.21.1","NeoForge","Server"],"hashes":[{"algo":1,"value":"$sha1"}],
                           "dependencies":[{"modId":21,"relationType":5},{"modId":24,"relationType":2}],"fileDate":"2025-01-02T03:04:05Z","releaseType":1},
                          {"id":1002,"displayName":"Mod 2.0 beta","fileName":"mod-2.0.jar","downloadUrl":"https://edge.forgecdn.net/files/1/2/mod-2.0.jar","fileLength":200,"isAvailable":true,
                           "gameVersions":["1.21.1","NeoForge","Client"],"hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":"2026-01-01T00:00:00Z","releaseType":2},
                          {"id":1003,"displayName":"Mod 3.0 forge","fileName":"mod-3.0.jar","downloadUrl":"https://edge.forgecdn.net/files/1/3/mod-3.0.jar","fileLength":300,"isAvailable":true,
                           "gameVersions":["1.21.1","Forge","Server"],"hashes":[{"algo":1,"value":"$sha1"}],"dependencies":[],"fileDate":"2025-03-01T00:00:00Z","releaseType":1}
                        ],"pagination":{"resultCount":3,"totalCount":3}}""",
                    )
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val project = cartProject("31", name = "CF Mod", providerId = "curseforge")
            val result = client.resolve(listOf(ResourceCartEntry(project, placeholderVersion(), "curseforge")), "1.21.1", "neoforge")
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            val entry = result.entries.single()
            assertEquals("31", entry.project.id)
            assertEquals("curseforge", entry.providerId)
            assertEquals("1001", entry.version.id)
            assertEquals("Mod 1.0", entry.version.name)
            assertEquals("Mod 1.0", entry.version.number)
            assertEquals("release", entry.version.releaseType)
            assertEquals("2025-01-02T03:04:05Z", entry.version.publishedAt)
            assertEquals(listOf("1.21.1"), entry.version.gameVersions)
            assertEquals(listOf("neoforge"), entry.version.loaders)
            assertTrue(entry.version.serverCompatible)
            val file = entry.version.files.single()
            assertEquals("mod-1.0.jar", file.filename)
            assertEquals("https://edge.forgecdn.net/files/1/1/mod-1.0.jar", file.url)
            assertEquals("sha1:$sha1", file.sha512)
            assertEquals(100L, file.size)
            assertTrue(file.primary)
            assertEquals(
                listOf(ResourceDependency("21", null, "incompatible"), ResourceDependency("24", null, "optional")),
                entry.version.dependencies,
            )
            assertTrue(
                result.issues.any { it.message.contains("CF Mod 自动选择版本 Mod 1.0（neoforge/1.21.1）") },
                result.issues.joinToString { it.message },
            )
            assertEquals(1, tokenCalls)
            val mirrorRequest = mirrorRequests.single()
            assertEquals("1.21.1", mirrorRequest.url.parameters["gameVersion"])
            assertEquals("6", mirrorRequest.url.parameters["modLoaderType"])
            assertEquals("0", mirrorRequest.url.parameters["index"])
            assertEquals("50", mirrorRequest.url.parameters["pageSize"])
            assertEquals(FAKE_CF_TOKEN, mirrorRequest.headers["x-api-key"])
            val officialRequest = officialRequests.single()
            assertEquals(FAKE_CF_TOKEN, officialRequest.headers["x-api-key"])
            assertEquals("1.21.1", officialRequest.url.parameters["gameVersion"])
            assertEquals("6", officialRequest.url.parameters["modLoaderType"])
            assertEquals("0", officialRequest.url.parameters["index"])
            assertEquals("50", officialRequest.url.parameters["pageSize"])
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun resolveReverseLooksUpVersionOnlyDependencyAndKeepsPluginTypeHint() = runTest {
        val sha = "d".repeat(128)
        val requestedPaths = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            requestedPaths += request.url.encodedPath
            when (request.url.host) {
                "api.modrinth.com" -> when (request.url.encodedPath) {
                    "/v3/project/app/version" -> respond(
                        """[${modrinthVersionJson("app-1", "1.0.0", "2025-01-01T00:00:00Z", deps = listOf(depJson(versionId = "dep-v1")), loaders = listOf("paper"), sha512 = sha)}]""",
                    )
                    "/v3/version/dep-v1" -> respond("""{"project_id":"depP"}""")
                    "/v3/project/depP" -> respond(
                        """{"id":"depP","project_types":["mod","plugin"],"slug":"library","title":"Library",
                           "summary":"Lib summary","description":"Lib body","author":"LibAuthor","downloads":5,
                           "icon_url":"https://cdn.example/lib.png","categories":["fabric","paper"],
                           "loaders":["fabric","paper"],"game_versions":["1.21.1"],
                           "environment":["client_and_server"],"server_side":"required","client_side":"required",
                           "date_modified":"2025-01-01T00:00:00Z"}""",
                    )
                    "/v3/project/depP/version" -> {
                        assertEquals("[\"paper\",\"spigot\",\"bukkit\"]", request.url.parameters["loaders"])
                        respond(
                            """[${modrinthVersionJson("dep-v1", "2.0.0", "2025-01-02T00:00:00Z", loaders = listOf("paper"), sha512 = sha)}]""",
                        )
                    }
                    else -> error("Unexpected request: ${request.method} ${request.url}")
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val root = cartProject("app", name = "App", type = "plugin")
            val result = client.resolve(listOf(ResourceCartEntry(root, placeholderVersion(), "modrinth")), "1.21.1", "paper")
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            assertEquals(listOf("app", "depP"), result.entries.map { it.project.id })
            assertEquals(listOf("app-1", "dep-v1"), result.entries.map { it.version.id })
            val dependency = result.entries[1]
            assertEquals("plugin", dependency.project.type, "依赖项目类型应使用父级 plugin 提示")
            assertEquals("library", dependency.project.slug)
            assertEquals(listOf("paper"), dependency.version.loaders)
            assertTrue(result.issues.any { it.message.contains("已自动加入必需依赖：Library") })
            assertTrue(requestedPaths.contains("/v3/version/dep-v1"), requestedPaths.toString())
            assertTrue(requestedPaths.contains("/v3/project/depP"), requestedPaths.toString())
        } finally {
            client.close()
            http.close()
        }
    }
}

// ---------------------------------------------------------------------------
// 测试夹具
// ---------------------------------------------------------------------------

private fun cartProject(
    id: String,
    name: String = id,
    type: String = "mod",
    providerId: String = "modrinth",
): ResourceProject = ResourceProject(
    id = id,
    name = name,
    summary = "",
    author = "",
    iconUrl = null,
    downloads = 0,
    updatedAt = "",
    type = type,
    loaders = emptyList(),
    gameVersions = emptyList(),
    serverCompatible = true,
    providerId = providerId,
)

private fun cartEntry(id: String, providerId: String = "modrinth"): ResourceCartEntry =
    ResourceCartEntry(cartProject(id, providerId = providerId), placeholderVersion(), providerId)

private fun placeholderVersion(): ResourceVersion = ResourceVersion(
    id = "__auto__",
    name = "自动解析",
    number = "自动解析",
    gameVersions = emptyList(),
    loaders = emptyList(),
    files = emptyList(),
    dependencies = emptyList(),
    serverCompatible = false,
)

private fun depJson(projectId: String? = null, versionId: String? = null, type: String = "required"): String {
    val parts = mutableListOf<String>()
    if (projectId != null) parts += "\"project_id\":\"$projectId\""
    if (versionId != null) parts += "\"version_id\":\"$versionId\""
    parts += "\"dependency_type\":\"$type\""
    return "{${parts.joinToString(",")}}"
}

private fun modrinthVersionJson(
    id: String,
    number: String,
    publishedAt: String,
    deps: List<String> = emptyList(),
    loaders: List<String> = listOf("fabric"),
    gameVersions: List<String> = listOf("1.21.1"),
    releaseType: String = "release",
    sha512: String = "a".repeat(128),
): String {
    val filename = "$id.jar"
    val loaderJson = loaders.joinToString(",") { "\"$it\"" }
    val versionJson = gameVersions.joinToString(",") { "\"$it\"" }
    return """{"id":"$id","name":"Version $number","version_number":"$number","version_type":"$releaseType","date_published":"$publishedAt","game_versions":[$versionJson],"loaders":[$loaderJson],"dependencies":[${deps.joinToString(",")}],"files":[{"filename":"$filename","url":"https://cdn.modrinth.com/data/$id/$filename","hashes":{"sha512":"$sha512"},"size":10,"primary":true}]}"""
}

private fun curseForgeSearchBody(): String = """
    {"data":[
      {"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary","downloadCount":50,
       "authors":[{"name":"Alice"}],"dateModified":"2025-01-02T03:04:05Z","logo":{"thumbnailUrl":"https://cdn.example/logo.png"},
       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6},{"gameVersion":"1.21.4","modLoader":4}],
       "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]},
      {"id":32,"classId":6,"name":"Client only mod","slug":"client-only","summary":"Only client","downloadCount":7,
       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
       "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Client"]}]}
    ],"pagination":{"resultCount":2,"totalCount":24}}
""".trimIndent()

private fun modrinthV2PluginHits(): String = """
    {"hits":[
      {"project_id":"P1","project_type":"mod","all_project_types":["plugin"],"slug":"essentialsx","title":"EssentialsX",
       "description":"Essential plugin suite","author":"mdcfe","downloads":1000,"icon_url":"https://cdn.modrinth.com/icon.webp",
       "categories":["bukkit","paper","economy"],"versions":["1.21.1"],"environment":["unknown"],
       "client_side":"unsupported","server_side":"required"},
      {"project_id":"P2","project_type":"plugin","slug":"luckperms","title":"LuckPerms","description":"Permissions",
       "author":"Luck","downloads":200,"categories":["paper","bukkit"],"versions":["1.21.1"],
       "environment":["server_only"],"client_side":"unsupported","server_side":"required"},
      {"project_id":"P2b","project_type":"plugin","slug":"luckperms","title":"LuckPerms duplicate","description":"Permissions",
       "categories":["paper"],"versions":["1.21.1"],"environment":["server_only"]},
      {"project_id":"P3","project_type":"plugin","slug":"old-plugin","title":"Old","description":"Old",
       "categories":["paper"],"versions":["1.20.1"]},
      {"project_id":"P4","project_type":"plugin","slug":"fabric-only","title":"FabricOnly","description":"x",
       "categories":["fabric"],"versions":["1.21.1"]},
      {"project_id":"P5","project_type":"plugin","slug":"client-mod","title":"Client Mod","description":"Client",
       "categories":["paper"],"versions":["1.21.1"],"environment":["client_only"],
       "server_side":"unsupported","client_side":"required"}
    ],"total_hits":6}
""".trimIndent()

private fun modrinthV3ModHits(): String = """
    {"hits":[
      {"project_id":"AANobbMI","project_types":["mod"],"slug":"sodium","title":"Sodium","summary":"Fast renderer",
       "description":"Fast renderer","author":"jellysquid3","downloads":100,"icon_url":"https://cdn.modrinth.com/sodium.webp",
       "categories":["fabric","optimization"],"loaders":["fabric"],"game_versions":["1.21.1"],
       "environment":["client_and_server"],"server_side":"required","client_side":"required"},
      {"project_id":"YL57xq9U","project_types":["mod"],"slug":"iris","title":"Iris Shaders","summary":"Shaders",
       "description":"Shaders","author":"coderbot","downloads":80,"categories":["fabric"],"loaders":["fabric"],
       "game_versions":["1.21.1"],"environment":["client_and_server"],"server_side":"required","client_side":"required"}
    ],"total_hits":2}
""".trimIndent()

private fun curseForgeAggregateHits(): String = """
    {"data":[
      {"id":394468,"classId":6,"name":"Sodium","slug":"sodium","summary":"CF Sodium","downloadCount":999,
       "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}],
       "latestFiles":[{"gameVersions":["1.21.1","Fabric","Server"]}]},
      {"id":238222,"classId":6,"name":"JEI","slug":"jei","summary":"Item list","downloadCount":500,
       "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}],
       "latestFiles":[{"gameVersions":["1.21.1","Fabric","Server"]}]}
    ],"pagination":{"resultCount":2,"totalCount":2}}
""".trimIndent()
