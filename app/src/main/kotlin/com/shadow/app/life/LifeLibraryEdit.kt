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

internal data class LibraryNote(val id: String, val text: String, val revision: Long?)
internal data class LibraryPart(val offset: Int, val text: String)
internal data class LibraryPosition(val revision: Long, val progress: Double, val offset: Int?) {
    val percent get() = (progress * 100).roundToInt()

    companion object {
        fun read(id: String, row: JSONObject): LibraryPosition {
            check(row.getString("item_id") == id) { "阅读位置与资料不一致。" }
            val rev = row.getLong("item_revision")
            val fraction = row.getDouble("progress")
            check(rev > 0 && fraction in 0.0..1.0) { "阅读进度无效。" }
            val locator = row.optJSONObject("locator")
            val offset = locator?.takeIf { it.optString("kind") == "text_offset" && it.optString("encoding") == "utf16" }
                ?.optInt("offset", -1)?.takeIf { it >= 0 }
            return LibraryPosition(rev, fraction, offset)
        }
    }
}

// Text offsets retain the original UTF-16 indices across line breaks and supplementary characters.
internal fun libraryParts(text: String): List<LibraryPart> = buildList {
    var offset = 0
    while (offset < text.length) {
        var end = minOf(offset + 900, text.length)
        if (end < text.length) {
            val line = text.lastIndexOf('\n', end - 1)
            if (line >= offset + 300) end = line + 1
            if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
        }
        add(LibraryPart(offset, text.substring(offset, end)))
        offset = end
    }
}

internal enum class LibraryAction(val title: String, val capability: String) {
    Revise("修订资料", "library.revise"), Note("写笔记", "library.annotate"), Position("保存阅读位置", "library.set_reading_state")
}

internal data class LibraryEdit(
    val action: LibraryAction, val revision: Long, val offset: Int = 0, val end: Int = 0,
    val title: String = "", val text: String = "", val url: String = "", val note: String = "",
) {
    fun command(id: String, article: LifeArticle): JournalCommand {
        require(revision == article.revision) { "资料已更新，请重新打开当前修订。" }
        val input = JSONObject().put("item_id", id)
        val length = article.text.orEmpty().length
        require(offset in 0..end && end <= length) { "阅读位置已过期，请重新打开资料。" }
        when (action) {
            LibraryAction.Revise -> {
                val heading = title.trim()
                require(heading.isNotEmpty() && heading.length <= 300) { "标题需要 1 至 300 个字。" }
                val link = url.trim()
                require(text.length <= 100_000 && (text.isNotBlank() || link.isNotEmpty())) { "请保留正文或链接，正文最多 10 万字。" }
                if (link.isNotEmpty()) {
                    val uri = runCatching { URI(link) }.getOrNull()
                    require(link.length <= 2000 && uri?.scheme in setOf("http", "https") && !uri?.rawAuthority.isNullOrBlank()) { "请填写完整的 HTTP 或 HTTPS 链接。" }
                    input.put("url", link)
                }
                if (text.isNotEmpty()) input.put("text", text)
                require(heading != article.title || text != article.text.orEmpty() || link != article.url.orEmpty()) { "资料内容尚未改动。" }
                val reason = note.trim()
                require(reason.length <= 500) { "修订说明最多 500 字。" }
                input.put("expected_revision", revision).put("title", heading)
                    .put("tags", JSONArray(requireNotNull(article.tags) { "无法读取本修订的标签。" }))
                    .put("reason", reason.ifEmpty { "用户修订资料" })
            }
            LibraryAction.Note -> {
                val value = note.trim()
                require(value.isNotEmpty() && value.length <= 10_000) { "笔记需要 1 至 10000 个字。" }
                val anchor = JSONObject().put("item_revision", revision)
                if (end > offset) anchor.put("kind", "text_offset").put("encoding", "utf16").put("offset", offset).put("end", end)
                else anchor.put("kind", "item")
                input.put("anchor", anchor).put("note", value)
            }
            LibraryAction.Position -> {
                val progress = if (length == 0) 1.0 else end.toDouble() / length
                val locator = if (length == 0) JSONObject().put("kind", "progress").put("fraction", progress)
                    else JSONObject().put("kind", "text_offset").put("encoding", "utf16").put("offset", offset)
                input.put("item_revision", revision).put("locator", locator).put("progress", progress)
                    .put("state", if (progress == 1.0) "completed" else "active")
            }
        }
        return JournalCommand(action.capability, input)
    }
}

internal class LifeLibraryEditor(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = AndroidLifeJournalStore(app)
    private var binding by mutableStateOf(saved.get<String>("libraryOwner"))
    var draft by mutableStateOf<LibraryEdit?>(null)
        private set
    var commandId by mutableStateOf(saved.get<String>("librarySubmission"))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun bind(key: String) {
        if (key == binding) return
        reset()
        binding = key
        saved["libraryOwner"] = key
    }

    fun change(value: LibraryEdit) {
        if (!busy && commandId == null) {
            draft = value
            error = null
        }
    }

    fun reset() {
        draft = null
        commandId = null
        saved.remove<String>("librarySubmission")
        error = null
        busy = false
    }

    fun submit(owner: ProductSession, id: String, article: LifeArticle, capabilities: Set<String>, edit: LibraryEdit) {
        if (busy || commandId != null) return
        if (edit.action.capability !in capabilities) { error = "当前账号无权执行此操作。"; return }
        val command = try { edit.command(id, article) }
        catch (e: IllegalArgumentException) { error = e.message; return }
        val request = journalCommandId(UUID.randomUUID().toString())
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
