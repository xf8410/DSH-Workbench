package io.github.jackwener.dsh.feature.workspace

import android.content.Context
import android.util.AtomicFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Entry(val name: String, val path: String, val directory: Boolean, val size: Long)

@HiltViewModel
class CodeEditorViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _entries = MutableStateFlow<List<Entry>?>(null)
    val entries: StateFlow<List<Entry>?> = _entries.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()
    private val _savedText = MutableStateFlow("")
    val savedText: StateFlow<String> = _savedText.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _tooLarge = MutableStateFlow(false)
    val tooLarge: StateFlow<Boolean> = _tooLarge.asStateFlow()
    private val _currentDir = MutableStateFlow("")
    val currentDir: StateFlow<String> = _currentDir.asStateFlow()
    private val _currentFile = MutableStateFlow<String?>(null)
    val currentFile: StateFlow<String?> = _currentFile.asStateFlow()
    private val _fileSize = MutableStateFlow(0L)
    val fileSize: StateFlow<Long> = _fileSize.asStateFlow()
    private val _savedAt = MutableStateFlow<Long?>(null)
    val savedAt: StateFlow<Long?> = _savedAt.asStateFlow()
    private val _previewPage = MutableStateFlow(-1)
    val previewPage: StateFlow<Int> = _previewPage.asStateFlow()
    private val _hasNextPage = MutableStateFlow(false)
    val hasNextPage: StateFlow<Boolean> = _hasNextPage.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _matches = MutableStateFlow<List<IntRange>>(emptyList())
    val matches: StateFlow<List<IntRange>> = _matches.asStateFlow()
    private val _activeMatch = MutableStateFlow(-1)
    val activeMatch: StateFlow<Int> = _activeMatch.asStateFlow()
    private val _jumpLine = MutableStateFlow<Int?>(null)
    val jumpLine: StateFlow<Int?> = _jumpLine.asStateFlow()
    private val _caretRequest = MutableStateFlow<Int?>(null)
    val caretRequest: StateFlow<Int?> = _caretRequest.asStateFlow()

    private var routePath: String? = null
    private var readJob: Job? = null
    private var charset = Charsets.UTF_8
    private var writable = false
    private var lastCaretOffset: Int? = null

    fun enter(path: String) {
        if (routePath == path) return
        routePath = path
        val target = if (path.isBlank()) File(context.filesDir, "home") else File(path).absoluteFile
        reset(target.path, null)
        read {
            if (target.isDirectory) {
                list(target)
            } else {
                withContext(Dispatchers.Main.immediate) {
                    _currentDir.value = target.parent ?: "/"
                    _currentFile.value = target.path
                }
                loadFile(target)
            }
        }
    }

    fun browse(dir: String) {
        if (_saving.value) return
        val target = File(dir).absoluteFile
        reset(target.path, null)
        read { list(target) }
    }

    fun open(file: String) {
        if (_saving.value) return
        val target = File(file).absoluteFile
        reset(target.parent ?: "/", target.path)
        read { loadFile(target) }
    }

    fun edit(newText: String) {
        if (writable && !_saving.value && _text.value != newText) {
            replaceEditorText(newText)
        }
    }

    fun setQuery(q: String) {
        if (_query.value == q) return
        _query.value = q
        refreshMatches()
    }

    fun nextMatch() = moveMatch(1)

    fun previousMatch() = moveMatch(-1)

    fun jumpToLine(line: Int) {
        val content = _text.value
        val target = line.coerceAtLeast(1)
        var current = 1
        var lineStart = 0
        var i = 0

        // CRLF 算一次换行；超出末行时停在末行行首。
        while (current < target && i < content.length) {
            val c = content[i++]
            if (c != '\n' && c != '\r') continue
            if (c == '\r' && i < content.length && content[i] == '\n') i++
            lineStart = i
            current++
        }

        lastCaretOffset = lineStart
        _jumpLine.value = current
        _caretRequest.value = lineStart
    }

    fun consumeCaretRequest() {
        _jumpLine.value = null
        _caretRequest.value = null
    }

    // 未传 offset 时沿用上次已知光标，未知时取文末；页面手动移动光标后应显式传入 offset。
    fun insertAtCaret(text: String, snippet: String): Int =
        insertAtCaret(text, snippet, lastCaretOffset ?: text.length)

    fun insertAtCaret(text: String, snippet: String, offset: Int): Int {
        val at = offset.coerceIn(0, text.length)
        if (!writable || _saving.value) return at
        val next = at + snippet.length
        replaceEditorText(text.replaceRange(at, at, snippet), next)
        return next
    }

    fun preview(page: Int) {
        val file = _currentFile.value ?: return
        if (!_tooLarge.value || _loading.value || page < 0) return
        val encoding = charset
        read {
            val chunk = readChunk(File(file), page.toLong() * PAGE_SIZE, PAGE_SIZE, encoding)
            withContext(Dispatchers.Main.immediate) {
                replaceEditorText(chunk.value)
                _savedText.value = chunk.value
                _previewPage.value = page
                _hasNextPage.value = chunk.more
            }
        }
    }

    fun save(file: String, onDone: (Boolean) -> Unit) {
        if (!writable || _saving.value || file != _currentFile.value) {
            onDone(false)
            return
        }
        val snapshot = _text.value
        val encoding = charset
        _saving.value = true
        _error.value = null
        viewModelScope.launch(Dispatchers.IO) {
            var failure: String? = null
            var size = 0L
            try {
                // 先校验编码，避免无法表示的字符被静默替换。
                val buffer = encoding.newEncoder().encode(CharBuffer.wrap(snapshot))
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val target = AtomicFile(File(file).canonicalFile)
                val stream = target.startWrite()
                try {
                    stream.write(bytes)
                    target.finishWrite(stream)
                } catch (e: Exception) {
                    target.failWrite(stream)
                    throw e
                }
                size = bytes.size.toLong()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CharacterCodingException) {
                failure = "原文件编码无法表示新增字符"
            } catch (e: Exception) {
                failure = e.reason()
            }
            withContext(Dispatchers.Main.immediate) {
                _saving.value = false
                if (_currentFile.value == file) {
                    if (failure == null) {
                        _savedText.value = snapshot
                        _fileSize.value = size
                        _savedAt.value = System.currentTimeMillis()
                    } else {
                        _error.value = failure
                    }
                }
                onDone(failure == null)
            }
        }
    }

    private fun replaceEditorText(value: String, caretOffset: Int? = null) {
        lastCaretOffset = caretOffset
        consumeCaretRequest()
        _text.value = value
        refreshMatches()
    }

    private fun refreshMatches() {
        val content = _text.value
        val needle = _query.value
        val ranges = if (needle.isEmpty() || needle.length > content.length) {
            emptyList()
        } else {
            buildList<IntRange> {
                val lastStart = content.length - needle.length
                var from = 0
                while (from <= lastStart && size < MAX_MATCHES) {
                    val hit = content.indexOf(needle, startIndex = from, ignoreCase = true)
                    if (hit < 0) break
                    add(hit until (hit + needle.length))
                    // 从下一字符继续，保留重叠命中。
                    from = hit + 1
                }
            }
        }
        _matches.value = ranges
        _activeMatch.value = if (ranges.isEmpty()) -1 else 0
    }

    private fun moveMatch(step: Int) {
        val count = _matches.value.size
        if (count == 0) return
        _activeMatch.value = (_activeMatch.value + count + step) % count
    }

    private fun reset(dir: String, file: String?) {
        readJob?.cancel()
        writable = false
        _currentDir.value = dir
        _currentFile.value = file
        _entries.value = null
        replaceEditorText("")
        _savedText.value = ""
        _tooLarge.value = false
        _fileSize.value = 0
        _savedAt.value = null
        _previewPage.value = -1
        _hasNextPage.value = false
    }

    private fun read(block: suspend () -> Unit) {
        readJob?.cancel()
        _error.value = null
        _loading.value = true
        readJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) { _error.value = e.reason() }
            }
            withContext(Dispatchers.Main.immediate) { _loading.value = false }
        }
    }

    private suspend fun list(dir: File) {
        val files = dir.listFiles() ?: throw IOException("目录不存在或没有读取权限")
        val result = files.map {
            val directory = it.isDirectory
            Entry(it.name, it.absolutePath, directory, if (directory) 0L else it.length())
        }.sortedWith(
            compareByDescending<Entry> { it.directory }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.name }
        )
        withContext(Dispatchers.Main.immediate) { _entries.value = result }
    }

    private suspend fun loadFile(file: File) {
        if (!file.isFile) throw IOException("文件不存在或不是普通文件")
        val chunk = readChunk(file, 0, EDIT_LIMIT, Charsets.UTF_8)
        val size = file.length()
        withContext(Dispatchers.Main.immediate) {
            charset = chunk.encoding
            _fileSize.value = size
            _tooLarge.value = chunk.more
            if (!chunk.more) {
                _savedText.value = chunk.value
                replaceEditorText(chunk.value)
                writable = true
            }
        }
    }

    private data class Chunk(val value: String, val more: Boolean, val encoding: Charset)

    // 多读一个字符判断是否还有下一页，大文件不整份载入内存。
    private fun readChunk(file: File, offset: Long, limit: Int, encoding: Charset): Chunk {
        fun decode(cs: Charset): Chunk {
            file.inputStream().use { input ->
                val reader = InputStreamReader(input, cs.newDecoder()).buffered()
                var remaining = offset
                while (remaining > 0) {
                    val skipped = reader.skip(remaining)
                    if (skipped == 0L) throw IOException("文件内容已变化，请重新打开")
                    remaining -= skipped
                }
                val buffer = CharArray(limit + 1)
                var count = 0
                while (count < buffer.size) {
                    val n = reader.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    count += n
                }
                return Chunk(String(buffer, 0, minOf(count, limit)), count > limit, cs)
            }
        }
        return try {
            decode(encoding)
        } catch (e: CharacterCodingException) {
            if (encoding != Charsets.UTF_8) throw e
            decode(Charsets.ISO_8859_1)
        }
    }

    private fun Exception.reason(): String = localizedMessage?.takeIf { it.isNotBlank() } ?: "读写失败"

    private companion object {
        const val EDIT_LIMIT = 200_000
        const val PAGE_SIZE = 16_000
        const val MAX_MATCHES = 500
    }
}
