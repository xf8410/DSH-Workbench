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

    private class Fake(
        private val presentedPin: String,
        private val files: Map<String, ByteArray> = emptyMap(),
        private val dirs: Map<String, List<RemoteEntry>> = emptyMap(),
    ) : RemoteTransport {
        var closed = 0
        var opens = 0
        var auths = 0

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
                override fun close() { closed++ }
            }
        }
    }

    private fun controller(transport: RemoteTransport): RemoteWorkspaceController =
        RemoteWorkspaceController(RemoteConnector(transport), SshPins(File(tmp.root, "pins.json")))

    @Test fun firstContactNeedsApprovalAndSendsNoPassword() = runBlocking {
        val fake = Fake(pin)
        val c = controller(fake)
        c.connect(workspace, "secret")
        assertEquals(RemoteWorkspaceController.State.NeedsApproval("[host.example]:2222", pin), c.state.value)
        assertEquals(0, fake.auths)
        // The probe connection is closed instead of being left open for a later password.
        assertEquals(1, fake.closed)
    }

    @Test fun afterApprovalTheApprovedRootIsListed() = runBlocking {
        val fake = Fake(
            pin,
            dirs = mapOf(
                "/srv/app" to listOf(RemoteEntry("src", true, 0), RemoteEntry("README.md", false, 12)),
            ),
        )
        val c = controller(fake)
        c.connect(workspace, "secret")
        c.approveAndConnect(workspace, pin, "secret")
        val browser = c.state.value as RemoteWorkspaceController.State.Browser
        assertEquals("/srv/app", browser.directory)
        assertEquals(listOf("src", "README.md"), browser.entries.map { it.name })
        assertEquals(1, fake.auths)
    }

    @Test fun theSessionNeverListsOutsideTheApprovedRoot() = runBlocking {
        val fake = Fake(pin, dirs = mapOf("/srv/app" to listOf(RemoteEntry("..", true, 0), RemoteEntry("src", true, 0))))
        val c = controller(fake)
        c.connect(workspace, "secret")
        c.approveAndConnect(workspace, pin, "secret")
        val browser = c.state.value as RemoteWorkspaceController.State.Browser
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
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("main.kt", false, 5))),
            files = mapOf("/srv/app/main.kt" to "fun main() {}\n".toByteArray()),
        )
        val c = controller(fake)
        c.connect(workspace, "secret")
        c.approveAndConnect(workspace, pin, "secret")
        val entry = (c.state.value as RemoteWorkspaceController.State.Browser).entries.single()
        c.open(entry)
        val file = c.state.value as RemoteWorkspaceController.State.File
        assertEquals("/srv/app/main.kt", file.path)
        assertEquals("fun main() {}\n", file.text)

        c.disconnect()
        assertNull(c.state.value as? RemoteWorkspaceController.State.File)
        assertEquals(RemoteWorkspaceController.State.Idle, c.state.value)
        // Two connections were made (probe, then the authenticated one); both are closed by now.
        assertEquals(2, fake.closed)
        assertEquals(2, fake.opens)
    }

    @Test fun aBinaryFileIsShownAsUnreadableNotEmpty() = runBlocking {
        val fake = Fake(
            pin,
            dirs = mapOf("/srv/app" to listOf(RemoteEntry("blob.bin", false, 3))),
            files = mapOf("/srv/app/blob.bin" to byteArrayOf(1, 0, 2)),
        )
        val c = controller(fake)
        c.connect(workspace, "secret")
        c.approveAndConnect(workspace, pin, "secret")
        c.open((c.state.value as RemoteWorkspaceController.State.Browser).entries.single())
        val file = c.state.value as RemoteWorkspaceController.State.File
        assertNull(file.text)
        assertEquals(3, file.bytes)
    }

    @Test fun aMalformedWorkspaceNeverOpensASocket() = runBlocking {
        val fake = Fake(pin)
        val c = controller(fake)
        c.connect(WorkspaceTarget("not-a-host", "/srv/app"), "secret")
        assertTrue(c.state.value is RemoteWorkspaceController.State.Failed)
        assertEquals(0, fake.opens)
    }
}