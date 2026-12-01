package io.github.jackwener.dsh.feature.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.workspace.Workspace

private const val PROJECTS = "/sdcard/Projects"
private enum class WorkspaceDialog { Add, Actions, Edit, Delete }

@Composable
fun WorkspacesScreen(
    onBack: () -> Unit,
    onOpenFiles: (path: String) -> Unit,
    vm: WorkspacesViewModel = hiltViewModel(),
) {
    val c = Dsh.colors
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf<WorkspaceDialog?>(null) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    val selected = workspaces.firstOrNull { it.id == selectedId }
    val active = workspaces.firstOrNull { it.id == activeId && it.enabled }
    val close = { dialog = null }

    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding()) {
        DTopBar("工作区", onBack) {
            IconBtn(
                R.drawable.dsw_project_add_outline,
                { dialog = WorkspaceDialog.Add },
                contentDescription = "新建工作区",
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "当前工作区：${active?.title ?: "未选择"}",
                        style = DshType.s14m,
                        color = c.labelPrimary,
                    )
                    Text(
                        "新会话在下条消息前切换目录（引擎会重启一次）",
                        style = DshType.xs13,
                        color = c.labelTertiary,
                    )
                    notice?.let { Text(it, style = DshType.xs13, color = c.labelSecondary) }
                }
            }
            if (workspaces.isEmpty()) {
                item(key = "empty") {
                    EmptyNote("还没有工作区。点右上角 + 添加一个目录，例如 /sdcard/Projects")
                }
            }
            workspaces.forEach { w ->
                item(key = "workspace:${w.id}") {
                    SettingsCard(Modifier.fillMaxWidth()) {
                        SettingsRow(
                            title = w.title,
                            description = w.location,
                            stacked = true,
                            onClick = if (w.enabled) ({ vm.activate(w.id) }) else null,
                            trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Tag(
                                        if (w.isRemote) "远程" else "本地",
                                        if (w.isRemote) Tone.Info else Tone.Neutral,
                                    )
                                    if (w.id == active?.id) Tag("当前", Tone.Neutral)
                                    if (!w.enabled) Tag("已停用", Tone.Neutral)
                                }
                            },
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DButton(
                                "浏览文件", { onOpenFiles(w.path) },
                                variant = BtnVariant.Ghost, size = BtnSize.Sm,
                                enabled = !w.isRemote,
                            )
                            IconBtn(
                                R.drawable.dsw_ellipsis_outline,
                                {
                                    selectedId = w.id
                                    dialog = WorkspaceDialog.Actions
                                },
                                contentDescription = "${w.title}的更多操作",
                            )
                        }
                    }
                }
            }
        }
    }

    when (dialog) {
        WorkspaceDialog.Actions -> selected?.let { w ->
            DDialog(
                onDismiss = close, title = w.title,
                buttons = { DButton("关闭", close, variant = BtnVariant.Ghost) },
            ) {
                SettingsRow("重命名 / 编辑", onClick = { dialog = WorkspaceDialog.Edit })
                SettingsRow(
                    "删除工作区", onClick = { dialog = WorkspaceDialog.Delete },
                    titleColor = c.error, divider = false,
                )
            }
        }
        WorkspaceDialog.Delete -> selected?.let { w ->
            DDialog(
                onDismiss = close, title = "删除工作区？",
                buttons = {
                    DButton("取消", close, variant = BtnVariant.Outline)
                    DButton("删除", { vm.delete(w.id); close() }, variant = BtnVariant.Danger)
                },
            ) {
                Text("从工作区列表移除“${w.title}”，不会删除目录中的文件。", style = DshType.s14, color = c.labelSecondary)
            }
        }
        WorkspaceDialog.Add, WorkspaceDialog.Edit -> {
            val creating = dialog == WorkspaceDialog.Add
            if (creating || selected != null) {
                WorkspaceEditor(
                    original = if (creating) null else selected,
                    homePath = vm.homePath,
                    onDismiss = close,
                    onSave = { vm.save(it); close() },
                )
            }
        }
        null -> Unit
    }
}

@Composable
private fun WorkspaceEditor(
    original: Workspace?,
    homePath: String,
    onDismiss: () -> Unit,
    onSave: (Workspace) -> Unit,
) {
    val c = Dsh.colors
    val id = original?.id
    var name by rememberSaveable(id) { mutableStateOf(original?.name.orEmpty()) }
    var remote by rememberSaveable(id) { mutableStateOf(original?.isRemote == true) }
    var host by rememberSaveable(id) { mutableStateOf(original?.host.orEmpty()) }
    var localPath by rememberSaveable(id) {
        mutableStateOf(original?.takeUnless { it.isRemote }?.path ?: PROJECTS)
    }
    var remotePath by rememberSaveable(id) {
        mutableStateOf(original?.takeIf { it.isRemote }?.path.orEmpty())
    }

    val path = (if (remote) remotePath else localPath).trim()
    val valid = if (remote) host.isNotBlank() && path.isNotEmpty() else path.startsWith('/')

    DDialog(
        onDismiss = onDismiss,
        title = if (original == null) "新建工作区" else "编辑工作区",
        buttons = {},
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("名称", style = DshType.xs13m, color = c.labelSecondary)
            DInput(name, { name = it }, Modifier.fillMaxWidth(), placeholder = "留空使用目录名")
            Segmented(
                listOf("本地目录", "远程主机"), if (remote) 1 else 0,
                { remote = it == 1 }, Modifier.fillMaxWidth(),
            )
            if (remote) {
                Text("主机", style = DshType.xs13m, color = c.labelSecondary)
                DInput(host, { host = it }, Modifier.fillMaxWidth(), placeholder = "user@host 或 SSH 别名")
            }
            Text(if (remote) "远端目录" else "本地目录", style = DshType.xs13m, color = c.labelSecondary)
            DInput(
                if (remote) remotePath else localPath,
                { if (remote) remotePath = it else localPath = it },
                Modifier.fillMaxWidth(),
                placeholder = if (remote) "远端项目路径" else PROJECTS,
            )
            if (!remote) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(PROJECTS, "/sdcard/Download", "/sdcard/DSH", "/sdcard", homePath)
                        .forEach { shortcut ->
                            FilterPill(
                                if (shortcut == homePath) "App 家目录" else shortcut,
                                path == shortcut,
                                { localPath = shortcut },
                            )
                        }
                }
                if (!valid) Text("本地路径必须以 / 开头", style = DshType.xs13, color = c.error)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                DButton("取消", onDismiss, variant = BtnVariant.Ghost)
                DButton(
                    "保存",
                    {
                        onSave(
                            (original ?: Workspace(id = "")).copy(
                                name = name.trim(),
                                path = path,
                                kind = if (remote) Workspace.KIND_REMOTE else Workspace.KIND_LOCAL,
                                host = if (remote) host.trim() else "",
                            ),
                        )
                    },
                    enabled = valid,
                )
            }
        }
    }
}
