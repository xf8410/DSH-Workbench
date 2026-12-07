package io.github.jackwener.dsh.core.remote

/**
 * Fixed ceilings for one manual SSH connection. They exist so a slow or hostile host cannot make the
 * app read a whole disk or hold a socket forever: timeouts are clamped on the way in, byte and entry
 * caps are constants, and stdout/stderr are bounded separately (see the client).
 */
internal data class RemoteLimits(
    val connectTimeoutMs: Int = DEFAULT_CONNECT_MS,
    val commandTimeoutMs: Int = DEFAULT_COMMAND_MS,
) {
    init {
        require(connectTimeoutMs in 1..MAX_MS && commandTimeoutMs in 1..MAX_MS)
    }

    companion object {
        const val DEFAULT_CONNECT_MS = 15_000
        const val DEFAULT_COMMAND_MS = 120_000
        const val MAX_MS = 120_000
        const val MAX_FILE_BYTES = 1 shl 20
        const val MAX_ENTRIES = 4096
        const val MAX_STREAM_BYTES = 256 shl 10

        /** User-typed or stored settings: out-of-range values are clamped, never accepted as "unlimited". */
        fun clamped(connectMs: Int?, commandMs: Int?): RemoteLimits = RemoteLimits(
            (connectMs ?: DEFAULT_CONNECT_MS).coerceIn(1, MAX_MS),
            (commandMs ?: DEFAULT_COMMAND_MS).coerceIn(1, MAX_MS),
        )
    }
}