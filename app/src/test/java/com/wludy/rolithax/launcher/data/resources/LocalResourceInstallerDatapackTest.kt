package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalResourceInstallerDatapackTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun serverPropertiesLevelNameWinsOverStaleInstanceMetadata() {
        val root = temp.newFolder("instance")
        root.resolve("server.properties").writeText(
            "#Minecraft server properties\nmotd=Hello\nlevel-name=my-custom-world\n",
        )
        root.resolve("instance.json").writeText("""{"name":"QA","levelName":"world"}""")
        assertEquals("my-custom-world", resolveDatapackWorldName(root))
    }

    @Test
    fun serverPropertiesToleratesSpacesAndCommentedLevelName() {
        val root = temp.newFolder("spaced")
        root.resolve("server.properties").writeText(
            "# level-name=ignored\n  level-name = my world  \n",
        )
        assertEquals("my world", resolveDatapackWorldName(root))
    }

    @Test
    fun missingOrBlankLevelNameFallsBackToMetadataThenWorld() {
        val missing = temp.newFolder("missing")
        missing.resolve("instance.json").writeText("""{"levelName":"meta-world"}""")
        assertEquals("meta-world", resolveDatapackWorldName(missing))

        missing.resolve("server.properties").writeText("level-name=\nmotd=No world\n")
        assertEquals("meta-world", resolveDatapackWorldName(missing))

        val empty = temp.newFolder("empty")
        assertEquals("world", resolveDatapackWorldName(empty))
    }
}
