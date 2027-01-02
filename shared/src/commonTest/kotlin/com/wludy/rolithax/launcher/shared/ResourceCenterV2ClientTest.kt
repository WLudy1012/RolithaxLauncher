package com.wludy.rolithax.launcher.shared

import com.wludy.rolithax.launcher.data.resources.ResourceBatch
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceDependency
import com.wludy.rolithax.launcher.data.resources.ResourceIndex
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.mergeResourcePages
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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

// Ktor 的模拟请求使用真实线程，不能让测试时钟先跳到来源超时。
internal fun runResourceHttpTest(block: suspend () -> Unit) = runTest {
    withContext(Dispatchers.Default) { block() }
}

class ResourceCenterV2ClientTest {
    @Test
    fun timedOutSourceKeepsItsOffsetWithoutDiscardingHealthyResults() = runTest {
        val project = ResourceProject(
            "id", "Example", "", "", null, 0, "", "mod", emptyList(), emptyList(), true, providerId = "modrinth",
        )
        val page = mergeResourcePages(
            listOf("modrinth", "curseforge"),
            mapOf("modrinth" to 30, "curseforge" to 15),
            { _, _, cause -> cause },
        ) { source, _ ->
            if (source == "curseforge") awaitCancellation()
            ResourceBatch(listOf(project), 30, 80)
        }
        assertEquals(listOf(project), page.projects)
        assertEquals(mapOf("modrinth" to 60, "curseforge" to 15), page.nextOffsets)
        assertEquals(listOf("curseforge"), page.unavailable)
    }

    @Test
    fun allAndMcimAdvanceIndependentRawOffsetsAcrossFilteredAndOverlappingPages() = runResourceHttpTest {
        for (provider in listOf("all", "mcim")) {
            val mr = mutableListOf<Int>()
            val cf = mutableListOf<Int>()
            val http = HttpClient(MockEngine { request ->
                when {
                    request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                    request.url.encodedPath.endsWith("/mods/search") -> {
                        val index = request.url.parameters["index"]!!.toInt()
                        cf += index
                        if (index == 0) respond(curseForgeAggregateHits().replace("\"totalCount\":2", "\"totalCount\":3"))
                        else respond("""{"data":[{"id":33,"name":"Third","slug":"third","classId":6}],"pagination":{"totalCount":3}}""")
                    }
                    request.url.encodedPath.endsWith("/search") -> {
                        val offset = request.url.parameters["offset"]!!.toInt()
                        mr += offset
                        val hits = (offset until minOf(offset + 30, 63)).joinToString(",") {
                            val loader = if (it in 22..59) "forge" else "fabric"
                            val slug = if (it == 60) "jei" else "project-$it"
                            """{"project_id":"p$it","title":"P$it","slug":"$slug","project_type":"mod","loaders":["$loader"]}"""
                        }
                        respond("""{"hits":[$hits],"total_hits":63}""")
                    }
                    else -> error("unexpected URL")
                }
            })
            val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
            try {
                suspend fun page(offsets: Map<String, Int>?) =
                    client.searchPage("", "mod", loader = "fabric", providerId = provider, offsets = offsets)
                val first = page(null)
                assertEquals(24, first.projects.size)
                assertEquals(mapOf("modrinth" to 30, "curseforge" to 2), first.nextOffsets)
                val second = page(first.nextOffsets)
                assertEquals(mapOf("modrinth" to 60), second.nextOffsets)
                val third = page(second.nextOffsets)
                val index = ResourceIndex()
                assertEquals(27, (first.projects + second.projects + third.projects).filter(index::add).size)
                assertTrue(third.nextOffsets.isEmpty())
                assertTrue(page(third.nextOffsets).projects.isEmpty())
                assertEquals(listOf(0, 30, 60), mr)
                assertEquals(listOf(0, 2), cf)
            } finally {
                client.close()
                http.close()
            }
        }
    }

    @Test
    fun curseForgeSearchUsesPublicTokenThroughMirrorAndMapsProjectFields() = runResourceHttpTest {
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
    fun curseForgeSearchFallsBackToOfficialWithSamePublicToken() = runResourceHttpTest {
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
    fun curseForgeTokenFailureIsReadableAndUnauthorizedTokenIsRotated() = runResourceHttpTest {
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
    fun modrinthSearchFallsBackToV2MirrorFiltersLocallyAndDeduplicates() = runResourceHttpTest {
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
    fun aggregateSearchInterleavesAndDeduplicatesAcrossProviders() = runResourceHttpTest {
        // `all` 仍只聚合 Modrinth 与 CurseForge 两个 canonical 来源（内部各自已含 MCIM 镜像回退）；
        // MCIM 国内镜像作为独立 `mcim` 来源由下面的 mcim 测试覆盖，`all` 不额外查询镜像。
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
    fun aggregateSearchKeepsWorkingSourceAndFailsWhenAllSourcesFail() = runResourceHttpTest {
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
    fun aggregateSearchFailsLoudlyWhenOneSourceFailsAndOtherHasNoHits() = runResourceHttpTest {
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
    fun cancellationIsPropagatedInsteadOfBeingWrapped() = runResourceHttpTest {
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

    // -----------------------------------------------------------------------
    // MCIM 国内镜像来源（mcim）：搜索只走国内接口，结果按 canonical provider 归源
    // -----------------------------------------------------------------------

    @Test
    fun mcimModSearchUsesBothDomesticMirrorsWithPublicTokenAndCanonicalProviders() = runResourceHttpTest {
        var tokenCalls = 0
        val requests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine { request ->
            requests += request
            when {
                request.url.host == "api.mslmc.cn" && request.url.encodedPath == "/v4/software/cf_token" -> {
                    tokenCalls++
                    respond("""{"code":200,"message":"ok","data":"$FAKE_CF_TOKEN_BASE64"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" ->
                    respond(mcimModrinthV2ModHits())
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" ->
                    respond(curseForgeSearchBody())
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search(
                "rail line", "mod", "1.21.4", "neoforge", providerId = " MCIM ", serverOnly = true,
            )
            // 两个镜像的结果按 slug 去重（M3 与 CF 31 同为 example-mod，CF 31 先出现）。
            assertEquals(listOf("M1", "31", "32"), projects.map { it.id })
            assertEquals(listOf("modrinth", "curseforge", "curseforge"), projects.map { it.providerId })
            assertEquals(listOf("mirror-mod", "example-mod", "client-only"), projects.map { it.slug })
            assertTrue(projects.none { it.providerId == "mcim" }, "mcim 只是搜索来源，结果 providerId 必须规范化为 canonical")
            val mirrorProject = projects.first()
            assertEquals("mod", mirrorProject.type)
            assertEquals("modrinth", mirrorProject.providerId)
            assertEquals("Mirror Author", mirrorProject.author)
            assertEquals(500L, mirrorProject.downloads)
            assertTrue("neoforge" in mirrorProject.loaders)
            assertEquals(listOf("1.21.4"), mirrorProject.gameVersions)
            assertFalse(projects.any { it.slug == "client-only-mirror" }, "Modrinth 镜像的 client_only 项目应按 serverOnly 过滤")
            assertFalse(
                projects.any { it.slug == "old-mirror" || it.slug == "fabric-mirror" },
                "镜像可能忽略 facets，返回后仍须按版本/加载器本地过滤",
            )
            // CF 项目级 serverCompatible 只是近似值：搜索阶段保留，交由解析器按文件标签判断。
            assertTrue(projects.any { it.id == "32" && !it.serverCompatible })

            assertEquals(1, tokenCalls)
            assertEquals(1, requests.count { it.url.encodedPath == "/modrinth/v2/search" })
            assertEquals(1, requests.count { it.url.encodedPath == "/curseforge/v1/mods/search" })
            assertTrue(
                requests.all { it.url.host == "api.mslmc.cn" || it.url.host == "mod.mcimirror.top" },
                "mcim 搜索不得访问官方 API：${requests.map { it.url }}",
            )
            assertFalse(requests.any { it.url.host == "api.modrinth.com" || it.url.host == "api.curseforge.com" })

            val mirrorSearch = requests.single { it.url.encodedPath == "/modrinth/v2/search" }
            val facets = mirrorSearch.url.parameters["facets"].orEmpty()
            assertTrue(facets.contains("project_types:mod"), facets)
            assertTrue(facets.contains("game_versions:1.21.4"), facets)
            assertTrue(facets.contains("loaders:neoforge"), facets)
            assertEquals("30", mirrorSearch.url.parameters["limit"])

            val cfSearch = requests.single { it.url.encodedPath == "/curseforge/v1/mods/search" }
            assertEquals(FAKE_CF_TOKEN, cfSearch.headers["x-api-key"], "沿用 MSLAPI 公共令牌作为 x-api-key")
            assertEquals("432", cfSearch.url.parameters["gameId"])
            assertEquals("6", cfSearch.url.parameters["classId"])
            assertEquals("rail line", cfSearch.url.parameters["searchFilter"])
            assertEquals("1.21.4", cfSearch.url.parameters["gameVersion"])
            assertEquals("6", cfSearch.url.parameters["modLoaderType"])
            assertEquals("0", cfSearch.url.parameters["index"])
            assertEquals("30", cfSearch.url.parameters["pageSize"])
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimNonModSearchUsesOnlyModrinthMirrorAndAllowsAllSupportedTypes() = runResourceHttpTest {
        val requests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine { request ->
            requests += request
            when {
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" ->
                    when (request.url.parameters["query"]) {
                        "essentials" -> respond(modrinthV2PluginHits())
                        "pack-query" -> respond(mcimModrinthV2ModpackHits())
                        "datapack-query" -> respond(mcimModrinthV2DatapackHits())
                        else -> error("Unexpected mirror query: ${request.url}")
                    }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val plugins = client.search("essentials", "plugin", "1.21.1", "paper", providerId = "mcim")
            assertEquals(listOf("P1", "P2", "P5"), plugins.map { it.id })
            assertTrue(plugins.all { it.providerId == "modrinth" && it.type == "plugin" })

            val packs = client.search("pack-query", "modpack", "1.21.1", "fabric", providerId = "mcim")
            assertEquals(listOf("MP1"), packs.map { it.id })
            assertEquals("modrinth", packs.single().providerId)
            assertEquals("modpack", packs.single().type)
            assertEquals(listOf("fabric"), packs.single().loaders)

            val datapacks = client.search("datapack-query", "datapack", "1.21.1", "", providerId = "mcim")
            assertEquals(listOf("D1"), datapacks.map { it.id })
            assertEquals("modrinth", datapacks.single().providerId)
            assertEquals("datapack", datapacks.single().type)

            // 非 mod 类型只查 Modrinth v2 镜像：不获取 CF 令牌、不请求 CurseForge 镜像。
            assertEquals(3, requests.size)
            assertTrue(
                requests.all { it.url.host == "mod.mcimirror.top" && it.url.encodedPath == "/modrinth/v2/search" },
                requests.map { it.url }.toString(),
            )
            val packFacets = requests[1].url.parameters["facets"].orEmpty()
            assertTrue(packFacets.contains("project_types:modpack"), packFacets)
            assertTrue(packFacets.contains("mrpack_loaders:fabric"), packFacets)
            val datapackFacets = requests[2].url.parameters["facets"].orEmpty()
            assertTrue(datapackFacets.contains("project_types:datapack"), datapackFacets)
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimSearchFailsReadablyWithoutOfficialFallbackOrTokenLeak() = runResourceHttpTest {
        val hosts = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            when (request.url.host) {
                "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                "mod.mcimirror.top" -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val error = assertFailsWith<ResourceClientException> {
                client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "mcim")
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("MCIM 国内镜像不可用"), message)
            assertTrue(message.contains("Modrinth：MCIM Modrinth 镜像暂时不可用（HTTP 503）"), message)
            assertTrue(message.contains("CurseForge：MCIM CurseForge 镜像暂时不可用（HTTP 503）"), message)
            assertFalse(message.contains(FAKE_CF_TOKEN), message)
            assertFalse(message.contains(FAKE_CF_TOKEN_BASE64), message)
            assertTrue(hosts.all { it == "api.mslmc.cn" || it == "mod.mcimirror.top" }, hosts.toString())
            assertFalse(
                hosts.any { it == "api.modrinth.com" || it == "api.curseforge.com" },
                "mcim 失败也不得回退官方 API",
            )

            hosts.clear()
            val pluginError = assertFailsWith<ResourceClientException> {
                client.search("essentials", "plugin", "1.21.1", "paper", providerId = "mcim")
            }
            val pluginMessage = pluginError.message.orEmpty()
            assertTrue(pluginMessage.contains("MCIM 国内镜像不可用"), pluginMessage)
            assertTrue(pluginMessage.contains("Modrinth：MCIM Modrinth 镜像暂时不可用（HTTP 503）"), pluginMessage)
            assertEquals(listOf("mod.mcimirror.top"), hosts, "plugin 只查 Modrinth 镜像，不获取 CF 令牌")
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimSearchKeepsWorkingDomesticSourceAndFlagsPartialFailure() = runResourceHttpTest {
        var mode = "partial-with-results"
        val requests = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            requests += "${request.url.host}${request.url.encodedPath}"
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" -> when (mode) {
                    "partial-with-results" -> respond("", HttpStatusCode.ServiceUnavailable)
                    "partial-empty", "all-empty" -> respond("""{"hits":[]}""")
                    else -> error("Unexpected mode: $mode")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> when (mode) {
                    "partial-with-results" -> respond(curseForgeSearchBody())
                    "partial-empty" -> respond("", HttpStatusCode.ServiceUnavailable)
                    "all-empty" -> respond("""{"data":[],"pagination":{"resultCount":0,"totalCount":0}}""")
                    else -> error("Unexpected mode: $mode")
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            // 1. Modrinth 镜像失败、CF 镜像成功：保留可用来源结果，不因单边故障丢弃。
            val projects = client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "mcim")
            assertEquals(listOf("31", "32"), projects.map { it.id })
            assertTrue(projects.all { it.providerId == "curseforge" })
            assertTrue(
                requests.all { it.startsWith("mod.mcimirror.top") || it.startsWith("api.mslmc.cn") },
                requests.toString(),
            )

            // 2. 成功来源为空 + 另一来源失败：必须报“部分不可用”，不能把来源故障谎报成没有匹配资源。
            requests.clear()
            mode = "partial-empty"
            val partial = assertFailsWith<ResourceClientException> {
                client.search("nothing", "mod", "1.21.4", "neoforge", providerId = "mcim")
            }
            val partialMessage = partial.message.orEmpty()
            assertTrue(partialMessage.contains("部分 MCIM 国内镜像来源不可用"), partialMessage)
            assertTrue(partialMessage.contains("无法确认是否没有匹配资源"), partialMessage)
            assertTrue(partialMessage.contains("CurseForge：MCIM CurseForge 镜像暂时不可用（HTTP 503）"), partialMessage)
            assertFalse(partialMessage.contains("Modrinth："), "Modrinth 成功但为空，不应列入失败来源：$partialMessage")
            assertTrue(
                requests.all { it.startsWith("mod.mcimirror.top") || it.startsWith("api.mslmc.cn") },
                requests.toString(),
            )

            // 3. 两镜像都成功但都没有命中：正常返回空列表，不抛错。
            requests.clear()
            mode = "all-empty"
            assertTrue(client.search("nothing", "mod", "1.21.4", "neoforge", providerId = "mcim").isEmpty())
            assertTrue(
                requests.all { it.startsWith("mod.mcimirror.top") || it.startsWith("api.mslmc.cn") },
                requests.toString(),
            )
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimCurseForgeMirrorRotatesPublicTokenWithoutOfficialFallback() = runResourceHttpTest {
        var tokenCalls = 0
        val cfKeys = mutableListOf<String?>()
        val hosts = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            when {
                request.url.host == "api.mslmc.cn" -> {
                    val encoded = if (tokenCalls == 0) FAKE_CF_TOKEN_BASE64 else ROTATED_CF_TOKEN_BASE64
                    tokenCalls++
                    respond("""{"code":200,"data":"$encoded"}""")
                }
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" ->
                    respond("""{"hits":[]}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" -> {
                    cfKeys += request.headers["x-api-key"]
                    if (request.headers["x-api-key"] == ROTATED_CF_TOKEN) {
                        respond(curseForgeSearchBody())
                    } else {
                        respond("", HttpStatusCode.Unauthorized)
                    }
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val projects = client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "mcim")
            assertEquals(listOf("31", "32"), projects.map { it.id })
            assertEquals(2, tokenCalls, "镜像 401 后应失效公共令牌并重新获取")
            assertEquals(listOf<String?>(FAKE_CF_TOKEN, ROTATED_CF_TOKEN), cfKeys, "重试时应换用新令牌")
            assertTrue(hosts.all { it == "api.mslmc.cn" || it == "mod.mcimirror.top" }, hosts.toString())
            assertFalse(hosts.any { it == "api.curseforge.com" || it == "api.modrinth.com" })
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimModrinthSearchProjectReusesCanonicalDetailAndResolve() = runResourceHttpTest {
        val sha = "e".repeat(128)
        val hosts = mutableListOf<String>()
        val paths = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            paths += "${request.url.host}${request.url.encodedPath}"
            when {
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" ->
                    respond(modrinthV2PluginHits())
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/P1" -> respond(
                    """{"id":"P1","project_types":["mod","plugin"],"slug":"essentialsx","title":"EssentialsX",
                       "summary":"Short summary","description":"# Full description","author":"mdcfe",
                       "downloads":1200,"icon_url":"https://cdn.modrinth.com/icon.webp","categories":["paper","bukkit"],
                       "loaders":["paper","bukkit"],"game_versions":["1.21.1"],"environment":["server_only"],
                       "server_side":"required","client_side":"unsupported","date_modified":"2025-02-01T00:00:00Z"}""",
                )
                request.url.host == "api.modrinth.com" && request.url.encodedPath == "/v3/project/P1/version" -> {
                    assertTrue(
                        request.url.parameters["loaders"].orEmpty().contains("\"paper\""),
                        request.url.parameters["loaders"],
                    )
                    respond(
                        """[${modrinthVersionJson("essentials-1", "1.0.0", "2025-01-01T00:00:00Z", loaders = listOf("paper"), sha512 = sha)}]""",
                    )
                }
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = client.search("essentials", "plugin", "1.21.1", "paper", providerId = "mcim").first()
            assertEquals("modrinth", listItem.providerId)
            assertEquals("plugin", listItem.type)

            // mcim 仅约束搜索；详情/版本/解析走既有 canonical Modrinth 链路（官方 v3 优先）。
            val detail = client.detail(listItem)
            assertEquals("modrinth", detail.providerId)
            assertEquals("plugin", detail.type, "列表分类 plugin 不能详情覆盖为 mod")
            assertEquals("EssentialsX", detail.name)
            assertEquals("# Full description", detail.description)
            assertTrue(paths.contains("api.modrinth.com/v3/project/P1"), paths.toString())

            val result = client.resolve(
                listOf(ResourceCartEntry(listItem, placeholderVersion(), "modrinth")), "1.21.1", "paper",
            )
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            val entry = result.entries.single()
            assertEquals("modrinth", entry.providerId)
            assertEquals("essentials-1", entry.version.id)
            assertTrue(paths.contains("api.modrinth.com/v3/project/P1/version"), paths.toString())
            assertTrue(hosts.none { it == "api.curseforge.com" || it == "api.mslmc.cn" }, hosts.toString())
        } finally {
            client.close()
            http.close()
        }
    }

    @Test
    fun mcimCurseForgeSearchProjectReusesCanonicalMirrorDetailAndResolve() = runResourceHttpTest {
        val sha1 = "b".repeat(40)
        val requests = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            val key = "${request.url.host}${request.url.encodedPath}"
            requests += key
            when {
                request.url.host == "api.mslmc.cn" -> respond("""{"code":200,"data":"$FAKE_CF_TOKEN_BASE64"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/modrinth/v2/search" ->
                    respond("""{"hits":[]}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/search" ->
                    respond(curseForgeSearchBody())
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31" -> respond(
                    """{"data":{"id":31,"classId":6,"name":"Example mod","slug":"example-mod","summary":"English summary",
                       "downloadCount":50,"authors":[{"name":"Alice"}],"dateModified":"2025-02-02T00:00:00Z",
                       "latestFilesIndexes":[{"gameVersion":"1.21.4","modLoader":6}],
                       "latestFiles":[{"gameVersions":["1.21.4","NeoForge","Server"]}]}}""",
                )
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31/description" ->
                    respond("""{"data":"<p>Mirror description</p>"}""")
                request.url.host == "mod.mcimirror.top" && request.url.encodedPath == "/curseforge/v1/mods/31/files" -> respond(
                    """{"data":[{"id":1001,"displayName":"Mod 1.0","fileName":"mod-1.0.jar",
                       "downloadUrl":"https://edge.forgecdn.net/files/1/1/mod-1.0.jar","fileLength":100,"isAvailable":true,
                       "gameVersions":["1.21.4","NeoForge","Server"],"hashes":[{"algo":1,"value":"$sha1"}],
                       "dependencies":[],"fileDate":"2025-01-02T03:04:05Z","releaseType":1}],
                       "pagination":{"resultCount":1,"totalCount":1}}""",
                )
                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        })
        val client = ResourceCenterV2Client(http, NoopResourceSummaryTranslator)
        try {
            val listItem = client.search("rail line", "mod", "1.21.4", "neoforge", providerId = "mcim")
                .first { it.id == "31" }
            assertEquals("curseforge", listItem.providerId)

            // 规范化后的 curseforge 项目复用既有 CurseForge 链路：镜像优先（含公共令牌），不访问官方。
            val detail = client.detail(listItem)
            assertEquals("curseforge", detail.providerId)
            assertEquals("mod", detail.type)
            assertEquals("Example mod", detail.name)
            assertEquals("<p>Mirror description</p>", detail.description)

            val result = client.resolve(
                listOf(ResourceCartEntry(listItem, placeholderVersion(), "curseforge")), "1.21.4", "neoforge",
            )
            assertFalse(result.blocked, result.issues.joinToString { it.message })
            val entry = result.entries.single()
            assertEquals("curseforge", entry.providerId)
            assertEquals("1001", entry.version.id)
            assertEquals("mod-1.0.jar", entry.version.files.single().filename)
            assertTrue(requests.contains("mod.mcimirror.top/curseforge/v1/mods/31"), requests.toString())
            assertTrue(requests.contains("mod.mcimirror.top/curseforge/v1/mods/31/files"), requests.toString())
            assertFalse(
                requests.any { it.startsWith("api.curseforge.com") || it.startsWith("api.modrinth.com") },
                requests.toString(),
            )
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

private fun mcimModrinthV2ModHits(): String = """
    {"hits":[
      {"project_id":"M1","project_type":"mod","slug":"mirror-mod","title":"Mirror Mod",
       "description":"Mirror summary","author":"Mirror Author","downloads":500,
       "icon_url":"https://cdn.example/mirror-mod.png","categories":["neoforge","optimization"],
       "versions":["1.21.4"],"environment":["client_and_server"],"client_side":"required","server_side":"required"},
      {"project_id":"M2","project_type":"mod","slug":"client-only-mirror","title":"Client Only Mirror",
       "description":"Client","author":"ClientAuthor","downloads":10,"categories":["neoforge"],
       "versions":["1.21.4"],"environment":["client_only"],"client_side":"required","server_side":"unsupported"},
      {"project_id":"M3","project_type":"mod","slug":"example-mod","title":"Example Mod on Mirror",
       "description":"Duplicate of CF slug","author":"Mirror Author","downloads":20,"categories":["neoforge"],
       "versions":["1.21.4"]},
      {"project_id":"M4","project_type":"mod","slug":"old-mirror","title":"Old Mirror Mod",
       "description":"Old","author":"Old","downloads":5,"categories":["neoforge"],"versions":["1.20.1"]},
      {"project_id":"M5","project_type":"mod","slug":"fabric-mirror","title":"Fabric Mirror Mod",
       "description":"Fabric","author":"Fabric","downloads":5,"categories":["fabric"],"versions":["1.21.4"]}
    ],"total_hits":5}
""".trimIndent()

private fun mcimModrinthV2ModpackHits(): String = """
    {"hits":[
      {"project_id":"MP1","project_type":"modpack","slug":"mirror-pack","title":"Mirror Pack",
       "description":"Pack summary","author":"PackAuthor","downloads":77,
       "categories":["fabric","optimization"],"versions":["1.21.1"],"environment":["client_and_server"]},
      {"project_id":"MP2","project_type":"modpack","slug":"old-pack","title":"Old Pack",
       "description":"Old","author":"Old","downloads":2,"categories":["fabric"],"versions":["1.20.1"]}
    ],"total_hits":2}
""".trimIndent()

private fun mcimModrinthV2DatapackHits(): String = """
    {"hits":[
      {"project_id":"D1","project_type":"datapack","slug":"mirror-datapack","title":"Mirror Datapack",
       "description":"Data summary","author":"DataAuthor","downloads":33,
       "categories":["datapack"],"versions":["1.21.1"],"environment":["server_only"]}
    ],"total_hits":1}
""".trimIndent()
