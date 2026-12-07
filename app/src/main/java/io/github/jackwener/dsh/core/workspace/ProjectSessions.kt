package io.github.jackwener.dsh.core.workspace

/**
 * What a chat tap on a workspace should do. Kept pure so the rules can be tested without an engine:
 * a project never inherits another project's conversation, and a running task is never killed just
 * because the user picked a different folder.
 */
internal object ProjectSessions {
    enum class Plan {
        /** The bound session was created for this exact directory: reopen it. */
        Reuse,

        /** New conversation; it is bound to this directory before the first message. */
        Create,

        /** Engine still runs another project's turn: do not restart under it. */
        WaitForRuns,

        /** Not an absolute local directory. */
        NoPath,

        /** Remote workspaces have no SSH transport yet; never fall back to the local engine. */
        Remote,
    }

    fun plan(boundSession: String?, target: Workspace, activePath: String?, busy: Boolean): Plan = when {
        target.isRemote -> Plan.Remote
        !target.path.startsWith('/') -> Plan.NoPath
        busy && activePath != target.path -> Plan.WaitForRuns
        !boundSession.isNullOrBlank() -> Plan.Reuse
        else -> Plan.Create
    }
}