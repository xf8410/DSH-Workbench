package io.github.jackwener.dsh.core.remote

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConnectorTest {
    private val target = RemoteTargets.parse("dev@host.example:2222", "/srv/app")
    private val limits = RemoteLimits()
    private val presented = HostKeyPins.of("host-key-blob".toByteArray())

    private class Fake(
        private val pin: String,
        private val openFailure: Exception? = null,
        private val authFailure: Exception? = null,
    ) : RemoteTransport {
        var opens = 0
        var closes = 0
        var authCount = 0
        var authUser: String? = null
        var lastPassword: CharArray? = null

        override fun open(target: RemoteTarget, limits: RemoteLimits): RemoteTransport.Session {
            opens++
            openFailure?.let { throw it }
            return object : RemoteTransport.Session {
                override val hostKeyPin = pin
                override fun authenticate(user: String, password: CharArray) {
                    authCount++
                    authUser = user
                    lastPassword = password
                    authFailure?.let { throw it }
                }
                override fun exec(command: String, checkActive: () -> Unit) =
                    RemoteCommandResult(0, "", "", truncated = false)
                override fun close() { closes++ }
            }
        }
    }

    @Test fun firstContactAsksForThePinAndSendsNoPassword() {
        val fake = Fake(presented)
        val result = RemoteConnector(fake).connect(target, approvedPin = null, password = "secret".toCharArray(), limits = limits)
        assertEquals(ConnectResult.NeedsApproval(presented), result)
        assertEquals(1, fake.opens)
        assertEquals(1, fake.closes)
        assertEquals(0, fake.authCount)
        assertNull(fake.lastPassword)
    }

    @Test fun aChangedHostKeyRefusesWithoutPromptingOrAuthenticating() {
        val fake = Fake(HostKeyPins.of("other-key".toByteArray()))
        val password = "secret".toCharArray()
        val result = RemoteConnector(fake).connect(target, approvedPin = presented, password = password, limits = limits)
        assertTrue(result is ConnectResult.Refused)
        assertEquals(0, fake.authCount)
        assertEquals(1, fake.closes)
        assertArrayEquals(CharArray(password.size), password)
    }

    @Test fun anInvalidStoredPinAlsoRefuses() {
        val fake = Fake(presented)
        val result = RemoteConnector(fake).connect(target, approvedPin = "MD5:whatever", password = "s".toCharArray(), limits = limits)
        assertTrue(result is ConnectResult.Refused)
        assertEquals(0, fake.authCount)
    }

    @Test fun theApprovedPinAuthenticatesOnceAndHandsTheSessionOver() {
        val fake = Fake(presented)
        val result = RemoteConnector(fake).connect(target, approvedPin = "$presented=", password = "secret".toCharArray(), limits = limits)
        assertTrue(result is ConnectResult.Connected)
        assertEquals(1, fake.authCount)
        assertEquals("dev", fake.authUser)
        assertEquals(0, fake.closes)
    }

    @Test fun transportFailuresAreClassifiedAndNeverRetried() {
        val timeout = RemoteConnector(Fake(presented, openFailure = SocketTimeoutException("t")))
            .connect(target, approvedPin = presented, password = "s".toCharArray(), limits = limits)
        assertEquals(ConnectResult.Failed(ConnectResult.Kind.Timeout, "连接超时"), timeout)

        val down = RemoteConnector(Fake(presented, openFailure = IOException("refused")))
            .connect(target, approvedPin = presented, password = "s".toCharArray(), limits = limits)
        assertEquals(ConnectResult.Failed(ConnectResult.Kind.Transport, "refused"), down)

        val fake = Fake(presented, authFailure = RemoteAuthException("bad password"))
        val auth = RemoteConnector(fake).connect(target, approvedPin = presented, password = "s".toCharArray(), limits = limits)
        assertEquals(ConnectResult.Failed(ConnectResult.Kind.Auth, "bad password"), auth)
        assertEquals(1, fake.opens)
        assertEquals(1, fake.authCount)
        assertEquals(1, fake.closes)

        val dropped = Fake(presented, authFailure = IOException("reset"))
        assertEquals(
            ConnectResult.Failed(ConnectResult.Kind.Transport, "reset"),
            RemoteConnector(dropped).connect(target, approvedPin = presented, password = "s".toCharArray(), limits = limits),
        )
        assertEquals(1, dropped.closes)
    }

    @Test fun thePasswordArrayIsClearedOnEveryPath() {
        for (pin in listOf(null, presented, HostKeyPins.of("other".toByteArray()))) {
            val password = "secret".toCharArray()
            RemoteConnector(Fake(presented)).connect(target, pin, password, limits)
            assertArrayEquals(CharArray(password.size), password)
        }
        val fake = Fake(presented)
        val password = "secret".toCharArray()
        val connected = RemoteConnector(fake).connect(target, presented, password, limits)
        assertArrayEquals(CharArray(password.size), password)
        assertSame(fake.lastPassword, password) // the transport saw the same array before it was cleared
        assertFalse((connected as ConnectResult.Connected).session.hostKeyPin.isEmpty())
    }
}