package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.remote.MslServerCoreApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.Closeable

private const val MCIM_PUBLIC_TOKEN = "public-token-abc123"
private const val MCIM_PUBLIC_TOKEN_BASE64 = "cHVibGljLXRva2VuLWFiYzEyMw=="
private const val MCIM_USER_KEY = "user-secret-key"
private const val SHA1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
private const val SHA512 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

class McimResourceProviderTest {
    @Test
    fun modSearchAggregatesBothMcimMirrorsWithoutOfficialApiOrUserKey(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.msl.enqueue(mcimTokenResponse())
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"AANobbMI","project_type":"mod","all_project_types":["mod"],
                     "slug":"sodium","title":"Sodium","description":"Fast renderer","author":"jellysquid3",
                     "downloads":100,"icon_url":"https://cdn.modrinth.com/sodium.webp",
                     "categories":["fabric","optimization"],"versions":["1.21.1"],
                     "environment":["client_and_server"],"client_side":"required","server_side":"required"}],
                     "total_hits":1}
                    """.trimIndent(),
                ),
            )
            cluster.curseForgeMirror.enqueue(mcimJson(mcimCurseForgeSearchBody()))
            var userKeyReads = 0
            val provider = cluster.provider(readUserKey = {
                userKeyReads++
                MCIM_USER_KEY
            })
            val page = provider.search(
                ResourceFilter("mod", "sodium", "1.21.1", "fabric", serverOnly = true, providerId = MCIM_PROVIDER_ID),
                20,
                0,
                null,
            )

            assertEquals(listOf("Sodium", "JEI"), page.projects.map { it.name })
            assertEquals(listOf("modrinth", "curseforge"), page.projects.map { it.providerId })
            assertEquals(listOf("mod", "mod"), page.projects.map { it.type })
            assertEquals(2, page.totalHits)
            assertEquals(2, page.resultCount)
            assertEquals(0, userKeyReads)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)

            val tokenRequest = cluster.msl.takeRequest()
            assertEquals("/v4/software/cf_token", tokenRequest.requestUrl?.encodedPath)

            val modrinthRequest = cluster.modrinthMirror.takeRequest()
            val modrinthUrl = requireNotNull(modrinthRequest.requestUrl)
            assertEquals("/modrinth/v2/search", modrinthUrl.encodedPath)
            assertEquals("sodium", modrinthUrl.queryParameter("query"))
            assertEquals("30", modrinthUrl.queryParameter("limit"))
            assertEquals("0", modrinthUrl.queryParameter("offset"))
            assertTrue(modrinthUrl.queryParameter("facets").orEmpty().contains("project_types:mod"))

            val cfRequest = cluster.curseForgeMirror.takeRequest()
            val cfUrl = requireNotNull(cfRequest.requestUrl)
            assertEquals("/curseforge/v1/mods/search", cfUrl.encodedPath)
            assertEquals("432", cfUrl.queryParameter("gameId"))
            assertEquals("6", cfUrl.queryParameter("classId"))
            assertEquals("sodium", cfUrl.queryParameter("searchFilter"))
            assertEquals("1.21.1", cfUrl.queryParameter("gameVersion"))
            assertEquals("4", cfUrl.queryParameter("modLoaderType"))
            assertEquals("0", cfUrl.queryParameter("index"))
            assertEquals("30", cfUrl.queryParameter("pageSize"))
            assertEquals(listOf(MCIM_PUBLIC_TOKEN), cfRequest.headers.values("x-api-key"))
            assertFalse(cfRequest.headers.values("x-api-key").contains(MCIM_USER_KEY))
            assertEquals(1, cluster.msl.requestCount)
        }
    }

    @Test
    fun pluginModpackAndDatapackSearchOnlyHitModrinthMirror(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"hXiIvTyT","all_project_types":["plugin"],"slug":"essentialsx",
                     "title":"EssentialsX","description":"Essential plugin suite","author":"mdcfe","downloads":1000,
                     "categories":["bukkit","paper"],"versions":["1.21.1"],"environment":["unknown"]}],"total_hits":1}
                    """.trimIndent(),
                ),
            )
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"packID12","project_type":"modpack","slug":"fabulously-optimized",
                     "title":"Fabulously Optimized","description":"Optimization pack","author":"robotkoer","downloads":10,
                     "categories":["fabric"],"versions":["1.21.1"],"environment":["client_only"]}],"total_hits":1}
                    """.trimIndent(),
                ),
            )
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"datapack1","project_type":"datapack","slug":"some-datapack",
                     "title":"Some Datapack","description":"Datapack","author":"a","downloads":10,
                     "categories":[],"versions":["1.21.1"],"environment":["unknown"]}],"total_hits":1}
                    """.trimIndent(),
                ),
            )
            val provider = cluster.provider()

            val plugin = provider.search(
                ResourceFilter("plugin", "essentials", "1.21.1", "paper", serverOnly = true, providerId = MCIM_PROVIDER_ID),
                20,
                0,
                null,
            ).projects.single()
            assertEquals("plugin", plugin.type)
            assertEquals("modrinth", plugin.providerId)
            assertEquals(listOf("bukkit", "paper"), plugin.loaders)

            val modpack = provider.search(
                ResourceFilter("modpack", "optimized", "1.21.1", "fabric", serverOnly = false, providerId = MCIM_PROVIDER_ID),
                20,
                0,
                null,
            ).projects.single()
            assertEquals("modpack", modpack.type)
            assertEquals("modrinth", modpack.providerId)

            val datapack = provider.search(
                ResourceFilter("datapack", "datapack", "1.21.1", "", serverOnly = true, providerId = MCIM_PROVIDER_ID),
                20,
                0,
                null,
            ).projects.single()
            assertEquals("datapack", datapack.type)
            assertEquals("modrinth", datapack.providerId)

            assertEquals(3, cluster.modrinthMirror.requestCount)
            assertEquals(0, cluster.curseForgeMirror.requestCount)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)
            assertEquals(0, cluster.msl.requestCount)
        }
    }

    @Test
    fun modrinthPaginationAndEtagAreForwardedForSingleSourceTypes(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"P1","project_type":"plugin","slug":"one","title":"One","description":"First",
                     "author":"a","downloads":2,"categories":["paper"],"versions":["1.21.1"]}],"total_hits":4}
                    """.trimIndent(),
                ).setHeader("ETag", "etag-from-mirror"),
            )
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"P2","project_type":"plugin","slug":"two","title":"Two","description":"Second",
                     "author":"a","downloads":1,"categories":["paper"],"versions":["1.21.1"]}],"total_hits":4}
                    """.trimIndent(),
                ),
            )
            val provider = cluster.provider()
            val filter = ResourceFilter("plugin", "ess", "1.21.1", "paper", serverOnly = false, providerId = MCIM_PROVIDER_ID)
            val first = provider.search(filter, 1, 0, "etag-client")
            assertEquals("etag-from-mirror", first.etag)
            assertEquals(4, first.totalHits)
            val second = provider.search(filter, 1, 1, null)
            assertEquals(listOf("P2"), second.projects.map { it.id })
            second.let { assertEquals(4, it.totalHits) }

            val firstRequest = cluster.modrinthMirror.takeRequest()
            assertEquals("1", firstRequest.requestUrl?.queryParameter("limit"))
            assertEquals("0", firstRequest.requestUrl?.queryParameter("offset"))
            assertEquals("etag-client", firstRequest.getHeader("If-None-Match"))
            val secondRequest = cluster.modrinthMirror.takeRequest()
            assertEquals("1", secondRequest.requestUrl?.queryParameter("offset"))
            assertNull(secondRequest.getHeader("If-None-Match"))
            assertEquals(0, cluster.curseForgeMirror.requestCount)
        }
    }

    @Test
    fun unsupportedTypeReturnsEmptyWithoutAnyRequest(): Unit = runBlocking {
        McimCluster().use { cluster ->
            val provider = cluster.provider()
            val page = provider.search(ResourceFilter("core", providerId = MCIM_PROVIDER_ID), 20, 0, null)
            assertTrue(page.projects.isEmpty())
            assertTrue(provider.versions("31", ResourceFilter("plugin", providerId = MCIM_PROVIDER_ID)).isEmpty())
            assertEquals(0, cluster.modrinthMirror.requestCount)
            assertEquals(0, cluster.curseForgeMirror.requestCount)
            assertEquals(0, cluster.msl.requestCount)
        }
    }

    @Test
    fun bothMirrorsFailingReportsMcimErrorWithoutLeakingTokenOrCallingOfficial(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.msl.enqueue(mcimTokenResponse())
            cluster.modrinthMirror.enqueue(MockResponse().setResponseCode(503))
            cluster.curseForgeMirror.enqueue(MockResponse().setResponseCode(503))
            var userKeyReads = 0
            val provider = cluster.provider(readUserKey = {
                userKeyReads++
                MCIM_USER_KEY
            })
            val error = runCatching {
                provider.search(ResourceFilter("mod", "sodium", "1.21.1", "fabric", true, MCIM_PROVIDER_ID), 20, 0, null)
            }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("MCIM 国内镜像不可用"))
            assertTrue(message, message.contains("CurseForge 镜像暂时不可用（HTTP 503）"))
            assertFalse(message, message.contains(MCIM_PUBLIC_TOKEN))
            assertFalse(message, message.contains(MCIM_PUBLIC_TOKEN_BASE64))
            assertFalse(message, message.contains(MCIM_USER_KEY))
            assertEquals(0, userKeyReads)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)
            assertEquals(1, cluster.msl.requestCount)
        }
    }

    @Test
    fun publicTokenFailureIsReportedAndNeverFallsBackToOfficialOrUserKey(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.msl.enqueue(mcimJson("""{"code":500,"message":"down","data":null}"""))
            cluster.modrinthMirror.enqueue(mcimJson("""{"hits":[],"total_hits":0}"""))
            var userKeyReads = 0
            val provider = cluster.provider(readUserKey = {
                userKeyReads++
                MCIM_USER_KEY
            })
            val error = runCatching {
                provider.search(ResourceFilter("mod", providerId = MCIM_PROVIDER_ID), 20, 0, null)
            }.exceptionOrNull()
            val message = requireNotNull(error).message.orEmpty()
            assertTrue(message, message.contains("MCIM 国内镜像不可用"))
            assertTrue(message, message.contains("CurseForge 公共令牌获取失败"))
            assertEquals(0, cluster.curseForgeMirror.requestCount)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)
            assertEquals(1, cluster.modrinthMirror.requestCount)
            assertEquals(0, userKeyReads)
        }
    }

    @Test
    fun projectAndVersionsDelegateByCanonicalIdShapeToMirrorsOnly(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.msl.enqueue(mcimTokenResponse())
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"id":"AANobbMI","project_type":"mod","all_project_types":["mod"],"slug":"sodium",
                     "title":"Sodium","description":"Fast renderer","body":"# Sodium\n\nDetails here",
                     "author":"jellysquid3","downloads":42,"icon_url":"https://cdn.modrinth.com/sodium.webp",
                     "categories":["fabric","optimization"],"versions":["1.21.1"],
                     "environment":["client_and_server"],"server_side":"required","client_side":"required"}
                    """.trimIndent(),
                ),
            )
            cluster.curseForgeMirror.enqueue(mcimJson(mcimCurseForgeProjectBody()))
            cluster.curseForgeMirror.enqueue(mcimJson("""{"data":"<p>JEI description</p>"}"""))
            var userKeyReads = 0
            val provider = cluster.provider(readUserKey = {
                userKeyReads++
                MCIM_USER_KEY
            })

            val modrinthProject = requireNotNull(provider.project("AANobbMI", "mod"))
            assertEquals("modrinth", modrinthProject.providerId)
            assertEquals("sodium", modrinthProject.slug)
            assertTrue(modrinthProject.description.orEmpty().contains("Details here"))

            val cfProject = requireNotNull(provider.project("238222", "mod"))
            assertEquals("curseforge", cfProject.providerId)
            assertEquals("jei", cfProject.slug)
            assertEquals("<p>JEI description</p>", cfProject.description)

            assertEquals(1, cluster.modrinthMirror.requestCount)
            assertEquals(2, cluster.curseForgeMirror.requestCount)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)
            assertEquals(0, userKeyReads)

            val modrinthProjectRequest = cluster.modrinthMirror.takeRequest()
            assertEquals("/modrinth/v2/project/AANobbMI", modrinthProjectRequest.requestUrl?.encodedPath)
            val cfProjectRequest = cluster.curseForgeMirror.takeRequest()
            assertEquals("/curseforge/v1/mods/238222", cfProjectRequest.requestUrl?.encodedPath)
            val cfDescriptionRequest = cluster.curseForgeMirror.takeRequest()
            assertEquals("/curseforge/v1/mods/238222/description", cfDescriptionRequest.requestUrl?.encodedPath)
            assertEquals(listOf(MCIM_PUBLIC_TOKEN), cfDescriptionRequest.headers.values("x-api-key"))

            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """[{"id":"ver-1","name":"Sodium 0.6","version_number":"0.6.0","version_type":"release",
                     "date_published":"2026-01-01T00:00:00Z","game_versions":["1.21.1"],"loaders":["fabric"],
                     "dependencies":[],"files":[{"filename":"sodium.jar",
                     "url":"https://cdn.modrinth.com/data/AANobbMI/versions/ver-1/sodium.jar",
                     "hashes":{"sha512":"$SHA512"},"size":10,"primary":true}]}]""".trimIndent(),
                ),
            )
            val modrinthVersions = provider.versions(
                "AANobbMI",
                ResourceFilter("modpack", gameVersion = "1.21.1", loader = "fabric", providerId = MCIM_PROVIDER_ID),
            )
            assertEquals(listOf("ver-1"), modrinthVersions.map { it.id })
            assertEquals("release", modrinthVersions.single().releaseType)

            cluster.curseForgeMirror.enqueue(mcimJson(mcimCurseForgeFilesBody()))
            val cfVersions = provider.versions(
                "238222",
                ResourceFilter("mod", gameVersion = "1.21.1", loader = "fabric", serverOnly = true, providerId = MCIM_PROVIDER_ID),
            )
            assertEquals(listOf("5001"), cfVersions.map { it.id })
            assertEquals("sha1:$SHA1", cfVersions.single().files.single().sha512)
            assertEquals("https://edge.forgecdn.net/files/5/1/jei-1.0.jar", cfVersions.single().files.single().url)
            assertTrue(
                provider.versions("238222", ResourceFilter("plugin", providerId = MCIM_PROVIDER_ID)).isEmpty(),
            )

            // 读取请求记录，确认后续 versions 只打镜像，不访问官方。
            val modrinthVersionsRequest = cluster.modrinthMirror.takeRequest()
            assertEquals("/modrinth/v2/project/AANobbMI/version", modrinthVersionsRequest.requestUrl?.encodedPath)
            val cfFilesRequest = cluster.curseForgeMirror.takeRequest()
            assertEquals("/curseforge/v1/mods/238222/files", cfFilesRequest.requestUrl?.encodedPath)
            assertEquals(0, cluster.curseForgeOfficial.requestCount)
            assertEquals(0, userKeyReads)
        }
    }

    @Test
    fun modrinthOnlyWrapperStillWorksWithoutCurseForgeMirror(): Unit = runBlocking {
        McimCluster().use { cluster ->
            cluster.modrinthMirror.enqueue(
                mcimJson(
                    """
                    {"hits":[{"project_id":"P1","project_type":"mod","slug":"one","title":"One","description":"First",
                     "author":"a","downloads":2,"categories":["fabric"],"versions":["1.21.1"]}],"total_hits":1}
                    """.trimIndent(),
                ),
            )
            val provider = McimResourceProvider(ModrinthResourceProvider(cluster.modrinthApi))
            val page = provider.search(ResourceFilter("mod", providerId = MCIM_PROVIDER_ID), 20, 0, null)
            assertEquals(listOf("P1"), page.projects.map { it.id })
            assertEquals("modrinth", page.projects.single().providerId)
            assertEquals(0, cluster.curseForgeMirror.requestCount)
            assertEquals(0, cluster.msl.requestCount)
        }
    }
}

private fun mcimJson(body: String): MockResponse = MockResponse()
    .setHeader("Content-Type", "application/json")
    .setBody(body)

private fun mcimTokenResponse(raw: String = MCIM_PUBLIC_TOKEN_BASE64, code: Int = 200): MockResponse =
    mcimJson("""{"code":$code,"message":"ok","data":"$raw"}""")

private fun mcimCurseForgeSearchBody(): String = """
    {"data":[
      {"id":238222,"classId":6,"name":"JEI","slug":"jei","summary":"Just Enough Items","downloadCount":500,
       "authors":[{"name":"mezz"}],"dateModified":"2026-01-02T03:04:05Z",
       "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}]}
    ],"pagination":{"resultCount":1,"totalCount":1}}
""".trimIndent()

private fun mcimCurseForgeProjectBody(): String = """
    {"data":{"id":238222,"classId":6,"name":"JEI","slug":"jei","summary":"Just Enough Items","downloadCount":500,
     "authors":[{"name":"mezz"}],"dateModified":"2026-01-02T03:04:05Z",
     "latestFilesIndexes":[{"gameVersion":"1.21.1","modLoader":4}]}}
""".trimIndent()

private fun mcimCurseForgeFilesBody(): String = """
    {"data":[{"id":5001,"displayName":"JEI 1.0","fileName":"jei-1.0.jar",
      "downloadUrl":"https://edge.forgecdn.net/files/5/1/jei-1.0.jar","fileLength":1234,"isAvailable":true,
      "gameVersions":["1.21.1","Fabric","Server"],
      "hashes":[{"algo":1,"value":"$SHA1"}],"dependencies":[],
      "fileDate":"2026-01-01T00:00:00Z","releaseType":1}],
     "pagination":{"resultCount":1,"totalCount":1}}
""".trimIndent()

private class McimCluster : Closeable {
    val msl = MockWebServer()
    val modrinthMirror = MockWebServer()
    val curseForgeOfficial = MockWebServer()
    val curseForgeMirror = MockWebServer()

    val mslApi: MslServerCoreApi = Retrofit.Builder()
        .baseUrl(msl.url("/v4/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(MslServerCoreApi::class.java)

    val modrinthApi: ModrinthApi = Retrofit.Builder()
        .baseUrl(modrinthMirror.url("/modrinth/v2/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(ModrinthApi::class.java)

    private val officialApi: CurseForgeApi = Retrofit.Builder()
        .baseUrl(curseForgeOfficial.url("/curseforge/v1/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(CurseForgeApi::class.java)

    private val mirrorApi: CurseForgeApi = Retrofit.Builder()
        .baseUrl(curseForgeMirror.url("/curseforge/v1/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(CurseForgeApi::class.java)

    fun provider(readUserKey: suspend () -> String? = { null }): McimResourceProvider = McimResourceProvider(
        modrinth = ModrinthResourceProvider(modrinthApi),
        curseforge = CurseForgeResourceProvider(
            api = officialApi,
            mirrorApi = mirrorApi,
            readUserKey = readUserKey,
            publicTokens = CurseForgeTokenSource(fetchRaw = { fetchCurseForgePublicToken(mslApi) }),
            mirrorOnly = true,
        ),
    )

    override fun close() {
        msl.shutdown()
        modrinthMirror.shutdown()
        curseForgeOfficial.shutdown()
        curseForgeMirror.shutdown()
    }
}
