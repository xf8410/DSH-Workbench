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
    private const val POLICY = 2
    data class Limits(val entries: Int = 2048, val texts: Int = 128, val bytes: Int = 2 * 1024 * 1024, val fileBytes: Int = 64 * 1024, val depth: Int = 8)

    @Serializable
    data class Snapshot(
        val root: String, val captured: Long, val texts: Map<String, String>,
        val children: Map<String, Set<String>>, val enumerated: Int, val bytesRead: Int, val skipped: Int,
        val rootId: String? = null, val policy: Int = 0,
    ) {
        fun provesAbsent(path: String): Boolean {
            if (policy != POLICY || !eligiblePath(path)) return false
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
        require(before.policy == POLICY && after.policy == POLICY) { "扫描规则已更新，请重新建立基线" }
        require(before.root == after.root && before.rootId != null && before.rootId == after.rootId) { "项目目录已被替换，请重新建立基线" }
        return (before.texts.keys + after.texts.keys).asSequence().filter(::eligiblePath).sorted().mapNotNull { path ->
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
        }.toList()
    }

    private val skippedNames = setOf("node_modules", "build", "dist", "out", "target", "vendor", "toolchains", "signing", "secrets", "credentials", "keys", "ssh", "gnupg", "build.gradle", "build.gradle.kts", "gradle.properties", "local.properties")
    private val sensitive = listOf("password", "passwd", "credential", "private-key", "private_key", "keystore", "secret", "token", "id_rsa", "id_ed25519", "apikey", "api_key", "api-key")
    private val authName = Regex("(^|[^a-z0-9])(auth|oauth|key|keys)([^a-z0-9]|$)")
    private val extensions = setOf("kt", "kts", "java", "c", "h", "cpp", "hpp", "rs", "go", "py", "js", "jsx", "ts", "tsx", "html", "css", "md", "txt", "sh", "xml", "gradle")
    private fun eligibleName(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return n.isNotEmpty() && !n.startsWith('.') && n !in skippedNames && sensitive.none { it in n } && !authName.containsMatchIn(n) && name.none { it.isISOControl() }
    }
    private fun textName(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in extensions
    private fun eligiblePath(path: String) = path.split('/').all(::eligibleName) && textName(path.substringAfterLast('/'))

    data class Target(val anchor: Path, val path: Path)

    /** Translate only platform-provided aliases. User-controlled links below the anchor stay unresolved. */
    fun target(path: Path, anchors: Map<Path, Path>): Target {
        require(path.isAbsolute && path == path.normalize()) { "请选择绝对项目路径，不要包含 . 或 .." }
        val alias = anchors.keys.filter { path.startsWith(it) }.maxByOrNull { it.nameCount } ?: error("请选择共享存储或应用家目录下的具体项目")
        val rel = alias.relativize(path)
        require(rel.toString().isNotEmpty() && rel.all { eligibleName(it.toString()) }) { "请选择具体项目，不能为存储根目录或排除的目录" }
        val anchor = anchors.getValue(alias)
        require(anchor.isAbsolute && anchor.toRealPath() == anchor) { "项目存储位置已变化" }
        return Target(anchor, anchor.resolve(rel))
    }

    fun scan(path: Path, limits: Limits = Limits(), checkActive: () -> Unit = {}): Snapshot {
        val anchor = requireNotNull(path.root) { "项目路径不是绝对路径" }
        return scan(target(path, mapOf(anchor to anchor)), limits, checkActive)
    }

    fun scan(target: Target, limits: Limits = Limits(), checkActive: () -> Unit = {}): Snapshot {
        require(limits.entries >= 0 && limits.texts >= 0 && limits.bytes >= 0 && limits.fileBytes >= 0 && limits.depth >= 0)
        checkActive()
        val root = target.path
        require(root.isAbsolute && root == root.normalize() && root != target.anchor && root.startsWith(target.anchor))
        val parts = target.anchor.relativize(root).toList()
        require(parts.size <= 64 && parts.all { eligibleName(it.toString()) }) { "项目目录不参与扫描" }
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
            if (!end.isRegularFile || attr.fileKey() == null || attr.fileKey() != end.fileKey() || attr.lastModifiedTime() != end.lastModifiedTime() || end.size() != attr.size()) return null
            buf.flip()
            val s = Charsets.UTF_8.newDecoder().decode(buf).toString()
            return s.takeUnless { text -> text.any { it.isISOControl() && it !in "\t\r\n\u000C" } }
        }

        fun walk(dir: SecureDirectoryStream<Path>, rel: String, depth: Int) {
            checkActive()
            val names = mutableListOf<Path>()
            val members = mutableSetOf<String>()
            val view = dir.getFileAttributeView(BasicFileAttributeView::class.java)
            val begin = view.readAttributes()
            val it = dir.iterator()
            var exhausted = true
            try {
                while (it.hasNext()) {
                    checkActive()
                    if (count == limits.entries) { exhausted = false; skips++; break }
                    val name = it.next().fileName
                    count++
                    if (!eligibleName(name.toString())) { skips++; continue }
                    names.add(name)
                }
            } catch (_: DirectoryIteratorException) { exhausted = false; skips++ }
            for (name in names.sortedBy { it.toString() }) {
                checkActive()
                val part = name.toString()
                val key = if (rel.isEmpty()) part else "$rel/$part"
                try {
                    val childView = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
                    val attr = childView.readAttributes()
                    // A link or non-directory can mask the old subtree; its name is positive evidence.
                    members.add(part)
                    when {
                        attr.isDirectory && depth < limits.depth && count < limits.entries -> {
                            dir.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
                                val opened = child.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
                                check(attr.fileKey() != null && attr.fileKey() == opened.fileKey()) { "扫描时子目录已更换" }
                                walk(child, key, depth + 1)
                                check(childView.readAttributes().fileKey() == opened.fileKey()) { "扫描时子目录已更换" }
                            }
                        }
                        attr.isRegularFile && textName(part) -> {
                            val text = fileText(dir, name, attr)
                            if (text != null) texts[key] = text else skips++
                        }
                        else -> skips++
                    }
                } catch (_: IOException) { members.add(part); skips++ } catch (_: SecurityException) { members.add(part); skips++ }
            }
            if (exhausted && begin.lastModifiedTime() == view.readAttributes().lastModifiedTime()) complete[rel] = members
        }

        fun descend(dir: SecureDirectoryStream<Path>, at: Int): String {
            checkActive()
            if (at == parts.size) {
                val key = requireNotNull(dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()) { "文件系统不支持目录身份校验" }
                walk(dir, "", 0)
                return key.toString()
            }
            val name = parts[at]
            val view = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
            val before = view.readAttributes()
            require(before.isDirectory && !before.isSymbolicLink && before.fileKey() != null) { "项目路径包含符号链接或不可识别的目录" }
            return dir.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
                val opened = child.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
                check(opened.fileKey() == before.fileKey()) { "项目目录已变化" }
                descend(child, at + 1).also { check(view.readAttributes().fileKey() == opened.fileKey()) { "项目目录已变化" } }
            }
        }
        val anchorAttrs = Files.readAttributes(target.anchor, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(anchorAttrs.isDirectory && anchorAttrs.fileKey() != null)
        val id = Files.newDirectoryStream(target.anchor).use { dir ->
            val secure = dir as? SecureDirectoryStream<Path> ?: throw IOException("这个文件系统不支持按目录句柄读取项目")
            check(secure.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() == anchorAttrs.fileKey()) { "项目存储位置已变化" }
            descend(secure, 0).also { check(Files.readAttributes(target.anchor, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() == anchorAttrs.fileKey()) { "项目存储位置已变化" } }
        }
        return Snapshot(root.toString(), System.currentTimeMillis(), texts, complete, count, spent, skips, id, POLICY)
    }
}