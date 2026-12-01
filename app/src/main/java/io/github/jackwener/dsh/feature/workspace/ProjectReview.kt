package io.github.jackwener.dsh.feature.workspace

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import kotlinx.serialization.Serializable

internal object ProjectReview {
    data class Limits(val entries: Int = 2048, val texts: Int = 128, val bytes: Int = 2 * 1024 * 1024, val fileBytes: Int = 64 * 1024, val depth: Int = 8)

    @Serializable
    data class Snapshot(
        val root: String, val captured: Long, val texts: Map<String, String>,
        val children: Map<String, Set<String>>, val enumerated: Int, val bytesRead: Int, val skipped: Int,
    ) {
        // Only an exhausted directory iterator can testify that a specific child was absent.
        fun provesAbsent(path: String): Boolean {
            var parent = ""
            for (part in path.split('/')) {
                if (children[parent]?.contains(part) == false) return true
                parent = if (parent.isEmpty()) part else "$parent/$part"
            }
            return false
        }
    }

    enum class Kind(val label: String) { Added("新增"), Deleted("删除"), Modified("修改"), Unknown("未确认") }
    data class Change(val path: String, val kind: Kind, val before: String?, val after: String?)

    fun compare(before: Snapshot, after: Snapshot): List<Change> {
        require(before.root == after.root) { "项目目录与基线不一致" }
        return (before.texts.keys + after.texts.keys).sorted().mapNotNull { path ->
            val a = before.texts[path]
            val b = after.texts[path]
            val kind = when {
                a == b -> return@mapNotNull null
                a != null && b != null -> Kind.Modified
                a == null && before.provesAbsent(path) -> Kind.Added
                b == null && after.provesAbsent(path) -> Kind.Deleted
                else -> Kind.Unknown
            }
            Change(path, kind, a, b)
        }
    }

    private val skippedDirs = setOf("node_modules", "build", "dist", "out", "target", "vendor", "toolchains", "signing", "secrets", "credentials")
    private val extensions = setOf("kt", "kts", "java", "c", "h", "cpp", "hpp", "rs", "go", "py", "js", "jsx", "ts", "tsx", "html", "css", "md", "txt", "sh", "xml", "gradle")
    private fun eligibleName(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return !n.startsWith('.') && n !in skippedDirs && listOf("password", "credential", "private-key", "private_key", "keystore", "secret").none { it in n }
    }

    fun scan(path: Path, limits: Limits = Limits(), checkActive: () -> Unit = {}): Snapshot {
        require(limits.entries >= 0 && limits.texts >= 0 && limits.bytes >= 0 && limits.fileBytes >= 0 && limits.depth >= 0)
        checkActive()
        require(!Files.isSymbolicLink(path)) { "项目根目录是符号链接" }
        val root = path.toRealPath()
        require(root.parent != null) { "请选具体项目目录" }
        val rootAttrs = Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(rootAttrs.isDirectory) { "项目目录不存在" }
        val texts = linkedMapOf<String, String>()
        val complete = mutableMapOf<String, Set<String>>()
        var count = 0
        var spent = 0
        var skips = 0

        fun fileText(dir: SecureDirectoryStream<Path>, name: Path, attr: BasicFileAttributes): String? {
            if (texts.size >= limits.texts || attr.size() !in 0L..minOf(limits.fileBytes, limits.bytes - spent).toLong()) return null
            val buf = ByteBuffer.allocate(attr.size().toInt())
            dir.newByteChannel(name, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use { ch ->
                if (ch.size() != attr.size()) return null
                while (buf.hasRemaining()) {
                    checkActive()
                    val n = ch.read(buf)
                    if (n <= 0) return null
                    spent += n
                }
                if (ch.size() != attr.size()) return null
            }
            val end = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
            if (!end.isRegularFile || attr.fileKey() != end.fileKey() || attr.lastModifiedTime() != end.lastModifiedTime() || end.size() != attr.size()) return null
            buf.flip()
            val s = Charsets.UTF_8.newDecoder().decode(buf).toString()
            return s.takeUnless { text -> text.any { it.isISOControl() && it !in "\t\r\n\u000C" } }
        }

        fun walk(dir: SecureDirectoryStream<Path>, rel: String, depth: Int) {
            checkActive()
            val names = mutableListOf<Path>()
            val members = mutableSetOf<String>()
            val begin = dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
            val it = dir.iterator()
            var exhausted = true
            try {
                while (it.hasNext()) {
                    checkActive()
                    if (count == limits.entries) { exhausted = false; skips++; break }
                    val name = it.next().fileName
                    count++
                    if (!eligibleName(name.toString())) { skips++; continue }
                    members.add(name.toString())
                    names.add(name)
                }
            } catch (_: DirectoryIteratorException) { exhausted = false; skips++ }
            val end = dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
            if (exhausted && begin.lastModifiedTime() == end.lastModifiedTime()) complete[rel] = members
            for (name in names.sortedBy { it.toString() }) {
                checkActive()
                val key = if (rel.isEmpty()) name.toString() else "$rel/$name"
                try {
                    val attr = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                    when {
                        attr.isDirectory && depth < limits.depth && count < limits.entries ->
                            dir.newDirectoryStream(name, NOFOLLOW_LINKS).use { walk(it, key, depth + 1) }
                        attr.isRegularFile && name.toString().substringAfterLast('.', "").lowercase(Locale.ROOT) in extensions -> {
                            val text = fileText(dir, name, attr)
                            if (text != null) texts[key] = text else skips++
                        }
                        else -> skips++
                    }
                } catch (_: IOException) { skips++ } catch (_: SecurityException) { skips++ }
            }
        }
        Files.newDirectoryStream(root).use { dir ->
            val secure = dir as? SecureDirectoryStream<Path> ?: throw IOException("这个文件系统不支持按目录句柄读取项目")
            val opened = secure.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
            check(rootAttrs.fileKey() != null && rootAttrs.fileKey() == opened.fileKey()) { "项目根目录已变化" }
            walk(secure, "", 0)
            val now = Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            check(now.fileKey() == opened.fileKey() && now.isDirectory) { "项目根目录已变化" }
        }
        return Snapshot(root.toString(), System.currentTimeMillis(), texts, complete, count, spent, skips)
    }
}