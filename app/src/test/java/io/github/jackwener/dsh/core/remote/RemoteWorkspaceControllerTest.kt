package io.github.jackwener.dsh.core.remote

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteWorkspaceControllerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val workspace = WorkspaceTarget("dev@host.example:2222", "/srv/app")
    private val pin = HostKeyPins.of("host-key".toByteArray())
    private val v1 = RemoteFileVersion(mtime = 1_700_000_000, size = 13)
    private val v2 = RemoteFileVersion(mtime = 1_700_000_100, size = 13)

    private class Fake(
        private val presentedPin: String,
        private val files: MutableMap<String, ByteArray> = mutableMapOf(),
        private val dirs: Map<String, List<RemoteEntry>> = emptyMap(),
    ) : RemoteTransport {
        var closed = 0
        var opens = 0
        var auths = 0
        var version: RemoteFileVersion? = null
        var writeResult: ((String, ByteArray, RemoteFileVersion?) -> RemoteWriteResult)? = null

        override fun open(target: RemoteTarget, limits: RemoteLimits): RemoteTransport.Session {
            opens++
            return object : RemoteTransport.Session {
                override val hostKeyPin = presentedPin
                override fun authenticate(user: String, password: CharArray) { auths++ }
                override fun exec(command: String, checkActive: () -> Unit) =
                    RemoteCommandResult(0, "", "", truncated = false)
                override fun list(directory: String, checkActive: () -> Unit) =
                    dirs[directory] ?: throw IllegalArgumentException("no such directory: $directory")
                override fun read(path: String, limit: Int, checkActive: () -> Unit) =
                    files[path] ?: throw IllegalArgumentException("no such file: $path")
                override fun stat(path: String): RemoteFileVersion? = version
                override fun write(path: String, bytes: ByteArray, expected: RemoteFileVersion?): RemoteWriteResult {
                    val custom = writeResult
                    if (custom != null) return custom(path, bytes, expected)
                    files[path] = bytes
                    return RemoteWriteResult.Ok(version)
                }
                override fun close() { closed++ }
            }
        }
    }

    private fun controller(transport: RemoteTransport): RemoteWorkspaceController =
        RemoteWorkspaceController(RemoteConnector(transport), SshPins(File(tmp.root, "pins.json")))

    private suspend fun connected(fake: Fake): RemoteWorkspaceController {
        val c = controller(fake)
        c.connect(workspace, "secret")
        c.approveAndConnect(workspace, pin, "secret")
        return c
    }

    @Test fun firstContactNeedsApprovalAndSendsNoPassword() = runBlocking {
        val fake = Fake(pin)
        val c = controller(fake)
        c.connect(workspace, "secret")
        assertEquals(RemoteWorkspaceController.State.NeedsApproval("[host.example]:2222", pin), c.state.value)
        assertEquals(0, fake.auths)
        assertEquals(1, fake.closed)
    }

    @Test fun afterApprovalTheApprovedRootIsListed() = runBlocking {
        val fake = Fake(
            pin,
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("src", true, 0), RemoteEntry("README.md", false, 12))),
        )
        val c = connected(fake)
        val browser = c.state.value as RemoteWorkspaceController.State.Browser
        assertEquals("/srv/app", browser.directory)
        assertEquals(listOf("src", "README.md"), browser.entries.map { it.name })
        assertEquals(1, fake.auths)
    }

    @Test fun theSessionNeverListsOutsideTheApprovedRoot() = runBlocking {
        val fake = Fake(pin, dirs = mapOf("/srv/app" to listOf(RemoteEntry("..", true, 0), RemoteEntry("src", true, 0))))
        val browser = connected(fake).state.value as RemoteWorkspaceController.State.Browser
        assertEquals(listOf("src"), browser.entries.map { it.name })
    }

    @Test fun changingTheHostKeyLaterRefusesInsteadOfPrompting() = runBlocking {
        val fake = Fake(HostKeyPins.of("another-key".toByteArray()))
        val store = SshPins(File(tmp.root, "pins.json"))
        store.approve("[host.example]:2222", pin)
        val c = RemoteWorkspaceController(RemoteConnector(fake), store)
        c.connect(workspace, "secret")
        assertTrue(c.state.value is RemoteWorkspaceController.State.Failed)
        assertEquals(0, fake.auths)
    }

    @Test fun aFileIsReadAsTextAndDisconnectClosesTheSession() = runBlocking {
        val fake = Fake(
            pin,
            files = mutableMapOf("/srv/app/main.kt" to "fun main() {}\n".toByteArray()),
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("main.kt", false, 14))),
        )
        fake.version = v1
        val c = connected(fake)
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        val file = c.state.value as RemoteWorkspaceController.State.File
        assertEquals("/srv/app/main.kt", file.path)
        assertEquals("fun main() {}\n", file.text)
        assertEquals(v1, file.version)

        c.disconnect()
        assertNull(c.state.value as? RemoteWorkspaceController.State.File)
        assertEquals(RemoteWorkspaceController.State.Idle, c.state.value)
        assertEquals(2, fake.closed)
        assertEquals(2, fake.opens)
    }

    @Test fun aBinaryFileIsShownAsUnreadableNotEmpty() = runBlocking {
        val fake = Fake(
            pin,
            files = mutableMapOf("/srv/app/blob.bin" to byteArrayOf(1, 0, 2)),
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("blob.bin", false, 3))),
        )
        val c = connected(fake)
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        val file = c.state.value as RemoteWorkspaceController.State.File
        assertNull(file.text)
        assertEquals(3, file.bytes)
        assertTrue(!file.editable)
    }

    @Test fun savingWritesWithTheReadVersionAndKeepsTheNewOne() = runBlocking {
        val fake = Fake(
            pin,
            files = mutableMapOf("/srv/app/main.kt" to "old\n".toByteArray()),
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("main.kt", false, 4))),
        )
        fake.version = v1
        fake.writeResult = { _, bytes, expected ->
            assertEquals("the save must carry the version that was read", v1, expected)
            fake.version = v2
            RemoteWriteResult.Ok(v2).also { fake.writeResult = null }.let {
                // The fake stores the bytes for a later read; the return value is what matters here.
                fake.version = v2
                RemoteWriteResult.Ok(v2)
            }
        }
        val c = connected(fake)
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        c.save("new\n")
        val saved = c.state.value as RemoteWorkspaceController.State.File
        assertEquals("new\n", saved.text)
        assertEquals(v2, saved.version)
    }

    @Test fun aConflictLeavesTheBufferAndSaysSo() = runBlocking {
        val fake = Fake(
            pin,
            files = mutableMapOf("/srv/app/main.kt" to "old\n".toByteArray()),
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("main.kt", false, 4))),
        )
        fake.version = v1
        val c = connected(fake)
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        fake.writeResult = { _, _, _ -> RemoteWriteResult.Conflict(v2) }
        c.save("mine\n")
        val failed = c.state.value as RemoteWorkspaceController.State.Failed
        assertTrue(failed.message.contains("没有写入"))
    }

    @Test fun anUnknownAcknowledgementIsNeverReportedAsSuccess() = runBlocking {
        val fake = Fake(
            pin,
            files = mutableMapOf("/srv/app/main.kt" to "old\n".toByteArray()),
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("main.kt", false, 4))),
        )
        fake.version = v1
        val c = connected(fake)
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        fake.writeResult = { _, _, _ -> RemoteWriteResult.Unknown("写入可能没有完成") }
        c.save("mine\n")
        assertTrue((c.state.value as RemoteWorkspaceController.State.Failed).message.contains("可能没有完成"))
    }

    @Test fun aMalformedWorkspaceNeverOpensASocket() = runBlocking {
        val fake = Fake(pin)
        val c = controller(fake)
        c.connect(WorkspaceTarget("not-a-host", "/srv/app"), "secret")
        assertTrue(c.state.value is RemoteWorkspaceController.State.Failed)
        assertEquals(0, fake.opens)
    }
}