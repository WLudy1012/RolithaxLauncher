package com.wludy.rolithax.launcher.ui.servers

import com.wludy.rolithax.launcher.data.resources.ALL_PROVIDERS_ID
import com.wludy.rolithax.launcher.data.resources.CURSEFORGE_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.MCIM_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceCenterViewModelPolicyTest {
    private fun project(id: String, type: String = "mod") = ResourceProject(
        id = id,
        name = id,
        summary = "",
        author = "",
        iconUrl = null,
        downloads = 0,
        updatedAt = "",
        type = type,
        loaders = listOf("fabric"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = "modrinth",
        slug = id,
    )

    private fun entry(project: ResourceProject, versionId: String = "__auto__") = ResourceCartEntry(
        project = project,
        version = ResourceVersion(
            id = versionId,
            name = versionId,
            number = versionId,
            gameVersions = emptyList(),
            loaders = emptyList(),
            files = emptyList(),
            dependencies = emptyList(),
            serverCompatible = false,
        ),
        providerId = project.providerId.orEmpty(),
    )

    @Test
    fun targetVersionAndLoaderParsingCoversCoreNames() {
        assertEquals("1.21.1", parseTargetVersion("paper-1.21.1-123"))
        assertEquals("26.1.2", parseTargetVersion("fabric 26.1.2"))
        assertEquals("1.20.4", parseTargetVersion("vanilla-1.20.4.jar"))
        assertEquals("", parseTargetVersion("paper"))

        assertEquals("paper", parseTargetLoader("paper-1.21.1"))
        assertEquals("neoforge", parseTargetLoader("neoforge-1.21.1"))
        assertEquals("fabric", parseTargetLoader("fabric-server 1.21.1"))
        assertEquals("", parseTargetLoader("vanilla-1.21.1"))
    }

    @Test
    fun missingTargetMetadataBlocksBeforeResolution() {
        val mod = entry(project("mod"))
        assertTrue(
            resourceTargetMetadataIssues(ResourceCenterUiState(), listOf(mod))
                .any { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("Minecraft 版本") },
        )
        val noLoader = resourceTargetMetadataIssues(
            ResourceCenterUiState(gameVersion = "1.21.1", loader = ""),
            listOf(mod),
        )
        assertTrue(noLoader.any { it.severity == ResourceIssue.Severity.BLOCKING && it.message.contains("加载器") })
    }

    @Test
    fun datapackDoesNotRequireLoaderButStillRequiresVersion() {
        val datapack = entry(project("pack", type = "datapack"))
        assertTrue(
            resourceTargetMetadataIssues(
                ResourceCenterUiState(gameVersion = "1.21.1", loader = ""),
                listOf(datapack),
            ).isEmpty(),
        )
        assertTrue(
            resourceTargetMetadataIssues(
                ResourceCenterUiState(gameVersion = "", loader = ""),
                listOf(datapack),
            ).isNotEmpty(),
        )
    }

    @Test
    fun autoAddedResolvedEntriesAreSeparatedFromCartRootsAndBlockedReflectsIssues() {
        val rootA = entry(project("a"))
        val rootB = entry(project("b"))
        val dependency = entry(project("dep"), versionId = "dep-v1")
        val state = ResourceCenterUiState(
            cart = listOf(rootA, rootB),
            resolvedCart = listOf(rootA, rootB, dependency),
            issues = listOf(ResourceIssue(ResourceIssue.Severity.BLOCKING, "冲突")),
        )
        assertEquals(listOf("dep"), state.autoAdded.map { it.project.id })
        assertTrue(state.blocked)
        assertFalse(state.copy(issues = listOf(ResourceIssue(ResourceIssue.Severity.INFO, "已自动选择"))).blocked)
    }

    @Test
    fun mcimKeepsAllCategoriesWhileCurseForgeStillForcesMod() {
        val allCategories = listOf("mod", "plugin", "modpack", "datapack")
        allCategories.forEach { category ->
            assertTrue(providerSupportsCategory(MCIM_PROVIDER_ID, category))
            assertEquals(category, normalizeCategoryForProvider(MCIM_PROVIDER_ID, category))
            assertTrue(providerSupportsCategory("modrinth", category))
            assertTrue(providerSupportsCategory(ALL_PROVIDERS_ID, category))
        }
        assertTrue(providerSupportsCategory(CURSEFORGE_PROVIDER_ID, "mod"))
        assertFalse(providerSupportsCategory(CURSEFORGE_PROVIDER_ID, "plugin"))
        assertFalse(providerSupportsCategory(CURSEFORGE_PROVIDER_ID, "modpack"))
        assertFalse(providerSupportsCategory(CURSEFORGE_PROVIDER_ID, "datapack"))
        assertEquals("mod", normalizeCategoryForProvider(CURSEFORGE_PROVIDER_ID, "plugin"))
        assertEquals("mod", normalizeCategoryForProvider(CURSEFORGE_PROVIDER_ID, "datapack"))
        assertEquals("mod", normalizeCategoryForProvider(CURSEFORGE_PROVIDER_ID, "mod"))
        assertEquals("mod", normalizeCategoryForProvider(MCIM_PROVIDER_ID, "core"))
        assertEquals("plugin", normalizeCategoryForProvider(MCIM_PROVIDER_ID, "plugin"))
        assertEquals("modpack", normalizeCategoryForProvider(MCIM_PROVIDER_ID, "modpack"))
        assertEquals("datapack", normalizeCategoryForProvider(MCIM_PROVIDER_ID, "datapack"))
    }

    @Test
    fun mcimBrowseLoaderAndServerOnlyFilterFollowModrinthRules() {
        assertTrue(providerSupportsServerOnlyFilter(MCIM_PROVIDER_ID))
        assertTrue(providerSupportsServerOnlyFilter(ALL_PROVIDERS_ID))
        assertTrue(providerSupportsServerOnlyFilter("modrinth"))
        assertFalse(providerSupportsServerOnlyFilter(CURSEFORGE_PROVIDER_ID))
        assertFalse(providerRequiresGameVersionForLoader(MCIM_PROVIDER_ID))
        assertFalse(providerRequiresGameVersionForLoader(ALL_PROVIDERS_ID))
        assertTrue(providerRequiresGameVersionForLoader(CURSEFORGE_PROVIDER_ID))

        // MCIM 的插件/整合包可只按加载器筛选（无需先填游戏版本）。
        assertEquals(
            "paper",
            ResourceCenterUiState(providerId = MCIM_PROVIDER_ID, category = "plugin", loader = "paper").browseLoader,
        )
        assertEquals(
            "fabric",
            ResourceCenterUiState(providerId = MCIM_PROVIDER_ID, category = "modpack", loader = "fabric").browseLoader,
        )
        // 数据包不支持加载器筛选，仍返回空。
        assertEquals(
            "",
            ResourceCenterUiState(providerId = MCIM_PROVIDER_ID, category = "datapack", loader = "fabric").browseLoader,
        )
        // CurseForge 仍要求指定游戏版本后才应用加载器筛选。
        assertEquals(
            "",
            ResourceCenterUiState(providerId = CURSEFORGE_PROVIDER_ID, category = "mod", loader = "forge").browseLoader,
        )
        assertEquals(
            "forge",
            ResourceCenterUiState(providerId = CURSEFORGE_PROVIDER_ID, category = "mod", gameVersion = "1.21.1", loader = "forge").browseLoader,
        )
    }

    @Test
    fun providerDescriptionsCoverMcimAndExplainNoOfficialApiOrPersonalKey() {
        val mcim = resourceProviderDescription(MCIM_PROVIDER_ID, false)
        assertTrue(mcim, mcim.contains("MCIM 国内镜像"))
        assertTrue(mcim, mcim.contains("不请求官方 API"))
        assertTrue(mcim, mcim.contains("不使用个人 API Key"))
        assertTrue(mcim, mcim.contains("插件"))
        assertTrue(mcim, mcim.contains("数据包"))
        assertTrue(mcim, mcim.contains("CurseForge 仅模组"))
        val all = resourceProviderDescription(ALL_PROVIDERS_ID, false)
        assertTrue(all, all.contains("整合 Modrinth 与 CurseForge"))
        assertTrue(all, all.contains("单独选择 MCIM 国内镜像"))
        assertFalse(all, all.contains("整合 Modrinth、CurseForge 与 MCIM"))
        assertTrue(resourceProviderDescription("modrinth", false).contains("Modrinth 官方接口优先"))
        assertTrue(resourceProviderDescription(CURSEFORGE_PROVIDER_ID, true).contains("个人 API Key"))
        assertTrue(resourceProviderDescription(CURSEFORGE_PROVIDER_ID, false).contains("MSLAPI 公共令牌"))
        assertTrue(resourceProviderDescription("unknown", false).isNotBlank())
    }
}
