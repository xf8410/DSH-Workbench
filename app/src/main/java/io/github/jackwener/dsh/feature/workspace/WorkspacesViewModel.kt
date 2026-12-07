package io.github.jackwener.dsh.feature.workspace

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.ProjectSessionBindings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.workspace.ProjectSessions
import io.github.jackwener.dsh.core.workspace.Workspace
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
class WorkspacesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: SettingsRepository,
    private val sessions: SessionStore,
    private val bindings: ProjectSessionBindings,
) : ViewModel() {
    val homePath: String = File(context.filesDir, "home").absolutePath

    val workspaces: StateFlow<List<Workspace>> = repo.settings
        .map { it.workspaces.sortedByDescending(Workspace::lastUsedAt) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeId: StateFlow<String> = repo.settings
        .map { it.activeWorkspaceId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Session the page should open; consumed once so recomposition does not reopen it. */
    private val _openSession = MutableStateFlow<String?>(null)
    val openSession: StateFlow<String?> = _openSession.asStateFlow()
    fun consumeOpenSession() { _openSession.value = null }

    private val changes = Mutex()

    /**
     * Only records the choice: the engine keeps its current directory while a task runs, and is
     * re-initialized before the next prompt when it is idle. Stopping it here would kill that task.
     */
    fun activate(id: String) = change("切换失败") {
        val settings = repo.current()
        if (settings.activeWorkspace?.id == id) return@change
        val target = settings.workspaces.firstOrNull { it.id == id && it.enabled } ?: return@change
        repo.touchWorkspace(id)
        if (sessions.hasEngineRuns() && settings.activeWorkspace?.path != target.path) {
            _notice.value = "有任务正在运行：当前引擎不会重启，新会话在下条消息前使用新目录"
        }
    }

    /**
     * 聊天: reopen this folder's own conversation, or bind a new id to it. A folder that already has a
     * running task elsewhere is not interrupted — the tap waits instead.
     */
    fun chatWith(id: String) = change("打开会话失败") {
        val settings = repo.current()
        val target = settings.workspaces.firstOrNull { it.id == id && it.enabled } ?: run {
            _notice.value = "工作区已被删除或停用"
            return@change
        }
        val active = settings.activeWorkspace
        val bound = bindings.sessionFor(id, target.path)
        when (ProjectSessions.plan(bound, target, active?.path, sessions.hasEngineRuns())) {
            ProjectSessions.Plan.Remote -> _notice.value = "远程工作区还没有接通 SSH，不能在这里聊天"
            ProjectSessions.Plan.NoPath -> _notice.value = "工作区路径无效，请先编辑为绝对目录"
            ProjectSessions.Plan.WaitForRuns -> _notice.value = "有任务正在运行：它结束或停掉之后再切到这个项目"
            ProjectSessions.Plan.Reuse -> {
                if (active?.id != id) repo.touchWorkspace(id)
                _openSession.value = bound
            }
            ProjectSessions.Plan.Create -> {
                val session = sessions.newSessionId()
                bindings.bind(id, target.path, session)
                if (active?.id != id) repo.touchWorkspace(id)
                _openSession.value = session
            }
        }
    }

    fun save(w: Workspace) = change("保存失败") {
        val settings = repo.current()
        val existing = settings.workspaces.firstOrNull { it.id == w.id }
        if (w.id.isNotBlank() && existing == null) {
            _notice.value = "工作区已被删除"
            return@change
        }

        val path = w.path.trim()
        val host = if (w.isRemote) w.host.trim() else ""
        require(if (w.isRemote) host.isNotEmpty() && path.isNotEmpty() else path.startsWith('/')) {
            "请检查工作区路径和主机"
        }
        val saved = w.copy(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = w.name.trim(),
            path = path,
            host = host,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            lastUsedAt = existing?.lastUsedAt ?: w.lastUsedAt,
        )
        repo.saveWorkspace(saved)

        // 目录变了：旧会话属于旧目录，不能再当这个工作区的会话用。
        if (existing != null && existing.path != saved.path) bindings.forget(saved.id)
        if (existing != null && settings.activeWorkspace?.id == existing.id &&
            (existing.path != saved.path || existing.kind != saved.kind || existing.host != saved.host) &&
            sessions.hasEngineRuns()
        ) {
            _notice.value = "目录已更新：有任务正在运行，引擎会在它结束后重启"
        }
    }

    fun delete(id: String) = change("删除失败") {
        val wasActive = repo.current().activeWorkspaceId == id
        repo.deleteWorkspace(id)
        bindings.forget(id)
        if (wasActive) repo.setActiveWorkspace("")
    }

    private fun change(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            changes.withLock {
                _notice.value = null
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _notice.value = "$failure：${e.localizedMessage ?: "请重试"}"
                }
            }
        }
    }
}