package io.github.jackwener.dsh.feature.workspace

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ModifierLocalBeyondBoundsLayout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FileDiffDialog(name: String, before: String, after: String, onDismiss: () -> Unit) {
    val colors = Dsh.colors
    key(name, before, after) {
        val result by produceState<FileDiff.Result?>(null) {
            value = withContext(Dispatchers.Default) { FileDiff.compare(before, after) }
        }
        DDialog(onDismiss, "差异 · ${name.substringAfterLast('/')}", buttons = {
            DButton("关闭", onDismiss, variant = BtnVariant.Outline)
        }) {
            val diff = result
            when {
                diff == null -> Text("正在比较…")
                diff.span != null -> {
                    val span = diff.span
                    Text("行数超过预览上限。首个差异位于第 ${span.offset + 1} 个 UTF-16 单元；以下数目不含相同首尾。")
                    Text("原文 ${span.oldEnd - span.offset} 个单元，新文 ${span.newEnd - span.offset} 个单元。")
                }
                diff.hunks.isEmpty() -> Text("内容一致")
                else -> {
                    if (diff.coarse) Text("改动较大，合并为一个替换区段显示。", style = DshType.xs13)
                    Text("− 原文　+ 修改后　·　↵ LF，␍ CR，∎ 无末尾换行", style = DshType.tiny10)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        for (hunk in diff.hunks) {
                            item { Text("@@ −${hunk.oldStart},${hunk.removed.size} +${hunk.newStart},${hunk.added.size} @@", style = DshType.xs13, color = colors.labelSecondary) }
                            items(hunk.removed.size) { i ->
                                Text("−${hunk.oldStart + i}  ${linePreview(hunk.removed[i])}", Modifier.horizontalScroll(rememberScrollState()), style = DshType.mono13, color = colors.error, maxLines = 1, softWrap = false)
                            }
                            items(hunk.added.size) { i ->
                                Text("+${hunk.newStart + i}  ${linePreview(hunk.added[i])}", Modifier.horizontalScroll(rememberScrollState()), style = DshType.mono13, color = colors.business, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun linePreview(line: String): String {
    val ending = when {
        line.endsWith("\r\n") -> "␍↵"
        line.endsWith('\n') -> "↵"
        line.endsWith('\r') -> "␍"
        else -> "∎"
    }
    val length = line.length - when (ending) { "␍↵" -> 2; "∎" -> 0; else -> 1 }
    val shown = minOf(length, 2000)
    return line.substring(0, shown) + (if (shown < length) "…〔省略 ${length - shown} 字符〕" else "") + ending
}