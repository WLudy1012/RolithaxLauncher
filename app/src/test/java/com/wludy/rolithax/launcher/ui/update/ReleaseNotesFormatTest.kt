package com.wludy.rolithax.launcher.ui.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesFormatTest {

    @Test
    fun stripsMarkdownHeadingsTablesAndLinkTargets() {
        val markdown = """
            # Rolithax Launcher v1.8.6

            ## Windows 远端管理

            - 新增 `MSLX` 图标。

            | 文件 | SHA-256 |
            | --- | --- |
            | `app.apk` | `abc123` |

            [完整提交记录](https://example.com/compare/v1.8.5...v1.8.6)
            ![截图](./shot.png)
            > **强制更新**
        """.trimIndent()

        val text = formatReleaseNotes(markdown)

        assertTrue(text.contains("Rolithax Launcher v1.8.6"))
        assertTrue(text.contains("Windows 远端管理"))
        assertTrue(text.contains("新增 MSLX 图标"))
        assertTrue(text.contains("完整提交记录"))
        assertTrue(text.contains("强制更新"))
        assertFalse(text.contains("##"))
        assertFalse(text.contains("**"))
        assertFalse(text.contains("`"))
        assertFalse(text.contains("|"))
        assertFalse(text.contains("https://"))
        assertFalse(text.contains("!["))
    }

    @Test
    fun keepsBulletListsAndCollapsesBlankLines() {
        val text = formatReleaseNotes("- 第一项\n\n\n- 第二项\n")

        assertEquals("- 第一项\n\n- 第二项", text)
    }

    @Test
    fun blankInputProducesEmptyText() {
        assertEquals("", formatReleaseNotes("  \n\n\t"))
    }
}
