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
        loaders: List<String> = listOf("fabric"),
    ) = ResourceVersion(
        id = id,
        name = id,
        number = id,
        gameVersions = listOf("1.21.1"),
        loaders = loaders,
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
        private val failKeys: Set<String> = emptySet(),
    ) : ResourceCatalog {
        override suspend fun project(providerId: String, projectId: String): ResourceProject? {
            if ("$providerId:$projectId" in failKeys) error("模拟身份查询失败")
            return projects["$providerId:$projectId"]
        }

        override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> =
            versions["$providerId:${project.id}"].orEmpty()

        override suspend fun projectIdForVersion(providerId: String, versionId: String): String? = null
    }

    private class HintCatalog(
        private val projects: Map<String, ResourceProject>,
        private val versions: Map<String, List<ResourceVersion>>,
    ) : ResourceCatalog {
        override suspend fun project(providerId: String, projectId: String): ResourceProject? =
            projects["$providerId:$projectId"]

        override suspend fun project(providerId: String, projectId: String, typeHint: String?): ResourceProject? {
            val project = projects["$providerId:$projectId"] ?: return null
            val hint = typeHint?.takeIf { it == "mod" || it == "plugin" } ?: return project
            return if (project.type == "mod") project.copy(type = hint) else project
        }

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

    @Test
    fun pluginDependencyWithBothLoaderKindsUsesParentTypeHintAndStaysPlugin(): Unit = runBlocking {
        val app = project("a", "modrinth", "app", "App", type = "plugin")
            .copy(loaders = listOf("paper"), gameVersions = listOf("1.21.1"))
        val dep = project("P1OZGk5p", "modrinth", "viaversion", "ViaVersion", type = "mod")
            .copy(loaders = listOf("fabric", "paper"), gameVersions = listOf("1.21.1"))
        val catalog = HintCatalog(
            projects = mapOf("modrinth:a" to app, "modrinth:P1OZGk5p" to dep),
            versions = mapOf(
                "modrinth:a" to listOf(
                    version("a1", listOf(ResourceDependency("P1OZGk5p", null, "required")), loaders = listOf("paper")),
                ),
                "modrinth:P1OZGk5p" to listOf(version("d1", loaders = listOf("paper"))),
            ),
        )
        val result = ResourceResolver(catalog).resolve(listOf(entry(app, "modrinth")), "1.21.1", "paper")
        assertTrue(result.issues.toString(), !result.blocked)
        assertEquals(listOf("a", "P1OZGk5p"), result.entries.map { it.project.id })
        assertEquals("plugin", result.entries.first { it.project.id == "P1OZGk5p" }.project.type)
    }

    @Test
    fun requiredDependencyIdentityLookupFailureBlocksInsteadOfDuplicatingResource(): Unit = runBlocking {
        val app = project("a", "modrinth", "app", "App")
        val cfRoot = project("999", "curseforge", "other", "Other")
        val dep = project("dep", "modrinth", "lithium", "Lithium")
        val catalog = Catalog(
            projects = mapOf("modrinth:a" to app, "curseforge:999" to cfRoot, "modrinth:dep" to dep),
            versions = mapOf(
                "modrinth:a" to listOf(version("a1", listOf(ResourceDependency("dep", null, "required")))),
                "curseforge:999" to listOf(version("b1", fileName = "other-cf.jar")),
                "modrinth:dep" to listOf(version("d1")),
            ),
            failKeys = setOf("modrinth:dep"),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(app, "modrinth"), entry(cfRoot, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue("身份查询失败时必须阻断", result.blocked)
        assertTrue(result.entries.isEmpty())
        assertTrue(
            result.issues.toString(),
            result.issues.any { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("无法确认") },
        )
    }

    @Test
    fun incompatibleDependencyIdentityLookupFailureBlocksInsteadOfSkippingConflictCheck(): Unit = runBlocking {
        val app = project("a", "modrinth", "app", "App")
        val cfRoot = project("999", "curseforge", "sodium", "Sodium")
        val catalog = Catalog(
            projects = mapOf("modrinth:a" to app, "curseforge:999" to cfRoot),
            versions = mapOf(
                "modrinth:a" to listOf(version("a1", listOf(ResourceDependency("x", null, "incompatible")))),
                "curseforge:999" to listOf(version("b1", fileName = "sodium-cf.jar")),
            ),
            failKeys = setOf("modrinth:x"),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(app, "modrinth"), entry(cfRoot, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue("不兼容身份查询失败时必须阻断", result.blocked)
        assertTrue(result.entries.isEmpty())
        assertTrue(
            result.issues.toString(),
            result.issues.any { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("无法检查") },
        )
    }

    @Test
    fun curseForgeApproximateProjectServerFlagDoesNotShortCircuitFileLevelSelection(): Unit = runBlocking {
        // latestFiles 近似值可能为 false，但旧文件仍带 Server 标签；必须继续按文件级过滤并回溯。
        val project = project("238222", "curseforge", "jei", "Just Enough Items")
            .copy(serverCompatible = false)
        val newestClientOnly = version("v2", fileName = "jei-2.jar")
            .copy(serverCompatible = false, publishedAt = "2026-02-01T00:00:00Z")
        val olderServer = version("v1", fileName = "jei-1.jar")
            .copy(serverCompatible = true, publishedAt = "2026-01-01T00:00:00Z")
        val catalog = Catalog(
            projects = mapOf("curseforge:238222" to project),
            versions = mapOf("curseforge:238222" to listOf(newestClientOnly, olderServer)),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(project, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue(result.issues.toString(), !result.blocked)
        assertEquals("v1", result.entries.single().version.id)
    }

    @Test
    fun datapackWithoutLoaderCannotSilentlyResolveModDependencyAcrossLoaders(): Unit = runBlocking {
        val datapack = project("dp", "modrinth", "pack", "Pack", type = "datapack")
        val lib = project("lib", "modrinth", "lib", "Lib", type = "mod")
        val catalog = Catalog(
            projects = mapOf("modrinth:dp" to datapack, "modrinth:lib" to lib),
            versions = mapOf(
                "modrinth:dp" to listOf(version("dp1", listOf(ResourceDependency("lib", null, "required")))),
                "modrinth:lib" to listOf(version("lib1")),
            ),
        )
        val result = ResourceResolver(catalog).resolve(listOf(entry(datapack, "modrinth")), "1.21.1", "")
        assertTrue("缺少 loader 时不应为数据包的模组依赖任意选择加载器版本", result.blocked)
        assertTrue(result.entries.isEmpty())
        assertTrue(result.issues.toString(), result.issues.toString().contains("加载器"))
    }

    @Test
    fun requiredDependenciesWithSameIdentityQueuedFromTwoProvidersDeduplicateBeforeAssignment(): Unit = runBlocking {
        // 两个来源的根各自声明必需依赖：Modrinth → Modrinth Fabric API，CurseForge → CurseForge Fabric API。
        // 依赖在根全部选定后才分配；不能因为 pending 等价项未去重而出现重复安装或误报文件名冲突。
        val mrApp = project("mrapp", "modrinth", "mr-app", "MR App")
        val cfApp = project("cfapp", "curseforge", "cf-app", "CF App")
        val mrFabric = project("mr-fabric", "modrinth", "fabric-api", "Fabric API")
        val cfFabric = project("306612", "curseforge", "fabric-api", "Fabric API")
        val catalog = Catalog(
            projects = mapOf(
                "modrinth:mrapp" to mrApp,
                "curseforge:cfapp" to cfApp,
                "modrinth:mr-fabric" to mrFabric,
                "curseforge:306612" to cfFabric,
            ),
            versions = mapOf(
                "modrinth:mrapp" to listOf(version("mr-app-1", listOf(ResourceDependency("mr-fabric", null, "required")))),
                "curseforge:cfapp" to listOf(
                    version("cf-app-1", listOf(ResourceDependency("306612", null, "required")), fileName = "cf-app.jar"),
                ),
                "modrinth:mr-fabric" to listOf(version("mr-fabric-1", fileName = "fabric-api.jar")),
                "curseforge:306612" to listOf(version("cf-fabric-1", fileName = "fabric-api.jar")),
            ),
        )
        for (cart in listOf(
            listOf(entry(mrApp, "modrinth"), entry(cfApp, "curseforge")),
            listOf(entry(cfApp, "curseforge"), entry(mrApp, "modrinth")),
        )) {
            val result = ResourceResolver(catalog).resolve(cart, "1.21.1", "fabric")
            assertTrue(result.issues.toString(), !result.blocked)
            val expectedDependency = if (cart.first().providerId == "modrinth") "mr-fabric" else "306612"
            assertEquals(cart.map { it.project.id } + expectedDependency, result.entries.map { it.project.id })
            assertEquals("等价必需依赖只能保留一个条目：${result.entries.map { "${it.providerId}:${it.project.id}" }}", 3, result.entries.size)
            assertEquals(1, result.entries.count { it.project.slug == "fabric-api" })
            assertEquals(1, result.issues.count { it.message.startsWith("已自动加入必需依赖：") })
        }
    }

    @Test
    fun pendingEquivalentDependenciesWithDifferentFilenamesDoNotEnterPlanTwice(): Unit = runBlocking {
        val mrApp = project("mrapp", "modrinth", "mr-app", "MR App")
        val cfApp = project("cfapp", "curseforge", "cf-app", "CF App")
        val mrFabric = project("mr-fabric", "modrinth", "fabric-api", "Fabric API")
        val cfFabric = project("306612", "curseforge", "fabric-api", "Fabric API")
        val catalog = Catalog(
            projects = mapOf(
                "modrinth:mrapp" to mrApp,
                "curseforge:cfapp" to cfApp,
                "modrinth:mr-fabric" to mrFabric,
                "curseforge:306612" to cfFabric,
            ),
            versions = mapOf(
                "modrinth:mrapp" to listOf(version("mr-app-1", listOf(ResourceDependency("mr-fabric", null, "required")))),
                "curseforge:cfapp" to listOf(
                    version("cf-app-1", listOf(ResourceDependency("306612", null, "required")), fileName = "cf-app.jar"),
                ),
                "modrinth:mr-fabric" to listOf(version("mr-fabric-1", fileName = "fabric-api-mr.jar")),
                "curseforge:306612" to listOf(version("cf-fabric-1", fileName = "fabric-api-cf.jar")),
            ),
        )
        val result = ResourceResolver(catalog).resolve(
            listOf(entry(mrApp, "modrinth"), entry(cfApp, "curseforge")),
            "1.21.1",
            "fabric",
        )
        assertTrue(result.issues.toString(), !result.blocked)
        assertEquals(listOf("mrapp", "cfapp", "mr-fabric"), result.entries.map { it.project.id })
        assertEquals(1, result.entries.count { it.project.slug == "fabric-api" })
    }
}
