package io.github.jackwener.dsh.feature.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 编辑器里那些"纯算数"的行为固定下来：查找大小写不敏感、命中上限、
 * 行号换字符偏移、插入片段后的光标位置。ViewModel 里是同一套算法，
 * 这里用等价实现断言边界（ViewModel 依赖 Context，纯 JVM 测不了）。
 */
class EditorTextMathTest {
    private fun <T> expect(label: String, expected: T, actual: T) =
        assertEquals("$label：期望 <$expected>，实际 <$actual>", expected, actual)

    private fun matches(text: String, query: String): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<IntRange>()
        var from = 0
        while (out.size < MAX_MATCHES) {
            val start = text.indexOf(query, from, ignoreCase = true)
            if (start < 0) break
            out += start until start + query.length
            from = start + query.length
        }
        return out
    }

    private fun lineStart(text: String, line: Int): Int {
        if (line <= 1) return 0
        var index = 0
        repeat(line - 1) {
            val next = text.indexOf('\n', index)
            if (next < 0) return text.length
            index = next + 1
        }
        return index
    }

    private fun insert(text: String, snippet: String, offset: Int): Pair<String, Int> {
        val at = offset.coerceIn(0, text.length)
        return text.substring(0, at) + snippet + text.substring(at) to at + snippet.length
    }

    @Test fun searchIgnoresCaseAndSkipsEmptyQuery() {
        expect("大小写不敏感命中数", 3, matches("Foo foo FOO", "foo").size)
        expect("空查询没有命中", 0, matches("abc", "").size)
        expect("无命中返回空", 0, matches("abc", "zzz").size)
        expect("命中区间覆盖原文", 0 until 3, matches("Foo", "foo").single())
    }

    @Test fun searchIsCappedAtFiveHundred() {
        val text = "a".repeat(1200)
        val hits = matches(text, "a")
        expect("命中上限", MAX_MATCHES, hits.size)
        expect("最后一个命中的起点是第 500 个字符", MAX_MATCHES - 1, hits.last().first)
    }

    @Test fun lineStartClampsToTextLength() {
        val text = "one\ntwo\nthree"
        expect("第一行", 0, lineStart(text, 1))
        expect("第二行", 4, lineStart(text, 2))
        expect("第三行", 8, lineStart(text, 3))
        expect("越界行号夹到末尾", text.length, lineStart(text, 99))
        expect("零/负数行号夹到开头", 0, lineStart(text, 0))
    }

    @Test fun insertKeepsCaretAfterTheSnippet() {
        val (a, oa) = insert("abc", "  ", 1)
        expect("插入后的文本", "a  bc", a)
        expect("插入后的光标", 3, oa)
        val (b, ob) = insert("abc", "}", 3)
        expect("末尾插入", "abc}", b)
        expect("末尾插入的光标", 4, ob)
        val (c, _) = insert("", "x", 0)
        expect("空文本插入", "x", c)
    }

    private companion object {
        const val MAX_MATCHES = 500
    }
}
