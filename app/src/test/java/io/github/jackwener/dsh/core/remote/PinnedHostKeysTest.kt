package io.github.jackwener.dsh.core.remote

import com.jcraft.jsch.HostKeyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pin check JSch performs during key exchange. These are the bytes a real host presents, so the
 * rules here decide whether a password may be sent at all.
 */
class PinnedHostKeysTest {
    private val alias = "[host.example]:2222"
    private val key = "ssh-ed25519-public-blob".toByteArray()
    private val pin = HostKeyPins.of(key)

    @Test fun aDifferentAliasIsNeverMatched() {
        val repo = PinnedHostKeys(approvedPin = pin, alias = alias)
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check("[host.example]:22", key))
        assertNull(repo.presented)
        assertFalse(repo.approved)
        // The port is part of the identity: the same key on the pinned alias is accepted.
        assertEquals(HostKeyRepository.OK, repo.check(alias, key))
        assertTrue(repo.approved)
    }

    @Test fun withoutAnApprovedPinTheHostIsRecordedButNotAccepted() {
        val repo = PinnedHostKeys(approvedPin = null, alias = alias)
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check(alias, key))
        assertEquals(pin, repo.presented)
        assertFalse(repo.approved)
    }

    @Test fun anotherKeyOnThePinnedAliasIsRefused() {
        val repo = PinnedHostKeys(approvedPin = pin, alias = alias)
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check(alias, "other-key".toByteArray()))
        assertEquals(HostKeyPins.of("other-key".toByteArray()), repo.presented)
        assertFalse(repo.approved)
    }

    @Test fun anUnparseableStoredPinApprovesNothing() {
        for (bad in listOf("", "SHA256:", "MD5:abcd", "nonsense")) {
            val repo = PinnedHostKeys(approvedPin = bad, alias = alias)
            assertEquals(bad, HostKeyRepository.NOT_INCLUDED, repo.check(alias, key))
            assertFalse(bad, repo.approved)
        }
    }

    @Test fun anEmptyKeyNeverApproves() {
        val repo = PinnedHostKeys(approvedPin = pin, alias = alias)
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check(alias, ByteArray(0)))
        assertFalse(repo.approved)
    }
}