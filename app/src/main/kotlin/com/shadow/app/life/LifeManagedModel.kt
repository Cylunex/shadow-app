package com.shadow.app.life

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class ManagedCommit(val id: String, val revision: Int, val childId: String? = null, val childRevision: Int? = null)

internal fun managedCommit(mode: ManagedEdit, json: JSONObject, command: String, existing: String?): ManagedCommit {
    check(json.getString("protocol") == "shadow.execution-result" && json.getString("status") == "committed" &&
        json.getString("command_id") == command && json.getString("capability") == mode.capability)
    val values = json.getJSONObject("actual_values")
    val item = mode == ManagedEdit.Item || mode == ManagedEdit.Event
    val id = values.getString(if (item) "owned_item_id" else "project_id")
    check(existing == null || existing == id)
    val refs = json.children("resources")
    fun revision(kind: String, target: String) = refs.single { it.getString("type") == kind && it.getString("id") == target }.getInt("revision")
    if (mode == ManagedEdit.Action) {
        val action = values.getString("action_item_id")
        return ManagedCommit(id, 0, action, revision("action_item", action))
    }
    val rev = revision(if (item) "owned_item" else "life_project", id)
    if (mode == ManagedEdit.Event) {
        val event = values.getString("event_id")
        return ManagedCommit(id, rev, event, revision("owned_item_event", event))
    }
    return ManagedCommit(id, rev)
}

internal class LifeManagedModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val collection = LifeCollection.entries.firstOrNull { it.name == saved.get<String>("collection") && it in listOf(LifeCollection.Items, LifeCollection.Plans) }
    var recordId by mutableStateOf(saved.get<String>("record"))
        private set
    var row by mutableStateOf<JSONObject?>(null)
        private set
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var mode by mutableStateOf(saved.get<String>("edit")?.let(ManagedEdit::valueOf))
        private set
    var inlineMilestone by mutableStateOf(saved.get<String>("inlineMilestone"))
        private set
    private var base = saved.get<String>("base")?.let(::JSONObject)
    private var child = saved.get<String>("child")?.let(::JSONObject)
    var fields by mutableStateOf(saved.get<Bundle>("fields")?.let { b -> b.keySet().associateWith { b.getString(it).orEmpty() } } ?: emptyMap())
        private set
    private var initialFields = saved.get<Bundle>("initialFields")?.let { b -> b.keySet().associateWith { b.getString(it).orEmpty() } }
    val draftChanged get() = mode != null && receipt == null && fields != initialFields
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private var check: Job? = null
    private var work: Job? = null
    private var observation: Job? = null
    private val supported = mutableSetOf<String>()
    private var draftId = saved.get<String>("cmd")

    val canDismissInline get() = inlineMilestone != null && !busy &&
        (receipt?.status == JournalStatus.FAILED || receipt == null && ready && error != null)

    fun dismissInlineFailure() {
        if (!canDismissInline) return
        leaveEditor()
        refresh()
    }

    fun foreground() {
        check?.cancel()
        if (mode == null || owner == null) error = null
        check = viewModelScope.launch {
            try {
                requireNotNull(collection) { "管理入口无效。" }
                val session = withContext(Dispatchers.IO) { store.active() }
                check(session != null && session.accountId == saved.get<String>("owner") &&
                    session.subjectId == saved.get<String>("subject") && session.generation == saved.get<Long>("generation")) {
                    "生活账号已切换，请从当前账号重新打开。"
                }
                owner = session
                if (busy) return@launch
                if (mode != null && draftId != null) {
                    if (inlineMilestone != null && row == null) row = base
                    if (observation?.isActive != true) observe(session)
                }
                else if (recordId != null) refresh()
                else begin(if (collection == LifeCollection.Items) ManagedEdit.Item else ManagedEdit.Project)
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                work?.cancel(); observation?.cancel()
                owner = null; row = null; ready = false; busy = false
                error = describe(e)
            }
        }
    }

    private fun describe(e: Exception) =
        if (e is IllegalStateException || e is IllegalArgumentException) e.message ?: "操作未完成，请重试。" else "暂时无法读取完整记录，请重试。"

    private suspend fun read(session: ProductSession, id: String): JSONObject {
        val result = readLifeApi(life, session, requireNotNull(collection).managedPath(id)) { it.readLifeJson() }
        return result.children("items").singleOrNull { it.getString("id") == id } ?: error("这条记录已无法查看。")
    }

    private fun perform(block: suspend (ProductSession) -> Unit) {
        val session = owner ?: return
        if (busy) return
        busy = true
        error = null
        work = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { life.checkLifeAccount(session) }
                block(session)
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (session == owner) {
                    if (!withContext(Dispatchers.IO) { runCatching { life.checkLifeAccount(session) }.isSuccess }) {
                        observation?.cancel()
                        owner = null; row = null; ready = false; busy = false
                    }
                    error = describe(e)
                }
            }
            finally { if (session == owner) busy = false }
        }
    }

    fun refresh() {
        val id = recordId ?: return
        perform { session -> row = read(session, id); ready = true }
    }

    private fun openEditor(edit: ManagedEdit, source: JSONObject?, selected: JSONObject?, session: ProductSession,
        completeInline: Boolean = false) {
        val packed = if (source == null) null else JSONObject().apply {
            // Large event logs, document bodies and other actions never enter the saved draft.
            val keys = if (collection == LifeCollection.Items) listOf("id","revision","name","location","location_path","ownership_state","started_on","return_by","warranty_ends_on","acquisition_cost","documents")
                else listOf("id","revision","title","goal","state","starts_on","ends_on","milestones")
            for (k in keys) if (source.has(k)) put(k, source.get(k))
        }
        base = packed; saved["base"] = packed?.toString()
        child = selected; saved["child"] = selected?.toString()
        // Use the purchase currency to seed the editor without persisting the order in the draft.
        fields = managedFields(edit, if (edit == ManagedEdit.Item) source else packed, selected, LocalDate.now())
        if (completeInline) fields = fields + ("state" to "completed")
        initialFields = fields
        saved["initialFields"] = Bundle().apply { fields.forEach { (key, value) -> putString(key, value) } }
        inlineMilestone = if (completeInline) requireNotNull(selected).getString("id") else null
        saved["inlineMilestone"] = inlineMilestone
        persistFields()
        mode = edit; saved["edit"] = edit.name
        draftId = newCommand()
        message = null
        observe(session)
    }

    private fun newCommand() = journalCommandId(UUID.randomUUID().toString()).also { saved["cmd"] = it }

    fun begin(edit: ManagedEdit, selected: JSONObject? = null) {
        if (mode != null) return
        perform { session ->
            checkPreservation(session, edit, selected)
            openEditor(edit, row, selected, session)
        }
    }

    fun completeMilestone(id: String) {
        if (mode != null) return
        perform { session ->
            val source = row ?: return@perform
            val selected = source.children("milestones").singleOrNull {
                it.getString("id") == id && it.getString("state") == "planned"
            } ?: return@perform
            val edit = ManagedEdit.Milestone
            checkPreservation(session, edit, selected)
            openEditor(edit, source, selected, session, completeInline = true)
            store.enqueue(session, requireNotNull(draftId), managedCommand(edit, base, child, fields, ZoneId.systemDefault()))
        }
    }

    private suspend fun checkPreservation(session: ProductSession, edit: ManagedEdit, selected: JSONObject?) {
        val flag = when {
            row != null && (edit == ManagedEdit.Project || edit == ManagedEdit.Milestone) -> "preserve_links"
            selected != null && edit == ManagedEdit.Action -> "preserve_sources"
            else -> return
        }
        if (flag in supported) return
        val schema = readLifeApi(life, session, "/api/capabilities/${edit.capability}") { it.readLifeJson() }
        check(schema.getJSONObject("input_schema").getJSONObject("properties").has(flag)) {
            "此生活服务尚未支持保留已有项目关联的编辑，请更新服务后重试。"
        }
        supported += flag
    }

    private fun persistFields() { saved["fields"] = Bundle().apply { for ((key, value) in fields) putString(key, value) } }
    fun field(key: String, value: String) {
        if (receipt != null || busy) return
        if (key == "event_kind" && value !in setOf("repair","maintenance")) fields = fields - "cost_entry_id" - "cost_label"
        fields = fields + (key to value)
        persistFields()
    }

    private fun observe(session: ProductSession) {
        observation?.cancel()
        val id = requireNotNull(draftId)
        receipt = null
        ready = false
        observation = viewModelScope.launch {
            store.submission(session, id).catch { error = "无法读取本机提交状态，请重试。" }.collect { value ->
                if (session == owner && id == draftId) {
                    receipt = value
                    ready = true
                    if (value?.status == JournalStatus.COMMITTED) readConfirmed(session, id)
                }
            }
        }
    }

    private suspend fun readConfirmed(session: ProductSession, id: String) {
        val edit = mode ?: return
        try {
            val commit = withContext(Dispatchers.IO) {
                life.checkLifeAccount(session)
                val pending = requireNotNull(life.database.commands().command(id))
                check(pending.accountId == session.accountId && pending.subjectId == session.subjectId &&
                    pending.capability == edit.capability && pending.state == "committed")
                managedCommit(edit, JSONObject(life.queue.receiptBody(pending)), id, recordId)
            }
            val latest = read(session, commit.id)
            check(latest.getInt("revision") >= commit.revision) { "服务端已确认，最新版本暂未可见。" }
            if (commit.childId != null) {
                val group = if (edit == ManagedEdit.Event) "events" else "actions"
                check(latest.children(group).any { it.getString("id") == commit.childId && it.getInt("revision") >= requireNotNull(commit.childRevision) }) {
                    "服务端已确认，新记录暂未可见。"
                }
            }
            if (session == owner && id == draftId) {
                row = latest
                recordId = commit.id; saved["record"] = commit.id
                resetEditor()
                ready = true
                message = "已保存到 Life"
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (e: Exception) { if (session == owner && id == draftId) error = describe(e) }
    }

    fun save() {
        val edit = mode ?: return
        if (!ready || receipt != null) return
        perform { session ->
            val command = managedCommand(edit, base, child, fields, ZoneId.systemDefault())
            store.enqueue(session, requireNotNull(draftId), command)
            observe(session)
        }
    }

    fun retry() {
        val status = receipt ?: return foreground()
        perform { session ->
            if (status.status == JournalStatus.COMMITTED) readConfirmed(session, status.commandId)
            else store.retry(session, status.commandId)
        }
    }

    fun revise() {
        val previous = receipt ?: return
        val edit = mode ?: return
        perform { session ->
            if (previous.conflict) {
                val latest = read(session, requireNotNull(recordId))
                if (inlineMilestone != null) {
                    row = latest
                    resetEditor()
                    ready = true
                    return@perform
                }
                val selected = child?.let { old ->
                    val group = if (edit == ManagedEdit.Milestone) "milestones" else "actions"
                    latest.children(group).singleOrNull { it.getString("id") == old.getString("id") } ?: error("这条子记录已无法编辑。")
                }
                row = latest
                openEditor(edit, latest, selected, session)
            } else if (previous.canCorrect) {
                inlineMilestone = null
                saved.remove<String>("inlineMilestone")
                draftId = newCommand()
                observe(session)
            }
        }
    }

    fun leaveEditor() {
        work?.cancel()
        busy = false
        resetEditor()
        ready = row != null
        if (!ready && recordId != null) refresh()
    }

    private fun resetEditor() {
        observation?.cancel()
        mode = null; base = null; child = null; draftId = null; receipt = null; fields = emptyMap(); error = null
        inlineMilestone = null
        initialFields = null
        for (key in listOf("edit","base","child","cmd","fields","inlineMilestone","initialFields")) saved.remove<Any>(key)
    }
}
