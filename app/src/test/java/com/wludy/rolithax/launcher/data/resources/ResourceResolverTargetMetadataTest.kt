package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceResolverTargetMetadataTest {
    private fun version(gameVersion: String = "1.21.1", loaders: List<String> = listOf("fabric")) = ResourceVersion(
        id = "v1",
        name = "Version 1",
        number = "1.0",
        gameVersions = listOf(gameVersion),
        loaders = loaders,
        files = listOf(ResourceFile("example.jar", "https://cdn.modrinth.com/data/p/v1/example.jar", "sha512:" + "a".repeat(128), 10, true)),
        dependencies = emptyList(),
        serverCompatible = true,
        publishedAt = "2026-01-01T00:00:00Z",
        releaseType = "release",
    )

    private fun project(type: String = "mod") = ResourceProject(
        id = "p",
        name = "Example",
        summary = "",
        author = "",
        iconUrl = null,
        downloads = 1,
        updatedAt = "",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = "modrinth",
        slug = "example",
    )

    private class Catalog(private val project: ResourceProject, private val versions: List<ResourceVersion>) : ResourceCatalog {
        var versionCalls = 0
        override suspend fun project(providerId: String, projectId: String): ResourceProject? = project
        override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> {
            versionCalls++
            return versions
        }

        override suspend fun projectIdForVersion(providerId: String, versionId: String): String? = project.id
    }

    private fun cart(project: ResourceProject) = ResourceCartEntry(
        project,
        ResourceVersion("__auto__", "", "", emptyList(), emptyList(), emptyList(), emptyList(), false),
        "modrinth",
    )

    @Test
    fun blankGameVersionBlocksBeforeAnyCatalogCall() = runBlocking {
        val catalog = Catalog(project(), listOf(version()))
        val result = ResourceResolver(catalog).resolve(listOf(cart(project())), "", "fabric")
        assertTrue(result.entries.isEmpty())
        assertTrue(result.blocked)
        assertTrue(result.issues.any { it.message.contains("Minecraft 版本") })
        assertEquals(0, catalog.versionCalls)
    }

    @Test
    fun blankLoaderBlocksModAndPluginButAllowsDatapack() = runBlocking {
        val modCatalog = Catalog(project(), listOf(version()))
        val modResult = ResourceResolver(modCatalog).resolve(listOf(cart(project())), "1.21.1", "")
        assertTrue(modResult.entries.isEmpty())
        assertTrue(modResult.issues.any { it.message.contains("加载器") })
        assertEquals(0, modCatalog.versionCalls)

        val datapack = project("datapack")
        val datapackVersion = version(loaders = listOf("datapack"))
        val datapackCatalog = Catalog(datapack, listOf(datapackVersion))
        val datapackResult = ResourceResolver(datapackCatalog).resolve(listOf(cart(datapack)), "1.21.1", "")
        assertEquals(listOf("v1"), datapackResult.entries.map { it.version.id })
        assertTrue(!datapackResult.blocked)
    }
}
