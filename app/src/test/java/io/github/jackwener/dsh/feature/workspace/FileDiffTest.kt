package io.github.jackwener.dsh.feature.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileDiffTest {
    @Test fun exactInsertsDeletesAndNoFinalNewline() {
        fun check(a: String, b: String, expected: FileDiff.Hunk) {
            val result = FileDiff.compare(a, b)
            assertEquals(listOf(expected), result.hunks)
            assertFalse(result.coarse)
            assertNull(result.span)
        }
        check("", "new", FileDiff.Hunk(1, 1, emptyList(), listOf("new")))
        check("x\r\ny", "x\r\n", FileDiff.Hunk(2, 2, listOf("y"), emptyList()))
        check("a\r\nb\rc", "a\nb\rc", FileDiff.Hunk(1, 1, listOf("a\r\n"), listOf("a\n")))
        check("a\n", "a", FileDiff.Hunk(1, 1, listOf("a\n"), listOf("a")))
        assertTrue(FileDiff.compare("same\r", "same\r").hunks.isEmpty())
    }

    @Test fun separatedChangesUseIndependentOldAndNewCoordinates() {
        val r = FileDiff.compare("keep\na\nb\nmid\nc\nend", "keep\nx\nmid\ny\nend")
        assertEquals(listOf(
            FileDiff.Hunk(2, 2, listOf("a\n", "b\n"), listOf("x\n")),
            FileDiff.Hunk(5, 4, listOf("c\n"), listOf("y\n")),
        ), r.hunks)
        assertFalse(r.coarse)
    }

    @Test fun disjointLinesHaveABoundedCoarseHunk() {
        val a = "a\n".repeat(500)
        val b = "b\n".repeat(500)
        val r = FileDiff.compare("keep\n" + a + "tail", "keep\n" + b + "tail")
        assertTrue(r.coarse)
        assertNull(r.span)
        val h = r.hunks.single()
        assertEquals(2, h.oldStart)
        assertEquals(2, h.newStart)
        assertEquals(a, h.removed.joinToString(""))
        assertEquals(b, h.added.joinToString(""))
    }

    @Test fun tooManyLinesFallBackToExactUtf16Span() {
        val prefix = "\n".repeat(24001) + "\uD83D\uDE42"
        val r = FileDiff.compare(prefix + "a!", prefix + "xyz!")
        assertTrue(r.coarse)
        assertTrue(r.hunks.isEmpty())
        assertEquals(FileDiff.Span(prefix.length, prefix.length + 1, prefix.length + 3), r.span)
    }
}