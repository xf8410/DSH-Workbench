package io.github.jackwener.dsh.core.remote

/** One entry of a remote directory, already reduced to what the list shows. */
internal data class RemoteEntry(
    val name: String,
    val directory: Boolean,
    val size: Long,
)

/**
 * What a directory listing is allowed to become. Pure: a hostile or huge listing cannot make the UI
 * allocate without bound, and a name that could not be displayed safely is dropped rather than shown
 * mangled.
 */
internal object RemoteListing {
    fun prepare(raw: List<RemoteEntry>, limit: Int = RemoteLimits.MAX_ENTRIES): List<RemoteEntry> {
        require(limit >= 0)
        if (limit == 0) return emptyList()
        val seen = HashSet<String>()
        val kept = ArrayList<RemoteEntry>(minOf(raw.size, limit))
        for (entry in raw) {
            if (kept.size == limit) break
            val name = RemotePaths.displayName(entry.name) ?: continue
            if (name == "." || name == "..") continue
            if (!seen.add(name)) continue
            kept += RemoteEntry(name, entry.directory, entry.size.coerceAtLeast(0))
        }
        // Directories first, then by name: the same order every time, independent of the host's ls.
        return kept.sortedWith(compareBy<RemoteEntry> { !it.directory }.thenBy { it.name })
    }

    /** The parent of [path] inside [root], or null when [path] is the root itself. */
    fun parent(root: String, path: String): String? {
        val base = RemotePaths.normalize(root)
        val current = RemotePaths.normalize(path)
        if (current == base) return null
        require(current.startsWith("$base/")) { "路径不在工作区内" }
        val cut = current.lastIndexOf('/')
        val parent = if (cut <= 0) "/" else current.substring(0, cut)
        return when {
            parent == base || parent.startsWith("$base/") -> parent
            else -> base
        }
    }
}