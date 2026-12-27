package com.wludy.rolithax.launcher.desktop

import com.wludy.rolithax.launcher.shared.DaemonInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionStateTest {
    @Test
    fun removingInactiveConnectionPreservesCurrentContext() {
        val current = DaemonInstance(7, status = 2)
        val state = DesktopState(
            selectedId = 1, connections = listOf(ConnectionItem(1, "one"), ConnectionItem(2, "two")),
            instances = listOf(current), instancesLoaded = true, consoleInstance = current,
            consoleConnected = true, monitorConnected = true, creationId = "task", fileContent = "draft",
        )
        assertEquals(state.copy(connections = listOf(ConnectionItem(1, "one"))), state.withoutInactiveConnection(2))
    }

    @Test
    fun switchingDaemonDropsEveryPerServerFieldButRetainsConnectionRecords() {
        val instance = DaemonInstance(7, status = 2)
        val base = DesktopState(
            connections = listOf(ConnectionItem(1, "one"), ConnectionItem(2, "two")),
            savedConnections = listOf(SavedDaemon("local", "one", "https://example.invalid", false, "")),
            orphanCredentialId = "pending",
        )
        val old = base.copy(
            selectedId = 1, instances = listOf(instance), instancesLoaded = true,
            consoleInstance = instance, consoleConnected = true, consoleLines = listOf("old"),
            resourceInstance = instance, resourceQuery = "old query", resourceInstalling = true,
            creationId = "old", creationProgress = 0.5, monitorConnected = true,
            settingsInstance = instance, settingsText = "settings", fileContent = "draft",
            fileInstance = instance, filePath = "config", editingPath = "config/file", managingUsers = true,
        )
        assertEquals(base.copy(selectedId = 2), old.forConnection(2))
        assertEquals(base, old.forConnection(null))
        assertTrue(old.copy(busy = true).forConnection(2).busy)
    }

    @Test
    fun consoleHistoryKeepsStableSnapshotsAndLimitsBurstsByLinesAndCharacters() {
        val history = DesktopConsoleHistory()
        repeat(50_000) { history.append(it.toString()) }
        val snapshot = history.snapshot()
        assertEquals(1000, snapshot.size)
        assertEquals("49000", snapshot.first())
        assertEquals("49999", snapshot.last())
        history.clear()
        assertTrue(history.snapshot().isEmpty())
        assertEquals("49000", snapshot.first())
        val longLine = "x".repeat(32 * 1024)
        repeat(200) { history.append(longLine) }
        val tail = history.snapshot()
        assertTrue(tail.isNotEmpty())
        assertTrue(tail.sumOf { it.length } <= 2 * 1024 * 1024)
        assertTrue(tail.last().endsWith("已截断）"))
    }

    @Test
    fun countsDistinguishUnavailableFromAnEmptySuccessfulList() {
        val initial = DesktopState(selectedId = 1)
        assertEquals("未知", overviewInstanceCount(initial, connected = true, runningOnly = false))
        assertEquals("加载中", overviewInstanceCount(initial.copy(busy = true), connected = true, runningOnly = false))
        val loaded = initial.withInstances(emptyList())
        assertTrue(loaded.instancesLoaded)
        assertEquals("0", overviewInstanceCount(loaded, connected = true, runningOnly = false))
        assertEquals("—", overviewInstanceCount(loaded, connected = false, runningOnly = false))
        assertFalse(initial.instancesLoaded)
    }

    @Test
    fun displayAddressOmitsCredentialsAndQuery() {
        assertEquals("https://example.com:8443", displayDaemonAddress("https://user:password@example.com:8443/path?token=secret"))
    }
}
