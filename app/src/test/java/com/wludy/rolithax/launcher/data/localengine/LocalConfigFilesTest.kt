package com.wludy.rolithax.launcher.data.localengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalConfigFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun failedWriteNeverTruncatesExistingFileOrLeavesPartialData() {
        val file = folder.newFile(ServerFiles.EULA_NAME).apply { writeText("original") }
        val result = runCatching {
            file.replaceContents {
                it.writeText("partial")
                error("failed")
            }
        }
        assertTrue(result.isFailure)
        assertEquals("original", file.readText())
        assertEquals(1, folder.root.list()!!.size)
    }

    @Test
    fun refusesToOverwriteAnExternalChange() {
        val file = LocalConfigFiles.resolve(folder.root, ServerFiles.PROPERTIES_NAME)
        file.writeText("motd=first")
        val original = LocalConfigFiles.read(file)
        file.writeText("motd=external")
        assertTrue(runCatching { LocalConfigFiles.save(file, original, "motd=ours") }.isFailure)
        assertEquals("motd=external", file.readText())
    }

    @Test
    fun validConfigCanBeCreatedAndUpdated() {
        val file = LocalConfigFiles.resolve(folder.root, ServerFiles.PROPERTIES_NAME)
        LocalConfigFiles.save(file, "", "motd=first")
        LocalConfigFiles.save(file, "motd=first", "motd=updated")
        assertEquals("motd=updated", LocalConfigFiles.read(file))
    }

    @Test
    fun unsupportedNamesAndInvalidTextAreRejected() {
        assertTrue(runCatching { LocalConfigFiles.resolve(folder.root, "../other") }.isFailure)
        val invalid = File(folder.root, ServerFiles.EULA_NAME).apply { writeBytes(byteArrayOf(0xFF.toByte())) }
        assertTrue(runCatching { LocalConfigFiles.read(invalid) }.isFailure)
    }
}
