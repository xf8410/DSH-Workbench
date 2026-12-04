package io.github.jackwener.dsh.feature.workspace

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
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
import io.github.jackwener.dsh.core.designsystem.DInput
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
import java.util.regex.Pattern
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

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

    val active = file
    val root = vm.rootDirectory
    var showHidden by rememberSaveable(path) { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable(path, active) { mutableStateOf(false) }
    var showSearch by rememberSaveable(path, active) { mutableStateOf(false) }
    var showDiff by rememberSaveable(path, active) { mutableStateOf(false) }
    var showReview by rememberSaveable(path) { mutableStateOf(false) }
    val dirty = active != null && !tooLarge && text != saved
    val canSearch = !loading && (if (tooLarge) page >= 0 else error == null || dirty)
    val parent = remember(dir, root) {
        if (root == null || dir.isEmpty()) null else {
            val base = File(root).toPath().toAbsolutePath().normalize()
            File(dir).toPath().toAbsolutePath().normalize().parent?.takeIf { it.startsWith(base) }?.toString()
        }
    }
    val back: () -> Unit = {
        val mode = EditorBack.action(vm.currentFile.value != null, !vm.tooLarge.value && vm.text.value != vm.savedText.value, vm.saving.value, parent != null)
        when (mode) {
            EditorBack.WaitForSave -> Unit
            EditorBack.ConfirmDiscard -> confirmDiscard = true
            EditorBack.CloseFile -> vm.browse(vm.currentDir.value)
            EditorBack.UpDirectory -> parent?.let { vm.browse(it) }
            EditorBack.Leave -> onBack()
        }
    }

    EditorLocalBack(EditorBack.action(active != null, dirty, saving, parent != null), confirmDiscard || showDiff || showReview, back)
    LaunchedEffect(vm, path) { vm.enter(path) }
    LaunchedEffect(vm, active, showSearch) {
        if (!showSearch) vm.setQuery("")
    }

    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding()) {
        DTopBar(
            title = if (active == null) File(dir).name.ifBlank { "/" }
            else File(active).name + if (dirty) " •" else "",
            onBack = back,
        ) {
            if (active == null) {
                IconBtn(R.drawable.dsw_compare_split_outline, { showReview = true }, contentDescription = "项目差异", enabled = root != null && !loading)
                IconBtn(
                    res = R.drawable.dsw_refresh_outline,
                    onClick = { vm.browse(dir) },
                    contentDescription = "刷新目录",
                    enabled = dir.isNotEmpty() && !loading,
                )
            } else {
                if (dirty) IconBtn(R.drawable.dsw_compare_split_outline, { showDiff = true }, contentDescription = "未保存的差异")
                IconBtn(
                    res = if (showSearch) R.drawable.dsw_close_outline else R.drawable.dsw_search_outline,
                    onClick = { showSearch = !showSearch },
                    contentDescription = if (showSearch) "关闭查找" else "查找",
                    enabled = canSearch,
                )
                if (!tooLarge) {
                    DButton(
                        text = if (saving) "保存中" else "保存",
                        onClick = { vm.save(active) {} },
                        modifier = Modifier.heightIn(min = 40.dp),
                        variant = BtnVariant.Primary,
                        size = BtnSize.Sm,
                        enabled = dirty && !saving && !loading,
                    )
                }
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
                    loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Spinner(20.dp)
                    }
                    tooLarge && page < 0 -> Column(Modifier.padding(16.dp)) {
                        EmptyNote("文件太大，手机上不打开（>200K 字符）")
                        error?.let { EmptyNote("预览失败：$it") }
                        DButton("只读预览", { vm.preview(0) }, Modifier.heightIn(min = 40.dp))
                    }
                    error != null && !dirty && !tooLarge -> EmptyNote("读不了这个文件：${error.orEmpty()}")
                    else -> {
                        val lines = remember(text) { EditorTextMath.lineStart(text, Int.MAX_VALUE).number }
                        key(active, page) {
                            EditorPane(
                                active = active, text = text, lines = lines, vm = vm,
                                showSearch = showSearch, readOnly = tooLarge || saving,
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

    if (showDiff && active != null) FileDiffDialog(active, saved, text) { showDiff = false }
    if (showReview && root != null) ProjectReviewDialog(root) { showReview = false }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorPane(
    active: String,
    text: String,
    lines: Int,
    vm: CodeEditorViewModel,
    showSearch: Boolean,
    readOnly: Boolean,
    modifier: Modifier,
) {
    var value by remember(active) { mutableStateOf(TextFieldValue(text)) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var preferredX by remember { mutableStateOf<Float?>(null) }
    var focused by remember { mutableStateOf(false) }
    var showJump by rememberSaveable { mutableStateOf(false) }
    var revealRequest by remember { mutableIntStateOf(0) }
    val editorFocus = remember { FocusRequester() }
    val reveal = remember { BringIntoViewRequester() }
    val caretRequest by vm.caretRequest.collectAsStateWithLifecycle()

    fun select(range: TextRange) {
        preferredX = null
        value = value.copy(selection = range, composition = null)
        revealRequest++
    }

    LaunchedEffect(text) {
        if (value.text != text && vm.text.value == text) {
            preferredX = null
            value = TextFieldValue(text)
        }
    }
    LaunchedEffect(caretRequest) {
        caretRequest?.let { offset ->
            if (vm.caretRequest.value == offset) {
                select(TextRange(offset.coerceIn(0, value.text.length)))
                vm.consumeCaretRequest()
                editorFocus.requestFocus()
            }
        }
    }
    LaunchedEffect(revealRequest) {
        if (revealRequest == 0) return@LaunchedEffect
        // 查找框持有焦点时，正文不会自动滚动；插入后还要等新文本完成排版。
        val result = snapshotFlow { layout?.takeIf { it.layoutInput.text.text == value.text } }
            .filterNotNull().first()
        val offset = value.selection.min.coerceIn(0, result.layoutInput.text.length)
        reveal.bringIntoView(result.getCursorRect(offset).inflate(1f))
    }

    Column(modifier) {
        if (showSearch) {
            SearchBar(
                vm = vm,
                onMatch = { match ->
                    if (value.text == vm.text.value) {
                        if (match != null && match.first >= 0 && match.last < value.text.length) {
                            select(TextRange(match.first, match.last + 1))
                        } else if (match == null && !value.selection.collapsed) {
                            value = value.copy(selection = TextRange(value.selection.start), composition = null)
                        }
                    }
                },
                onJump = { showJump = true },
            )
        }
        EditorBody(
            active = active,
            value = value,
            lines = lines,
            readOnly = readOnly,
            onValueChange = {
                if (it.text == value.text || (!readOnly && !vm.saving.value)) {
                    if (it.selection != value.selection || it.text != value.text) preferredX = null
                    value = it
                    vm.edit(it.text)
                }
            },
            onTextLayout = { layout = it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            fieldModifier = Modifier.focusRequester(editorFocus).onFocusChanged { focused = it.isFocused }
                .bringIntoViewRequester(reveal),
        )

        if (!readOnly && focused && !showJump && WindowInsets.ime.getBottom(LocalDensity.current) > 0) {
            EditAssistBar { label ->
                if (vm.saving.value || vm.loading.value || vm.text.value != value.text) return@EditAssistBar
                val selection = value.selection
                when (label) {
                    "←", "→" -> select(TextRange(horizontalCaret(value, right = label == "→")))
                    "↑", "↓" -> {
                        val result = layout?.takeIf { it.layoutInput.text.text == value.text }
                            ?: return@EditAssistBar
                        val at = selection.end
                        val line = result.getLineForOffset(at)
                        val target = (line + if (label == "↑") -1 else 1).coerceIn(0, result.lineCount - 1)
                        val x = preferredX ?: result.getCursorRect(at).left
                        val y = (result.getLineTop(target) + result.getLineBottom(target)) / 2f
                        val next = if (target == line) at else result.getOffsetForPosition(Offset(x, y))
                        select(TextRange(next))
                        preferredX = x
                    }
                    else -> {
                        val snippet = if (label == "Tab") "\t" else label
                        val next = vm.replaceSelection(value.text, snippet, selection.start, selection.end)
                        val updated = vm.text.value
                        value = TextFieldValue(updated, TextRange(next.coerceIn(0, updated.length)))
                        preferredX = null
                        revealRequest++
                    }
                }
            }
        }
    }

    if (showJump) {
        JumpDialog(
            lines = lines,
            onDismiss = { showJump = false },
            onJump = {
                showJump = false
                vm.jumpToLine(it)
            },
        )
    }
}

@Composable
private fun SearchBar(
    vm: CodeEditorViewModel,
    onMatch: (IntRange?) -> Unit,
    onJump: () -> Unit,
) {
    val c = Dsh.colors
    val query by vm.query.collectAsStateWithLifecycle()
    val matches by vm.matches.collectAsStateWithLifecycle()
    val activeMatch by vm.activeMatch.collectAsStateWithLifecycle()
    val index = activeMatch.takeIf { it in matches.indices } ?: -1
    val focus = remember { FocusRequester() }

    fun selectCurrent() {
        onMatch(vm.matches.value.getOrNull(vm.activeMatch.value))
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DInput(
            query,
            {
                vm.setQuery(it)
                selectCurrent()
            },
            Modifier.weight(1f).focusRequester(focus),
            placeholder = "查找",
            singleLine = true,
        )
        Text("${index + 1}/${matches.size}", style = DshType.xxs12, color = c.labelSecondary, maxLines = 1)
        IconBtn(
            R.drawable.dsw_chevron_left_outline, { vm.previousMatch(); selectCurrent() },
            modifier = Modifier.rotate(90f), contentDescription = "上一个匹配", enabled = matches.isNotEmpty(),
        )
        IconBtn(
            R.drawable.dsw_chevron_right_outline, { vm.nextMatch(); selectCurrent() },
            modifier = Modifier.rotate(90f), contentDescription = "下一个匹配", enabled = matches.isNotEmpty(),
        )
        DButton(
            "#", onJump, Modifier.semantics { contentDescription = "跳转到行" },
            variant = BtnVariant.Outline, size = BtnSize.Sm,
        )
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        if (vm.query.value.isNotEmpty()) selectCurrent()
    }
}

@Composable
private fun JumpDialog(lines: Int, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    fun submit(digits: String) {
        digits.toIntOrNull()?.takeIf { it > 0 }?.let(onJump)
    }

    DDialog(
        onDismiss = onDismiss,
        title = "跳转到行",
        buttons = {
            DButton("取消", onDismiss, variant = BtnVariant.Outline)
            DButton(
                "跳转", { submit(input) }, variant = BtnVariant.Primary,
                enabled = (input.toIntOrNull() ?: 0) > 0,
            )
        },
    ) {
        DInput(
            input,
            { raw ->
                val digits = raw.filter { it in '0'..'9' }
                input = digits
                if ('\n' in raw || '\r' in raw) submit(digits)
            },
            Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                    if (event.type == KeyEventType.KeyDown) submit(input)
                    true
                } else false
            },
            placeholder = "行号（1 至 $lines）",
            singleLine = false,
        )
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

private val assistKeys = listOf("Tab", "{", "}", "(", ")", "\"", "'", ":", ";", "←", "→", "↑", "↓")

@Composable
private fun EditAssistBar(onKey: (String) -> Unit) {
    val c = Dsh.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (label in assistKeys) {
            val description = when (label) {
                "Tab" -> "插入制表符"
                "←" -> "光标左移"
                "→" -> "光标右移"
                "↑" -> "光标上移"
                "↓" -> "光标下移"
                else -> "插入 $label"
            }
            Box(
                Modifier.width(44.dp).heightIn(min = 44.dp).pressable(onClick = { onKey(label) })
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = DshType.mono13, color = c.labelPrimary, maxLines = 1)
            }
        }
    }
}

private fun horizontalCaret(value: TextFieldValue, right: Boolean): Int {
    val selection = value.selection
    if (!selection.collapsed) return if (right) selection.max else selection.min
    val at = selection.end
    val text = value.text
    return when {
        right && at == text.length -> at
        !right && at == 0 -> at
        right && text.startsWith("\r\n", at) -> at + 2
        !right && at >= 2 && text.startsWith("\r\n", at - 2) -> at - 2
        else -> Character.offsetByCodePoints(text, at, if (right) 1 else -1)
    }
}

@Composable
private fun EditorBody(
    active: String,
    value: TextFieldValue,
    lines: Int,
    readOnly: Boolean,
    onValueChange: (TextFieldValue) -> Unit,
    onTextLayout: (TextLayoutResult) -> Unit,
    modifier: Modifier,
    fieldModifier: Modifier,
) {
    val c = Dsh.colors
    val style = DshType.mono13
    val lineHeight = style.lineHeight.takeUnless { it == TextUnit.Unspecified } ?: 19.sp
    val numbers = remember(lines) { (1..lines).joinToString("\n") }
    val gutter = with(LocalDensity.current) {
        (13.sp.toDp() * (0.7f * lines.toString().length) + 8.dp).coerceAtLeast(40.dp)
    }
    val dark = c.bgBase.luminance() < 0.45f
    val syntax = remember(active, dark, c.labelSecondary, c.business) {
        Syntax.forExtension(File(active).extension.lowercase(Locale.ROOT), c.labelSecondary, c.business, dark)
    }
    val text = value.text
    val transformation = remember(text, syntax) {
        if (syntax == null || text.length > HIGHLIGHT_LIMIT) {
            VisualTransformation.None
        } else {
            val highlighted = syntax.highlight(text)
            VisualTransformation { source ->
                TransformedText(if (source.text == text) highlighted else source, OffsetMapping.Identity)
            }
        }
    }

    BoxWithConstraints(modifier) {
        val viewportHeight = maxHeight
        val textWidth = (maxWidth - gutter).coerceAtLeast(1.dp)
        Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                numbers, Modifier.width(gutter).padding(end = 4.dp),
                style = style.copy(lineHeight = lineHeight), color = c.labelCaption,
                textAlign = TextAlign.End, softWrap = false,
            )
            Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState())) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = fieldModifier.widthIn(min = textWidth).heightIn(min = viewportHeight),
                    readOnly = readOnly,
                    singleLine = false,
                    maxLines = Int.MAX_VALUE,
                    textStyle = style.copy(color = c.labelPrimary, lineHeight = lineHeight),
                    cursorBrush = SolidColor(c.business),
                    visualTransformation = transformation,
                    onTextLayout = onTextLayout,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        keyboardType = KeyboardType.Text,
                    ),
                )
            }
        }
    }
}

private const val HIGHLIGHT_LIMIT = 50_000
private const val C_COMMENT = """//[^\r\n]*|/\*[\s\S]*?(?:\*/|\z)"""
private const val HASH_COMMENT = """#[^\r\n]*"""
private const val SEPARATED_HASH_COMMENT = """(?<!\S)#[^\r\n]*"""
private const val DOUBLE_QUOTE = """["](?:[^"\\\r\n]++|\\[^\r\n]?)*+["]?"""
private const val SINGLE_QUOTE = """'(?:[^'\\\r\n]++|\\[^\r\n]?)*+'?"""
private const val QUOTED = "$DOUBLE_QUOTE|$SINGLE_QUOTE"
private const val TRIPLE_DOUBLE = """["]{3}[\s\S]*?(?:["]{3}|\z)"""
private const val TRIPLE_SINGLE = """'{3}[\s\S]*?(?:'{3}|\z)"""
private const val BACKTICK = """`(?:[^`\\]++|\\[\s\S]?)*+`?"""
private const val RUST_CHAR = """'(?:\\(?:u\{[\da-fA-F_]+\}|x[\da-fA-F]{2}|[^\r\n])|[^'\\\r\n])'"""
private const val NUMBER =
    """\b(?:0[xX][\da-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|\d[\d_]*(?:\.\d[\d_]*)?(?:[eE][+-]?\d[\d_]*)?)(?:[uU]?[lL]|[fFdDnNuU])?\b"""
private const val JS_WORDS =
    "async await break case catch class const continue debugger default delete do else export extends " +
        "false finally for from function get if import in instanceof let new null of return set static " +
        "super switch this throw true try typeof undefined var void while with yield"

private class Syntax(
    comments: String,
    strings: String,
    keywords: String,
    commentColor: Color,
    keywordColor: Color,
    dark: Boolean,
) {
    private val tokens = Pattern.compile("($comments)|($strings)|($NUMBER)|($keywords)")
    private val commentStyle = SpanStyle(color = commentColor)
    private val stringStyle = SpanStyle(color = if (dark) Color(0xFF98D6AD) else Color(0xFF24643B))
    private val numberStyle = SpanStyle(color = if (dark) Color(0xFFFFBE85) else Color(0xFF904A16))
    private val keywordStyle = SpanStyle(color = keywordColor)

    fun highlight(code: String): AnnotatedString = buildAnnotatedString {
        append(code)
        val matcher = tokens.matcher(code)
        while (matcher.find()) {
            val style = when {
                matcher.start(1) >= 0 -> commentStyle
                matcher.start(2) >= 0 -> stringStyle
                matcher.start(3) >= 0 -> numberStyle
                else -> keywordStyle
            }
            addStyle(style, matcher.start(), matcher.end())
        }
    }

    companion object {
        private fun words(value: String): String = "\\b(?:${value.replace(' ', '|')})\\b"

        fun forExtension(extension: String, comment: Color, keyword: Color, dark: Boolean): Syntax? = when (extension) {
            "kt", "kts" -> Syntax(C_COMMENT, "$QUOTED|$TRIPLE_DOUBLE", words(KOTLIN_WORDS), comment, keyword, dark)
            "java" -> Syntax(C_COMMENT, QUOTED, words(JAVA_WORDS), comment, keyword, dark)
            "json", "js", "jsx", "ts", "tsx", "mjs", "cjs" ->
                Syntax(C_COMMENT, "$QUOTED|$BACKTICK", words(JS_WORDS), comment, keyword, dark)
            "py" -> Syntax(HASH_COMMENT, "$QUOTED|$TRIPLE_DOUBLE|$TRIPLE_SINGLE", words(PY_WORDS), comment, keyword, dark)
            "rs" -> Syntax(C_COMMENT, "$QUOTED|$RUST_CHAR", words(RS_WORDS), comment, keyword, dark)
            "sh", "bash", "zsh", "yml", "yaml", "toml", "ini", "conf", "properties" ->
                Syntax(SEPARATED_HASH_COMMENT, QUOTED, words(SH_WORDS), comment, keyword, dark)
            "md", "markdown" -> Syntax(MD_HEADING, QUOTED, NEVER, comment, keyword, dark)
            else -> null
        }
    }
}

private const val NEVER = "(?!)"
private const val MD_HEADING = "(?m)^#{1,6}[^\\r\\n]*|^\\x60\\x60\\x60[\\s\\S]*?(?:^\\x60\\x60\\x60|\\z)"
private const val KOTLIN_WORDS =
    "as break class continue do else false for fun if in interface is null object package return super " +
        "this throw true try typealias typeof val var when while by catch constructor delegate dynamic field " +
        "file finally get import init param property receiver set setparam where actual abstract annotation " +
        "companion const crossinline data enum expect external final infix inline inner internal lateinit " +
        "noinline open operator out override private protected public reified sealed suspend tailrec vararg"
private const val JAVA_WORDS =
    "abstract assert boolean break byte case catch char class const continue default do double else enum " +
        "extends final finally float for goto if implements import instanceof int interface long native new " +
        "package private protected public return short static strictfp super switch synchronized this throw " +
        "throws transient try void volatile while var record sealed permits"
private const val PY_WORDS =
    "and as assert async await break class continue def del elif else except False finally for from global if " +
        "import in is lambda None nonlocal not or pass raise return True try while with yield match case self"
private const val RS_WORDS =
    "as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod " +
        "move mut pub ref return self Self static struct super trait true type unsafe use where while Box Option " +
        "Result String Vec Some None Ok Err"
private const val SH_WORDS =
    "if then else elif fi case esac for while until do done in function return local export readonly declare " +
        "unset shift exit exec eval source alias true false"

private fun humanSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
}