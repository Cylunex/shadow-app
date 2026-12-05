package com.shadow.app.life

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID
import kotlin.math.roundToInt

internal class LifeLibraryEditor(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = AndroidLifeJournalStore(app)
    private var binding by mutableStateOf(saved.get<String>("libraryOwner"))
    var draft by mutableStateOf(LibraryEdit.restore(saved.get<String>("libraryDraft")))
        private set
    var commandId by mutableStateOf(saved.get<String>("librarySubmission"))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val draftChanged get() = draft?.persisted()?.let { it != saved.get<String>("libraryInitialDraft") } == true

    fun bind(key: String) {
        if (key == binding) return
        reset()
        binding = key
        saved["libraryOwner"] = key
    }

    fun change(value: LibraryEdit) {
        if (!busy && commandId == null) {
            if (value.title.length > 300 || value.text.length > 100_000 || value.url.length > 2000 || value.note.length > 10_000) {
                error = "内容超过此字段可保存的长度。"
                return
            }
            if (draft == null) saved["libraryInitialDraft"] = value.persisted()
            draft = value
            saved["libraryDraft"] = value.persisted()
            error = null
        }
    }

    fun reset() {
        draft = null
        commandId = null
        saved.remove<String>("librarySubmission")
        saved.remove<String>("libraryDraft")
        saved.remove<String>("libraryInitialDraft")
        error = null
        busy = false
    }

    fun submit(owner: ProductSession, id: String, article: LifeArticle, capabilities: Set<String>, edit: LibraryEdit) {
        if (busy || commandId != null) return
        if (edit.action.capability !in capabilities) { error = "当前账号无权执行此操作。"; return }
        change(edit)
        enqueue(owner,id,article,edit,journalCommandId(UUID.randomUUID().toString()))
    }

    fun recover(owner:ProductSession,id:String,article:LifeArticle,capabilities:Set<String>) {
        val request = commandId ?: return
        val current = draft ?: return
        if (busy || current.action.capability !in capabilities) return
        enqueue(owner,id,article,current,request)
    }

    private fun enqueue(owner:ProductSession,id:String,article:LifeArticle,edit:LibraryEdit,request:String) {
        if (libraryOwnerKey(owner,id) != binding) return
        val command = try { edit.command(id, article) }
        catch (e: IllegalArgumentException) { error = e.message; return }
        val ownerKey = binding
        busy = true
        error = null
        commandId = request
        saved["librarySubmission"] = request
        viewModelScope.launch {
            try { store.enqueue(owner, request, command) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (binding == ownerKey && commandId == request) {
                    error = "未能确认写入本机，请检查当前账号与同步记录。"
                }
            } finally { if (binding == ownerKey && commandId == request) busy = false }
        }
    }

    fun observe(owner: ProductSession, id: String) = store.submission(owner, id)

    fun retry(owner: ProductSession, id: String) {
        if (busy || commandId != id) return
        busy = true
        viewModelScope.launch {
            try { store.retry(owner, id) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (commandId == id) error = "无法重试，请检查账号与同步记录。" }
            finally { if (commandId == id) busy = false }
        }
    }
}

internal fun libraryOwnerKey(session: ProductSession, id: String): String =
    JSONArray(listOf(session.accountId, session.subjectId, session.generation, id)).toString()
