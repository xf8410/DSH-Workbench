package io.github.jackwener.dsh.core.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectSessionsTest {
    private fun local(path: String) = Workspace(id = "w", path = path, kind = Workspace.KIND_LOCAL)
    private val remote = Workspace(id = "r", path = "/srv/app", kind = Workspace.KIND_REMOTE, host = "user@host.invalid")

    @Test fun aBoundConversationIsReopenedForTheSameFolder() {
        assertEquals(ProjectSessions.Plan.Reuse, ProjectSessions.plan("s-1", local("/sdcard/A"), "/sdcard/A", busy = false))
        // Also while another project's turn runs elsewhere? No: switching projects waits.
        assertEquals(ProjectSessions.Plan.Reuse, ProjectSessions.plan("s-1", local("/sdcard/A"), null, busy = false))
    }

    @Test fun editingAFolderToAnotherPathNeverReusesTheOldConversation() {
        // The store returns null for a path that changed, so the plan is a fresh conversation.
        assertEquals(ProjectSessions.Plan.Create, ProjectSessions.plan(null, local("/sdcard/B"), "/sdcard/B", busy = false))
        assertEquals(ProjectSessions.Plan.Create, ProjectSessions.plan("", local("/sdcard/B"), "/sdcard/B", busy = false))
    }

    @Test fun aRunningTaskElsewhereIsNeverStoppedToSwitch() {
        assertEquals(ProjectSessions.Plan.WaitForRuns, ProjectSessions.plan("s-1", local("/sdcard/A"), "/sdcard/B", busy = true))
        // Same folder already active: reuse does not need a restart.
        assertEquals(ProjectSessions.Plan.Reuse, ProjectSessions.plan("s-1", local("/sdcard/A"), "/sdcard/A", busy = true))
    }

    @Test fun remoteAndMalformedFoldersNeverFallBackToTheLocalEngine() {
        assertEquals(ProjectSessions.Plan.Remote, ProjectSessions.plan(null, remote, "/sdcard/A", busy = false))
        assertEquals(ProjectSessions.Plan.NoPath, ProjectSessions.plan(null, local("sdcard/A"), "/sdcard/A", busy = false))
        assertEquals(ProjectSessions.Plan.NoPath, ProjectSessions.plan("s-1", local(""), "", busy = false))
    }
}