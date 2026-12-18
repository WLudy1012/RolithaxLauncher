package com.wludy.rolithax.launcher.data.localengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalStorageNameTest {

    @Test
    fun sanitizeNameIsIdempotentAndBounded() {
        val inputs = listOf(
            "a".repeat(60),
            "a".repeat(47) + "-b",
            "a".repeat(47) + "_",
            "a".repeat(46) + "!",
            "服务器".repeat(30),
            "foo/bar\\baz:*?\"<>|",
            "..--__",
            "😀".repeat(60),
            "abc   def",
            "a".repeat(48),
            " ",
        )
        inputs.forEach { input ->
            val once = LocalStorage.sanitizeName(input)
            assertTrue("结果不能为空: $input", once.isNotEmpty())
            assertTrue("结果不能超过 48 字符: $once (${once.length})", once.length <= 48)
            assertEquals("消毒必须幂等: $input", once, LocalStorage.sanitizeName(once))
        }
        assertEquals("a".repeat(47), LocalStorage.sanitizeName("a".repeat(47) + "-b"))
        assertEquals("server", LocalStorage.sanitizeName("---"))
    }

    @Test
    fun allocationFor46CharNameKeepsSuffixInsideLimitAndNeverReusesExisting() {
        val base = "a".repeat(46)
        val existing = mutableSetOf(base)
        val allocated = mutableListOf<String>()
        repeat(30) {
            val candidate = LocalStorage.allocateUniqueDirName(base) { it in existing }
            assertTrue("候选不能复用已存在目录: $candidate", existing.add(candidate))
            assertTrue("候选不能超过 48 字符: $candidate", candidate.length <= 48)
            assertEquals("候选必须消毒稳定: $candidate", candidate, LocalStorage.sanitizeName(candidate))
            allocated += candidate
        }
        assertEquals("a".repeat(46) + "-2", allocated[0])
        assertEquals(30, allocated.distinct().size)
    }

    @Test
    fun allocationFor47CharNameTruncatesBaseToReserveSuffixRoom() {
        val base = "b".repeat(47)
        val existing = mutableSetOf(base)
        val first = LocalStorage.allocateUniqueDirName(base) { it in existing }
        val expectedPrefix = "b".repeat(46)
        assertEquals("$expectedPrefix-2", first)
        assertEquals(48, first.length)
        assertEquals(first, LocalStorage.sanitizeName(first))
        existing += first

        val second = LocalStorage.allocateUniqueDirName(base) { it in existing }
        assertNotEquals(first, second)
        assertEquals("$expectedPrefix-3", second)
        assertEquals(second, LocalStorage.sanitizeName(second))
    }

    @Test
    fun allocationFor48CharNameDoesNotCollapseBackToBaseOrHang() {
        val base = "c".repeat(48)
        val existing = mutableSetOf(base)
        val first = LocalStorage.allocateUniqueDirName(base) { it in existing }
        assertEquals("c".repeat(46) + "-2", first)
        assertEquals(48, first.length)
        assertEquals(first, LocalStorage.sanitizeName(first))
        assertNotEquals("候选不能再消毒回原目录", base, first)
        existing += first

        val second = LocalStorage.allocateUniqueDirName(base) { it in existing }
        assertEquals("c".repeat(46) + "-3", second)
        assertEquals(second, LocalStorage.sanitizeName(second))
        assertNotEquals(first, second)
    }

    @Test
    fun sequentialSuffixGrowthShortensPrefixAndRemainsUniqueAcrossDigitBoundaries() {
        val base = "d".repeat(46)
        val existing = mutableSetOf(base)
        val allocated = mutableListOf<String>()
        repeat(20) {
            val candidate = LocalStorage.allocateUniqueDirName(base) { it in existing }
            assertTrue("候选重复或未登记: $candidate", existing.add(candidate))
            assertTrue("候选超过 48 字符: $candidate (${candidate.length})", candidate.length <= 48)
            assertEquals("候选消毒不稳定: $candidate", candidate, LocalStorage.sanitizeName(candidate))
            allocated += candidate
        }
        assertTrue("应覆盖 -10 之后的多位后缀: $allocated", allocated.any { it.endsWith("-10") })
        assertEquals(20, allocated.distinct().size)
    }

    @Test
    fun allocationBoundsSequentialAttemptsAndAcceptsBoundedFallback() {
        val base = "e".repeat(48)
        val fallback = "abc12345"
        val expectedFallback = "e".repeat(39) + "-$fallback"
        var fallbackCalls = 0

        val candidate = LocalStorage.allocateUniqueDirName(
            base,
            fallbackSuffix = { fallbackCalls++; fallback },
            maxSequentialAttempts = 3,
            fallbackAttempts = 3,
        ) { it != expectedFallback }

        assertEquals(expectedFallback, candidate)
        assertEquals(1, fallbackCalls)
        assertEquals(candidate, LocalStorage.sanitizeName(candidate))
        assertEquals(48, candidate.length)
    }

    @Test
    fun allocationFailsAfterBoundedAttemptsInsteadOfLoopingForever() {
        val base = "f".repeat(48)
        var fallbackCalls = 0
        var existsCalls = 0
        val error = runCatching {
            LocalStorage.allocateUniqueDirName(
                base,
                fallbackSuffix = { fallbackCalls++; "fallback" },
                maxSequentialAttempts = 3,
                fallbackAttempts = 4,
            ) {
                existsCalls++
                true
            }
        }.exceptionOrNull()

        assertTrue("应抛出明确错误而不是无限循环: $error", error is IllegalStateException)
        assertEquals("兜底尝试必须受上限约束", 4, fallbackCalls)
        assertEquals("顺序 + 兜底 + 初始检查的调用次数必须固定", 1 + 3 + 4, existsCalls)
    }
}
