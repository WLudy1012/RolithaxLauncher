package com.wludy.rolithax.launcher.ui.connect

import com.wludy.rolithax.launcher.data.DaemonConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingIdentityTest {
    @Test fun onlyMatchingAccountsCanBeRenewed() {
        val url = "https://example.org/server"
        val first = DaemonConfig(baseUrl = url, apiKey = "fixture-one")
        val second = DaemonConfig(baseUrl = "$url/", apiKey = "fixture-two")
        val other = first.copy(baseUrl = "https://example.org/Server")
        val clear = first.copy(baseUrl = "http://example.org/server")
        val records = listOf(first, second, other, clear, first.copy(apiKey = ""))
        assertEquals(listOf(first, second), pairingCandidates(records, url))
        assertTrue(pairingCandidates(records, clear.baseUrl).isEmpty())
        assertEquals(listOf(clear.copy(allowHttp = true)), pairingCandidates(listOf(clear.copy(allowHttp = true)), clear.baseUrl))
    }

    @Test fun onlyNewDestinationsNeedConfirmationWhenReusingSavedCredentials() {
        val known = setOf("https://example.test/Service", "https://other.test")
        val state = ConnectUiState(credentialTargets = known)
        val input = listOf(
            "EXAMPLE.test:443/Service/", "https://example.test/Service", "", "https://other.test/",
            "https://example.test/service", "http://example.test/Service", "https://example.test:8443/Service",
        )
        val targets = requireNotNull(connectionTargets(input, true))
        assertEquals(5, targets.size)
        val new = listOf("https://example.test/service", "http://example.test/Service", "https://example.test:8443/Service")
        assertEquals(new, state.unconfirmedTargets(targets))
        assertTrue(state.copy(newTargets = new).busy)
        assertTrue(state.copy(credentialTargets = known + new).unconfirmedTargets(targets).isEmpty())
        assertTrue(ConnectUiState().unconfirmedTargets(targets).isEmpty())
    }

    @Test fun invalidAlternateAddressesCannotReachTheConfirmationDialog() {
        for (bad in listOf("https://user@example.test", "ftp://example.test", "https://example.test?a=1",
            "https://example.test/path#fragment", "https://exam\tple.test")) {
            assertNull(connectionTargets(listOf("example.test", bad), false))
        }
        assertEquals(listOf("https://example.test"), connectionTargets(listOf("http://example.test"), false))
    }

    @Test fun newConnectionsGetIndependentRandomIdsWithoutReadingDeviceIdentifiers() {
        val first = pairingDeviceId(null) { error("read hardware ID") }
        val second = pairingDeviceId(null) { error("read hardware ID") }
        assertNotEquals(first.second, second.second)
        assertEquals("android-${first.second}", first.first)
        val saved = DaemonConfig(pairingDeviceId = first.second)
        assertEquals(first, pairingDeviceId(saved) { error("read hardware ID") })
    }

    @Test fun renewalOfLegacyRecordDoesNotStoreTheHardwareId() {
        val (fingerprint, saved) = pairingDeviceId(DaemonConfig()) { "legacy" }
        assertEquals("android-legacy", fingerprint)
        assertNull(saved)
    }
}
