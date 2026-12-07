package io.github.jackwener.dsh.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteWritePolicyTest {
    private val v1 = RemoteFileVersion(mtime = 1_700_000_000, size = 42)

    @Test fun anUnchangedFileMayBeWritten() {
        assertNull(RemoteWritePolicy.conflict(v1, v1))
    }

    @Test fun aFileChangedBySomebodyElseIsAConflictNotAnOverwrite() {
        val bigger = v1.copy(size = 43)
        assertEquals(RemoteWriteResult.Conflict(bigger), RemoteWritePolicy.conflict(v1, bigger))
        val touched = v1.copy(mtime = v1.mtime + 1)
        assertEquals(RemoteWriteResult.Conflict(touched), RemoteWritePolicy.conflict(v1, touched))
    }

    @Test fun aFileThatDisappearedIsAlsoAConflict() {
        assertEquals(RemoteWriteResult.Conflict(null), RemoteWritePolicy.conflict(v1, null))
    }

    @Test fun noBaselineMeansNoCheckAndThatIsExplicit() {
        // A brand-new file (or a caller that deliberately does not pin a version) is not a conflict.
        assertNull(RemoteWritePolicy.conflict(null, null))
        assertNull(RemoteWritePolicy.conflict(null, v1))
    }
}