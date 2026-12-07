package io.github.jackwener.dsh.core.remote

import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException

/** What one remote command produced. Streams are separate and already bounded by the transport. */
internal data class RemoteCommandResult(
    val exitStatus: Int?,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean,
)

internal class RemoteAuthException(message: String, cause: Throwable? = null) : Exception(message, cause)
internal class RemoteProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The transport contract. [open] may only establish TCP and read the host key; the password is handed
 * over exclusively through [Session.authenticate], so a wrong or unapproved host can never receive it.
 *
 * Listing, reading and writing have no silent default: a transport that cannot do them says so
 * instead of showing the remote project as empty or pretending a save worked.
 */
internal interface RemoteTransport {
    fun open(target: RemoteTarget, limits: RemoteLimits): Session

    interface Session : Closeable {
        /** Pin of the key this host actually presented, computed from the raw blob. */
        val hostKeyPin: String

        fun authenticate(user: String, password: CharArray)

        fun exec(command: String, checkActive: () -> Unit = {}): RemoteCommandResult

        fun list(directory: String, checkActive: () -> Unit = {}): List<RemoteEntry> =
            throw UnsupportedOperationException("这个连接不支持目录浏览")

        /** Up to [limit] bytes plus one marker byte, so a caller can tell "ends here" from "was cut here". */
        fun read(path: String, limit: Int, checkActive: () -> Unit = {}): ByteArray =
            throw UnsupportedOperationException("这个连接不支持读取文件")

        /** The file's current version, or null when it does not exist. */
        fun stat(path: String): RemoteFileVersion? =
            throw UnsupportedOperationException("这个连接不支持写入文件")

        /** Best effort: see [RemoteWritePolicy]. A failed acknowledgement is never retried here. */
        fun write(path: String, bytes: ByteArray, expected: RemoteFileVersion?): RemoteWriteResult =
            throw UnsupportedOperationException("这个连接不支持写入文件")
    }
}

internal sealed interface ConnectResult {
    /** Authenticated; the caller owns the session and must close it. */
    data class Connected(val session: RemoteTransport.Session) : ConnectResult

    /** First contact with this host: the user must approve exactly this pin before a password is sent. */
    data class NeedsApproval(val pin: String) : ConnectResult

    /** The host is not the one that was approved: no prompt, no password, no retry. */
    data class Refused(val reason: String) : ConnectResult

    data class Failed(val kind: Kind, val message: String) : ConnectResult

    enum class Kind { Timeout, Auth, Transport, Protocol }
}

/**
 * One attempt, no retries, no fallback. A rejected pin fails closed; a timeout or a dropped socket
 * becomes [ConnectResult.Failed] so the caller can say "不知道是否执行过" instead of replaying a command.
 */
internal class RemoteConnector(private val transport: RemoteTransport) {

    fun connect(target: RemoteTarget, approvedPin: String?, password: CharArray, limits: RemoteLimits): ConnectResult {
        val session = try {
            transport.open(target, limits)
        } catch (e: SocketTimeoutException) {
            return ConnectResult.Failed(ConnectResult.Kind.Timeout, "连接超时")
        } catch (e: IOException) {
            return ConnectResult.Failed(ConnectResult.Kind.Transport, e.message ?: "连接失败")
        } catch (e: RemoteProtocolException) {
            return ConnectResult.Failed(ConnectResult.Kind.Protocol, e.message ?: "协议错误")
        } catch (e: Exception) {
            return ConnectResult.Failed(ConnectResult.Kind.Transport, e.message ?: e.javaClass.simpleName)
        }

        var keep = false
        try {
            val presented = session.hostKeyPin
            val expected = approvedPin?.let { pin ->
                runCatching { HostKeyPins.parse(pin) }.getOrNull()
                    ?: return ConnectResult.Refused("已保存的主机指纹无效，请重新确认主机")
            }
            if (expected == null) return ConnectResult.NeedsApproval(presented)
            if (expected != runCatching { HostKeyPins.parse(presented) }.getOrNull()) {
                return ConnectResult.Refused("主机密钥已变化，可能是另一台机器")
            }
            try {
                session.authenticate(target.user, password)
            } catch (e: RemoteAuthException) {
                return ConnectResult.Failed(ConnectResult.Kind.Auth, e.message ?: "认证失败")
            } catch (e: SocketTimeoutException) {
                return ConnectResult.Failed(ConnectResult.Kind.Timeout, "认证超时")
            } catch (e: IOException) {
                return ConnectResult.Failed(ConnectResult.Kind.Transport, e.message ?: "连接中断")
            }
            keep = true
            return ConnectResult.Connected(session)
        } finally {
            password.fill('\u0000')
            if (!keep) runCatching { session.close() }
        }
    }
}