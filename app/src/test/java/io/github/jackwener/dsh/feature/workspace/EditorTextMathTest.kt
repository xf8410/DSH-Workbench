package io.github.jackwener.dsh.feature.workspace

import io.github.jackwener.dsh.feature.workspace.EditorTextMath.Edit
import io.github.jackwener.dsh.feature.workspace.EditorTextMath.Line
import io.github.jackwener.dsh.feature.workspace.EditorTextMath.lineStart
import io.github.jackwener.dsh.feature.workspace.EditorTextMath.matches
import io.github.jackwener.dsh.feature.workspace.EditorTextMath.replace
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorTextMathTest {
    @Test fun searchKeepsOriginalRangesAndDoesNotOverlap() {
        assertEquals(listOf(0..2, 4..6, 8..10), matches("Foo foo FOO", "foo"))
        assertEquals(listOf(0..1, 2..3), matches("aaaaa", "aa"))
        assertEquals(emptyList<IntRange>(), matches("abc", ""))
        assertEquals(emptyList<IntRange>(), matches("abc", "z"))
    }

    @Test fun searchReturnsOnlyTheFirst500Hits() {
        val hits = matches("a".repeat(1200), "a")
        assertEquals(500, hits.size)
        assertEquals(0..0, hits.first())
        assertEquals(499..499, hits.last())
    }

    @Test fun jumpsToActualLineStartsIncludingFinalEmptyLine() {
        val text = "甲\r\n乙\r丙\n丁"
        assertEquals(Line(1, 0), lineStart(text, Int.MIN_VALUE))
        assertEquals(Line(2, 3), lineStart(text, 2))
        assertEquals(Line(3, 5), lineStart(text, 3))
        assertEquals(Line(4, 7), lineStart(text, Int.MAX_VALUE))
        assertEquals(Line(2, 3), lineStart("甲\r\n", 999))
        assertEquals(Line(1, 0), lineStart("", 999))
    }

    @Test fun toolbarInsertionReplacesEitherSelectionDirectionInUtf16Units() {
        val text = "甲🙂乙"
        val edit = Edit("甲中文乙", 3)
        assertEquals(edit, replace(text, "中文", 1, 3))
        assertEquals(edit, replace(text, "中文", 3, 1))
        assertEquals(Edit("甲乙", 1), replace(text, "", 3, 1))
        assertEquals(Edit("🙂", 2), replace("", "🙂", 0))
        assertEquals(Edit("a\tbc", 2), replace("abc", "\t", 1))
        assertEquals(Edit("!", 1), replace("abc", "!", 99, -9))
        assertEquals(Edit("abc!", 4), replace("abc", "!", 99))
    }
}