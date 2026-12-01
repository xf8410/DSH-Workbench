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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Entry(val name: String, val path: String, val directory: Boolean, val size: Long)

@HiltViewModel
class CodeEditorViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _entries = MutableStateFlow<List<Entry>?>(null)
    val entries = _entries.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _text = MutableStateFlow("")
    val text = _text.asStateFlow()
    private val _savedText = MutableStateFlow("")
    val savedText = _savedText.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving = _saving.asStateFlow()
    private val _tooLarge = MutableStateFlow(false)
    val tooLarge = _tooLarge.asStateFlow()
    private val _currentDir = MutableStateFlow("")
    val currentDir = _currentDir.asStateFlow()
    private val _currentFile = MutableStateFlow<String?>(null)
    val currentFile = _currentFile.asStateFlow()
    private val _fileSize = MutableStateFlow(0L)
    val fileSize = _fileSize.asStateFlow()
    private val _savedAt = MutableStateFlow<Long?>(null)
    val savedAt = _savedAt.asStateFlow()
    private val _previewPage = MutableStateFlow(-1)
    val previewPage = _previewPage.asStateFlow()
    private val _hasNextPage = MutableStateFlow(false)
    val hasNextPage = _hasNextPage.asStateFlow()
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    private val _matches = MutableStateFlow<List<IntRange>>(emptyList())
    val matches = _matches.asStateFlow()
    private val _activeMatch = MutableStateFlow(-1)
    val activeMatch = _activeMatch.asStateFlow()
    private val _jumpLine = MutableStateFlow<Int?>(null)
    val jumpLine = _jumpLine.asStateFlow()
    private val _caretRequest = MutableStateFlow<Int?>(null)
    val caretRequest = _caretRequest.asStateFlow()

    private var routePath: String? = null
    private var readJob: Job? = null
    private var charset = Charsets.UTF_8
    private var writable = false
    private var lastCaretOffset: Int? = null
    var rootDirectory: String? = null
        private set

    fun enter(path: String) {
        if (routePath == path) return
        routePath = path
        val target = if (path.isBlank()) File(context.filesDir, "home") else File(path).absoluteFile
        rootDirectory = target.path
        reset(target.path, null)
        read {
            if (target.isDirectory) list(target) else {
                withContext(Dispatchers.Main.immediate) {
                    rootDirectory = target.parent ?: "/"
                    _currentDir.value = rootDirectory!!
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
        if (writable && !_saving.value && _text.value != newText) replaceEditorText(newText)
    }

    fun setQuery(q: String) {
        if (_query.value == q) return
        _query.value = q
        refreshMatches()
    }

    fun nextMatch() = moveMatch(1)
    fun previousMatch() = moveMatch(-1)

    fun jumpToLine(line: Int) {
        val target = EditorTextMath.lineStart(_text.value, line)
        lastCaretOffset = target.offset
        _jumpLine.value = target.number
        _caretRequest.value = target.offset
    }

    fun consumeCaretRequest() {
        _jumpLine.value = null
        _caretRequest.value = null
    }

    fun replaceSelection(text: String, snippet: String, anchor: Int, focus: Int): Int {
        if (!writable || _saving.value || _text.value != text) return focus.coerceIn(0, _text.value.length)
        val edit = EditorTextMath.replace(text, snippet, anchor, focus)
        replaceEditorText(edit.text, edit.caret)
        return edit.caret
    }

    fun insertAtCaret(text: String, snippet: String, offset: Int = lastCaretOffset ?: text.length): Int =
        replaceSelection(text, snippet, offset, offset)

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
        val original = _savedText.value
        val encoding = charset
        _saving.value = true
        _error.value = null
        viewModelScope.launch(Dispatchers.IO) {
            var failure: String? = null
            var size = 0L
            try {
                val targetFile = File(file).canonicalFile
                val disk = readChunk(targetFile, 0, maxOf(EDIT_LIMIT, original.length), encoding)
                if (disk.more || disk.value != original || disk.encoding != encoding) {
                    throw IOException("磁盘内容已变化，本次没有覆盖文件。请保留草稿并重新打开。")
                }
                val buffer = encoding.newEncoder().encode(CharBuffer.wrap(snapshot))
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val target = AtomicFile(targetFile)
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
                failure = "原文件编码不支持新增字符，未保存"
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
                    } else _error.value = failure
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
        val ranges = EditorTextMath.matches(_text.value, _query.value)
        _matches.value = ranges
        _activeMatch.value = if (ranges.isEmpty()) -1 else 0
    }

    private fun moveMatch(step: Int) {
        val count = _matches.value.size
        if (count != 0) _activeMatch.value = (_activeMatch.value + count + step) % count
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
        }.sortedWith(compareByDescending<Entry> { it.directory }.thenBy { it.name.lowercase(Locale.ROOT) }.thenBy { it.name })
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

    private fun readChunk(file: File, offset: Long, limit: Int, encoding: Charset): Chunk {
        fun decode(cs: Charset): Chunk {
            InputStreamReader(file.inputStream(), cs.newDecoder()).buffered().use { reader ->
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

    private fun Exception.reason(): String = localizedMessage?.takeIf(String::isNotBlank) ?: "读写失败"

    private companion object {
        const val EDIT_LIMIT = 200_000
        const val PAGE_SIZE = 16_000
    }
}