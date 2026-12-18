package com.wludy.rolithax.launcher.data.localengine

import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuSyncBackTest {

    @Test
    fun keepsServerGeneratedConfigAndCustomWorldsThatWereMissingFromTheWhitelist() {
        val remote = listOf(
            "world",
            "config",
            "bukkit.yml",
            "spigot.yml",
            "paper-global.yml",
            "my-custom-world",
            "usercache.json",
            "server-icon.png",
            "server.jar",
            "plugins",
            "mods",
            "logs",
            "server.properties",
            "eula.txt",
            "ops.json",
            "whitelist.json",
            "banned-players.json",
            "banned-ips.json",
            "instance.json",
        )

        assertEquals(remote, ShizukuSyncBack.selectTopLevelNames(remote))
    }

    @Test
    fun excludesOnlyRuntimeScratchDirectoriesAndInvalidListingEntries() {
        val remote = listOf(
            "tmp",
            "home",
            "natives",
            "",
            ".",
            "..",
            "nested/path",
            "world",
            "config",
            "world",
            ".hidden-config",
        )

        assertEquals(
            listOf("world", "config", ".hidden-config"),
            ShizukuSyncBack.selectTopLevelNames(remote),
        )
    }

    @Test
    fun keepsNamesWithSpacesUntrimmedForQuotedTarArguments() {
        val remote = listOf("my world", "config backup", "tmp", " ")
        assertEquals(listOf("my world", "config backup", " "), ShizukuSyncBack.selectTopLevelNames(remote))
    }
}
