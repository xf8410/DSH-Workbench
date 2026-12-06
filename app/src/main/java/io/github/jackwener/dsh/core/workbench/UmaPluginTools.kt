package io.github.jackwener.dsh.core.workbench

import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.serialization.json.JsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 直连游戏内插件（127.0.0.1:18765）的只读工具。
 *
 * 为什么需要它：以前只能靠 bash + node 手工拼 fetch，慢且容易写错参数；
 * 这里把最常用的三类查询固化成工具：
 *   - 端点探测（/health、/status）
 *   - master.mdb SQL（/mdb/raw?sql=）
 *   - 插件诊断端点（/debug/*、/api/*）
 *
 * 安全约束：
 *   - 仅 GET，且路径必须在白名单前缀内
 *   - 响应有字节上限，超限截断并说明
 *   - 不写任何游戏状态：只用 GET，不碰 action 端点
 */
@Singleton
class UmaPluginTools @Inject constructor() : ToolSet {

    override val tools: List<Tool> = listOf(
        object : Tool(
            "uma_plugin_health", ToolGroup.System, Risk.read, false,
            "Probe the in-game plugin on 127.0.0.1:18765 and report its version plus endpoint count.",
            {},
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val body = runCatching { httpGet("/health") }
                    .getOrElse { return ToolResult.error("plugin_offline", it.message ?: "fetch failed") }
                val version = Regex("\"version\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
                    ?: return ToolResult.text("plugin responded without version: ${body.take(400)}")
                val endpoints = Regex("\"/[^\"]*\"").findAll(body).count()
                return ToolResult.text("plugin 127.0.0.1:$PORT version=$version endpoints≈$endpoints")
            }
        },

        object : Tool(
            "uma_plugin_get", ToolGroup.System, Risk.read, false,
            "GET a whitelisted read-only endpoint on the in-game plugin (127.0.0.1:18765). " +
                "Allowed prefixes: /health /status /summary /wallet /fields/ /mdb /debug/ /api/ /il2cpp/. " +
                "Use this instead of crafting shell+node fetch calls.",
            {
                string("path", "Endpoint path, e.g. /status or /debug/mission?type=LegendRaceLimited")
                int("max_bytes", "Response cap in bytes, 1000-500000; default 80000")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val path = args.str("path")?.trim().orEmpty()
                if (path.isEmpty() || !path.startsWith("/")) {
                    return ToolResult.error("invalid_args", "path must start with '/', e.g. /status")
                }
                if (!ALLOWED.any { path.startsWith(it) }) {
                    return ToolResult.error(
                        "path_not_allowed",
                        "Only read-only endpoints are allowed. Permitted prefixes: ${ALLOWED.joinToString(" ")}",
                    )
                }
                return runCatching { httpGet(path) }
                    .map { resp ->
                        val limit = (args.int("max_bytes") ?: DEFAULT_BYTES).coerceIn(1_000, 500_000)
                        if (resp.length <= limit) ToolResult.text(resp)
                        else ToolResult.text(resp.take(limit) + "\n… truncated ${resp.length - limit} bytes")
                    }
                    .getOrElse { ToolResult.error("plugin_offline", it.message ?: "fetch failed") }
            }
        },

        object : Tool(
            "uma_mdb_sql", ToolGroup.System, Risk.read, false,
            "Run a read-only SELECT against the game's master.mdb through the plugin (/mdb/raw). " +
                "Useful tables: chara_story_data, single_mode_story_data, main_story_data, text_data, " +
                "omakase_default_plan, omakase_default_plan_set. Only SELECT/WITH is accepted.",
            {
                string("sql", "SELECT ... (single statement, no semicolon)")
                int("max_bytes", "Response cap in bytes, 1000-500000; default 80000")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val sql = args.str("sql")?.trim().orEmpty()
                val head = sql.lowercase().trimStart()
                if (!head.startsWith("select") && !head.startsWith("with")) {
                    return ToolResult.error("sql_not_allowed", "Only SELECT / WITH queries are permitted.")
                }
                if (sql.contains(';')) {
                    return ToolResult.error("sql_not_allowed", "Semicolons are rejected; send one statement.")
                }
                val path = "/mdb/raw?sql=" + URLEncoder.encode(sql, "UTF-8")
                return runCatching { httpGet(path) }
                    .map { resp ->
                        val limit = (args.int("max_bytes") ?: DEFAULT_BYTES).coerceIn(1_000, 500_000)
                        if (resp.length <= limit) ToolResult.text(resp)
                        else ToolResult.text(resp.take(limit) + "\n… truncated ${resp.length - limit} bytes")
                    }
                    .getOrElse { ToolResult.error("plugin_offline", it.message ?: "fetch failed") }
            }
        },
    )

    private fun httpGet(path: String): String {
        val conn = (URL("http://127.0.0.1:$PORT$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code >= 400) error("HTTP $code: ${body.take(300)}")
            return body
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val PORT = 18765
        const val DEFAULT_BYTES = 80_000
        val ALLOWED = listOf(
            "/health", "/status", "/summary", "/wallet",
            "/fields/", "/mdb", "/debug/", "/api/", "/il2cpp/",
        )
    }
}
