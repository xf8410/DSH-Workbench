package io.github.jackwener.dsh.feature.workspace

import android.content.Context
import android.os.Environment
import android.util.AtomicFile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.pressable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Path
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private object Baselines {
    private const val MAX_STORED = 16 * 1024 * 1024
    val lock = Mutex()
    fun file(home: File, root: String): AtomicFile {
        val digest = MessageDigest.getInstance("SHA-256").digest(root.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(home, "project-review-v1/$digest.json"))
    }
    fun read(file: AtomicFile): ProjectReview.Snapshot? {
        val input = try { file.openRead() } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e else return null
        }
        return input.use {
            val n = it.channel.size()
            require(n in 1L..MAX_STORED.toLong()) { "基线大小异常" }
            val buf = ByteArray(n.toInt())
            java.io.DataInputStream(it).readFully(buf)
            check(it.read() == -1) { "基线在读取时发生变化" }
            Json.decodeFromString(ProjectReview.Snapshot.serializer(), buf.toString(Charsets.UTF_8))
        }
    }
    fun write(file: AtomicFile, data: ProjectReview.Snapshot) {
        val buf = Json.encodeToString(ProjectReview.Snapshot.serializer(), data).toByteArray()
        require(buf.size <= MAX_STORED) { "基线超过大小上限" }
        val parent = file.baseFile.parentFile ?: throw IOException("基线目录不存在")
        check(parent.isDirectory || parent.mkdirs()) { "基线目录不可写" }
        val out = file.startWrite()
        try { out.write(buf); file.finishWrite(out) } catch (e: Throwable) { file.failWrite(out); throw e }
    }
    fun remove(file: AtomicFile) {
        file.delete()
        check(!file.baseFile.exists() && !File("${file.baseFile}.bak").exists()) { "清除基线失败" }
    }
}

private fun Context.reviewTarget(path: Path): ProjectReview.Target {
    val shared = Environment.getExternalStorageDirectory()
    val appHome = File(filesDir, "home")
    val roots = mutableMapOf<Path, Path>()
    for (dir in listOf(shared, appHome)) {
        val canonical = dir.canonicalFile.toPath()
        roots[dir.toPath()] = canonical
        roots[canonical] = canonical
        if (dir == shared) for (alias in listOf(File("/sdcard"), File("/storage/self/primary"))) {
            if (alias.canonicalFile.toPath() == canonical) roots[alias.toPath()] = canonical
        }
    }
    return ProjectReview.target(path, roots)
}

private enum class ReviewOp { Open, Compare, Capture, Forget }
private data class ReviewResult(val base: ProjectReview.Snapshot?, val current: ProjectReview.Snapshot? = null, val changes: List<ProjectReview.Change> = emptyList())

@Composable
internal fun ProjectReviewDialog(root: String, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var op by remember(root) { mutableStateOf(ReviewOp.Open) }
    var revision by remember(root) { mutableIntStateOf(0) }
    var result by remember(root) { mutableStateOf<ReviewResult?>(null) }
    var error by remember(root) { mutableStateOf<String?>(null) }
    var busy by remember(root) { mutableStateOf(true) }
    var confirm by remember(root) { mutableStateOf<ReviewOp?>(null) }
    var selected by remember(root) { mutableStateOf<ProjectReview.Change?>(null) }
    fun run(next: ReviewOp) { busy = true; error = null; selected = null; op = next; revision++ }

    LaunchedEffect(root, revision) {
        val operation = op
        try {
            result = withContext(Dispatchers.IO) {
                val path = File(root).absoluteFile.toPath()
                val home = context.noBackupFilesDir
                val old = Baselines.file(home, path.normalize().toString())
                val ctx = currentCoroutineContext()
                Baselines.lock.withLock {
                    if (operation == ReviewOp.Forget) {
                        // Old baselines remain removable even if their root no longer exists or is now excluded.
                        val canonical = runCatching { context.reviewTarget(path).path.toString() }.getOrNull()
                        if (canonical != null) Baselines.remove(Baselines.file(home, canonical))
                        Baselines.remove(old)
                        return@withLock ReviewResult(null)
                    }
                    val project = context.reviewTarget(path)
                    val file = Baselines.file(home, project.path.toString())
                    val legacy = old.takeIf { it.baseFile != file.baseFile }
                    fun baseline() = Baselines.read(file) ?: legacy?.let(Baselines::read)
                    when (operation) {
                        ReviewOp.Open -> ReviewResult(baseline())
                        ReviewOp.Capture -> {
                            val snapshot = ProjectReview.scan(project) { ctx.ensureActive() }
                            ctx.ensureActive()
                            Baselines.write(file, snapshot)
                            legacy?.let(Baselines::remove)
                            ReviewResult(snapshot)
                        }
                        ReviewOp.Compare -> {
                            val base = baseline() ?: error("项目还没有基线")
                            val now = ProjectReview.scan(project) { ctx.ensureActive() }
                            ReviewResult(base, now, ProjectReview.compare(base, now))
                        }
                        ReviewOp.Forget -> error("unreachable")
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { result = result?.let { ReviewResult(it.base) }; error = e.localizedMessage ?: e.javaClass.simpleName }
        finally { busy = false }
    }

    DDialog(onDismiss, "项目差异", buttons = {
        DButton("关闭", onDismiss, variant = BtnVariant.Outline)
        if (result?.base != null) DButton("比较", { run(ReviewOp.Compare) }, enabled = !busy)
        else DButton("建立基线", { confirm = ReviewOp.Capture }, enabled = !busy)
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(root, style = DshType.xs13)
            error?.let { Text(it) }
            val data = result
            val base = data?.base
            if (busy) Text("正在读取…")
            if (base == null && !busy && error == null) Text("尚未建立基线。保存的是项目中可读的 UTF-8 源文件副本，仅存于此应用的私有目录。")
            if (base != null) {
                Text("基线：${DateFormat.getDateTimeInstance().format(Date(base.captured))} · ${base.texts.size} 个文本", style = DshType.xs13)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton("更新基线", { confirm = ReviewOp.Capture }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                    DButton("清除基线", { confirm = ReviewOp.Forget }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                }
            } else if (error != null && !busy) {
                DButton("清除旧基线", { confirm = ReviewOp.Forget }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
            if (data?.current != null) {
                Text("当前已读 ${data.current.texts.size} 个文本，跳过 ${data.current.skipped} 项；基线跳过 ${data.base?.skipped ?: 0} 项。", style = DshType.xs13)
                if (data.changes.isEmpty()) Text("已比较的文本中没有改动。")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 270.dp)) {
                    items(data.changes, key = { it.path }) { change ->
                        Text("${change.kind.label}  ${change.path}", Modifier.fillMaxWidth().pressable(onClick = { selected = change }), style = DshType.mono13)
                    }
                }
            }
        }
    }
    confirm?.let { next ->
        val forget = next == ReviewOp.Forget
        DDialog({ confirm = null }, if (forget) "清除此项目的基线？" else "保存当前项目基线？", buttons = {
            DButton("取消", { confirm = null }, variant = BtnVariant.Outline)
            DButton(if (forget) "清除" else "保存", { confirm = null; run(next) })
        }) { Text(if (forget) "仅移除应用内的基线副本，项目文件保持原样。" else "将当前可读源文件内容存在应用私有目录；旧基线会被替换。") }
    }
    selected?.let { change ->
        if (change.kind == ProjectReview.Kind.Unknown) {
            DDialog({ selected = null }, "未确认 · ${change.path}", buttons = { DButton("关闭", { selected = null }) }) {
                Text("至少一次扫描没有读到这个路径的文本，也没有证据表明它不存在。")
            }
        } else FileDiffDialog(change.path, change.before.orEmpty(), change.after.orEmpty()) { selected = null }
    }
}