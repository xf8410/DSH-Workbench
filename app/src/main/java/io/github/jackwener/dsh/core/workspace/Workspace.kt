package io.github.jackwener.dsh.core.workspace

import kotlinx.serialization.Serializable

/**
 * 工作区（对标 Codex workspace）: a named place a conversation runs in.
 *
 * [kind] is stored as a plain string ("local" / "remote") so an older or newer build reading the
 * same settings never fails to decode a list it does not know yet; unknown values fall back to a
 * local workspace. A local workspace's [path] is an absolute directory on the phone (normally under
 * /sdcard) that becomes the engine's `cwd`; a remote one names an `user@host` in [host] plus the
 * directory on that machine, for agents driven over SSH / DSH Remote.
 */
@Serializable
data class Workspace(
    val id: String,
    val name: String = "",
    val path: String = "",
    val kind: String = KIND_LOCAL,
    /** Remote only: `user@host`, an SSH alias, or a DSH Remote endpoint. */
    val host: String = "",
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val lastUsedAt: Long = 0L,
) {
    val isRemote: Boolean get() = kind == KIND_REMOTE

    /** Display name: the given one, else the last path segment. */
    val title: String get() = name.ifBlank { path.trimEnd('/').substringAfterLast('/').ifBlank { "工作区" } }

    /** The one-line location shown under the name. */
    val location: String get() = if (isRemote) "${host.ifBlank { "remote" }}:$path" else path

    companion object {
        const val KIND_LOCAL = "local"
        const val KIND_REMOTE = "remote"

        /** The app-private home directory every build starts in; the fallback workspace. */
        const val DEFAULT_ID = "home"
    }
}
