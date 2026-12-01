package io.github.jackwener.dsh.core.workspace

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceTest {
    private fun <T> expect(label: String, expected: T, actual: T) =
        assertEquals("$label：期望 <$expected>，实际 <$actual>", expected, actual)

    private val remote = Workspace(
        id = "a", name = "别名", path = "/path", kind = "remote",
        host = "user@host", enabled = false, createdAt = 17L, lastUsedAt = 29L,
    )

    @Test fun titleUsesNameThenPathThenFallback() {
        val unnamed = remote.copy(name = "", path = "/one/two")
        expect("名称优先于路径", "别名", remote.title)
        expect("空名称取路径末段", "two", unnamed.title)
        expect("忽略路径末尾的斜杠", "two", unnamed.copy(path = "/one/two/").title)
        expect("根路径使用默认标题", "工作区", unnamed.copy(path = "/").title)
    }

    @Test fun locationUsesHostOnlyForRemoteWorkspaces() {
        expect("本地位置仅含路径", "/path", remote.copy(kind = "local").location)
        expect("远程位置包含主机和路径", "user@host:/path", remote.location)
        expect("远程主机为空时使用默认前缀", "remote:/path", remote.copy(host = "").location)
    }

    @Test fun remoteKindRequiresAnExactMatch() {
        for ((kind, expected) in listOf("remote" to true, "Remote" to false, "x" to false)) {
            expect("类型 <$kind> 的远程标记", expected, remote.copy(kind = kind).isRemote)
        }
    }

    @Test fun jsonRoundTripPreservesAllFields() {
        val encoded = Json.encodeToString(Workspace.serializer(), remote)
        expect("JSON 往返后的工作区", remote, Json.decodeFromString(Workspace.serializer(), encoded))
    }

    @Test fun legacyJsonUsesOriginalDefaults() {
        val expected = Workspace(
            id = "a", name = "", path = "", kind = "local",
            host = "", enabled = true, createdAt = 0L, lastUsedAt = 0L,
        )
        val actual = Json.decodeFromString(Workspace.serializer(), """{"id":"a"}""")
        expect("旧 JSON 缺失字段的默认值", expected, actual)
    }
}
