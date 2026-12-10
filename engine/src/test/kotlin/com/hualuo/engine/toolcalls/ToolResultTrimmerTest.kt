package com.hualuo.engine.toolcalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ToolResultTrimmer contract: default limit 64_000, hard cap 262_144,
 * explicit limit is clamped, short text unchanged, over-limit keeps the
 * head and accounts for the cut.
 */
class ToolResultTrimmerTest {

    @Test
    fun defaultsAre64kAndHardCap256k() {
        assertEquals(64_000, ToolResultTrimmer.RESULT_LIMIT)
        assertEquals(262_144, ToolResultTrimmer.HARD_LIMIT)
    }

    @Test
    fun shortTextUnchanged() {
        val text = "hello"
        assertEquals(text, ToolResultTrimmer.trim(text))
    }

    @Test
    fun defaultLimitKeeps64kHeadAndAccountsCut() {
        val text = "a".repeat(70_000)
        val out = ToolResultTrimmer.trim(text)
        assertTrue(out.startsWith("a".repeat(100)))
        assertTrue(out.contains("省了 6000 字"))
    }

    @Test
    fun explicitLimitAboveHardCapIsClamped() {
        val text = "b".repeat(300_000)
        val out = ToolResultTrimmer.trim(text, limit = Int.MAX_VALUE)
        assertTrue(out.contains("省了 ${300_000 - 262_144} 字"))
        assertFalse(out.length > 262_144 + 100)
    }

    @Test
    fun explicitSmallerLimitHonored() {
        val text = "c".repeat(5_000)
        val out = ToolResultTrimmer.trim(text, limit = 1_000)
        assertTrue(out.contains("省了 4000 字"))
    }
}
