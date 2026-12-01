package io.github.jackwener.dsh.feature.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.pressable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CodeEditorScreen(
    path: String,
    onBack: () -> Unit,
    vm: CodeEditorViewModel = hiltViewModel(),
) {
    val c = Dsh.colors
    val dir by vm.currentDir.collectAsStateWithLifecycle()
    val file by vm.currentFile.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val text by vm.text.collectAsStateWithLifecycle()
    val saved by vm.savedText.collectAsStateWithLifecycle()
    val tooLarge by vm.tooLarge.collectAsStateWithLifecycle()
    val page by vm.previewPage.collectAsStateWithLifecycle()
    val nextPage by vm.hasNextPage.collectAsStateWithLifecycle()
    val size by vm.fileSize.collectAsStateWithLifecycle()
    val savedAt by vm.savedAt.collectAsStateWithLifecycle()
    var showHidden by rememberSaveable(path) { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable(path, file) { mutableStateOf(false) }
    val active = file
    val dirty = active != null && !tooLarge && text != saved
    val parent = remember(dir) { dir.takeIf { it.isNotEmpty() }?.let { File(it).parent } }
    val back: () -> Unit = {
        when {
            saving -> Unit
            dirty -> confirmDiscard = true
            active != null -> vm.browse(dir)
            parent != null -> vm.browse(parent)
            else -> onBack()
        }
    }

    LaunchedEffect(vm, path) { vm.enter(path) }
    BackHandler(onBack = back)

    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding()) {
        DTopBar(
            title = if (active == null) File(dir).name.ifBlank { "/" }
            else File(active).name + if (dirty) " •" else "",
            onBack = back,
        ) {
            if (active == null) {
                IconBtn(
                    res = R.drawable.dsw_refresh_outline,
                    onClick = { vm.browse(dir) },
                    contentDescription = "刷新目录",
                    enabled = dir.isNotEmpty() && !loading,
                )
            } else if (!tooLarge) {
                DButton(
                    text = if (saving) "保存中" else "保存",
                    onClick = { active?.let { f -> vm.save(f) {} } },
                    modifier = Modifier.heightIn(min = 40.dp),
                    variant = BtnVariant.Primary,
                    size = BtnSize.Sm,
                    enabled = dirty && !saving && !loading,
                )
            }
        }

        if (active == null) {
            val visible = remember(entries, showHidden) {
                entries.orEmpty().filter { showHidden || !it.name.startsWith('.') }
            }
            Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 16.dp)) {
                key(dir) {
                    Text(
                        dir, Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                        style = DshType.tiny10, color = c.labelCaption, maxLines = 1,
                    )
                }
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    FilterPill("显示隐藏文件", showHidden, { showHidden = !showHidden })
                }
                when {
                    loading || dir.isEmpty() -> Spinner()
                    error != null -> EmptyNote("读不了这个目录：${error.orEmpty()}")
                    visible.isEmpty() -> EmptyNote(
                        if (entries.isNullOrEmpty()) "这个目录是空的" else "只有隐藏文件"
                    )
                    else -> key(dir) {
                        LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState()) {
                            items(visible, key = { it.path }) { entry ->
                                Row(
                                    Modifier.fillMaxWidth().pressable(onClick = {
                                        if (entry.directory) vm.browse(entry.path) else vm.open(entry.path)
                                    }).heightIn(min = 48.dp).padding(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painterResource(
                                            if (entry.directory) R.drawable.dsw_folder_open_outline
                                            else R.drawable.dsw_code_outline
                                        ),
                                        contentDescription = if (entry.directory) "目录" else "文件",
                                        modifier = Modifier.size(20.dp),
                                        tint = if (entry.directory) c.business else c.labelSecondary,
                                    )
                                    Text(
                                        entry.name, Modifier.weight(1f), style = DshType.s14,
                                        color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!entry.directory) {
                                        Text(humanSize(entry.size), style = DshType.xxs12, color = c.labelTertiary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                when {
                    loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) }
                    tooLarge && page < 0 -> Column(Modifier.padding(16.dp)) {
                        EmptyNote("文件太大，手机上不打开（>200K 字符）")
                        error?.let { EmptyNote("预览失败：$it") }
                        DButton("只读预览", { vm.preview(0) }, Modifier.heightIn(min = 40.dp))
                    }
                    error != null && !dirty && !tooLarge -> EmptyNote("读不了这个文件：${error.orEmpty()}")
                    else -> {
                        val lines = remember(text) { 1 + text.count { it == '\n' } }
                        key(active, page) {
                            EditorBody(
                                text, lines, vm::edit, enabled = !tooLarge, saving = saving,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }
                        if (tooLarge) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconBtn(
                                    R.drawable.dsw_chevron_left_outline, { vm.preview(page - 1) },
                                    contentDescription = "上一页", enabled = page > 0,
                                )
                                Text("只读预览 · 第 ${page + 1} 页", style = DshType.xs13, color = c.labelSecondary)
                                IconBtn(
                                    R.drawable.dsw_chevron_right_outline, { vm.preview(page + 1) },
                                    contentDescription = "下一页", enabled = nextPage,
                                )
                            }
                        }
                        val stamp = remember(savedAt) {
                            savedAt?.let { SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(it)) }
                        }
                        val status = buildString {
                            if (tooLarge) append("本页 ")
                            append("$lines 行 · ${text.length} 字符 · ${humanSize(size)}")
                            if (stamp != null && !dirty) append(" · 已保存 $stamp")
                        }
                        error?.let {
                            Text(
                                "${if (tooLarge) "预览失败" else "保存失败"}：$it",
                                Modifier.padding(horizontal = 12.dp), style = DshType.xs13, color = c.error,
                            )
                        }
                        Text(
                            status, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            style = DshType.tiny10, color = c.labelTertiary,
                        )
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        DDialog(
            onDismiss = { confirmDiscard = false },
            title = "放弃未保存的修改？",
            buttons = {
                DButton("继续编辑", { confirmDiscard = false }, variant = BtnVariant.Outline)
                DButton("放弃修改", {
                    confirmDiscard = false
                    vm.browse(dir)
                }, variant = BtnVariant.Danger)
            },
        ) {
            Text("返回目录后，这次修改不会保留。", style = DshType.s14, color = c.labelSecondary)
        }
    }
}

@Composable
private fun EditorBody(
    text: String,
    lines: Int,
    onEdit: (String) -> Unit,
    enabled: Boolean,
    saving: Boolean,
    modifier: Modifier,
) {
    val c = Dsh.colors
    val style = DshType.mono13
    val lineHeight = style.lineHeight.takeUnless { it == TextUnit.Unspecified } ?: 19.sp
    val numbers = remember(lines) { (1..lines).joinToString("\n") }
    BoxWithConstraints(modifier) {
        val viewportHeight = maxHeight
        val textWidth = (maxWidth - 40.dp).coerceAtLeast(1.dp)
        Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                numbers,
                Modifier.width(40.dp).padding(end = 4.dp),
                style = style.copy(lineHeight = lineHeight, color = c.labelCaption),
                textAlign = TextAlign.End,
                softWrap = false,
                color = c.labelCaption,
            )
            // 正文横向滚动而不折行，行号与正文共用外层纵向滚动。
            Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState())) {
                BasicTextField(
                    value = text,
                    onValueChange = onEdit,
                    modifier = Modifier.widthIn(min = textWidth).heightIn(min = viewportHeight),
                    enabled = enabled,
                    readOnly = saving,
                    singleLine = false,
                    maxLines = Int.MAX_VALUE,
                    textStyle = style.copy(color = c.labelPrimary, lineHeight = lineHeight),
                    cursorBrush = SolidColor(c.business),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        keyboardType = KeyboardType.Ascii,
                    ),
                )
            }
        }
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
}
