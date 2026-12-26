package com.wludy.rolithax.launcher.data

import com.wludy.rolithax.launcher.data.localengine.InstanceStorage
import com.wludy.rolithax.launcher.data.localengine.LocalInstancePlacement
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val password = UUID.randomUUID().toString().toCharArray()
    private val archive by lazy { BackupArchive(folder.newFolder("theme")) { true } }

    @Test
    fun roundTripRestoresSettingsAndFilesButExcludesWorkingDirectories() = runBlocking {
        val source = folder.newFolder("server")
        val data = ByteArray(131_073).also { kotlin.random.Random.nextBytes(it) }
        File(source, "world").mkdir()
        File(source, "world/level.dat").writeBytes(data)
        for (path in listOf("cache", "logs", ".rolithax-install-stale")) {
            File(source, path).mkdir()
            File(source, "$path/ignore").writeText("excluded")
        }
        File(source, "core.part").writeText("unfinished")
        val daemon = DaemonConfig(name = "demo", baseUrl = "https://example.org")
        val settings = AppSettings(daemons = listOf(daemon), activeDaemonId = daemon.id)
        val bytes = ByteArrayOutputStream()
        val deviceSettings = settings.copy(
            daemons = listOf(daemon.copy(trustedCertificates = mapOf(daemon.baseUrl to "a".repeat(64)), pairingDeviceId = daemon.id)),
        )
        archive.write(bytes, password, deviceSettings, listOf(LocalInstancePlacement("server", source, InstanceStorage.PRIVATE)))
        val staging = folder.newFolder("staging")
        val restored = archive.read(bytes.toByteArray().inputStream(), password, staging)
        assertEquals(settings, restored.settings)
        assertEquals(setOf(InstanceStorage.PRIVATE to "server"), restored.instances)
        assertEquals(1, restored.files)
        assertArrayEquals(data, File(staging, "instances/private/server/world/level.dat").readBytes())
    }

    @Test
    fun rejectsIncompleteBackupBeforeItCanBeCommitted() = runBlocking {
        val bytes = ByteArrayOutputStream()
        archive.write(bytes, password, AppSettings(), emptyList())
        val incomplete = bytes.toByteArray().copyOf(bytes.size() - 1)
        val result = runCatching { archive.read(incomplete.inputStream(), password, folder.newFolder()) }
        assertTrue(result.isFailure)
    }

    @Test
    fun exportDoesNotWriteAnEmptyReplacementForUnreadableConnections() = runBlocking {
        val output = ByteArrayOutputStream()
        val result = runCatching {
            archive.write(output, password, AppSettings(daemonDecodeFailed = true), emptyList())
        }
        assertTrue(result.isFailure)
        assertEquals(0, output.size())
    }

    @Test
    fun entryLimitsApplyToBothDirectionsAndCountManifests() {
        archive.checkEntryCount(4_998 + 2)
        assertFalse(runCatching { archive.checkEntryCount(4_999 + 2) }.isSuccess)
        assertEquals("a/b", archive.validateEntry("a/b"))
        for (name in listOf("abs//path", "/path", "a/../c", "a/./b", "a\\b", "a".repeat(241), "a/".repeat(16) + "b")) {
            assertTrue(runCatching { archive.validateEntry(name) }.isFailure)
        }
    }
}
