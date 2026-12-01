package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.workspace.Workspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 工作区在设置里的读写：坏数据不能连累整份设置，当前工作区只能命中启用中的那一个。 */
class WorkspaceSettingsTest {
    private fun <T> expect(label: String, expected: T, actual: T) =
        assertEquals("$label：期望 <$expected>，实际 <$actual>", expected, actual)

    @Test fun invalidInputsDecodeToEmptyLists() {
        for (raw in listOf(null, "", "not json", "{}", "[{\"nope\":1}]")) {
            expect("输入 <$raw> 的解码结果", emptyList<Workspace>(), decodeWorkspaces(raw))
        }
    }

    @Test fun listPreservesOrderAndFields() {
        val raw = """[
            {"id":"z","name":"远端","path":"/srv","kind":"remote","host":"u@h","enabled":false,"createdAt":7,"lastUsedAt":19},
            {"id":"a","name":"本地","path":"/work"}
        ]"""
        val remote = Workspace(
            id = "z", name = "远端", path = "/srv", kind = "remote",
            host = "u@h", enabled = false, createdAt = 7L, lastUsedAt = 19L,
        )
        val local = Workspace(id = "a", name = "本地", path = "/work")
        expect("解码后的顺序与字段", listOf(remote, local), decodeWorkspaces(raw))
    }

    @Test fun oldRowsFallBackToDefaults() {
        val decoded = decodeWorkspaces("""[{"id":"only"}]""").single()
        expect("kind 缺省是本地", Workspace.KIND_LOCAL, decoded.kind)
        expect("默认启用", true, decoded.enabled)
        expect("默认没有主机", "", decoded.host)
        expect("默认没有名字", "", decoded.name)
    }

    @Test fun activeWorkspaceIsEnabledAndKnown() {
        val on = Workspace(id = "on", path = "/a")
        val off = Workspace(id = "off", path = "/b", enabled = false)
        val settings = Settings(workspaces = listOf(on, off))

        assertSame("命中启用中的工作区", on, settings.copy(activeWorkspaceId = "on").activeWorkspace)
        assertNull("停用的工作区不算当前", settings.copy(activeWorkspaceId = "off").activeWorkspace)
        assertNull("不存在的 id 不算当前", settings.copy(activeWorkspaceId = "gone").activeWorkspace)
        assertNull("没有选择时是 null", settings.activeWorkspace)
    }

    @Test fun defaultsHaveNoWorkspaces() {
        val defaults = Settings()
        expect("默认工作区列表为空", emptyList<Workspace>(), defaults.workspaces)
        expect("默认没有当前工作区", "", defaults.activeWorkspaceId)
    }
}
