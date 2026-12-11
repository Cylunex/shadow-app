package com.shadow.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class PersonalLibraryViewModel(
    application: Application,
    val store: PersonalLibraryStore,
    private val readDraftText: () -> String?,
    private val writeDraftText: (String) -> Unit,
) : AndroidViewModel(application) {
    private constructor(application: Application, vault: SecureStateStore) : this(application, PersonalLibraryStore(vault),
        { vault.readPrivate("personal-note-draft") }, { vault.writePrivate("personal-note-draft", it) })
    constructor(application: Application) : this(application, SecureStateStore(application))
    private val resolver = application.contentResolver
    private val draftLock = Mutex()
    private val operations = Mutex()
    private var draftWrite: Job? = null
    private var pending = 0
    var notes by mutableStateOf(emptyList<PersonalNote>())
        private set
    var editor by mutableStateOf<LibraryEditor?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    fun load() = operate(queue = true) {
        val restoreDraft = !ready
        ready = false
        notes = withContext(Dispatchers.IO) { store.notes() }
        if (restoreDraft) {
            try { editor = draftLock.withLock { withContext(Dispatchers.IO) { decodeDraft(readDraftText()) } } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = "上次的编辑草稿无法恢复。已保存的笔记仍可读取。" }
        }
        ready = true
    }

    fun showNotice(text: String) { notice = text }

    private fun operate(queue: Boolean = false, action: suspend () -> Unit) {
        if (busy && !queue) return
        pending++
        busy = true
        viewModelScope.launch {
            try {
                operations.withLock {
                    notice = null
                    try { action() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { notice = message(failure) }
                }
            } finally {
                pending--
                busy = pending > 0
            }
        }
    }

    fun receive(text: String, onHandled: () -> Unit) {
        if (!ready) return
        operate(queue = true) {
            val draft = editor
            if (draft != null && text.isEmpty()) {
                notice = "已恢复未保存草稿"
                onHandled()
                return@operate
            }
            if (draft != null && (draft.original != null || draft.note.body != text)) return@operate
            if (text.length > PersonalLibraryFile.maxBody) {
                notice = "正文超过 ${PersonalLibraryFile.maxBody} 字，请从原文选择较短的片段。"
                onHandled()
                return@operate
            }
            val next = draft ?: LibraryEditor.new(text)
            // Acknowledging an Android share hands ownership of the only copy to the library.
            draftLock.withLock { withContext(Dispatchers.IO) { writeDraft(next) } }
            editor = next
            onHandled()
        }
    }

    fun edit(value: LibraryEditor) {
        if (!ready || busy) return
        editor = value
        persistDraft(value, 200)
    }

    fun flushDraft() { editor?.let { persistDraft(it, 0) } }

    private fun persistDraft(value: LibraryEditor, delayMs: Long) {
        draftWrite?.cancel()
        draftWrite = viewModelScope.launch {
            try {
                delay(delayMs)
                draftLock.withLock {
                    if (editor == value) withContext(Dispatchers.IO) { writeDraft(value) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = "编辑草稿暂时无法保存到本机，请重新保存。" }
        }
    }

    private suspend fun closeEditor() {
        draftWrite?.cancel()
        draftLock.withLock {
            withContext(Dispatchers.IO) { writeDraft(null) }
            editor = null
        }
    }

    fun discard() = operate { closeEditor() }

    fun save(draft: LibraryEditor) = operate {
        val updated = draft.note.copy(title = draft.note.title.trim())
        notes = withContext(Dispatchers.IO) { store.save(draft.original, updated) }
        closeEditor()
        notice = "笔记已保存到本机。"
    }

    fun remove(note: PersonalNote) = operate {
        notes = withContext(Dispatchers.IO) { store.remove(note) }
        notice = "笔记已移除。"
    }

    fun importFile(uri: Uri) = operate(queue = true) {
        val result = withContext(Dispatchers.IO) {
            requireNotNull(resolver.openInputStream(uri)) { "无法打开所选文件。" }.use(store::merge)
        }
        notes = result.notes
        notice = "已导入 ${result.added} 条，${result.unchanged} 条相同。" +
            if (result.conflicts > 0) "另有 ${result.conflicts} 条编号相同、内容不同，已保留本机版本。" else ""
    }

    fun exportFile(uri: Uri) = operate(queue = true) {
        withContext(Dispatchers.IO) {
            val text = PersonalLibraryFile.encode(store.notes())
            requireNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选文件。" }.use { it.write(text.toByteArray()) }
        }
        notice = "已导出 JSON 资料库。"
    }

    private fun writeDraft(draft: LibraryEditor?) {
        fun json(note: PersonalNote) = JSONObject().put("id", note.id).put("title", note.title).put("body", note.body)
        val text = draft?.let { JSONObject().put("note", json(it.note)).put("original", it.original?.let(::json)).toString() }.orEmpty()
        writeDraftText(text)
    }

    private fun decodeDraft(text: String?): LibraryEditor? {
        if (text.isNullOrEmpty()) return null
        fun note(row: JSONObject) = PersonalNote(row.getString("id"), row.getString("title"), row.getString("body"))
        val json = JSONObject(text)
        return LibraryEditor(json.optJSONObject("original")?.let(::note), note(json.getJSONObject("note")))
    }

    private fun message(failure: Exception) =
        (failure as? IllegalArgumentException)?.message ?: "无法读写资料，请检查文件和可用空间后重试。"
}
