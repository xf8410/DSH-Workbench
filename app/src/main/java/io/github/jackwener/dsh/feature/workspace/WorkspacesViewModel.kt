package io.github.jackwener.dsh.feature.workspace

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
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
    private val engine: EngineManager,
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

    private val changes = Mutex()

    fun activate(id: String) = change("切换失败") {
        val settings = repo.current()
        if (settings.activeWorkspace?.id == id) return@change
        if (settings.workspaces.none { it.id == id && it.enabled }) return@change

        repo.touchWorkspace(id)
        val running = engine.state.value.let {
            it == EngineState.Ready || it == EngineState.Starting
        }
        if (stopEngine() && running) _notice.value = "已切换，下条消息生效"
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

        // 当前目录发生变化时，也要让下一条消息使用新目录。
        if (existing != null && settings.activeWorkspace?.id == existing.id &&
            (existing.path != saved.path || existing.kind != saved.kind || existing.host != saved.host)
        ) {
            stopEngine()
        }
    }

    fun delete(id: String) = change("删除失败") {
        val wasActive = repo.current().activeWorkspaceId == id
        repo.deleteWorkspace(id)
        if (wasActive) {
            repo.setActiveWorkspace("")
            stopEngine()
        }
    }

    private suspend fun stopEngine(): Boolean = runCatching { engine.stop() }
        .onFailure {
            if (it is CancellationException) throw it
            _notice.value = "工作区已更新，但未能停止旧引擎"
        }
        .isSuccess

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
