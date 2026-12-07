package io.github.jackwener.dsh.core.remote

import java.security.MessageDigest
import java.util.Base64

/**
 * Host-key pinning for a manual SSH connection: the identity the user approved once is the only one
 * accepted afterwards. The pin is `SHA256:` + unpadded Base64 of the SHA-256 of the **raw host-key
 * blob** (the same text OpenSSH prints), not of a formatted key line: a different key-format string
 * for the same key must not produce a different pin, and a pin must not be forgeable by text edits.
 */
internal object HostKeyPins {
    private const val PREFIX = "SHA256:"
    private const val DIGEST_BYTES = 32

    /** A pin for [rawHostKeyBlob]; refuses an empty blob instead of hashing "nothing". */
    fun of(rawHostKeyBlob: ByteArray): String {
        require(rawHostKeyBlob.isNotEmpty()) { "主机密钥为空" }
        val digest = MessageDigest.getInstance("SHA-256").digest(rawHostKeyBlob)
        return PREFIX + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /** Canonical form of a stored or typed pin; throws when it is not a SHA-256 host-key digest. */
    fun parse(pin: String): String {
        val text = pin.trim()
        require(text.length > PREFIX.length && text.regionMatches(0, PREFIX, 0, PREFIX.length, ignoreCase = true)) {
            "指纹格式是 SHA256:…"
        }
        val body = text.substring(PREFIX.length)
        require(body.none { it.isWhitespace() }) { "指纹里不能有空白" }
        return PREFIX + Base64.getEncoder().withoutPadding().encodeToString(decode(body))
    }

    /** True only when [rawHostKeyBlob] hashes to [pin]. Comparison is on the digest bytes. */
    fun matches(pin: String, rawHostKeyBlob: ByteArray): Boolean {
        if (rawHostKeyBlob.isEmpty()) return false
        val expected = runCatching { decode(pin.trim().removePrefix(PREFIX).removePrefix("sha256:")) }.getOrNull() ?: return false
        val actual = MessageDigest.getInstance("SHA-256").digest(rawHostKeyBlob)
        return MessageDigest.isEqual(expected, actual)
    }

    private fun decode(body: String): ByteArray {
        val padded = body.trimEnd('=').let { it + "=".repeat((4 - it.length % 4) % 4) }
        val bytes = runCatching { Base64.getDecoder().decode(padded) }.getOrNull()
            ?: throw IllegalArgumentException("指纹不是合法的 Base64")
        require(bytes.size == DIGEST_BYTES) { "SHA-256 指纹应为 32 字节" }
        return bytes
    }
}