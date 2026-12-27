package com.wludy.rolithax.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    @Test fun removesPairingPayloadsQuotedJsonHeadersAndLocations() {
        val input = """
            请求失败 https://example.invalid/resource?token=hide1
            {"apiKey":"hide2","previousApiKey":"hide3","password":"hide4 with spaces","deviceFingerprint":"hide5"}
            mslxp1:hide6==
            Authorization: Basic hide7
            Cookie: id=hide8; session=hide9
            192.0.2.4:12345 /home/hide10/config
            C:\Users\hide11\file name
            java.lang.IllegalStateException at app.Connection.run(Connection.kt:18)
        """.trimIndent()
        val sanitized = LogRedactor.sanitize(input)
        for (part in listOf("hide", "192.0.2.4", "example.invalid", "with spaces", "mslxp1:")) {
            assertFalse(sanitized.contains(part))
        }
        assertTrue(sanitized.contains("Connection.kt:18"))
        assertTrue(sanitized.contains("请求失败"))
    }

    @Test fun plainTextRemainsReadable() {
        val line = "更新完成，已载入 25 个实例，耗时 128 ms"
        assertEquals(line, LogRedactor.sanitize(line))
    }
}
