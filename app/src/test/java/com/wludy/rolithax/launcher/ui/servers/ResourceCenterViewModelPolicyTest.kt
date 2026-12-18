package com.wludy.rolithax.launcher.ui.servers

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
}
