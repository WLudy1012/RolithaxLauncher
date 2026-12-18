package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CurseForgeProjectEnvironmentTest {
    private fun file(tags: List<String>) = CurseForgeFile(
        id = 10,
        displayName = "Example 1.0",
        fileName = "example.jar",
        downloadUrl = "https://edge.forgecdn.net/files/0/10/example.jar",
        fileLength = 100,
        isAvailable = true,
        gameVersions = tags,
        hashes = listOf(CurseForgeHash(1, "a".repeat(40))),
        dependencies = emptyList(),
    )

    private fun project(latest: List<CurseForgeFile>) = CurseForgeProject(
        id = 42,
        classId = 6,
        name = "Example",
        summary = "Example",
        authors = listOf(CurseForgeAuthor("author")),
        logo = null,
        downloadCount = 10,
        dateModified = "2026-01-01T00:00:00Z",
        latestFilesIndexes = listOf(CurseForgeFileIndex("1.21.1", 4)),
        slug = "example",
        latestFiles = latest,
    )

    @Test
    fun onlyClientLatestFilesMakesProjectServerIncompatibleForSearch() {
        val project = project(listOf(file(listOf("Client", "Fabric", "1.21.1")))).toDomain()
        assertFalse(project!!.serverCompatible)
    }

    @Test
    fun serverTagOrUnknownEnvironmentStaysServerCompatible() {
        assertTrue(project(listOf(file(listOf("Client", "Server", "Fabric", "1.21.1")))).toDomain()!!.serverCompatible)
        assertTrue(project(listOf(file(listOf("Fabric", "1.21.1")))).toDomain()!!.serverCompatible)
        assertTrue(project(emptyList()).toDomain()!!.serverCompatible)
    }
}
