package io.github.jackwener.dsh.feature.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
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
import java.text.Collator
import java.util.Collections
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val PROJECTS = "/sdcard/Projects"
private val HOST_EXAMPLES = listOf("dev-example", "build-example", "user@host.example.invalid")

private enum class WorkspaceDialog { Sort, Add, Actions, Edit, Delete }

private enum class WorkspaceSort(val label: String) {
    Recent("最近使用"), Name("名称"), Manual("手动")
}

@Composable
fun WorkspacesScreen(
    onBack: () -> Unit,
    onOpenFiles: (path: String) -> Unit,
    onOpenChat: (id: String) -> Unit,
    vm: WorkspacesViewModel = hiltViewModel(),
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()

    var search by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(WorkspaceSort.Recent) }
    var manualIds by rememberSaveable { mutableStateOf<List<String>>(arrayListOf()) }
    var dialog by rememberSaveable { mutableStateOf<WorkspaceDialog?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingChatId by rememberSaveable { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val openChat by rememberUpdatedState(onOpenChat)

    val active = workspaces.firstOrNull { it.id == activeId && it.enabled }
    val selected = workspaces.firstOrNull { it.id == selectedId }
    val ordered = remember(workspaces, sort, manualIds) {
        when (sort) {
            WorkspaceSort.Recent -> workspaces // ViewModel 已按 lastUsedAt 降序排列。
            WorkspaceSort.Name -> {
                val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
                workspaces.sortedWith(compareBy<Workspace, String>(collator) { it.title }.thenBy { it.id })
            }
            WorkspaceSort.Manual -> {
                val rank = manualIds.withIndex().associate { (index, id) -> id to index }
                workspaces.sortedWith(
                    compareBy<Workspace> { rank[it.id] ?: Int.MAX_VALUE }
                        .thenBy { it.createdAt }
                        .thenBy { it.id },
                )
            }
        }
    }
    val query = search.orEmpty().trim()
    val visible = remember(ordered, query) {
        if (query.isEmpty()) ordered else ordered.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.path.contains(query, ignoreCase = true) ||
                it.location.contains(query, ignoreCase = true)
        }
    }

    fun move(index: Int, offset: Int) {
        val from = visible.getOrNull(index) ?: return
        val to = visible.getOrNull(index + offset) ?: return
        // 只交换两个可见项，搜索隐藏的工作区保持原位。
        val ids = ordered.mapTo(ArrayList<String>(ordered.size)) { it.id }
        Collections.swap(ids, ids.indexOf(from.id), ids.indexOf(to.id))
        manualIds = ids
    }

    fun showDialog(next: WorkspaceDialog, id: String? = null) {
        pendingChatId = null
        selectedId = id
        dialog = next
    }

    fun createLocal(path: String, name: String = "") {
        search = null
        vm.save(Workspace(id = "", name = name, path = path, kind = Workspace.KIND_LOCAL, enabled = true))
    }

    val close: () -> Unit = {
        dialog = null
        selectedId = null
    }

    LaunchedEffect(vm, pendingChatId) {
        val id = pendingChatId ?: return@LaunchedEffect
        vm.activate(id)
        // activate 异步写入设置；确认生效后再离开持有 ViewModel 的页面。
        val ready = withTimeoutOrNull(10_000L) {
            combine(vm.activeId, vm.workspaces) { current, rows ->
                current == id && rows.any { it.id == id && it.enabled }
            }.first { it }
        } == true
        if (pendingChatId != id) return@LaunchedEffect
        pendingChatId = null
        if (ready) openChat(id)
        else if (vm.notice.value == null) feedback = "未能确认工作区已切换，请重试"
    }

    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(3_000L)
            feedback = null
        }
    }

    Column(
        Modifier.fillMaxSize().background(c.bgBase)
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        DTopBar("工作区", onBack) {
            FilterPill("排序：${sort.label}", sort != WorkspaceSort.Recent, { showDialog(WorkspaceDialog.Sort) })
            IconBtn(
                if (search == null) R.drawable.dsw_search_outline else R.drawable.dsw_close_outline,
                {
                    pendingChatId = null
                    search = if (search == null) "" else null
                },
                contentDescription = if (search == null) "搜索工作区" else "关闭搜索",
            )
            IconBtn(
                R.drawable.dsw_project_add_outline,
                { showDialog(WorkspaceDialog.Add) },
                contentDescription = "新建工作区",
            )
        }

        search?.let { value ->
            val focus = remember { FocusRequester() }
            DInput(
                value, { search = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
                placeholder = "搜索名称或路径",
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        }

        if (active?.isRemote == true) {
            Text(
                "远程工作区：Agent 会用 SSH 在该目录下执行（需要本机有 ssh 与已配置的密钥或密码）",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                style = DshType.xs13, color = c.labelSecondary,
            )
        }
        (feedback ?: notice)?.let {
            Text(
                it, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                style = DshType.xs13, color = c.labelSecondary,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "当前工作区：${active?.title ?: "未选择"}",
                        style = DshType.s14m, color = c.labelPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text("新会话在下条消息前切换目录（引擎会重启一次）", style = DshType.xs13, color = c.labelTertiary)
                }
            }

            if (workspaces.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyNote("还没有工作区")
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DButton(PROJECTS, { createLocal(PROJECTS) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                            DButton(
                                "App 家目录", { createLocal(vm.homePath, "App 家目录") },
                                variant = BtnVariant.Outline, size = BtnSize.Sm,
                            )
                        }
                    }
                }
            } else if (visible.isEmpty()) {
                item(key = "no_matches") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyNote("没有匹配的工作区")
                        DButton("清除搜索", { search = "" }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                    }
                }
            }

            itemsIndexed(visible, key = { _, w -> "workspace:${w.id}" }) { index, w ->
                SettingsCard(Modifier.fillMaxWidth()) {
                    SettingsRow(
                        title = w.title,
                        description = w.location,
                        divider = false,
                        titleColor = if (w.enabled) c.labelPrimary else c.labelTertiary,
                        onClick = if (w.enabled) ({
                            pendingChatId = null
                            vm.activate(w.id)
                        }) else null,
                        trailing = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Tag(if (w.isRemote) "远程" else "本地", if (w.isRemote) Tone.Info else Tone.Neutral)
                                if (w.id == active?.id) Tag("当前", Tone.Info)
                                if (!w.enabled) Tag("已停用", Tone.Neutral)
                            }
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DButton(
                                "浏览文件", {
                                    pendingChatId = null
                                    onOpenFiles(w.path)
                                },
                                variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !w.isRemote,
                            )
                            DButton(
                                if (pendingChatId == w.id) "切换中" else "聊天",
                                { pendingChatId = w.id },
                                variant = BtnVariant.Ghost, size = BtnSize.Sm,
                                enabled = w.enabled && pendingChatId == null,
                            )
                            if (sort == WorkspaceSort.Manual) {
                                IconBtn(
                                    R.drawable.dsw_chevron_right_outline, { move(index, -1) },
                                    Modifier.rotate(-90f), contentDescription = "上移${w.title}",
                                    size = 32.dp, enabled = index > 0,
                                )
                                IconBtn(
                                    R.drawable.dsw_chevron_right_outline, { move(index, 1) },
                                    Modifier.rotate(90f), contentDescription = "下移${w.title}",
                                    size = 32.dp, enabled = index < visible.lastIndex,
                                )
                            }
                        }
                        IconBtn(
                            R.drawable.dsw_ellipsis_outline,
                            { showDialog(WorkspaceDialog.Actions, w.id) },
                            contentDescription = "${w.title}的更多操作",
                        )
                    }
                }
            }
        }
    }

    when (dialog) {
        WorkspaceDialog.Sort -> DDialog(
            onDismiss = close, title = "排序方式",
            buttons = { DButton("关闭", close, variant = BtnVariant.Ghost) },
        ) {
            val modes = WorkspaceSort.values()
            Segmented(
                modes.map { it.label }, sort.ordinal,
                { sort = modes[it]; close() }, Modifier.fillMaxWidth(),
            )
        }
        WorkspaceDialog.Actions -> selected?.let { w ->
            DDialog(
                onDismiss = close, title = w.title,
                buttons = { DButton("关闭", close, variant = BtnVariant.Ghost) },
            ) {
                WorkspaceDialogColumn {
                    SettingsRow("重命名 / 编辑", onClick = { dialog = WorkspaceDialog.Edit }, divider = false)
                    SettingsRow("复制路径", onClick = {
                        feedback = if (context.copyWorkspacePath(w.path)) "路径已复制" else "复制路径失败"
                        close()
                    })
                    SettingsRow(if (w.enabled) "停用工作区" else "启用工作区", onClick = {
                        vm.save(w.copy(enabled = !w.enabled))
                        close()
                    })
                    SettingsRow("删除工作区", onClick = { dialog = WorkspaceDialog.Delete }, titleColor = c.error)
                }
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
    var enabled by rememberSaveable(id) { mutableStateOf(original?.enabled ?: true) }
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
        WorkspaceDialogColumn(8.dp) {
            Text("名称", style = DshType.xs13m, color = c.labelSecondary)
            DInput(name, { name = it }, Modifier.fillMaxWidth(), placeholder = "留空使用目录名")
            Segmented(
                listOf("本地目录", "远程主机"), if (remote) 1 else 0,
                { remote = it == 1 }, Modifier.fillMaxWidth(),
            )
            if (remote) {
                Text("主机", style = DshType.xs13m, color = c.labelSecondary)
                DInput(host, { host = it }, Modifier.fillMaxWidth(), placeholder = "user@host 或 SSH 别名")
                Text(
                    "SSH 别名说明：可以填 user@host，也可以填 ~/.ssh/config 中已配置的别名。下方仅为示例。",
                    style = DshType.xs13, color = c.labelTertiary,
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HOST_EXAMPLES.forEach { example ->
                        FilterPill(example, host.trim() == example, { host = example })
                    }
                }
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
                        .distinct().forEach { shortcut ->
                            FilterPill(
                                if (shortcut == homePath) "App 家目录" else shortcut,
                                path == shortcut, { localPath = shortcut },
                            )
                        }
                }
                if (!valid) Text("本地路径必须以 / 开头", style = DshType.xs13, color = c.error)
            }

            SettingsRow(
                title = "启用到列表", divider = false, onClick = { enabled = !enabled },
                trailing = { DSwitch(enabled, { enabled = it }) },
            )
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
                                enabled = enabled,
                            ),
                        )
                    },
                    enabled = valid,
                )
            }
        }
    }
}

@Composable
private fun WorkspaceDialogColumn(
    gap: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scroll = if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.fillMaxWidth().then(scroll), verticalArrangement = Arrangement.spacedBy(gap), content = content)
    }
}

private fun Context.copyWorkspacePath(path: String): Boolean = runCatching {
    val clipboard = checkNotNull(getSystemService(ClipboardManager::class.java))
    clipboard.setPrimaryClip(ClipData.newPlainText("工作区路径", path))
}.isSuccess
