package io.github.jackwener.dsh.feature.workspace

/** Offsets are UTF-16 indices, as used by String and Compose TextRange. */
internal object EditorTextMath {
    const val MAX_MATCHES = 500
    data class Line(val number: Int, val offset: Int)
    data class Edit(val text: String, val caret: Int)

    fun matches(text: String, query: String): List<IntRange> = buildList {
        if (query.isEmpty()) return@buildList
        var from = 0
        while (size < MAX_MATCHES) {
            val hit = text.indexOf(query, startIndex = from, ignoreCase = true)
            if (hit < 0) break
            from = hit + query.length
            add(hit until from)
        }
    }

    /** One-based. Past EOF selects the beginning of the last line, not the last character. */
    fun lineStart(text: String, line: Int): Line {
        var number = 1
        var start = 0
        var i = 0
        while (number < line && i < text.length) {
            when (text[i++]) {
                '\r' -> if (i < text.length && text[i] == '\n') i++
                '\n' -> Unit
                else -> continue
            }
            start = i
            number++
        }
        return Line(number, start)
    }

    fun replace(text: String, snippet: String, anchor: Int, focus: Int = anchor): Edit {
        val start = minOf(anchor, focus).coerceIn(0, text.length)
        val end = maxOf(anchor, focus).coerceIn(0, text.length)
        return Edit(text.replaceRange(start, end, snippet), start + snippet.length)
    }
}