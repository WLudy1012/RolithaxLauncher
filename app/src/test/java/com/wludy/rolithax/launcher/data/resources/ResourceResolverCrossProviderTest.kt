package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceResolverCrossProviderTest {
    private fun project(
        id: String,
        provider: String,
        slug: String,
        name: String = slug,
        type: String = "mod",
    ) = ResourceProject(
        id = id,
        name = name,
        summary = "",
        author = "",
        iconUrl = null,
        downloads = 1,
        updatedAt = "",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = provider,
        slug = slug,
    )

    private fun version(
        id: String,
        dependencies: List<ResourceDependency> = emptyList(),
        fileName: String = "$id.jar",
    ) = ResourceVersion(
        id = id,
        name = id,
        number = id,
        gameVersions = listOf("1.21.1"),
        loaders = listOf("fabric"),
        files = listOf(ResourceFile(fileName, "https://cdn.modrinth.com/data/x/$fileName", "sha512:" + "a".repeat(128), 10, true)),
        dependencies = dependencies,
        serverCompatible = true,
        publishedAt = "2026-01-01T00:00:00Z",
        releaseType = "release",
    )

    private fun entry(project: ResourceProject, provider: String) = ResourceCartEntry(
        project,
        ResourceVersion("__auto__", "", "", emptyList(), emptyList(), emptyList(), emptyList(), false),
        provider,
    )

    private class Catalog(
        private val projects: Map<String, ResourceProject>,
        private val versions: Map<String, List<ResourceVersion>>,
    ) : ResourceCatalog {
        override suspend fun project(providerId: String, projectId: String): ResourceProject? =
            projects["$providerId:$projectId"]

        override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> =
            versions["$providerId:${project.id}"].orEmpty()

        override suspend fun projectIdForVersion(providerId: String, versionId: String): String? = null
    }

    @Test
    fun requiredDependencyEquivalentToExistingOtherProviderRootIsReused(): Unit = runBlocking {
        val app = project("a", "modrinth", "app", "App")
        val lithiumCf = project("999", "curseforge", "lithium", "Lithium")
        val dep = project("dep", "modrinth", "lithium", "Lithium")
        val catalog = Catalog(
            projects = mapOf("modrinth:a" to app, "curseforge:999" to lithiumCf, "modrinth:dep" to dep),
            versions = mapOf(
                "modrinth:a" to listOf(version("a1", listOf(ResourceDependency("dep", null, "required")))),
                "curseforge:999" to listOf(version("b1", fileName = "lithium-cf.jar")),
                "modrinth:dep" to listOf(version("d1")),
            ),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(app, "modrinth"), entry(lithiumCf, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue(result.issues.toString(), !result.blocked)
        assertEquals(listOf("a", "999"), result.entries.map { it.project.id })
        assertEquals(listOf("modrinth", "curseforge"), result.entries.map { it.providerId })
    }

    @Test
    fun incompatibilityResolvesEquivalentOtherProviderProjectBySlug(): Unit = runBlocking {
        val app = project("a", "modrinth", "app", "App")
        val sodiumCf = project("999", "curseforge", "sodium", "Sodium")
        val sodiumMr = project("x", "modrinth", "sodium", "Sodium")
        val catalog = Catalog(
            projects = mapOf("modrinth:a" to app, "curseforge:999" to sodiumCf, "modrinth:x" to sodiumMr),
            versions = mapOf(
                "modrinth:a" to listOf(version("a1", listOf(ResourceDependency("x", null, "incompatible")))),
                "curseforge:999" to listOf(version("b1", fileName = "sodium-cf.jar")),
            ),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(app, "modrinth"), entry(sodiumCf, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue(result.entries.isEmpty())
        assertTrue(result.blocked)
        assertTrue(result.issues.any { it.message.contains("不兼容") && it.message.contains("App") && it.message.contains("Sodium") })
    }
}
