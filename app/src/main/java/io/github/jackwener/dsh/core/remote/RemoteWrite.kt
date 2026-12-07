package io.github.jackwener.dsh.core.remote

/** The version of a remote file as the host reports it: modification time (seconds) and size. */
internal data class RemoteFileVersion(val mtime: Int, val size: Long)

internal sealed interface RemoteWriteResult {
    /** Written and re-read: this is the file's version now. */
    data class Ok(val version: RemoteFileVersion?) : RemoteWriteResult

    /** The file is not the one that was read; nothing was written. */
    data class Conflict(val current: RemoteFileVersion?) : RemoteWriteResult

    /**
     * The write may or may not have reached the host (a rename or a dropped socket failed after the
     * data was uploaded). Never retried automatically: the user must re-read the file first.
     */
    data class Unknown(val reason: String) : RemoteWriteResult
}

/**
 * The save rule. A write is only attempted when the file still looks like the version that was read;
 * SFTP has no compare-and-swap, so this narrows the window instead of closing it — the page says
 * "best effort", not "safe".
 */
internal object RemoteWritePolicy {
    fun conflict(expected: RemoteFileVersion?, current: RemoteFileVersion?): RemoteWriteResult.Conflict? = when {
        expected == null -> null
        current == null -> RemoteWriteResult.Conflict(null)
        current != expected -> RemoteWriteResult.Conflict(current)
        else -> null
    }
}