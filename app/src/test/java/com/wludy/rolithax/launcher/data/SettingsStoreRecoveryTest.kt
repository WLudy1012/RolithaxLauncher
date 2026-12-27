package com.wludy.rolithax.launcher.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsStoreRecoveryTest {
    private val records = stringPreferencesKey("daemons")
    private val active = stringPreferencesKey("active_daemon")
    private val initial = "enc:v1:saved"
    private val store = object : DataStore<Preferences> {
        override val data = MutableStateFlow(preferencesOf(records to initial, active to "a"))
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }
    private var decoded: String? = null
    private var reads = 0
    private var writes = 0
    private val saved = """[{"id":"a","name":"Home","baseUrl":"https://example.test/"}]"""
    private val settings = SettingsStore(store, File("."),
        encrypt = { writes++; "enc:v1:updated" },
        decrypt = { reads++; decoded },
    )

    @Test
    fun unreadableSettingsSurviveUnrelatedEditsAndRecover() = runBlocking {
        assertTrue(settings.settingsFlow.first().daemonDecodeFailed)
        settings.setGlassAlpha(0.4f)
        assertTrue(runCatching { settings.upsertDaemon(DaemonConfig(baseUrl = "https://second.test")) }.isFailure)
        assertEquals(initial, store.data.value[records])
        assertEquals("a", store.data.value[active])
        assertEquals(0, writes)
        decoded = saved
        settings.retryDaemons()
        val recovered = settings.settingsFlow.first()
        assertFalse(recovered.daemonDecodeFailed)
        assertEquals("Home", recovered.activeDaemon?.name)
        assertEquals(0.4f, recovered.glassAlpha)
    }

    @Test
    fun clearRechecksForRecoveryAndOnlyRemovesUnavailableRecords() = runBlocking {
        assertTrue(settings.settingsFlow.first().daemonDecodeFailed)
        decoded = saved
        assertFalse(settings.clearUnreadableDaemons())
        assertEquals(initial, store.data.value[records])
        store.data.value = preferencesOf(records to "enc:v1:other", active to "b")
        decoded = null
        settings.setThemeBrightness(ThemeBrightness.DARK)
        assertTrue(settings.clearUnreadableDaemons())
        assertNull(store.data.value[records])
        assertNull(store.data.value[active])
        assertEquals(ThemeBrightness.DARK, settings.settingsFlow.first().themeBrightness)
        assertFalse(settings.settingsFlow.first().daemonDecodeFailed)
    }

    @Test
    fun themeUpdatesReuseTheSameEncryptedRecord() = runBlocking {
        decoded = saved
        repeat(20) { settings.setGlassAlpha(0.5f + it / 100f) }
        assertEquals(1, reads)
        assertEquals(0, writes)
        settings.removeDaemon("a")
        assertEquals(1, writes)
        assertEquals("enc:v1:updated", store.data.value[records])
    }

    @Test
    fun malformedRecordsDoNotReachTheRegistry() = runBlocking {
        for (json in listOf("[null]", "[{}]", "null", """[{"baseUrl":"https://example.test","endpoints":null}]""")) {
            decoded = json
            assertTrue(settings.settingsFlow.first().daemonDecodeFailed)
            assertEquals(initial, store.data.value[records])
        }
    }
}
