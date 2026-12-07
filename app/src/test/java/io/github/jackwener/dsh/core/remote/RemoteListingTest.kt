package io.github.jackwener.dsh.core.remote

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteListingTest {
    private fun entry(name: String, dir: Boolean = false, size: Long = 0) = RemoteEntry(name, dir, size)

    @Test fun dotEntriesAreDroppedAndDirectoriesComeFirst() {
        val listed = RemoteListing.prepare(
            listOf(
                entry("b.txt", size = 10),
                entry("."), entry(".."),
                entry("src", dir = true),
                entry("A.kt", size = 3),
            ),
        )
        assertEquals(listOf("src", "A.kt", "b.txt"), listed.map { it.name })
        assertTrue(listed.first().directory)
    }

    @Test fun hostileNamesAreDroppedInsteadOfShown() {
        val listed = RemoteListing.prepare(listOf(entry("ok.txt"), entry("bad\nname"), entry(""), entry("x".repeat(300))))
        assertEquals(listOf("ok.txt"), listed.map { it.name })
    }

    @Test fun theCapIsExactAndDuplicatesAreNotCountedTwice() {
        val many = (1..10).map { entry("f$it.txt") } + entry("f1.txt")
        assertEquals(10, RemoteListing.prepare(many).size)
        assertEquals(3, RemoteListing.prepare(many, limit = 3).size)
        assertEquals(0, RemoteListing.prepare(many, limit = 0).size)
        // A negative size from a broken server is clamped, not shown as -1.
        assertEquals(0L, RemoteListing.prepare(listOf(entry("f", size = -5))).single().size)
    }

    @Test fun aParentStaysInsideTheRoot() {
        assertNull(RemoteListing.parent("/srv/app", "/srv/app"))
        assertEquals("/srv/app", RemoteListing.parent("/srv/app", "/srv/app/src"))
        // The parent of a file is the directory that holds it.
        assertEquals("/srv/app/src/main", RemoteListing.parent("/srv/app", "/srv/app/src/main/Main.kt"))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteListing.parent("/srv/app", "/etc/passwd")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteListing.parent("/srv/app", "/srv/app/../etc")
        }
    }
}

class RemotePinsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun pins() = RemotePins(File(tmp.root, "ssh-pins.json"))

    @Test fun nothingIsTrustedUntilApproved() {
        val store = pins()
        assertNull(store.get("[host]:22"))
        val pin = HostKeyPins.of("key".toByteArray())
        assertEquals(pin, store.approve("[host]:22", pin))
        assertEquals(pin, store.get("[host]:22"))
        // A different port is a different identity.
        assertNull(store.get("[host]:2222"))
        // …and it survives a new instance (next app start).
        assertEquals(pin, pins().get("[host]:22"))
    }

    @Test fun aPaddedPinIsStoredCanonicalAndReplacedOnApproval() {
        val store = pins()
        val pin = HostKeyPins.of("key".toByteArray())
        store.approve("[host]:22", "$pin=")
        assertEquals(pin, store.get("[host]:22"))
        val second = HostKeyPins.of("new-key".toByteArray())
        store.approve("[host]:22", second)
        assertEquals(second, store.get("[host]:22"))
    }

    @Test fun aMalformedPinIsRefusedAndNothingIsWritten() {
        val store = pins()
        for (bad in listOf("", "SHA256:", "MD5:x", "not a pin")) {
            assertThrows(bad, IllegalArgumentException::class.java) { store.approve("[host]:22", bad) }
            assertNull(bad, store.get("[host]:22"))
        }
    }

    @Test fun forgettingOneHostKeepsTheOthers() {
        val store = pins()
        val a = HostKeyPins.of("a".toByteArray())
        val b = HostKeyPins.of("b".toByteArray())
        store.approve("[a]:22", a)
        store.approve("[b]:22", b)
        store.forget("[a]:22")
        assertNull(store.get("[a]:22"))
        assertEquals(b, store.get("[b]:22"))
    }

    @Test fun aCorruptFileMeansNoTrustAndCanBeRebuilt() {
        val file = File(tmp.root, "ssh-pins.json")
        file.writeText("{ broken")
        val store = RemotePins(file)
        assertNull(store.get("[host]:22"))
        val pin = HostKeyPins.of("key".toByteArray())
        store.approve("[host]:22", pin)
        assertEquals(pin, RemotePins(file).get("[host]:22"))
    }
}