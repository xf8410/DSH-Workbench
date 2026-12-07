package io.github.jackwener.dsh.core.remote

/**
 * A manual SSH workspace: what the user typed, parsed strictly, with no credential in it.
 *
 * The host key alias is what a pin is bound to (`[host]:port`, as OpenSSH and JSch spell it), so the
 * same hostname on another port or another user is a different identity — a pin can never be reused
 * across them.
 */
internal data class RemoteTarget(
    val user: String,
    val host: String,
    val port: Int,
    val directory: String,
) {
    val hostKeyAlias: String get() = "[$host]:$port"

    /** Shown in the UI: never carries a password or a passphrase. */
    val display: String get() = "$user@$host:$port$directory"
}

internal object RemoteTargets {
    private val user = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,31}")
    private val dns = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*")
    private val ipv4 = Regex("(?:\\d{1,3}\\.){3}\\d{1,3}")

    /**
     * `user@host`, `user@host:port`, `user@[ipv6]` or `user@[ipv6]:port`, plus an absolute directory.
     * Ambiguous or unsafe forms are rejected instead of guessed: a password pasted into the host
     * field, whitespace, a bare hostname on a non-default port, `..` in the path.
     */
    fun parse(rawHost: String, directory: String): RemoteTarget {
        val text = rawHost.trim()
        require(text.isNotEmpty()) { "请填写 user@host" }
        require(text.none { it.isWhitespace() || it.isISOControl() }) { "主机里不能有空白字符" }
        val at = text.indexOf('@')
        require(at > 0) { "主机格式是 user@host" }
        require(text.indexOf('@', at + 1) < 0) { "主机里只能有一个 @" }
        val name = text.substring(0, at)
        val rest = text.substring(at + 1)
        require(user.matches(name)) { "用户名只能用字母、数字、点、下划线和短横线" }

        val host: String
        val port: Int
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            require(close > 1) { "IPv6 地址要用 [ ] 括起来" }
            host = rest.substring(1, close)
            require(host.all { it == ':' || it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) { "IPv6 地址无效" }
            val tail = rest.substring(close + 1)
            port = when {
                tail.isEmpty() -> 22
                tail.startsWith(":") -> port(tail.substring(1))
                else -> throw IllegalArgumentException("IPv6 地址后面只能是 :端口")
            }
        } else {
            val colon = rest.indexOf(':')
            host = if (colon < 0) rest else rest.substring(0, colon)
            port = if (colon < 0) 22 else port(rest.substring(colon + 1))
            require(ipv4.matches(host) || dns.matches(host)) { "主机名无效" }
            require(host.none { it == ':' }) { "IPv6 地址要用 [ ] 括起来" }
        }
        require(!host.contains('@')) { "主机名里不能有 @" }
        require(host.length in 1..253) { "主机名太长" }
        if (ipv4.matches(host)) require(host.split('.').all { it.toInt() in 0..255 }) { "IPv4 地址无效" }

        return RemoteTarget(name, host.lowercase(), port, path(directory))
    }

    private fun port(raw: String): Int {
        require(raw.isNotEmpty() && raw.all(Char::isDigit)) { "端口必须是数字" }
        val port = raw.toIntOrNull() ?: throw IllegalArgumentException("端口超出范围")
        require(port in 1..65535) { "端口要在 1 到 65535 之间" }
        return port
    }

    private fun path(raw: String): String {
        val text = raw.trim()
        require(text.startsWith('/')) { "远端目录必须是绝对路径" }
        require(text.none { it == '\u0000' || it == '\n' || it == '\r' }) { "目录里有非法字符" }
        require(text.split('/').none { it == ".." }) { "目录里不能有 .." }
        return if (text.length > 1) text.trimEnd('/').ifEmpty { "/" } else "/"
    }
}