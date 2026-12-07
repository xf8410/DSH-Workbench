package io.github.jackwener.dsh.core.remote

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException

/**
 * Approves exactly one host-key digest, for exactly one `[host]:port` alias. With no approved pin it
 * approves nothing: JSch then refuses the host before any password is sent, and [presented] still
 * records what the host offered so the UI can ask the user.
 */
internal class PinnedHostKeys(private val approvedPin: String?, private val alias: String) : HostKeyRepository {
    @Volatile
    var presented: String? = null
        private set

    @Volatile
    var approved = false
        private set

    override fun check(host: String, key: ByteArray): Int {
        if (host != alias) return HostKeyRepository.NOT_INCLUDED
        val seen = runCatching { HostKeyPins.of(key) }.getOrNull() ?: return HostKeyRepository.NOT_INCLUDED
        presented = seen
        val expected = approvedPin?.let { pin -> runCatching { HostKeyPins.parse(pin) }.getOrNull() }
            ?: return HostKeyRepository.NOT_INCLUDED
        if (expected != seen) return HostKeyRepository.NOT_INCLUDED
        approved = true
        return HostKeyRepository.OK
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "dsh-pinned-host-key"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/** Keeps at most [limit] bytes and remembers whether anything was dropped, so a chatty command cannot grow memory. */
private class BoundedSink(private val limit: Int) : OutputStream() {
    private val buffer = ByteArrayOutputStream()

    @Volatile
    var truncated = false
        private set

    override fun write(b: Int) {
        if (buffer.size() < limit) buffer.write(b) else truncated = true
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = limit - buffer.size()
        if (room <= 0) {
            truncated = true
            return
        }
        if (len <= room) buffer.write(b, off, len) else {
            buffer.write(b, off, room)
            truncated = true
        }
    }

    override fun toString(): String = buffer.toString(Charsets.UTF_8.name())
}

private fun readCapped(input: InputStream, cap: Int, checkActive: () -> Unit): ByteArray {
    val buffer = ByteArray(8 * 1024)
    val out = ByteArrayOutputStream(minOf(cap, 64 * 1024))
    while (out.size() < cap) {
        checkActive()
        val n = input.read(buffer, 0, minOf(buffer.size, cap - out.size()))
        if (n < 0) break
        if (n > 0) out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/**
 * JSch-backed transport for one manual connection. [open] exchanges keys only, without a password;
 * [RemoteTransport.Session.authenticate] opens a second connection whose key must match the same pin
 * and only then sends the password. No known-hosts file, no agent, no keyboard-interactive, no retry.
 *
 * Listing, reading and writing go through SFTP (never a shell command), so a hostile file name is data
 * rather than something a shell could interpret.
 */
internal class SshJschTransport : RemoteTransport {

    override fun open(target: RemoteTarget, limits: RemoteLimits): RemoteTransport.Session {
        val repo = PinnedHostKeys(approvedPin = null, alias = target.hostKeyAlias)
        val probe = session(target, limits, repo)
        try {
            probe.connect(limits.connectTimeoutMs)
        } catch (_: JSchException) {
            // Expected: with no approved pin the host is refused right after key exchange, before auth.
        } finally {
            runCatching { probe.disconnect() }
        }
        val seen = repo.presented ?: throw RemoteProtocolException("主机没有提供可识别的主机密钥")
        return SshSession(target, limits, seen)
    }

    private inner class SshSession(
        private val target: RemoteTarget,
        private val limits: RemoteLimits,
        override val hostKeyPin: String,
    ) : RemoteTransport.Session {
        private var active: com.jcraft.jsch.Session? = null

        override fun authenticate(user: String, password: CharArray) {
            val repo = PinnedHostKeys(approvedPin = hostKeyPin, alias = target.hostKeyAlias)
            val session = session(target, limits, repo)
            val secret = String(password).toByteArray(Charsets.UTF_8)
            try {
                session.setPassword(secret)
                session.connect(limits.connectTimeoutMs)
            } catch (e: JSchException) {
                val cause = e.cause
                if (cause is SocketTimeoutException || e.message?.contains("timeout", ignoreCase = true) == true) {
                    throw SocketTimeoutException(e.message ?: "认证超时")
                }
                if (!repo.approved) throw RemoteProtocolException("认证连接上的主机密钥与批准的不一致", e)
                throw RemoteAuthException(e.message ?: "认证失败", e)
            } finally {
                secret.fill(0)
            }
            active = session
        }

        override fun exec(command: String, checkActive: () -> Unit): RemoteCommandResult {
            val session = active ?: throw IllegalStateException("未认证")
            checkActive()
            val channel = session.openChannel("exec") as ChannelExec
            val out = BoundedSink(RemoteLimits.MAX_STREAM_BYTES)
            val err = BoundedSink(RemoteLimits.MAX_STREAM_BYTES)
            channel.setCommand(command)
            channel.setInputStream(null) // EOF: the command gets no stdin.
            channel.setErrStream(err, true)
            try {
                channel.connect(limits.connectTimeoutMs)
                channel.inputStream.use { input ->
                    val buffer = ByteArray(8 * 1024)
                    while (true) {
                        checkActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n > 0) out.write(buffer, 0, n)
                    }
                }
                // stderr is written on JSch's reader thread; give it a moment, then report the status.
                val deadline = System.currentTimeMillis() + 2_000
                while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                    checkActive()
                    Thread.sleep(10)
                }
                val status = channel.exitStatus
                return RemoteCommandResult(
                    exitStatus = if (status >= 0) status else null,
                    stdout = out.toString(),
                    stderr = err.toString(),
                    truncated = out.truncated || err.truncated,
                )
            } finally {
                runCatching { channel.disconnect() }
            }
        }

        override fun list(directory: String, checkActive: () -> Unit): List<RemoteEntry> {
            val dir = RemotePaths.normalize(directory)
            val raw = ArrayList<RemoteEntry>()
            withSftp(checkActive) { channel ->
                for (entry in channel.ls(dir)) {
                    checkActive()
                    val attrs = entry.attrs ?: continue
                    raw += RemoteEntry(entry.filename, attrs.isDir, attrs.size)
                }
            }
            return RemoteListing.prepare(raw)
        }

        override fun read(path: String, limit: Int, checkActive: () -> Unit): ByteArray {
            val target = RemotePaths.normalize(path)
            val cap = minOf(limit.coerceAtLeast(0), RemoteLimits.MAX_FILE_BYTES) + 1
            return withSftp(checkActive) { channel ->
                channel.get(target).use { input -> readCapped(input, cap, checkActive) }
            }
        }

        override fun stat(path: String): RemoteFileVersion? {
            val target = RemotePaths.normalize(path)
            return withSftp({}) { channel -> versionOf(channel, target) }
        }

        override fun write(path: String, bytes: ByteArray, expected: RemoteFileVersion?): RemoteWriteResult {
            val target = RemotePaths.normalize(path)
            if (bytes.size > RemoteLimits.MAX_FILE_BYTES) {
                return RemoteWriteResult.Unknown("文件超过 ${RemoteLimits.MAX_FILE_BYTES} 字节上限，没有写入")
            }
            return withSftp({}) { channel ->
                val current = versionOf(channel, target)
                val conflict = RemoteWritePolicy.conflict(expected, current)
                if (conflict != null) {
                    conflict
                } else {
                    // Upload next to the target, then rename: a half-uploaded file never becomes the file.
                    val temp = "$target.dsh-tmp-${System.nanoTime()}"
                    var uploaded = false
                    try {
                        channel.put(ByteArrayInputStream(bytes), temp)
                        uploaded = true
                        channel.rename(temp, target)
                    } catch (e: Exception) {
                        if (uploaded) runCatching { channel.rm(temp) }
                        // The upload may already have reached the host: nothing is retried automatically.
                        RemoteWriteResult.Unknown("写入可能没有完成：${e.message ?: e.javaClass.simpleName}")
                    }.let { result ->
                        if (result is RemoteWriteResult.Unknown) result else {
                            val after = versionOf(channel, target)
                            if (after == null) RemoteWriteResult.Unknown("写入后无法确认文件状态")
                            else RemoteWriteResult.Ok(after)
                        }
                    }
                }
            }
        }

        private fun versionOf(channel: ChannelSftp, path: String): RemoteFileVersion? = try {
            val attrs = channel.stat(path)
            RemoteFileVersion(attrs.mTime, attrs.size)
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
        }

        private fun <T> withSftp(checkActive: () -> Unit, block: (ChannelSftp) -> T): T {
            val session = active ?: throw IllegalStateException("未认证")
            checkActive()
            val channel = session.openChannel("sftp") as ChannelSftp
            try {
                channel.connect(limits.connectTimeoutMs)
                return block(channel)
            } finally {
                runCatching { channel.disconnect() }
            }
        }

        override fun close() {
            runCatching { active?.disconnect() }
            active = null
        }
    }

    private fun session(target: RemoteTarget, limits: RemoteLimits, repo: PinnedHostKeys): com.jcraft.jsch.Session = try {
        JSch().getSession(target.user, target.host, target.port).apply {
            hostKeyAlias = target.hostKeyAlias
            hostKeyRepository = repo
            setConfig("StrictHostKeyChecking", "yes")
            setTimeout(limits.connectTimeoutMs)
            setServerAliveInterval(0)
        }
    } catch (e: JSchException) {
        throw IOException(e.message ?: "无法创建 SSH 会话", e)
    }
}