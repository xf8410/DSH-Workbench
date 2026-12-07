package io.github.jackwener.dsh.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTargetsTest {
    @Test fun aPlainHostAndAnAbsoluteDirectoryParse() {
        val t = RemoteTargets.parse("  dev@Example.COM  ", "/srv/app/")
        assertEquals("dev", t.user)
        assertEquals("example.com", t.host)
        assertEquals(22, t.port)
        assertEquals("/srv/app", t.directory)
        assertEquals("[example.com]:22", t.hostKeyAlias)
        assertEquals("dev@example.com:22/srv/app", t.display)
    }

    @Test fun aPortAndAnIpv6LiteralKeepTheirOwnIdentity() {
        val p = RemoteTargets.parse("dev@build-01.internal:2222", "/srv")
        assertEquals(2222, p.port)
        assertEquals("[build-01.internal]:2222", p.hostKeyAlias)

        val v6 = RemoteTargets.parse("dev@[fd00::1]:2200", "/srv")
        assertEquals("fd00::1", v6.host)
        assertEquals(2200, v6.port)
        assertEquals("[fd00::1]:2200", v6.hostKeyAlias)

        // The default port never collapses into a different alias.
        assertEquals("[fd00::1]:22", RemoteTargets.parse("dev@[fd00::1]", "/").hostKeyAlias)
        assertEquals("/", RemoteTargets.parse("dev@[fd00::1]", "/").directory)
    }

    @Test fun aPasswordInTheHostFieldOrAnAmbiguousHostIsRejected() {
        for (raw in listOf(
            "dev:secret@host",       // looks like credentials
            "dev@host password",     // whitespace
            "dev@host\nother",       // control character
            "host",                  // no user
            "dev@",                  // no host
            "@host",                 // empty user
            "dev@host:0",
            "dev@host:65536",
            "dev@host:22x",
            "dev@[fd00::1",          // unclosed bracket
            "dev@[fd00::1]x",
            "dev@host:",             // empty port
            "de v@host",
        )) {
            assertThrows(raw, IllegalArgumentException::class.java) { RemoteTargets.parse(raw, "/srv") }
        }
    }

    @Test fun aRelativeOrEscapingDirectoryIsRejected() {
        for (dir in listOf("", "srv/app", "/srv/../etc", "./app", "/srv/\u0000x", "/srv\napp")) {
            assertThrows(dir, IllegalArgumentException::class.java) { RemoteTargets.parse("dev@host", dir) }
        }
    }

    @Test fun anIpv4OctetIsNotAllowedToOverflow() {
        assertThrows(IllegalArgumentException::class.java) { RemoteTargets.parse("dev@999.1.1.1", "/srv") }
        assertEquals("10.0.0.7", RemoteTargets.parse("dev@10.0.0.7", "/srv").host)
    }
}

class HostKeyPinsTest {
    // Independent vector: SHA-256("abc") = ba7816bf…20015ad, Base64 of those 32 bytes.
    private val abcPin = "SHA256:ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0"

    @Test fun aPinIsTheDigestOfTheRawBlobNotOfAFormattedKey() {
        assertEquals(abcPin, HostKeyPins.of("abc".toByteArray()))
        assertEquals(abcPin, HostKeyPins.of("abc".toByteArray()))
        assertTrue(HostKeyPins.matches(abcPin, "abc".toByteArray()))
        assertFalse(HostKeyPins.matches(abcPin, "abd".toByteArray()))
        // ssh-ed25519 key text hashing to the same pin would be a collision; different text must differ.
        assertFalse(HostKeyPins.of("abc".toByteArray()) == HostKeyPins.of("abc\n".toByteArray()))
    }

    @Test fun anEmptyBlobIsNeverPinned() {
        assertThrows(IllegalArgumentException::class.java) { HostKeyPins.of(ByteArray(0)) }
        assertFalse(HostKeyPins.matches(abcPin, ByteArray(0)))
    }

    @Test fun paddingCaseAndGarbageAreHandledExplicitly() {
        assertEquals(abcPin, HostKeyPins.parse("$abcPin="))
        assertEquals(abcPin, HostKeyPins.parse("sha256:ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0"))
        assertEquals(abcPin, HostKeyPins.parse("  $abcPin  "))
        assertTrue(HostKeyPins.matches("$abcPin=", "abc".toByteArray()))

        for (bad in listOf("", "SHA256:", "MD5:abc", "SHA256:not base64!", "SHA256:AAAA")) {
            assertThrows(bad, IllegalArgumentException::class.java) { HostKeyPins.parse(bad) }
            assertFalse(bad, HostKeyPins.matches(bad, "abc".toByteArray()))
        }
    }
}

class RemoteLimitsTest {
    @Test fun storedTimeoutsAreClampedInsteadOfUnlimited() {
        assertEquals(RemoteLimits(), RemoteLimits.clamped(null, null))
        assertEquals(1, RemoteLimits.clamped(0, 0).connectTimeoutMs)
        assertEquals(RemoteLimits.MAX_MS, RemoteLimits.clamped(Int.MAX_VALUE, Int.MAX_VALUE).commandTimeoutMs)
        assertEquals(5_000, RemoteLimits.clamped(5_000, 5_000).connectTimeoutMs)
        assertEquals(1, RemoteLimits.clamped(-1, 1).commandTimeoutMs)
    }

    @Test fun theConstructorRefusesAnOutOfRangeTimeout() {
        assertThrows(IllegalArgumentException::class.java) { RemoteLimits(connectTimeoutMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { RemoteLimits(commandTimeoutMs = RemoteLimits.MAX_MS + 1) }
        assertEquals(1 shl 20, RemoteLimits.MAX_FILE_BYTES)
        assertEquals(4096, RemoteLimits.MAX_ENTRIES)
        assertEquals(256 shl 10, RemoteLimits.MAX_STREAM_BYTES)
    }
}