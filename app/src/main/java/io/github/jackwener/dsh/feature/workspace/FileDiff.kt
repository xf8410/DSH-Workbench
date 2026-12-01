package io.github.jackwener.dsh.feature.workspace

/** Keeps original line endings. All reported line/character positions are one-based for display. */
internal object FileDiff {
    private const val LINE_LIMIT = 24_000
    private const val CELL_LIMIT = 200_000L
    data class Hunk(val oldStart: Int, val newStart: Int, val removed: List<String>, val added: List<String>)
    data class Span(val offset: Int, val oldEnd: Int, val newEnd: Int)
    data class Result(val hunks: List<Hunk>, val coarse: Boolean = false, val span: Span? = null)

    private fun split(text: String): List<String>? {
        val lines = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            when (text[i++]) {
                '\r' -> if (i < text.length && text[i] == '\n') i++
                '\n' -> Unit
                else -> continue
            }
            if (lines.size == LINE_LIMIT) return null
            lines.add(text.substring(start, i))
            start = i
        }
        if (start != text.length) {
            if (lines.size == LINE_LIMIT) return null
            lines.add(text.substring(start))
        }
        return lines
    }

    private fun byCharacters(a: String, b: String): Result {
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i++
        var x = a.length
        var y = b.length
        while (x > i && y > i && a[x - 1] == b[y - 1]) { x--; y-- }
        return Result(emptyList(), coarse = true, span = Span(i, x, y))
    }

    fun compare(before: String, after: String): Result {
        if (before == after) return Result(emptyList())
        val a = split(before) ?: return byCharacters(before, after)
        val b = split(after) ?: return byCharacters(before, after)
        var first = 0
        while (first < minOf(a.size, b.size) && a[first] == b[first]) first++
        var endA = a.size
        var endB = b.size
        while (endA > first && endB > first && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val n = endA - first
        val m = endB - first
        // Cap both the LCS table and repeated string comparisons. Large disjoint edits form one
        // honest replacement hunk rather than running a quadratic diff on the Android UI thread.
        val cells = (n + 1L) * (m + 1L)
        if (n == 0 || m == 0 || cells > CELL_LIMIT) {
            return Result(listOf(Hunk(first + 1, first + 1, a.subList(first, endA), b.subList(first, endB))), coarse = cells > CELL_LIMIT)
        }
        // Intern exact lines once: identical long lines need not be compared for every LCS cell.
        val ids = HashMap<String, Int>()
        fun id(line: String): Int = ids.getOrPut(line) { ids.size }
        val aa = IntArray(n) { id(a[first + it]) }
        val bb = IntArray(m) { id(b[first + it]) }
        val stride = m + 1
        val lcs = IntArray(cells.toInt())
        for (x in n - 1 downTo 0) for (y in m - 1 downTo 0) {
            val k = x * stride + y
            lcs[k] = if (aa[x] == bb[y]) 1 + lcs[k + stride + 1] else maxOf(lcs[k + stride], lcs[k + 1])
        }
        val hunks = ArrayList<Hunk>()
        var x = 0
        var y = 0
        while (x < n || y < m) {
            if (x < n && y < m && aa[x] == bb[y]) { x++; y++; continue }
            val startX = x
            val startY = y
            do {
                if (x < n && (y == m || lcs[(x + 1) * stride + y] >= lcs[x * stride + y + 1])) x++ else y++
            } while ((x < n || y < m) && !(x < n && y < m && aa[x] == bb[y]))
            hunks += Hunk(first + startX + 1, first + startY + 1, a.subList(first + startX, first + x), b.subList(first + startY, first + y))
        }
        return Result(hunks)
    }
}