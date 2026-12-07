package io.github.jackwener.dsh.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePathsTest {
    @Test fun aRelativeNameResolvesInsideTheWorkspace() {
        assertEquals("/srv/app/src/Main.kt", RemotePaths.resolve("/srv/app", "src/Main.kt"))
        assertEquals("/srv/app/src/Main.kt", RemotePaths.resolve("/srv/app/", "src//./Main.kt"))
        assertEquals("/app", RemotePaths.resolve("/", "app"))
        // ".." is refused even though it would land back inside the root.
        assertThrows(IllegalArgumentException::class.java) { RemotePaths.resolve("/srv/app", "sub/..") }
    }

    @Test fun escapingTheWorkspaceOrPassingAnAbsolutePathIsRefused() {
        for (bad in listOf("../etc", "src/../../etc", "/etc/passwd", "", ".", "./", "a/\u0000b")) {
            assertThrows(bad, IllegalArgumentException::class.java) { RemotePaths.resolve("/srv/app", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { RemotePaths.resolve("srv/app", "src") }
    }

    @Test fun aDirectoryIsNormalizedWithoutTrailingSlashes() {
        assertEquals("/", RemotePaths.normalize("/"))
        assertEquals("/srv/app", RemotePaths.normalize("/srv/app/"))
        assertEquals("/srv/app", RemotePaths.normalize("//srv//./app"))
        assertThrows(IllegalArgumentException::class.java) { RemotePaths.normalize("/srv/../app") }
        assertThrows(IllegalArgumentException::class.java) { RemotePaths.normalize("srv/app") }
    }

    @Test fun hostileEntryNamesAreNotShown() {
        assertEquals("Main.kt", RemotePaths.displayName("Main.kt"))
        assertNull(RemotePaths.displayName(""))
        assertNull(RemotePaths.displayName("bad\nname"))
        assertNull(RemotePaths.displayName("x".repeat(256)))
    }

    @Test fun aNullByteMeansBinary() {
        assertTrue(RemotePaths.looksBinary(byteArrayOf(0x50, 0x00, 0x4B)))
        assertFalse(RemotePaths.looksBinary(byteArrayOf(0x50, 0x4B)))
        assertFalse(RemotePaths.looksBinary(ByteArray(0)))
    }
}

class RemoteTextTest {
    @Test fun utf8TextIsDecoded() {
        val view = RemoteText.decode("你好, ${'$'}x = 1\n".toByteArray())
        assertEquals("你好, ${'$'}x = 1\n", view.text)
        assertTrue(view.readable)
        assertFalse(view.truncated)
    }

    @Test fun invalidUtf8IsNotReportedAsAnEmptyFile() {
        val view = RemoteText.decode(byteArrayOf(-1, -2, -3))
        assertNull(view.text)
        assertFalse(view.readable)
        assertEquals(3, view.bytes)
    }

    @Test fun exceedingTheLimitIsTruncationNotBinary() {
        val bytes = "abcdef".toByteArray()
        val view = RemoteText.decode(bytes, limit = 3)
        assertEquals("abc", view.text)
        assertTrue(view.truncated)
        assertEquals(3, view.bytes)

        // A multi-byte character cut in half must not turn the file into "binary".
        val chinese = "你好".toByteArray() // 6 bytes
        val cut = RemoteText.decode(chinese, limit = 4)
        assertTrue(cut.truncated)
        assertEquals("你", cut.text)
    }

    @Test fun aZeroLimitYieldsNothingButStaysHonest() {
        val view = RemoteText.decode("abc".toByteArray(), limit = 0)
        assertEquals("", view.text)
        assertTrue(view.truncated)
        assertEquals(0, view.bytes)
    }
}