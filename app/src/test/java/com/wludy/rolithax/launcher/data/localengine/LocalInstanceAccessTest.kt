package com.wludy.rolithax.launcher.data.localengine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalInstanceAccessTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun archivePreventsConflictingMutationsAndReleasesOnError() {
        val result = runCatching {
            LocalInstanceAccess.archive {
                assertTrue(runCatching { LocalInstanceAccess.write("a") {} }.isFailure)
                assertTrue(runCatching { LocalInstanceAccess.archive {} }.isFailure)
                assertTrue(runCatching { LocalInstanceAccess.create({ error("unexpected") }) {} }
                    .exceptionOrNull()?.message?.contains("备份") == true)
                error("done")
            }
        }
        assertEquals("done", result.exceptionOrNull()?.message)
        LocalInstanceAccess.write("a") { LocalInstanceAccess.write("b") {} }
    }

    @Test
    fun reservationSpansSuspensionAndReleasesOnCancellation() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            LocalInstanceAccess.create({ LocalInstancePlacement("a", folder.newFolder(), InstanceStorage.PRIVATE) }) {
                awaitCancellation()
            }
        }
        assertTrue(runCatching { LocalInstanceAccess.write("a") {} }.isFailure)
        assertTrue(LocalServerRuntime.deleteGuarded("a") {}.isFailure)
        assertTrue(runCatching { LocalInstanceAccess.archive {} }.isFailure)
        LocalInstanceAccess.write("b") {}
        job.cancelAndJoin()
        LocalInstanceAccess.write("a") {}
        LocalInstanceAccess.archive {}
    }

    @Test
    fun lookupUsesExactNamesAndSkipsTransientDirectories() {
        val dir = folder.newFolder("folder_a")
        folder.newFolder(".rolithax-import-test")
        assertEquals(dir.canonicalFile, LocalStorage.existingChild(folder.root, "folder_a"))
        assertNull(LocalStorage.existingChild(folder.root, "folder a"))
        assertNull(LocalStorage.existingChild(folder.root, "../folder_a"))
        assertNull(LocalStorage.existingChild(folder.root, ".rolithax-import-test"))
    }

    @Test
    fun sizeEstimateExpiresEvenWhenRootTimestampDoesNotChange() {
        val dir = folder.newFolder("server")
        val file = File(dir, "world/region").apply { parentFile!!.mkdir() }
        file.writeBytes(ByteArray(1024 * 1024))
        assertEquals(1L, LocalInstanceStore.sizeMb(dir, 0L))
        file.appendBytes(ByteArray(1024 * 1024))
        assertEquals(1L, LocalInstanceStore.sizeMb(dir, 1L))
        assertEquals(2L, LocalInstanceStore.sizeMb(dir, 15_000_000_000L))
    }
}
