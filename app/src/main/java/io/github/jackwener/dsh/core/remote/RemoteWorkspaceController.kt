package io.github.jackwener.dsh.core.remote

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Android-free holder of the approved pins; the Hilt side only supplies the private file. */
internal class SshPins(private val file: File) {
    private val store = RemotePins(file)
    fun get(alias: String): String? = store.get(alias)
    fun approve(alias: String, pin: String): String = store.approve(alias, pin)
    fun forget(alias: String) = store.forget(alias)
}

/**
 * One manual remote workspace, driven only by user actions: nothing here opens a socket until
 * [connect] is called, and nothing reconnects by itself. The password is never stored; it lives only
 * for the duration of a connect call.
 */
internal class RemoteWorkspaceController(
    private val connector: RemoteConnector,
    private val pins: SshPins,
    private val limits: RemoteLimits = RemoteLimits(),
) {
    sealed interface State {
        /** Nothing connected; the page shows the connect form. */
        data object Idle : State

        data object Connecting : State

        /** First contact: the user must approve this exact pin, then connect again. */
        data class NeedsApproval(val alias: String, val pin: String) : State

        data class Browser(val directory: String, val entries: List<RemoteEntry>) : State

        /** [version] is what a save compares against; null means the host could not report one. */
        data class File(
            val path: String,
            val text: String?,
            val truncated: Boolean,
            val bytes: Int,
            val version: RemoteFileVersion? = null,
        ) : State {
            val editable: Boolean get() = text != null && !truncated
        }

        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val lock = Mutex()
    private var session: RemoteTransport.Session? = null
    private var target: RemoteTarget? = null

    suspend fun connect(workspace: WorkspaceTarget, password: String) = lock.withLock {
        val parsed = try {
            RemoteTargets.parse(workspace.host, workspace.directory)
        } catch (e: IllegalArgumentException) {
            _state.value = State.Failed(e.message ?: "主机格式无效")
            return@withLock
        }
        closeSession()
        target = parsed
        _state.value = State.Connecting
        val secret = password.toCharArray()
        val result = try {
            connector.connect(parsed, pins.get(parsed.hostKeyAlias), secret, limits)
        } finally {
            secret.fill('\u0000')
        }
        when (result) {
            is ConnectResult.NeedsApproval -> _state.value = State.NeedsApproval(parsed.hostKeyAlias, result.pin)
            is ConnectResult.Refused -> _state.value = State.Failed(result.reason)
            is ConnectResult.Failed -> _state.value = State.Failed(result.message)
            is ConnectResult.Connected -> {
                session = result.session
                openLocked(parsed.directory)
            }
        }
    }

    /** Records the pin the user just saw, then connects again with the same password. */
    suspend fun approveAndConnect(workspace: WorkspaceTarget, pin: String, password: String) {
        val alias = runCatching { RemoteTargets.parse(workspace.host, workspace.directory).hostKeyAlias }.getOrNull()
        if (alias == null) {
            _state.value = State.Failed("主机格式无效")
            return
        }
        try {
            pins.approve(alias, pin)
        } catch (e: IllegalArgumentException) {
            _state.value = State.Failed(e.message ?: "指纹无效")
            return
        }
        connect(workspace, password)
    }

    suspend fun open(entry: RemoteEntry) = lock.withLock {
        val current = _state.value as? State.Browser ?: return@withLock
        val path = try {
            RemotePaths.resolve(current.directory, entry.name)
        } catch (e: IllegalArgumentException) {
            _state.value = State.Failed(e.message ?: "路径无效")
            return@withLock
        }
        if (entry.directory) openLocked(path) else readLocked(path)
    }

    /**
     * Save the file that is on screen. Only attempted when the host still reports the version that was
     * read; a conflict or an unknown acknowledgement leaves the buffer alone and says so.
     */
    suspend fun save(text: String) = lock.withLock {
        val current = _state.value as? State.File ?: return@withLock
        if (!current.editable) {
            _state.value = State.Failed("这个文件不能在这里保存")
            return@withLock
        }
        val active = session
        if (active == null) {
            _state.value = State.Failed("连接已断开")
            return@withLock
        }
        _state.value = try {
            when (val result = active.write(current.path, text.toByteArray(Charsets.UTF_8), current.version)) {
                is RemoteWriteResult.Ok -> current.copy(text = text, version = result.version, bytes = text.toByteArray().size)
                is RemoteWriteResult.Conflict -> State.Failed("文件已被别处修改或删除，本次没有写入；请重新打开再改")
                is RemoteWriteResult.Unknown -> State.Failed(result.reason)
            }
        } catch (e: Exception) {
            State.Failed(readFailure(e))
        }
    }

    /** Back to the parent directory, never above the workspace root. */
    suspend fun up() = lock.withLock {
        val current = _state.value as? State.Browser ?: return@withLock
        val root = target?.directory ?: return@withLock
        val parent = RemoteListing.parent(root, current.directory) ?: return@withLock
        if (parent != current.directory) openLocked(parent)
    }

    /** From a file back to the directory that holds it. */
    suspend fun closeFile() = lock.withLock {
        val current = _state.value as? State.File ?: return@withLock
        val root = target?.directory ?: return@withLock
        openLocked(RemoteListing.parent(root, current.path) ?: root)
    }

    fun disconnect() = closeSession()

    private fun closeSession() {
        runCatching { session?.close() }
        session = null
        if (_state.value !is State.Failed) _state.value = State.Idle
    }

    private fun openLocked(directory: String) {
        val active = session
        if (active == null) {
            _state.value = State.Failed("连接已断开")
            return
        }
        _state.value = try {
            // Prepared again here: a transport bug must not be able to put ".." or a control character on screen.
            State.Browser(directory, RemoteListing.prepare(active.list(directory)))
        } catch (e: Exception) {
            State.Failed(readFailure(e))
        }
    }

    private fun readLocked(path: String) {
        val active = session
        if (active == null) {
            _state.value = State.Failed("连接已断开")
            return
        }
        _state.value = try {
            val bytes = active.read(path, RemoteLimits.MAX_FILE_BYTES)
            val version = runCatching { active.stat(path) }.getOrNull()
            if (RemotePaths.looksBinary(bytes)) {
                State.File(path, text = null, truncated = false, bytes = bytes.size, version = version)
            } else {
                val view = RemoteText.decode(bytes, RemoteLimits.MAX_FILE_BYTES)
                State.File(path, view.text, view.truncated, view.bytes, version)
            }
        } catch (e: Exception) {
            State.Failed(readFailure(e))
        }
    }

    private fun readFailure(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "远端没有及时响应"
        is UnsupportedOperationException -> "这个连接不支持浏览文件"
        else -> e.message ?: e.javaClass.simpleName
    }
}

/** The parts of a workspace a manual connection needs; kept separate so the controller has no UI types. */
internal data class WorkspaceTarget(val host: String, val directory: String)