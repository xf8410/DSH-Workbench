package io.github.jackwener.dsh.core.data

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Which conversation belongs to which project folder. Keyed by workspace id **and** its directory:
 * editing a workspace to another folder must not reopen the old folder's conversation, because the
 * session's journal keeps the directory it was created in.
 *
 * A missing or unreadable file means "no binding": the caller then creates a fresh conversation
 * instead of guessing one. Nothing here touches the engine, so recording a binding never starts or
 * stops a run.
 */
@Singleton
class ProjectSessionBindings @Inject constructor(@ApplicationContext context: Context) {
    @Serializable
    private data class Entry(val workspaceId: String, val path: String, val sessionId: String)

    private val file = AtomicFile(File(context.filesDir, "workspace-sessions.json"))
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun sessionFor(workspaceId: String, path: String): String? =
        read().firstOrNull { it.workspaceId == workspaceId && it.path == path }?.sessionId?.takeIf { it.isNotBlank() }

    @Synchronized
    fun bind(workspaceId: String, path: String, sessionId: String) {
        require(workspaceId.isNotBlank() && path.isNotBlank() && sessionId.isNotBlank())
        write(read().filterNot { it.workspaceId == workspaceId } + Entry(workspaceId, path, sessionId))
    }

    @Synchronized
    fun forget(workspaceId: String) {
        val all = read()
        val kept = all.filterNot { it.workspaceId == workspaceId }
        if (kept.size != all.size) write(kept)
    }

    private fun read(): List<Entry> {
        val text = try {
            file.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: FileNotFoundException) {
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        return runCatching { json.decodeFromString(ListSerializer, text) }.getOrDefault(emptyList())
            .filter { it.workspaceId.isNotBlank() && it.path.isNotBlank() && it.sessionId.isNotBlank() }
    }

    private fun write(entries: List<Entry>) {
        val bytes = json.encodeToString(ListSerializer, entries).toByteArray()
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Throwable) {
            file.failWrite(out)
            throw e
        }
    }

    private companion object {
        val ListSerializer = kotlinx.serialization.builtins.ListSerializer(Entry.serializer())
    }
}