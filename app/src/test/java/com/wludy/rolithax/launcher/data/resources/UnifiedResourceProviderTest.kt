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

    @Test
    fun allSourcesAggregateOnlyCanonicalProvidersAndExcludeMcim(): Unit = runBlocking {
        val modrinth = FakeProvider(
            "modrinth",
            listOf(project("AANobbMI", "Sodium", "sodium", "modrinth")),
        )
        val curseforge = FakeProvider(
            "curseforge",
            listOf(project("238222", "JEI", "jei", "curseforge")),
        )
        val mcim = FakeProvider(
            "mcim",
            listOf(
                project("AANobbMI", "Sodium", "sodium", "modrinth"),
                project("M1", "Mirror Extra", "mirror-extra", "modrinth"),
            ),
        )
        val provider = UnifiedResourceProvider(listOf(modrinth, curseforge, mcim))
        val page = provider.search(
            ResourceFilter("mod", gameVersion = "1.21.1", loader = "fabric", serverOnly = true, providerId = ALL_PROVIDERS_ID),
            20,
            0,
            null,
        )
        assertEquals(listOf("Sodium", "JEI"), page.projects.map { it.name })
        assertEquals(listOf("modrinth", "curseforge"), page.projects.map { it.providerId })
        assertEquals(2, page.totalHits)
        assertEquals(0, mcim.calls)
        assertEquals(1, modrinth.calls)
        assertEquals(1, curseforge.calls)
        assertEquals("modrinth", modrinth.lastFilter?.providerId)
        assertEquals("curseforge", curseforge.lastFilter?.providerId)
        assertEquals(true, modrinth.lastFilter?.serverOnly)
        assertEquals(false, curseforge.lastFilter?.serverOnly)
    }

    @Test
    fun pluginSearchQueriesOnlyModrinthAndExcludesCurseforgeAndMcim(): Unit = runBlocking {
        val modrinth = FakeProvider(
            "modrinth",
            listOf(project("P1", "EssentialsX", "essentialsx", "modrinth", type = "plugin")),
        )
        val curseforge = FakeProvider("curseforge", emptyList())
        val mcim = FakeProvider("mcim", emptyList())
        val provider = UnifiedResourceProvider(listOf(modrinth, curseforge, mcim))
        val page = provider.search(
            ResourceFilter("plugin", gameVersion = "1.21.1", loader = "paper", providerId = ALL_PROVIDERS_ID),
            20,
            0,
            null,
        )
        assertEquals(listOf("EssentialsX"), page.projects.map { it.name })
        assertEquals(1, modrinth.calls)
        assertEquals(0, curseforge.calls)
        assertEquals(0, mcim.calls)
    }

    @Test
    fun mcimNeverParticipatesInAllAggregationEvenIfPassedIn(): Unit = runBlocking {
        val brokenModrinth = FakeProvider("modrinth", emptyList()).apply { failure = IllegalStateException("modrinth down") }
        val brokenCf = FakeProvider("curseforge", emptyList()).apply { failure = IllegalStateException("cf down") }
        val mcim = FakeProvider("mcim", listOf(project("M1", "Mirror Mod", "mirror-mod", "modrinth")))
        val error = runCatching {
            UnifiedResourceProvider(listOf(brokenModrinth, brokenCf, mcim))
                .search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error?.message.orEmpty().contains("所有资源来源均不可用"))
        assertTrue(error?.message.orEmpty().contains("modrinth down"))
        assertTrue(error?.message.orEmpty().contains("cf down"))
        assertEquals(0, mcim.calls)

        // 只传 MCIM 时也不进入 “all”：不请求 MCIM、返回空页；用户需要 MCIM 时必须显式选择 mcim chip。
        val onlyMcim = FakeProvider("mcim", listOf(project("M2", "Mirror Only", "mirror-only", "modrinth")))
        val page = UnifiedResourceProvider(listOf(onlyMcim))
            .search(ResourceFilter("mod", providerId = ALL_PROVIDERS_ID), 20, 0, null)
        assertTrue(page.projects.isEmpty())
        assertEquals(0, onlyMcim.calls)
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
        var lastFilter: ResourceFilter? = null
        var failure: Throwable? = null
        override suspend fun search(filter: ResourceFilter, limit: Int, offset: Int, etag: String?): ResourceSearchPage {
            calls++
            lastLimit = limit
            lastFilter = filter
            failure?.let { throw it }
            return ResourceSearchPage(items, items.size, items.size, null)
        }

        override suspend fun versions(projectId: String, filter: ResourceFilter): List<ResourceVersion> = emptyList()
        override suspend fun project(projectId: String): ResourceProject? = null
        override suspend fun projectIdForVersion(versionId: String): String? = null
    }
}
