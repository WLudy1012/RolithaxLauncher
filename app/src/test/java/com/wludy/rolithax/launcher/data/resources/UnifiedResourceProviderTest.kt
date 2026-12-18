package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedResourceProviderTest {
    @Test
    fun mergesProvidersInterleavesAndDeduplicatesBySlug(): Unit = runBlocking {
        val modrinth = FakeProvider(
            "modrinth",
            listOf(
                project("AANobbMI", "Sodium", "sodium", "modrinth", downloads = 100),
                project("YL57xq9U", "Iris Shaders", "iris", "modrinth", downloads = 80),
            ),
        )
        val curseforge = FakeProvider(
            "curseforge",
            listOf(
                project("394468", "Sodium", "sodium", "curseforge", downloads = 999),
                project("238222", "JEI", "jei", "curseforge", downloads = 500),
            ),
        )
        val provider = UnifiedResourceProvider(listOf(modrinth, curseforge))
        val page = provider.search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        assertEquals(listOf("Sodium", "Iris Shaders", "JEI"), page.projects.map { it.name })
        assertEquals(listOf("modrinth", "modrinth", "curseforge"), page.projects.map { it.providerId })
        assertEquals(3, page.totalHits)
        assertEquals(30, modrinth.lastLimit)
        assertEquals(30, curseforge.lastLimit)
    }

    @Test
    fun pluginSearchOnlyQueriesModrinthAndCurseForgeNeverReceivesLoaderOnlyAmbiguity(): Unit = runBlocking {
        val modrinth = FakeProvider(
            "modrinth",
            listOf(project("P1", "EssentialsX", "essentialsx", "modrinth", type = "plugin")),
        )
        val curseforge = FakeProvider("curseforge", emptyList())
        val provider = UnifiedResourceProvider(listOf(modrinth, curseforge))
        val filter = ResourceFilter("plugin", gameVersion = "1.21.1", loader = "paper", providerId = ALL_PROVIDERS_ID)
        val page = provider.search(filter, 20, 0, null)
        assertEquals(listOf("EssentialsX"), page.projects.map { it.name })
        assertEquals(0, curseforge.calls)
        assertEquals(1, modrinth.calls)
    }

    @Test
    fun oneBrokenProviderStillReturnsTheOtherAndAllBrokenFailsClosed(): Unit = runBlocking {
        val good = FakeProvider(
            "modrinth",
            listOf(project("P1", "Sodium", "sodium", "modrinth")),
        )
        val broken = FakeProvider("curseforge", emptyList()).apply { failure = IllegalStateException("mirror down") }
        val provider = UnifiedResourceProvider(listOf(good, broken))
        val page = provider.search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        assertEquals(listOf("Sodium"), page.projects.map { it.name })

        val bothBroken = UnifiedResourceProvider(listOf(broken, broken))
        val error = runCatching {
            bothBroken.search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)

        // 一个来源失败、另一个成功但为空：应暴露部分失败，不能误报“没有匹配资源”。
        val empty = FakeProvider("modrinth", emptyList())
        val partial = UnifiedResourceProvider(listOf(empty, broken))
        val partialError = runCatching {
            partial.search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        }.exceptionOrNull()
        assertTrue("应抛出部分来源失败，实际 $partialError", partialError is IllegalStateException)
        assertTrue(partialError?.message, partialError?.message.orEmpty().contains("部分资源来源不可用"))
        assertTrue(partialError?.message, partialError?.message.orEmpty().contains("mirror down"))
    }

    @Test
    fun filteredCrossProviderResultsAreNotCountedAsHits(): Unit = runBlocking {
        val cf = FakeProvider(
            "curseforge",
            listOf(
                project("1", "Fabric Mod", "fabric-mod", "curseforge", loaders = listOf("fabric"), versions = listOf("1.21.1")),
                project("2", "Forge Mod", "forge-mod", "curseforge", loaders = listOf("forge"), versions = listOf("1.21.1")),
            ),
        )
        val provider = UnifiedResourceProvider(listOf(cf))
        val page = provider.search(ResourceFilter("mod", gameVersion = "1.21.1", loader = "fabric", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        assertEquals(listOf("Fabric Mod"), page.projects.map { it.name })
    }

    private fun project(
        id: String,
        name: String,
        slug: String,
        providerId: String,
        type: String = "mod",
        downloads: Long = 1,
        loaders: List<String> = listOf("fabric"),
        versions: List<String> = listOf("1.21.1"),
    ) = ResourceProject(
        id = id,
        name = name,
        summary = "",
        author = "",
        iconUrl = null,
        downloads = downloads,
        updatedAt = "",
        type = type,
        loaders = loaders,
        gameVersions = versions,
        serverCompatible = true,
        providerId = providerId,
        slug = slug,
    )

    private class FakeProvider(
        override val id: String,
        private val items: List<ResourceProject>,
    ) : ResourceProvider {
        var calls = 0
        var lastLimit = -1
        var failure: Throwable? = null
        override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage {
            calls++
            lastLimit = limit
            failure?.let { throw it }
            return ResourceSearchPage(items, items.size, items.size, null)
        }

        override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> = emptyList()
        override suspend fun project(projectId: String): ResourceProject? = null
        override suspend fun projectIdForVersion(versionId: String): String? = null
    }
}
