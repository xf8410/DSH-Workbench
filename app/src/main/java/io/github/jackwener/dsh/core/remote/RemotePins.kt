package io.github.jackwener.dsh.core.remote

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Approved host keys, one per `[host]:port` alias. Pure (a [File], no Android), so the rules are
 * testable and the store cannot silently "trust on first use": only [approve] ever adds a pin.
 */
internal class RemotePins(private val file: File) {
    @Serializable
    private data class Entry(val alias: String, val pin: String, val approvedAt: Long)

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun get(alias: String): String? = read().firstOrNull { it.alias == alias }?.pin

    /** Stores the canonical form of [pin]; a malformed pin is refused instead of written. */
    @Synchronized
    fun approve(alias: String, pin: String): String {
        require(alias.isNotBlank()) { "主机标识为空" }
        val canonical = HostKeyPins.parse(pin)
        val kept = read().filterNot { it.alias == alias }
        write(kept + Entry(alias, canonical, System.currentTimeMillis()))
        return canonical
    }

    @Synchronized
    fun forget(alias: String) {
        val all = read()
        val kept = all.filterNot { it.alias == alias }
        if (kept.size != all.size) write(kept)
    }

    private fun read(): List<Entry> {
        if (!file.isFile) return emptyList()
        val text = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer, text) }.getOrDefault(emptyList())
            .filter { it.alias.isNotBlank() && runCatching { HostKeyPins.parse(it.pin) }.isSuccess }
    }

    private fun write(entries: List<Entry>) {
        val parent = file.parentFile ?: throw IllegalStateException("目录不存在")
        if (!parent.isDirectory && !parent.mkdirs()) throw IllegalStateException("目录不可写")
        val tmp = File(parent, "${file.name}.new")
        tmp.writeText(json.encodeToString(ListSerializer, entries))
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IllegalStateException("无法保存主机指纹")
        }
    }

    private companion object {
        val ListSerializer = ListSerializer(Entry.serializer())
    }
}