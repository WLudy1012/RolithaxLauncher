package com.wludy.rolithax.launcher.data.resources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceResolverTest {
    @Test
    fun newestStableIsPreferredAndIncompatibleVersionsAreExcluded() = runBlocking {
        val catalog = FakeCatalog()
        val root = resourceProject("app", name = "App")
        catalog.putVersions(
            "app",
            resourceVersion("app-release-old", number = "1.0.0", publishedAt = "2024-01-01T00:00:00Z"),
            resourceVersion("app-release-new", number = "2.0.0", publishedAt = "2025-02-03T04:05:06Z"),
            resourceVersion("app-beta-newest", number = "3.0.0-beta", releaseType = "beta", publishedAt = "2026-01-01T00:00:00Z"),
            resourceVersion("app-alpha-newest", number = "4.0.0-alpha", releaseType = "alpha", publishedAt = "2027-01-01T00:00:00Z"),
            resourceVersion("app-wrong-game", number = "9.0.0", gameVersions = listOf("1.20.1"), publishedAt = "2028-01-01T00:00:00Z"),
            resourceVersion("app-wrong-loader", number = "9.1.0", loaders = listOf("forge"), publishedAt = "2028-01-01T00:00:00Z"),
            resourceVersion("app-client-only", number = "9.2.0", serverCompatible = false, publishedAt = "2028-01-01T00:00:00Z"),
            resourceVersion("app-no-metadata", number = "9.3.0", gameVersions = emptyList(), publishedAt = "2028-01-01T00:00:00Z"),
        )
        val placeholder = placeholderVersion()
        val requests = listOf(ResourceCartEntry(root, placeholder, "Modrinth"))
        val snapshot = requests.toList()

        val result = ResourceResolver(catalog).resolve(requests, "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("app-release-new"), result.entries.map { it.version.id })
        val entry = result.entries.single()
        assertEquals(root, entry.project)
        assertEquals("modrinth", entry.providerId)
        assertTrue("解析结果不能复用占位版本", entry.version !== placeholder)
        assertEquals("不能修改输入列表", snapshot, requests)
        assertEquals("不能修改输入条目的占位版本", placeholder, requests.single().version)
        assertTrue(result.messages().any { it.contains("App 自动选择版本 2.0.0（Fabric/1.21.1）") })
        assertTrue(result.issues.none { it.severity == ResourceIssue.Severity.WARNING })

        val call = catalog.versionCalls.single()
        assertEquals("modrinth", call.providerId)
        assertEquals("app", call.project.id)
        assertEquals(
            ResourceFilter(type = "mod", gameVersion = "1.21.1", loader = "Fabric", serverOnly = true, providerId = "modrinth"),
            call.filter,
        )
    }

    @Test
    fun betaIsUsedWithWarningOnlyWhenNoStableReleaseIsAvailable() = runBlocking {
        val catalog = FakeCatalog()
        val root = resourceProject("beta-only", name = "Beta Only")
        catalog.putVersions(
            "beta-only",
            resourceVersion("b-alpha", number = "1.0.0-alpha", releaseType = "ALPHA", publishedAt = "2026-01-01T00:00:00Z"),
            resourceVersion("b-beta", number = "2.0.0-beta", releaseType = "Beta", publishedAt = "2025-01-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(root)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("b-beta"), result.entries.map { it.version.id })
        assertTrue(result.messages().any { it.contains("Beta Only 自动选择版本 2.0.0-beta（Fabric/1.21.1）") })
        val warnings = result.issues.filter { it.severity == ResourceIssue.Severity.WARNING }
        assertTrue(
            "使用 beta 必须给出 WARNING：${result.issues}",
            warnings.any { it.message.contains("没有可用的稳定版") && it.message.contains("beta") && it.message.contains("2.0.0-beta") },
        )
        assertTrue(warnings.single().projectIds.contains("beta-only"))
    }

    @Test
    fun alphaAndUnknownReleaseTypesAreWarned() = runBlocking {
        val catalog = FakeCatalog()
        val alphaOnly = resourceProject("alpha-only", name = "Alpha Only")
        val unknownOnly = resourceProject("unknown-only", name = "Unknown Only")
        catalog.putVersions(
            "alpha-only",
            resourceVersion("a-alpha", number = "1.0.0-alpha", releaseType = "alpha", publishedAt = "2025-01-01T00:00:00Z"),
            resourceVersion("a-unknown", number = "99.0.0", releaseType = "snapshot", publishedAt = "2030-01-01T00:00:00Z"),
        )
        catalog.putVersions(
            "unknown-only",
            resourceVersion("u-v1", number = "1.0.0", releaseType = null),
        )

        val alphaResult = ResourceResolver(catalog).resolve(listOf(cartEntry(alphaOnly)), "1.21.1", "Fabric")
        assertFalse(alphaResult.blocked)
        assertEquals(listOf("a-alpha"), alphaResult.entries.map { it.version.id })
        assertTrue(
            alphaResult.issues.any {
                it.severity == ResourceIssue.Severity.WARNING && it.message.contains("alpha") && it.message.contains("没有可用的稳定版")
            },
        )

        val unknownResult = ResourceResolver(catalog).resolve(listOf(cartEntry(unknownOnly)), "1.21.1", "Fabric")
        assertFalse(unknownResult.blocked)
        assertEquals(listOf("u-v1"), unknownResult.entries.map { it.version.id })
        assertTrue(
            unknownResult.issues.any {
                it.severity == ResourceIssue.Severity.WARNING && it.message.contains("发布类型未知")
            },
        )
    }

    @Test
    fun sameReleaseTimeUsesNaturalVersionNumberAndUnknownTypeSortsLast() = runBlocking {
        val catalog = FakeCatalog()
        val root = resourceProject("tie", name = "Tie")
        catalog.putVersions(
            "tie",
            resourceVersion("r-19", number = "1.9.0", publishedAt = "2025-01-01T00:00:00Z"),
            resourceVersion("r-110", number = "1.10.0", publishedAt = "2025-01-01T00:00:00Z"),
            resourceVersion("r-9-null", number = "9.0.0", publishedAt = null),
            resourceVersion("r-unknown", number = "99.0.0", releaseType = "snapshot", publishedAt = "2030-01-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(root)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals("同发布时间应按版本号自然序优先 1.10.0，未知发布类型排最后", listOf("r-110"), result.entries.map { it.version.id })
    }

    @Test
    fun requiredDependenciesAreAutoAddedRecursivelyInDiscoveryOrder() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val libA = resourceProject("lib-a", name = "Lib A")
        val libB = resourceProject("lib-b", name = "Lib B")
        val core = resourceProject("core", name = "Core")
        val extra = resourceProject("extra", name = "Extra")
        val base = resourceProject("base", name = "Base")
        listOf(libA, libB, core, extra, base).forEach { catalog.putProject(it) }
        catalog.putVersions(
            "app",
            resourceVersion("v-app", number = "1.0.0", dependencies = listOf(required("lib-a"), required("lib-b"))),
        )
        catalog.putVersions("lib-a", resourceVersion("v-lib-a", dependencies = listOf(required("core"))))
        catalog.putVersions("lib-b", resourceVersion("v-lib-b", dependencies = listOf(required("core"), required("extra"))))
        catalog.putVersions("core", resourceVersion("v-core", dependencies = listOf(required("base"))))
        catalog.putVersions("extra", resourceVersion("v-extra"))
        catalog.putVersions("base", resourceVersion("v-base"))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(
            listOf("app", "lib-a", "lib-b", "core", "extra", "base"),
            result.entries.map { it.project.id },
        )
        assertEquals(
            listOf("v-app", "v-lib-a", "v-lib-b", "v-core", "v-extra", "v-base"),
            result.entries.map { it.version.id },
        )
        val autoAdded = result.messages().filter { it.startsWith("已自动加入必需依赖：") }
        assertEquals(
            listOf(
                "已自动加入必需依赖：Lib A",
                "已自动加入必需依赖：Lib B",
                "已自动加入必需依赖：Core",
                "已自动加入必需依赖：Extra",
                "已自动加入必需依赖：Base",
            ),
            autoAdded,
        )
        assertTrue(result.messages().any { it.contains("App 自动选择版本 1.0.0（Fabric/1.21.1）") })
        assertTrue(result.messages().any { it.contains("Core 自动选择版本 v-core（Fabric/1.21.1）") })
        assertEquals(5, catalog.projectCalls.size)
        assertEquals(1, catalog.projectCalls.count { it.projectId == "core" })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "core" })
        assertEquals(6, catalog.versionCalls.size)
    }

    @Test
    fun fixedVersionDependencyIsRespected() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putProject(lib)
        catalog.putVersions(
            "app",
            resourceVersion(
                "v-app",
                dependencies = listOf(required(projectId = "lib", versionId = "lib-v1")),
            ),
        )
        catalog.putVersions(
            "lib",
            resourceVersion("lib-v2", number = "2.0.0", publishedAt = "2025-12-01T00:00:00Z"),
            resourceVersion("lib-v1", number = "1.0.0", publishedAt = "2025-01-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("v-app", "lib-v1"), result.entries.map { it.version.id })
        assertEquals("lib", result.entries[1].project.id)
        assertTrue(result.messages().any { it.contains("Lib 自动选择版本 1.0.0（Fabric/1.21.1）") })
        assertTrue("固定版本不是回退，不应出现回退说明", result.messages().none { it.contains("回退") })
        assertEquals(1, catalog.projectCalls.size)
        assertEquals(1, catalog.versionCalls.count { it.project.id == "lib" })
    }

    @Test
    fun versionIdOnlyDependencyIsResolvedThroughReverseLookupAndCached() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val libA = resourceProject("lib-a", name = "Lib A")
        val libB = resourceProject("lib-b", name = "Lib B")
        val lib = resourceProject("lib", name = "Lib")
        listOf(libA, libB, lib).forEach { catalog.putProject(it) }
        catalog.putVersions(
            "app",
            resourceVersion("v-app", dependencies = listOf(required("lib-a"), required("lib-b"))),
        )
        catalog.putVersions("lib-a", resourceVersion("v-lib-a", dependencies = listOf(required(versionId = "lib-v1"))))
        catalog.putVersions("lib-b", resourceVersion("v-lib-b", dependencies = listOf(required(versionId = "lib-v1"))))
        catalog.putVersions(
            "lib",
            resourceVersion("lib-v2", number = "2.0.0", publishedAt = "2025-12-01T00:00:00Z"),
            resourceVersion("lib-v1", number = "1.0.0", publishedAt = "2025-01-01T00:00:00Z"),
        )
        catalog.putVersionOwner("lib-v1", "lib")

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(
            listOf("app" to "v-app", "lib-a" to "v-lib-a", "lib-b" to "v-lib-b", "lib" to "lib-v1"),
            result.entries.map { it.project.id to it.version.id },
        )
        assertEquals("同一 versionId 的反查应缓存并只调用一次", listOf("modrinth" to "lib-v1"), catalog.reverseCalls)
    }

    @Test
    fun optionalEmbeddedAndUnselectedIncompatibleDependenciesAreIgnored() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val optional = resourceProject("opt", name = "Optional")
        val embedded = resourceProject("emb", name = "Embedded")
        catalog.putProject(optional)
        catalog.putProject(embedded)
        catalog.putVersions("opt", resourceVersion("opt-v1"))
        catalog.putVersions("emb", resourceVersion("emb-v1"))
        catalog.putVersions(
            "app",
            resourceVersion(
                "v-app",
                dependencies = listOf(
                    optional("opt"),
                    optional(versionId = "opt-v1"),
                    embedded("emb"),
                    incompatible("ghost"),
                ),
            ),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("app"), result.entries.map { it.project.id })
        assertTrue(result.messages().none { it.startsWith("已自动加入必需依赖：") })
        assertTrue("optional / embedded 不应触发依赖查询", catalog.projectCalls.isEmpty())
        assertEquals(listOf("app"), catalog.versionCalls.map { it.project.id })
        assertTrue("未选中的不兼容目标不应阻断", result.issues.none { it.severity == ResourceIssue.Severity.BLOCKING })
        assertTrue(catalog.reverseCalls.isEmpty())
    }

    @Test
    fun optionalDependencyDoesNotConstrainExplicitRoot() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putVersions(
            "app",
            resourceVersion("v-app", dependencies = listOf(optional("lib", versionId = "lib-v1"))),
        )
        catalog.putVersions(
            "lib",
            resourceVersion("lib-v2", number = "2.0.0", publishedAt = "2025-12-01T00:00:00Z"),
            resourceVersion("lib-v1", number = "1.0.0", publishedAt = "2025-01-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(
            listOf(cartEntry(app), cartEntry(lib)),
            "1.21.1",
            "Fabric",
        )

        assertFalse(result.blocked)
        assertEquals(listOf("v-app", "lib-v2"), result.entries.map { it.version.id })
        assertEquals(listOf("app", "lib"), result.entries.map { it.project.id })
    }

    @Test
    fun incompatibleDependencyIsCheckedInBothDirections() = runBlocking {
        for (alphaFirst in listOf(true, false)) {
            val catalog = FakeCatalog()
            val alpha = resourceProject("a", name = "Alpha")
            val beta = resourceProject("b", name = "Beta")
            catalog.putVersions("a", resourceVersion("a-v1", dependencies = listOf(incompatible("b"))))
            catalog.putVersions("b", resourceVersion("b-v1"))
            val roots = if (alphaFirst) listOf(cartEntry(alpha), cartEntry(beta)) else listOf(cartEntry(beta), cartEntry(alpha))

            val result = ResourceResolver(catalog).resolve(roots, "1.21.1", "Fabric")

            assertBlocked(result, "Alpha 与 Beta 不兼容")
            val issue = result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("不兼容") }
            assertEquals(setOf("a", "b"), issue.projectIds)
        }
    }

    @Test
    fun incompatibleVersionConstraintOnlyBlocksMatchingVersion() = runBlocking {
        val blockedCatalog = FakeCatalog()
        val alpha = resourceProject("a", name = "Alpha")
        val beta = resourceProject("b", name = "Beta")
        blockedCatalog.putVersions(
            "a",
            resourceVersion("a-v1", dependencies = listOf(incompatible(projectId = "b", versionId = "b-v2"))),
        )
        blockedCatalog.putVersions("b", resourceVersion("b-v2", number = "2.0.0"))

        val blocked = ResourceResolver(blockedCatalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")
        assertBlocked(blocked, "Alpha 与 Beta 不兼容")

        val allowedCatalog = FakeCatalog()
        allowedCatalog.putVersions(
            "a",
            resourceVersion("a-v1", dependencies = listOf(incompatible(projectId = null, versionId = "b-v2"))),
        )
        allowedCatalog.putVersions("b", resourceVersion("b-v1", number = "1.0.0"))
        allowedCatalog.putVersionOwner("b-v2", "b")

        val allowed = ResourceResolver(allowedCatalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")

        assertFalse(allowed.blocked)
        assertEquals(listOf("a-v1", "b-v1"), allowed.entries.map { it.version.id })
        assertEquals(listOf("modrinth" to "b-v2"), allowedCatalog.reverseCalls)
    }

    @Test
    fun backtrackingPicksOlderCompatibleRootVersion() = runBlocking {
        val catalog = FakeCatalog()
        val alpha = resourceProject("a", name = "Alpha")
        val beta = resourceProject("b", name = "Beta")
        catalog.putVersions(
            "a",
            resourceVersion("a-v2", number = "2.0.0", publishedAt = "2025-06-01T00:00:00Z"),
            resourceVersion("a-v1", number = "1.0.0", publishedAt = "2024-06-01T00:00:00Z"),
        )
        catalog.putVersions(
            "b",
            resourceVersion("b-v1", dependencies = listOf(incompatible(projectId = "a", versionId = "a-v2"))),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("a-v1", "b-v1"), result.entries.map { it.version.id })
        assertEquals(listOf("Alpha", "Beta"), result.entries.map { it.project.name })
        assertTrue(result.messages().any { it.contains("Alpha 自动选择版本 1.0.0（Fabric/1.21.1）") })
        assertTrue(
            "回溯成功应说明为何选择旧版本：${result.issues}",
            result.issues.any {
                it.severity == ResourceIssue.Severity.INFO &&
                    it.message.contains("Alpha") &&
                    it.message.contains("回退选择版本 1.0.0")
            },
        )
        assertTrue(result.messages().none { it.contains("自动选择版本 2.0.0") })
        assertEquals("候选版本查询应缓存，回溯不应重复请求版本接口", 1, catalog.versionCalls.count { it.project.id == "a" })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "b" })
    }

    @Test
    fun conflictingFixedVersionConstraintsBlock() = runBlocking {
        val catalog = FakeCatalog()
        val alpha = resourceProject("a", name = "Alpha")
        val beta = resourceProject("b", name = "Beta")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putProject(lib)
        catalog.putVersions(
            "a",
            resourceVersion("a-v1", dependencies = listOf(required(projectId = "lib", versionId = "lib-v1"))),
        )
        catalog.putVersions(
            "b",
            resourceVersion("b-v1", dependencies = listOf(required(projectId = "lib", versionId = "lib-v2"))),
        )
        catalog.putVersions("lib", resourceVersion("lib-v1"), resourceVersion("lib-v2"))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")

        assertBlocked(result, "版本约束冲突", "Lib", "lib-v1", "lib-v2")
        val conflict = result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("版本约束冲突") }
        assertEquals(setOf("a", "b", "lib"), conflict.projectIds)
        assertTrue(conflict.message.contains("Alpha 需要 Lib 的版本 lib-v1"))
        assertTrue(conflict.message.contains("Beta 需要 Lib 的版本 lib-v2"))
    }

    @Test
    fun fixedVersionConflictCanBeResolvedByBacktracking() = runBlocking {
        val catalog = FakeCatalog()
        val alpha = resourceProject("a", name = "Alpha")
        val beta = resourceProject("b", name = "Beta")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putProject(lib)
        catalog.putVersions(
            "a",
            resourceVersion(
                "a-v2",
                number = "2.0.0",
                publishedAt = "2025-06-01T00:00:00Z",
                dependencies = listOf(required(projectId = "lib", versionId = "lib-v1")),
            ),
            resourceVersion(
                "a-v1",
                number = "1.0.0",
                publishedAt = "2024-06-01T00:00:00Z",
                dependencies = listOf(required(projectId = "lib", versionId = "lib-v2")),
            ),
        )
        catalog.putVersions(
            "b",
            resourceVersion("b-v1", dependencies = listOf(required(projectId = "lib", versionId = "lib-v2"))),
        )
        catalog.putVersions(
            "lib",
            resourceVersion("lib-v2", number = "2.0.0", publishedAt = "2025-01-01T00:00:00Z"),
            resourceVersion("lib-v1", number = "1.0.0", publishedAt = "2024-01-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(
            listOf("a" to "a-v1", "b" to "b-v1", "lib" to "lib-v2"),
            result.entries.map { it.project.id to it.version.id },
        )
        assertTrue(result.messages().any { it.contains("Alpha") && it.contains("回退选择版本 1.0.0") })
        assertEquals("回溯后复用依赖查询缓存", 1, catalog.projectCalls.count { it.projectId == "lib" })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "lib" })
    }

    @Test
    fun noCompatibleServerVersionBlocks() = runBlocking {
        val catalog = FakeCatalog()
        val legacy = resourceProject("legacy", name = "Legacy")
        catalog.putVersions(
            "legacy",
            resourceVersion("legacy-v1", gameVersions = listOf("1.20.1")),
            resourceVersion("legacy-v2", loaders = listOf("forge")),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(legacy)), "1.21.1", "Fabric")

        assertBlocked(result, "Legacy 没有兼容 Minecraft 1.21.1 / Fabric 服务端版本")
        val issue = result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }
        assertEquals(setOf("legacy"), issue.projectIds)
        assertEquals(1, catalog.versionCalls.size)
    }

    @Test
    fun clientOnlyProjectIsExcludedEvenIfVersionClaimsServerCompatible() = runBlocking {
        val catalog = FakeCatalog()
        val clientOnly = resourceProject("client", name = "Client Only", serverCompatible = false)
        catalog.putVersions("client", resourceVersion("client-v1", serverCompatible = true))

        val rootResult = ResourceResolver(catalog).resolve(listOf(cartEntry(clientOnly)), "1.21.1", "Fabric")

        assertBlocked(rootResult, "Client Only 不支持服务端安装")
        assertEquals(setOf("client"), rootResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)

        val app = resourceProject("app", name = "App")
        catalog.putProject(clientOnly)
        catalog.putVersions("app", resourceVersion("app-v1", dependencies = listOf(required("client"))))

        val dependencyResult = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertBlocked(dependencyResult, "缺少必需依赖 Client Only：该资源不支持服务端安装")
        assertEquals(
            setOf("app", "client"),
            dependencyResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds,
        )
    }

    @Test
    fun duplicateRootsWithSameProviderAreDedupedSilently() = runBlocking {
        val catalog = FakeCatalog()
        val root = resourceProject("dupe", name = "Dupe")
        catalog.putVersions(
            "dupe",
            resourceVersion("dupe-v1", publishedAt = "2025-01-01T00:00:00Z"),
            resourceVersion("dupe-v2", publishedAt = "2025-02-01T00:00:00Z"),
        )

        val result = ResourceResolver(catalog).resolve(
            listOf(
                cartEntry(root, "modrinth"),
                cartEntry(root.copy(id = "DUPE"), "Modrinth"),
                cartEntry(root, "modrinth"),
            ),
            "1.21.1",
            "Fabric",
        )

        assertFalse(result.blocked)
        assertEquals(listOf("dupe-v2"), result.entries.map { it.version.id })
        assertEquals(1, result.entries.size)
        assertEquals(1, catalog.versionCalls.size)
        assertTrue(result.messages().none { it.contains("已跳过重复资源") })
    }

    @Test
    fun crossProviderDuplicateSlugOrNormalizedNameIsDedupedWithInfo() = runBlocking {
        val catalog = FakeCatalog()
        val first = resourceProject("first", name = "Sample Mod", slug = "sample-mod")
        val duplicateBySlug = resourceProject("cf-slug", name = "CF Different Name", slug = "sample-mod")
        val duplicateByName = resourceProject("cf-name", name = "  SAMPLE   MOD  ", slug = null)
        val unique = resourceProject("cf-unique", name = "Unique", slug = "unique-mod")
        catalog.putVersions("first", resourceVersion("first-v1"))
        catalog.putVersions("cf-unique", resourceVersion("unique-v1"), providerId = "curseforge")

        val result = ResourceResolver(catalog).resolve(
            listOf(
                cartEntry(first, "modrinth"),
                cartEntry(duplicateBySlug, "curseforge"),
                cartEntry(duplicateByName, "curseforge"),
                cartEntry(unique, "curseforge"),
            ),
            "1.21.1",
            "Fabric",
        )

        assertFalse(result.blocked)
        assertEquals(listOf("first", "cf-unique"), result.entries.map { it.project.id })
        assertEquals(listOf("first-v1", "unique-v1"), result.entries.map { it.version.id })
        assertEquals("被去重的根不应发起版本查询", listOf("first", "cf-unique"), catalog.versionCalls.map { it.project.id })
        val dedupeIssues = result.issues.filter { it.severity == ResourceIssue.Severity.INFO && it.message.contains("已跳过重复资源") }
        assertEquals(2, dedupeIssues.size)
        assertEquals(setOf("first", "cf-slug"), dedupeIssues[0].projectIds)
        assertEquals(setOf("first", "cf-name"), dedupeIssues[1].projectIds)
        assertTrue(dedupeIssues.all { it.message.contains("保留先出现的资源") })
    }

    @Test
    fun cyclicDependenciesTerminateAndReuseAssignedProjects() = runBlocking {
        val catalog = FakeCatalog()
        val a = resourceProject("a", name = "A")
        val b = resourceProject("b", name = "B")
        val c = resourceProject("c", name = "C")
        catalog.putProject(b)
        catalog.putProject(c)
        catalog.putVersions("a", resourceVersion("a-v1", dependencies = listOf(required("b"))))
        catalog.putVersions("b", resourceVersion("b-v1", dependencies = listOf(required("a"), required("c"))))
        catalog.putVersions("c", resourceVersion("c-v1", dependencies = listOf(required("a"), required("b"))))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(a)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("a", "b", "c"), result.entries.map { it.project.id })
        assertEquals(listOf("a-v1", "b-v1", "c-v1"), result.entries.map { it.version.id })
        assertEquals(3, catalog.versionCalls.size)
        assertEquals(1, catalog.projectCalls.count { it.projectId == "b" })
        assertEquals(1, catalog.projectCalls.count { it.projectId == "c" })
        assertEquals(2, result.messages().count { it.startsWith("已自动加入必需依赖：") })
    }

    @Test
    fun missingRequiredDependencyBlocks() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        catalog.putVersions("app", resourceVersion("app-v1", dependencies = listOf(required("ghost"))))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertBlocked(result, "缺少必需依赖 ghost：没有兼容 Minecraft 1.21.1 / Fabric 服务端版本")
        val issue = result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }
        assertEquals(setOf("app", "ghost"), issue.projectIds)
        assertEquals(1, catalog.projectCalls.count { it.projectId == "ghost" })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "ghost" })
    }

    @Test
    fun dependencyAndRootVersionApiFailuresBecomeBlockingIssues() = runBlocking {
        val dependencyCatalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val lib = resourceProject("lib", name = "Lib")
        dependencyCatalog.putProject(lib)
        dependencyCatalog.putVersions("app", resourceVersion("app-v1", dependencies = listOf(required("lib"))))
        dependencyCatalog.failVersions("lib", IllegalStateException("network down"))

        val dependencyResult = ResourceResolver(dependencyCatalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertBlocked(dependencyResult, "缺少必需依赖 Lib：获取版本列表失败（network down）")
        assertEquals(
            setOf("app", "lib"),
            dependencyResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds,
        )

        val rootCatalog = FakeCatalog()
        val broken = resourceProject("broken", name = "Broken")
        rootCatalog.failVersions("broken", IllegalStateException("network down"))

        val rootResult = ResourceResolver(rootCatalog).resolve(listOf(cartEntry(broken)), "1.21.1", "Fabric")

        assertBlocked(rootResult, "获取 Broken 的版本列表失败（network down）")
        assertEquals(setOf("broken"), rootResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)
    }

    @Test
    fun dependencyProjectLookupFailureBecomesBlockingIssue() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        catalog.putVersions("app", resourceVersion("app-v1", dependencies = listOf(required("lib"))))
        catalog.failProject("lib", IllegalStateException("project boom"))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertBlocked(result, "缺少必需依赖 lib：无法获取项目信息（project boom）")
        assertEquals(setOf("app", "lib"), result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)
        assertTrue("项目信息获取失败后不应继续请求版本接口", catalog.versionCalls.none { it.project.id == "lib" })
    }

    @Test
    fun unrecognizedRequiredDependenciesBlock() = runBlocking {
        val catalog = FakeCatalog()
        val noIds = resourceProject("no-ids", name = "No Ids")
        val missingReverse = resourceProject("missing-reverse", name = "Missing Reverse")
        val failedReverse = resourceProject("failed-reverse", name = "Failed Reverse")
        catalog.putVersions(
            "no-ids",
            resourceVersion("no-ids-v1", dependencies = listOf(required(projectId = null, versionId = null))),
        )
        catalog.putVersions(
            "missing-reverse",
            resourceVersion("missing-reverse-v1", dependencies = listOf(required(versionId = "missing-v"))),
        )
        catalog.putVersions(
            "failed-reverse",
            resourceVersion("failed-reverse-v1", dependencies = listOf(required(versionId = "err-v"))),
        )
        catalog.failVersionLookup("err-v", IllegalStateException("lookup boom"))

        val noIdsResult = ResourceResolver(catalog).resolve(listOf(cartEntry(noIds)), "1.21.1", "Fabric")
        assertBlocked(noIdsResult, "缺少必需依赖", "无法识别的必需依赖", "未提供项目 ID 或版本 ID")
        assertEquals(setOf("no-ids"), noIdsResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)

        val missingResult = ResourceResolver(catalog).resolve(listOf(cartEntry(missingReverse)), "1.21.1", "Fabric")
        assertBlocked(missingResult, "无法识别的必需依赖", "missing-v", "反查所属项目")
        assertEquals(setOf("missing-reverse"), missingResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)
        assertEquals(listOf("modrinth" to "missing-v"), catalog.reverseCalls)

        val failedResult = ResourceResolver(catalog).resolve(listOf(cartEntry(failedReverse)), "1.21.1", "Fabric")
        assertBlocked(failedResult, "缺少必需依赖", "err-v", "无法反查所属项目", "lookup boom")
        assertEquals(setOf("failed-reverse"), failedResult.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)
    }

    @Test
    fun filenameConflictBlocksWhenNoAlternativeExists() = runBlocking {
        val catalog = FakeCatalog()
        val alpha = resourceProject("a", name = "Alpha")
        val beta = resourceProject("b", name = "Beta")
        catalog.putVersions("a", resourceVersion("a-v1", files = listOf(resourceFile("Foo.jar"))))
        catalog.putVersions("b", resourceVersion("b-v1", files = listOf(resourceFile("foo.JAR"))))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(alpha), cartEntry(beta)), "1.21.1", "Fabric")

        assertBlocked(result, "多个资源将写入同一文件：mods/foo.jar")
        val issue = result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }
        assertEquals(setOf("a", "b"), issue.projectIds)
        assertTrue(issue.message.contains("Alpha") && issue.message.contains("Beta"))
    }

    @Test
    fun dependencyFilenameConflictTriggersRootBacktracking() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val beta = resourceProject("b", name = "Beta")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putProject(lib)
        catalog.putVersions(
            "app",
            resourceVersion(
                "app-v2",
                number = "2.0.0",
                publishedAt = "2026-01-01T00:00:00Z",
                files = listOf(resourceFile("app-v2.jar")),
                dependencies = listOf(required("lib")),
            ),
            resourceVersion(
                "app-v1",
                number = "1.0.0",
                publishedAt = "2025-01-01T00:00:00Z",
                files = listOf(resourceFile("app-v1.jar")),
            ),
        )
        catalog.putVersions("b", resourceVersion("b-v1", files = listOf(resourceFile("shared.jar"))))
        catalog.putVersions("lib", resourceVersion("lib-v1", files = listOf(resourceFile("SHARED.jar"))))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app), cartEntry(beta)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(
            listOf("app" to "app-v1", "b" to "b-v1"),
            result.entries.map { it.project.id to it.version.id },
        )
        assertTrue(result.messages().any { it.contains("App") && it.contains("回退选择版本 1.0.0") })
        assertTrue("成功后不应保留失败冲突原因", result.messages().none { it.contains("多个资源将写入同一文件") })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "app" })
        assertEquals(1, catalog.versionCalls.count { it.project.id == "lib" })
    }

    @Test
    fun dependencyCandidateBacktracksOnFilenameConflict() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        val beta = resourceProject("b", name = "Beta")
        val lib = resourceProject("lib", name = "Lib")
        catalog.putProject(lib)
        catalog.putVersions("app", resourceVersion("app-v1", dependencies = listOf(required("lib"))))
        catalog.putVersions("b", resourceVersion("b-v1", files = listOf(resourceFile("shared.jar"))))
        catalog.putVersions(
            "lib",
            resourceVersion(
                "lib-v2",
                number = "2.0.0",
                publishedAt = "2026-01-01T00:00:00Z",
                files = listOf(resourceFile("shared.jar")),
            ),
            resourceVersion(
                "lib-v1",
                number = "1.0.0",
                publishedAt = "2025-01-01T00:00:00Z",
                files = listOf(resourceFile("lib-v1.jar")),
            ),
        )

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(app), cartEntry(beta)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(
            listOf("app" to "app-v1", "b" to "b-v1", "lib" to "lib-v1"),
            result.entries.map { it.project.id to it.version.id },
        )
        assertTrue(
            result.issues.any {
                it.severity == ResourceIssue.Severity.INFO && it.message.contains("Lib") && it.message.contains("回退选择版本 1.0.0")
            },
        )
        assertEquals(1, catalog.versionCalls.count { it.project.id == "lib" })
    }

    @Test
    fun filenameConflictIsScopedByTypeAndOnlyComparesPrimaryFile() = runBlocking {
        val catalog = FakeCatalog()
        val modA = resourceProject("mod-a", name = "Mod A", type = "mod")
        val pluginB = resourceProject("plugin-b", name = "Plugin B", type = "plugin")
        val modC = resourceProject("mod-c", name = "Mod C", type = "mod")
        val modD = resourceProject("mod-d", name = "Mod D", type = "mod")
        catalog.putVersions("mod-a", resourceVersion("mod-a-v1", files = listOf(resourceFile("same.jar"))))
        catalog.putVersions("plugin-b", resourceVersion("plugin-b-v1", files = listOf(resourceFile("same.jar"))))
        catalog.putVersions(
            "mod-c",
            resourceVersion("mod-c-v1", files = listOf(resourceFile("c.jar"), resourceFile("shared.jar", primary = false))),
        )
        catalog.putVersions(
            "mod-d",
            resourceVersion("mod-d-v1", files = listOf(resourceFile("d.jar"), resourceFile("shared.jar", primary = false))),
        )

        val result = ResourceResolver(catalog).resolve(
            listOf(cartEntry(modA), cartEntry(pluginB), cartEntry(modC), cartEntry(modD)),
            "1.21.1",
            "Fabric",
        )

        assertFalse(result.blocked)
        assertEquals(listOf("mod-a", "plugin-b", "mod-c", "mod-d"), result.entries.map { it.project.id })
    }

    @Test
    fun maxProjectLimitBlocksSafely() = runBlocking {
        val catalog = FakeCatalog()
        val a = resourceProject("a", name = "A")
        val b = resourceProject("b", name = "B")
        val c = resourceProject("c", name = "C")
        catalog.putProject(b)
        catalog.putProject(c)
        catalog.putVersions("a", resourceVersion("a-v1", dependencies = listOf(required("b"))))
        catalog.putVersions("b", resourceVersion("b-v1", dependencies = listOf(required("c"))))
        catalog.putVersions("c", resourceVersion("c-v1"))

        val result = ResourceResolver(catalog, maxProjects = 2).resolve(listOf(cartEntry(a)), "1.21.1", "Fabric")

        assertBlocked(result, "依赖数量超过安全上限（2）")
        assertTrue(result.issues.filter { it.severity == ResourceIssue.Severity.BLOCKING }.all { it.projectIds.isNotEmpty() })
        assertTrue(catalog.versionCalls.none { it.project.id == "c" })
    }

    @Test
    fun maxStepLimitBlocksSafely() = runBlocking {
        val catalog = FakeCatalog()
        val app = resourceProject("app", name = "App")
        catalog.putVersions(
            "app",
            resourceVersion(
                "app-v3",
                number = "3.0.0",
                publishedAt = "2027-01-01T00:00:00Z",
                dependencies = listOf(required("ghost-3")),
            ),
            resourceVersion(
                "app-v2",
                number = "2.0.0",
                publishedAt = "2026-01-01T00:00:00Z",
                dependencies = listOf(required("ghost-2")),
            ),
            resourceVersion(
                "app-v1",
                number = "1.0.0",
                publishedAt = "2025-01-01T00:00:00Z",
                dependencies = listOf(required("ghost-1")),
            ),
        )

        val result = ResourceResolver(catalog, maxSteps = 2).resolve(listOf(cartEntry(app)), "1.21.1", "Fabric")

        assertBlocked(result, "资源解析尝试次数超过安全上限（2）")
        assertTrue(result.issues.filter { it.severity == ResourceIssue.Severity.BLOCKING }.all { it.projectIds.isNotEmpty() })
        assertTrue("超过步数上限后不应继续尝试后续候选", result.messages().none { it.contains("ghost-1") })
    }

    @Test
    fun rootCountOverLimitBlocksBeforeCatalogCalls() = runBlocking {
        val catalog = FakeCatalog()
        val a = resourceProject("a", name = "A")
        val b = resourceProject("b", name = "B")

        val result = ResourceResolver(catalog, maxProjects = 1).resolve(listOf(cartEntry(a), cartEntry(b)), "1.21.1", "Fabric")

        assertBlocked(result, "资源数量超过安全上限（1）")
        assertEquals(setOf("a", "b"), result.issues.single { it.severity == ResourceIssue.Severity.BLOCKING }.projectIds)
        assertTrue(catalog.versionCalls.isEmpty())
    }

    @Test
    fun dependencyTypePrefersCatalogProjectType() = runBlocking {
        val catalog = FakeCatalog()
        val parent = resourceProject("parent", name = "Parent", type = "mod")
        val lib = resourceProject("lib", name = "Lib", type = "plugin")
        catalog.putProject(lib)
        catalog.putVersions("parent", resourceVersion("parent-v1", dependencies = listOf(required("lib"))))
        catalog.putVersions("lib", resourceVersion("lib-v1", loaders = listOf("fabric")))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(parent)), "1.21.1", "Fabric")

        assertFalse(result.blocked)
        assertEquals(listOf("parent", "lib"), result.entries.map { it.project.id })
        assertEquals("plugin", result.entries[1].project.type)
        val libCall = catalog.versionCalls.single { it.project.id == "lib" }
        assertEquals("依赖的项目类型应优先采用 catalog.project 返回值", "plugin", libCall.filter.type)
        assertTrue(libCall.filter.serverOnly)
        assertEquals("modrinth", libCall.filter.providerId)
    }

    @Test
    fun dependencyTypeFallsBackToParentTypeWhenProjectLookupReturnsNull() = runBlocking {
        val catalog = FakeCatalog()
        val parent = resourceProject("parent", name = "Parent", type = "plugin")
        catalog.putVersions(
            "parent",
            resourceVersion("parent-v1", loaders = listOf("paper"), dependencies = listOf(required("lib"))),
        )
        catalog.putVersions("lib", resourceVersion("lib-v1", loaders = listOf("spigot")))

        val result = ResourceResolver(catalog).resolve(listOf(cartEntry(parent)), "1.21.1", "paper")

        assertFalse(result.blocked)
        assertEquals(listOf("parent", "lib"), result.entries.map { it.project.id })
        assertEquals("plugin", result.entries[1].project.type)
        assertEquals("lib", result.entries[1].project.name)
        val libCall = catalog.versionCalls.single { it.project.id == "lib" }
        assertEquals("项目信息缺失时应回退到父项目类型", "plugin", libCall.filter.type)
        assertEquals(1, catalog.projectCalls.count { it.projectId == "lib" })
    }

    private fun assertBlocked(resolution: ResourceResolution, vararg fragments: String) {
        assertTrue("应被阻断：${resolution.issues}", resolution.blocked)
        assertTrue("阻断时 entries 必须为空", resolution.entries.isEmpty())
        val blocking = resolution.issues.filter { it.severity == ResourceIssue.Severity.BLOCKING }
        assertTrue("必须至少有一条 BLOCKING", blocking.isNotEmpty())
        fragments.forEach { fragment ->
            assertTrue(
                "BLOCKING 原因应包含「$fragment」，实际：${blocking.map { it.message }}",
                blocking.any { it.message.contains(fragment) },
            )
        }
    }
}

private class FakeCatalog : ResourceCatalog {
    data class Key(val providerId: String, val projectId: String)

    data class VersionCall(
        val providerId: String,
        val project: ResourceProject,
        val filter: ResourceFilter,
    )

    private val projectData = mutableMapOf<Key, ResourceProject>()
    private val versionData = mutableMapOf<Key, List<ResourceVersion>>()
    private val projectErrors = mutableMapOf<Key, Throwable>()
    private val versionErrors = mutableMapOf<Key, Throwable>()
    private val versionOwners = mutableMapOf<Pair<String, String>, String>()
    private val versionLookupErrors = mutableMapOf<Pair<String, String>, Throwable>()

    val projectCalls = mutableListOf<Key>()
    val versionCalls = mutableListOf<VersionCall>()
    val reverseCalls = mutableListOf<Pair<String, String>>()

    fun putProject(project: ResourceProject, providerId: String = "modrinth") {
        projectData[Key(providerId.lowercase(), project.id.lowercase())] = project
    }

    fun putVersions(projectId: String, vararg versions: ResourceVersion, providerId: String = "modrinth") {
        versionData[Key(providerId.lowercase(), projectId.lowercase())] = versions.toList()
    }

    fun putVersionOwner(versionId: String, projectId: String, providerId: String = "modrinth") {
        versionOwners[providerId.lowercase() to versionId.lowercase()] = projectId
    }

    fun failProject(projectId: String, error: Throwable = IllegalStateException("project boom"), providerId: String = "modrinth") {
        projectErrors[Key(providerId.lowercase(), projectId.lowercase())] = error
    }

    fun failVersions(projectId: String, error: Throwable = IllegalStateException("versions boom"), providerId: String = "modrinth") {
        versionErrors[Key(providerId.lowercase(), projectId.lowercase())] = error
    }

    fun failVersionLookup(versionId: String, error: Throwable = IllegalStateException("lookup boom"), providerId: String = "modrinth") {
        versionLookupErrors[providerId.lowercase() to versionId.lowercase()] = error
    }

    override suspend fun project(providerId: String, projectId: String): ResourceProject? {
        val key = Key(providerId.lowercase(), projectId.lowercase())
        projectCalls += key
        projectErrors[key]?.let { throw it }
        return projectData[key]
    }

    override suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion> {
        val key = Key(providerId.lowercase(), project.id.lowercase())
        versionCalls += VersionCall(providerId, project, filter)
        versionErrors[key]?.let { throw it }
        return versionData[key].orEmpty()
    }

    override suspend fun projectIdForVersion(providerId: String, versionId: String): String? {
        val key = providerId.lowercase() to versionId.lowercase()
        reverseCalls += key
        versionLookupErrors[key]?.let { throw it }
        return versionOwners[key]
    }
}

private fun resourceProject(
    id: String,
    name: String = id,
    type: String = "mod",
    serverCompatible: Boolean = true,
    slug: String? = null,
): ResourceProject = ResourceProject(
    id = id,
    name = name,
    summary = "$name summary",
    author = "tester",
    iconUrl = null,
    downloads = 10L,
    updatedAt = "2025-01-01T00:00:00Z",
    type = type,
    loaders = listOf("fabric"),
    gameVersions = listOf("1.21.1"),
    serverCompatible = serverCompatible,
    providerId = null,
    slug = slug,
)

private fun resourceFile(filename: String, primary: Boolean = true): ResourceFile = ResourceFile(
    filename = filename,
    url = "https://cdn.example/$filename",
    sha512 = "sha512:${"a".repeat(128)}",
    size = 1024L,
    primary = primary,
)

private fun resourceVersion(
    id: String,
    number: String = id,
    gameVersions: List<String> = listOf("1.21.1"),
    loaders: List<String> = listOf("fabric"),
    publishedAt: String? = "2025-01-01T00:00:00Z",
    files: List<ResourceFile> = listOf(resourceFile("$id.jar")),
    dependencies: List<ResourceDependency> = emptyList(),
    serverCompatible: Boolean = true,
    releaseType: String? = "release",
): ResourceVersion = ResourceVersion(
    id = id,
    name = "Version $number",
    number = number,
    gameVersions = gameVersions,
    loaders = loaders,
    files = files,
    dependencies = dependencies,
    serverCompatible = serverCompatible,
    publishedAt = publishedAt,
    releaseType = releaseType,
)

private fun required(projectId: String? = null, versionId: String? = null): ResourceDependency =
    ResourceDependency(projectId = projectId, versionId = versionId, type = "required")

private fun optional(projectId: String? = null, versionId: String? = null): ResourceDependency =
    ResourceDependency(projectId = projectId, versionId = versionId, type = "optional")

private fun embedded(projectId: String? = null, versionId: String? = null): ResourceDependency =
    ResourceDependency(projectId = projectId, versionId = versionId, type = "embedded")

private fun incompatible(projectId: String? = null, versionId: String? = null): ResourceDependency =
    ResourceDependency(projectId = projectId, versionId = versionId, type = "incompatible")

private fun placeholderVersion(): ResourceVersion = ResourceVersion(
    id = "placeholder",
    name = "placeholder",
    number = "placeholder",
    gameVersions = emptyList(),
    loaders = emptyList(),
    files = emptyList(),
    dependencies = emptyList(),
    serverCompatible = false,
    publishedAt = null,
    releaseType = null,
)

private fun cartEntry(
    project: ResourceProject,
    providerId: String = "modrinth",
    version: ResourceVersion = placeholderVersion(),
): ResourceCartEntry = ResourceCartEntry(project = project, version = version, providerId = providerId)

private fun ResourceResolution.messages(): List<String> = issues.map { it.message }
