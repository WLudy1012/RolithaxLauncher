package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectDetailMergeTest {
    private fun project(type: String) = ResourceProject(
        id = "hXiIvTyT",
        name = "WorldEdit",
        summary = "In-game map editor",
        author = "enginehub",
        iconUrl = null,
        downloads = 100,
        updatedAt = "2026-01-01",
        type = type,
        loaders = listOf("paper", "spigot"),
        gameVersions = listOf("1.21.1"),
        serverCompatible = true,
        providerId = "modrinth",
        slug = "worldedit",
    )

    @Test
    fun detailResponseCannotOverwriteListCategoryForMixedModPluginProjects() {
        val listItem = project("plugin")
        val detail = project("mod").copy(description = "long description", downloads = 120)
        val merged = mergeProjectDetail(listItem, detail, "modrinth")
        assertEquals("plugin", merged.type)
        assertEquals("long description", merged.description)
        assertEquals(120, merged.downloads)
        assertEquals("worldedit", merged.slug)
        assertTrue(merged.loaders.contains("paper"))
    }

    @Test
    fun missingListTypeFallsBackToDetailType() {
        val merged = mergeProjectDetail(project(""), project("datapack"), "modrinth")
        assertEquals("datapack", merged.type)
    }
}
