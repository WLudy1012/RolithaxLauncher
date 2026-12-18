package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class ModrinthMirrorProviderTest {
    @Test
    fun mirrorFallbackParsesV2PluginSearchAndSlug(): Unit = runBlocking {
        MockWebServer().use { primary ->
            MockWebServer().use { mirror ->
                primary.enqueue(MockResponse().setResponseCode(503))
                mirror.enqueue(MockResponse().setBody("""
                    {"hits":[{"project_id":"hXiIvTyT","project_type":"mod","all_project_types":["plugin"],
                    "slug":"essentialsx","title":"EssentialsX","description":"Essential plugin suite",
                    "author":"mdcfe","downloads":1000,"icon_url":"https://cdn.modrinth.com/icon.webp",
                    "categories":["bukkit","paper","economy"],"versions":["1.21.1"],
                    "environment":["unknown"],"client_side":"unsupported","server_side":"required"}],
                    "total_hits":3}
                """.trimIndent()))
                val provider = ModrinthResourceProvider(api(primary), api(mirror))
                val filter = ResourceFilter("plugin", "essentials", "1.21.1", "paper", serverOnly = true, providerId = "modrinth")
                val page = provider.search(filter, 20, 0, null)
                assertEquals(1, page.projects.size)
                val project = page.projects.single()
                assertEquals("plugin", project.type)
                assertEquals("modrinth", project.providerId)
                assertEquals("essentialsx", project.slug)
                assertTrue("paper" in project.loaders)
                assertTrue("1.21.1" in project.gameVersions)
                assertEquals(3, page.totalHits)
                primary.takeRequest()
                val mirrorRequest = mirror.takeRequest()
                assertEquals("/search", mirrorRequest.requestUrl?.encodedPath)
                assertNotNull(mirrorRequest.requestUrl?.queryParameter("facets"))
            }
        }
    }

    @Test
    fun mirrorFallbackParsesV2ModpackVersions(): Unit = runBlocking {
        MockWebServer().use { primary ->
            MockWebServer().use { mirror ->
                primary.enqueue(MockResponse().setResponseCode(500))
                mirror.enqueue(MockResponse().setBody("""[
                    {"id":"pack-1","name":"Pack 1","version_number":"1.0","version_type":"release",
                     "date_published":"2026-01-01T00:00:00Z","game_versions":["1.21"],"loaders":["fabric"],
                     "dependencies":[],
                     "files":[{"filename":"pack.mrpack","url":"https://cdn.modrinth.com/data/pack/pack.mrpack",
                       "hashes":{"sha512":"${"a".repeat(128)}"},"size":10,"primary":true}]}
                ]""".trimIndent()))
                val provider = ModrinthResourceProvider(api(primary), api(mirror))
                val filter = ResourceFilter("modpack", gameVersion = "1.21", loader = "fabric")
                val versions = provider.versions("1KVo5zza", filter)
                assertEquals(listOf("pack-1"), versions.map { it.id })
                assertEquals(listOf("fabric"), versions.single().loaders)
                assertEquals("release", versions.single().releaseType)
                assertEquals("2026-01-01T00:00:00Z", versions.single().publishedAt)
                primary.takeRequest()
                mirror.takeRequest()
                Unit
            }
        }
    }

    @Test
    fun detailAndVersionLookupAlsoFallBackToMirrorWithDescription(): Unit = runBlocking {
        MockWebServer().use { primary ->
            MockWebServer().use { mirror ->
                primary.enqueue(MockResponse().setResponseCode(503))
                mirror.enqueue(MockResponse().setBody("""
                    {"id":"AANobbMI","project_type":"mod","all_project_types":["mod"],"slug":"sodium",
                     "title":"Sodium","description":"Fast renderer","body":"# Sodium\n\nDetails here",
                     "author":"jellysquid3","downloads":42,"icon_url":"https://cdn.modrinth.com/sodium.webp",
                     "categories":["fabric","optimization"],"versions":["1.21.1"],
                     "environment":["client_and_server"],"server_side":"required","client_side":"required"}
                """.trimIndent()))
                primary.enqueue(MockResponse().setResponseCode(503))
                mirror.enqueue(MockResponse().setBody("""{"project_id":"AANobbMI"}"""))
                val provider = ModrinthResourceProvider(api(primary), api(mirror))
                val project = requireNotNull(provider.project("AANobbMI"))
                assertEquals("sodium", project.slug)
                assertEquals("modrinth", project.providerId)
                assertTrue(project.description.orEmpty().contains("Details here"))
                assertEquals("AANobbMI", provider.projectIdForVersion("v1"))
            }
        }
    }

    @Test
    fun translatedSummaryIsMergedWithoutHidingOriginalErrors(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""
                {"hits":[{"project_id":"P1","project_types":["mod"],"slug":"sodium","title":"Sodium",
                 "summary":"Fast renderer","author":"a","downloads":1,"categories":["fabric"],
                 "versions":["1.21.1"],"environment":["client_and_server"]}]}
            """.trimIndent()))
            val translator = object : ResourceTranslator {
                override suspend fun translateModrinth(ids: List<String>): Map<String, String> = mapOf("P1" to "高性能渲染器")
            }
            val provider = ModrinthResourceProvider(api(server), translator = translator)
            val page = provider.search(ResourceFilter("mod", gameVersion = "1.21.1", loader = "fabric"), 20, 0, null)
            assertEquals("高性能渲染器", page.projects.single().summary)
        }
    }

    @Test
    fun v3ProjectUsesDescriptionAsLongTextAndSummaryAsShortText(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""
                {"id":"P7dR8mSH","project_types":["mod"],"slug":"fabric-api","title":"Fabric API",
                 "summary":"Lightweight API for Fabric mods","description":"Long markdown body for Fabric API",
                 "author":"modmuss50","downloads":300000000,"categories":["fabric"],
                 "game_versions":["1.21.1"],"loaders":["fabric"],"environment":["unknown"]}
            """.trimIndent()))
            val provider = ModrinthResourceProvider(api(server))
            val project = requireNotNull(provider.project("P7dR8mSH"))
            assertEquals("Lightweight API for Fabric mods", project.summary)
            assertTrue(project.description.orEmpty().contains("Long markdown body"))
        }
    }

    @Test
    fun mixedModPluginProjectDetailInfersPluginTypeFromPluginLoaders(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""
                {"id":"hXiIvTyT","project_types":["mod","plugin"],"slug":"worldedit","title":"WorldEdit",
                 "summary":"In-game map editor","description":"Long body","author":"enginehub","downloads":100,
                 "loaders":["bukkit","paper","spigot"],"game_versions":["1.21.1"],
                 "environment":["server_only"],"server_side":"required","client_side":"unsupported"}
            """.trimIndent()))
            val provider = ModrinthResourceProvider(api(server))
            val project = requireNotNull(provider.project("hXiIvTyT"))
            assertEquals("plugin", project.type)
            assertEquals("worldedit", project.slug)
        }
    }

    @Test
    fun mixedModPluginProjectWithBothLoaderKindsUsesTypeHintFromCaller(): Unit = runBlocking {
        MockWebServer().use { server ->
            val body = """
                {"id":"NpvuJQoq","project_types":["mod","plugin"],"slug":"viabackwards","title":"ViaBackwards",
                 "summary":"Compatibility layer","description":"Long body","author":"ViaVersion","downloads":100,
                 "loaders":["fabric","paper","velocity"],"game_versions":["1.21.1"],
                 "environment":["server_only"],"server_side":"required","client_side":"unsupported"}
            """.trimIndent()
            server.enqueue(MockResponse().setBody(body))
            server.enqueue(MockResponse().setBody(body))
            val provider = ModrinthResourceProvider(api(server))
            assertEquals("plugin", requireNotNull(provider.project("NpvuJQoq", "plugin")).type)
            assertEquals("mod", requireNotNull(provider.project("NpvuJQoq")).type)
        }
    }

    private fun api(server: MockWebServer): ModrinthApi = Retrofit.Builder()
        .baseUrl(server.url("/"))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(ModrinthApi::class.java)
}
