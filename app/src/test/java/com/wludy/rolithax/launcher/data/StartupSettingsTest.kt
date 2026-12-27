package com.wludy.rolithax.launcher.data

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupSettingsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val existing = AppSettings(disclaimerAccepted = true, onboarded = true)

    @After fun close() = scope.cancel()

    @Test fun firstReadFailureDoesNotOpenSetupOrRetryAutomatically() {
        var reads = 0
        var failures = 0
        val loader = StartupSettings(scope, flow {
            if (++reads < 3) throw IOException("storage unavailable")
            emit(existing)
        }) { failures++ }

        assertEquals(1, reads)
        assertTrue(loader.readFailed.value)
        assertNull(loader.current.value)
        loader.retry()
        assertEquals(2, failures)
        assertTrue(loader.readFailed.value)
        assertNull(loader.current.value)
        loader.retry()
        assertFalse(loader.readFailed.value)
        assertEquals(existing, loader.current.value)
        loader.retry()
        assertEquals(3, reads)
    }

    @Test fun laterReadFailureKeepsTheLastGoodSettingsUntilRecovery() {
        var reads = 0
        val updated = existing.copy(localMaxMemMb = 4096)
        val loader = StartupSettings(scope, flow {
            if (++reads == 1) {
                emit(existing)
                throw IOException("read failed")
            }
            emit(updated)
        }) {}

        assertTrue(loader.readFailed.value)
        assertEquals(existing, loader.current.value)
        loader.retry()
        assertFalse(loader.readFailed.value)
        assertEquals(updated, loader.current.value)
    }
}
