package com.shadow.app.life

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal class LifePersonalModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val groups = application.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
    val source = PersonalSource.find(saved["source"])
    val sourceId = saved.get<String>("sourceId")
    var sourceRecord by mutableStateOf<JSONObject?>(null)
        private set
    var viewingSource by mutableStateOf(saved.get<Boolean>("viewingSource") ?: (source != null))
        private set
    val date = saved.get<String>("day")?.let(LocalDate::parse) ?: LocalDate.now()
    private val zone = ZoneId.systemDefault()
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    private var groupIndex by mutableIntStateOf(saved["group"] ?: -1)
    private var actionIndex by mutableIntStateOf(saved["action"] ?: -1)
    val group get() = groups.getOrNull(groupIndex)
    val action get() = group?.actions?.getOrNull(actionIndex)
    val values = mutableStateMapOf<String,String>()
    val referenceNames = mutableStateMapOf<String,String>().apply { putAll(restoredFields("referenceNames")) }
    private val picked = restoredFields("picked").toMutableMap()
    var pickedTitle by mutableStateOf(saved.get<String>("pickedTitle").orEmpty())
        private set
    var rows by mutableStateOf(emptyList<JSONObject>())
    var summary by mutableStateOf(emptyList<Pair<String,String>>())
        private set
    var next by mutableStateOf(emptyMap<String,String>())
    var busy by mutableStateOf(false)
    var queried by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var receipt by mutableStateOf<JournalSubmission?>(null)
    var receiptId by mutableStateOf(saved.get<String>("receipt"))
        private set
    private var request: Job? = null
    private var watch: Job? = null
    private var draft = saved.get<String>("draft") ?: freshId()
    private fun freshId() = journalCommandId(UUID.randomUUID().toString()).also { saved["draft"] = it }

    init {
        saved.get<String>("segment")?.let { segment ->
            if (!saved.contains("group")) {
                groupIndex = groups.indexOfFirst { g -> g.actions.any { it.capability == "life.save_clip" } }
                actionIndex = group?.actions?.indexOfFirst { it.capability == "life.save_clip" } ?: -1
                saved["group"] = groupIndex
                saved["action"] = actionIndex
                picked.putAll(mapOf("segment_id" to segment,"title" to saved.get<String>("clipTitle").orEmpty()))
                for ((field,extra) in listOf("start_ms" to "clipStart","end_ms" to "clipEnd"))
                    saved.get<Int>(extra)?.let { picked[field] = it.toBigDecimal().movePointLeft(3).toPlainString() }
                rememberSelection()
            }
        }
        fill()
        values.putAll(restoredFields("values").filterKeys { it in values })
    }

    private fun restoredFields(key: String): Map<String,String> {
        val data = saved.get<String>(key)?.let(::JSONObject) ?: return emptyMap()
        return data.keys().asSequence().associateWith { data.getString(it) }
    }

    private fun rememberSelection() {
        saved["picked"] = JSONObject(picked.toMap()).toString()
        saved["pickedTitle"] = pickedTitle
    }

    fun checkOwner() {
        val active = app.sessions.active()
        if (active == null || active.accountId != saved.get<String>("owner") || active.subjectId != saved.get<String>("subject") ||
            active.generation != saved.get<Long>("generation")) {
            stop(); sourceRecord = null; owner = null; values.clear(); picked.clear(); pickedTitle = ""
            referenceNames.clear(); saved.remove<String>("referenceNames")
            rememberSelection(); saved.remove<String>("values"); error = "生活账号已切换，请返回重新打开。"; return
        }
        owner = active
        if (viewingSource && source != null && sourceId != null) {
            request?.cancel()
            sourceRecord = null; busy = true; error = null
            request = viewModelScope.launch {
                try { sourceRecord = readLifeApi(app,active,source.path(sourceId)) { source.record(it.readLifeJson(),sourceId) } }
                catch (cancel:CancellationException) { throw cancel }
                catch (e:Exception) { error = e.message ?: "无法读取原记录。" }
                finally { busy = false }
            }
        }
        receiptId?.let { observe(active,it) }
    }

    fun useSource() {
        val target = source ?: return
        val row = sourceRecord ?: return
        val group = groups.indexOfFirst { g -> g.actions.any { it.capability == target.capability && it.rows == target.rows } }
        if (group < 0) return
        viewingSource = false; saved["viewingSource"] = false
        openGroup(group)
        openAction(groups[group].actions.indexOfFirst { it.capability == target.capability && it.rows == target.rows })
        pick(row)
    }
    private fun stop() {
        request?.cancel(); watch?.cancel(); busy = false; queried = false; rows = emptyList(); summary = emptyList(); next = emptyMap()
        error = null; receipt = null
    }

    fun openGroup(index: Int) {
        stop(); groupIndex = index; saved["group"] = index; picked.clear(); pickedTitle = ""; rememberSelection(); openAction(-1)
    }
    fun openAction(index: Int) {
        stop(); actionIndex = index; saved["action"] = index; receiptId = null; saved.remove<String>("receipt")
        draft = freshId(); saved.remove<String>("values"); referenceNames.clear(); saved.remove<String>("referenceNames"); fill()
    }
    private fun fill() {
        values.clear()
        for (field in action?.fields.orEmpty()) values[field.key] = picked[field.key] ?: field.default(date,zone)
    }
    fun edit(key:String, value:String) {
        if (key in referenceNames) { referenceNames.remove(key); saved["referenceNames"] = JSONObject(referenceNames.toMap()).toString() }
        values[key] = value; saved["values"] = JSONObject(values.toMap()).toString(); rows = emptyList(); summary = emptyList(); next = emptyMap(); queried = false; error = null
    }
    fun selectReference(key: String, fields: Map<String,String>, title: String) {
        if (key == "workout_id" && values[key] != fields[key] && "expected_revision" in values) edit("expected_revision", "")
        fields.filterKeys { it in values }.forEach { (name, value) -> edit(name, value) }
        referenceNames[key] = title
        saved["referenceNames"] = JSONObject(referenceNames.toMap()).toString()
    }
    fun pick(row: JSONObject) {
        val step = action ?: return
        val assigned = step.pick.mapValues { (key,source) -> personalPicked(row,key,source) }
        // Selecting a different parent clears the previous child's ID and optimistic revision.
        if (listOf("trip_id","report_id","purchase_item_id","segment_id","workout_id").any { key ->
                key in assigned && picked[key] != assigned[key] }) picked.clear()
        picked.putAll(assigned)
        pickedTitle = personalRowTitle(row)
        rememberSelection()
        val target = step.edit?.let { edit -> group?.actions?.indexOfFirst { it.capability == edit && it.path == null } } ?: -1
        openAction(target)
    }
    fun browseSavedFilter(row: JSONObject) {
        val list = group?.actions?.indexOfFirst { it.capability == "library.records" } ?: -1
        if (list < 0) return
        pick(row)
        openAction(list)
    }
    fun choose(key:String, value:String) { picked[key] = value; pickedTitle = "已选择对照指标"; rememberSelection(); openAction(-1) }

    private fun observe(session: ProductSession, id: String) {
        watch?.cancel()
        watch = viewModelScope.launch {
            try { store.submission(session,id).collect { receipt = it } }
            catch (cancel: CancellationException) { throw cancel }
            catch (e:Exception) { error = e.message ?: "无法读取提交回执。" }
        }
    }
    suspend fun committed(): DayRecordTarget? {
        val session = owner ?: return null
        return receiptId?.let { store.committedTarget(session,it) }
    }
    fun run(more:Boolean = false) {
        val step = action ?: return
        val session = owner ?: return
        if (busy || (receiptId != null && step.path == null) || more && next.isEmpty()) return
        busy = true; error = null
        request = viewModelScope.launch {
            try {
                val input = step.input(values,zone)
                if (step.path == null) {
                    store.enqueue(session,draft,JournalCommand(step.capability,input))
                    receiptId = draft; saved["receipt"] = draft; observe(session,draft)
                } else {
                    val continuation = if (more) next else emptyMap()
                    val loaded = readLifeApi(app,session,step.uri(input,continuation)) {
                        step.page(it.readLifeJson(), if (more) rows.size else 0)
                    }
                    require(continuation.isEmpty() || loaded.next != continuation) { "服务返回了重复的分页位置。" }
                    rows = if (more) rows+loaded.rows else loaded.rows
                    summary = loaded.summary
                    next = loaded.next; queried = true
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { error = e.message ?: "操作失败，请重试。" }
            finally { busy = false }
        }
    }
}

private val personalTitles = listOf("title", "name", "label", "raw_name", "dish", "place_name", "product", "merchant",
    "report_title", "service_number", "route", "source_name", "counterparty", "occurred_on", "local_day", "date", "kind", "id")

internal fun personalTitleField(row: JSONObject): String? = personalTitles.firstOrNull { !row.reviewText(it).isNullOrBlank() }
internal fun personalRowTitle(row: JSONObject): String = personalTitleField(row)?.let(row::getString) ?: "记录"
