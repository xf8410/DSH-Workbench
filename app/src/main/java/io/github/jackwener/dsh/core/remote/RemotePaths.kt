package io.github.jackwener.dsh.core.remote

/**
 * Path and content rules for browsing a remote project. They are pure so they can be tested without a
 * server, and strict because every path here becomes a command or an SFTP request on someone's machine:
 * a name that escapes the workspace root is rejected, not "fixed" silently.
 */
internal object RemotePaths {
    private const val MAX_SEGMENTS = 64
    private const val MAX_LENGTH = 4096

    /** Absolute path inside [root] for a user-selected [relative] name. `..`, NUL and absolute input are refused. */
    fun resolve(root: String, relative: String): String {
        require(root.startsWith('/')) { "远端工作区目录必须是绝对路径" }
        require(relative.isNotEmpty()) { "路径为空" }
        require(!relative.startsWith('/')) { "只能选择工作区内的相对路径" }
        require(relative.none { it == '\u0000' }) { "路径里有非法字符" }
        val base = normalize(root)
        val parts = relative.split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.isNotEmpty() && parts.none { it == ".." }) { "路径不能跳出工作区" }
        require(parts.size <= MAX_SEGMENTS) { "目录层级过深" }
        val joined = listOf(base.trimEnd('/')).plus(parts).joinToString("/")
        require(joined.length <= MAX_LENGTH) { "路径过长" }
        return joined
    }

    /** The canonical form of an absolute directory: no trailing slash, `/` for the root itself. */
    fun normalize(path: String): String {
        require(path.startsWith('/')) { "必须是绝对路径" }
        require(path.none { it == '\u0000' || it == '\n' || it == '\r' }) { "路径里有非法字符" }
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.none { it == ".." }) { "路径里不能有 .." }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    /** One display line for a directory entry; a control character would corrupt the list. */
    fun displayName(name: String): String? =
        name.takeIf { it.isNotEmpty() && it.none { c -> c.isISOControl() } && it.length <= 255 }

    /** Sniff a NUL byte: the same rule the local editor uses to refuse a binary as text. */
    fun looksBinary(bytes: ByteArray): Boolean = bytes.any { it == 0.toByte() }
}

/**
 * Remote text handling. `text == null` means "this is not UTF-8 text" and must be shown as such —
 * never as an empty file, which would look like the file was blank and invite an overwrite.
 */
internal object RemoteText {
    data class View(val text: String?, val bytes: Int, val truncated: Boolean) {
        val readable: Boolean get() = text != null
    }

    fun decode(bytes: ByteArray, limit: Int = RemoteLimits.MAX_FILE_BYTES): View {
        require(limit >= 0)
        val truncated = bytes.size > limit
        val slice = if (truncated) bytes.copyOf(limit) else bytes
        val decoded = runCatching {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(slice)).toString()
        }.getOrNull()
        // A cut at the limit can split a multi-byte character: that is truncation, not a binary file.
        val text = decoded ?: if (truncated) runCatching {
            val end = slice.size
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(slice, 0, end - 1)).toString()
        }.getOrNull() else null
        return View(text, slice.size, truncated)
    }
}