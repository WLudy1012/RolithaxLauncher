package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.resources.LocalResourceInstaller.PendingFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalResourceTransactionTest {
    @get:Rule val folder = TemporaryFolder()
    private val installer = LocalResourceInstaller()

    @Test
    fun laterFailureRestoresPreviousFilesWithoutReplacingDirectory() = runBlocking {
        val root = folder.newFolder("server")
        val old = File(root, "core.jar").apply { writeText("old") }
        val data = File(root, "data").apply { mkdir() }
        val world = File(data, "world").apply { writeText("keep") }
        val result = runCatching {
            installer.installInto(root) { stage, files ->
                listOf("core.jar", "mod.jar", "data").forEachIndexed { index, path ->
                    files += PendingFile(File(stage, "$index").apply { writeText("new") }, path, false)
                }
            }
        }
        assertTrue(result.isFailure)
        assertEquals("old", old.readText())
        assertEquals("keep", world.readText())
        assertEquals(setOf("core.jar", "data"), root.list()!!.toSet())
    }

    @Test
    fun serverOverridesOnlySupersedeMatchingDefaultsAndRespectUserSettings() = runBlocking {
        val archive = folder.newFile("test.mrpack")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, content) in listOf(
                "modrinth.index.json" to """{"files":[]}""",
                "server-overrides/config/local" to "server",
                "overrides/config/local" to "default",
                "overrides/common" to "common",
                "overrides/existing" to "default",
                "client-overrides/client" to "ignore",
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val root = folder.newFolder("server")
        File(root, "existing").writeText("custom")
        val paths = installer.installInto(root) { stage, files -> installer.expandModpack(archive, stage, files) }
        assertEquals(setOf("config/local", "common"), paths.toSet())
        assertEquals("server", File(root, "config/local").readText())
        assertEquals("common", File(root, "common").readText())
        assertEquals("custom", File(root, "existing").readText())
        assertTrue(!File(root, "client").exists())
    }

    @Test
    fun rejectsAbsoluteAndDuplicateDestinationsBeforeCommit() = runBlocking {
        val root = folder.newFolder("server")
        for (paths in listOf(listOf("/absolute"), listOf("mods/a", "mods\\A"), listOf("a/../other"))) {
            val result = runCatching {
                installer.installInto(root) { stage, files ->
                    paths.forEachIndexed { index, path ->
                        files += PendingFile(File(stage, "$index").apply { writeText("new") }, path, false)
                    }
                }
            }
            assertTrue(result.isFailure)
            assertTrue(root.list()!!.isEmpty())
        }
    }
}
