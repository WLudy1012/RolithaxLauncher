package com.wludy.rolithax.launcher.data.resources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceTextTest {
    @Test
    fun htmlIsConvertedToReadablePlainText() {
        val text = cleanResourceDescription("<p>Hello &amp; welcome</p><br><ul><li>Fast</li><li>Safe</li></ul><script>alert(1)</script>")
        assertTrue(text.contains("Hello & welcome"))
        assertTrue(text.contains("• Fast"))
        assertTrue(text.contains("• Safe"))
        assertFalse(text.contains("alert"))
        assertFalse(text.contains("<p>"))
    }

    @Test
    fun markdownLinksAndFormattingAreSimplified() {
        val text = cleanResourceDescription("# Sodium\n\nA **fast** renderer. See [docs](https://example.com) ![icon](https://example.com/i.png) `code`")
        assertFalse(text.contains("# Sodium"))
        assertFalse(text.contains("**"))
        assertTrue(text.contains("A fast renderer."))
        assertTrue(text.contains("docs (https://example.com)"))
        assertTrue(text.contains("icon"))
        assertFalse(text.contains("`"))
    }

    @Test
    fun emptyOrNullDescriptionIsEmpty() {
        assertEquals("", cleanResourceDescription(null))
        assertEquals("", cleanResourceDescription("  "))
    }
}
