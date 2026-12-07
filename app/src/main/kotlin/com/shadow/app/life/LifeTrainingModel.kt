package com.shadow.app.life

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal enum class TrainingScreen { Home, Plan, Fact, PlanEditor, Session }
internal class TrainingModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private val drafts = TrainingDraftStore(app)
    val catalog by lazy { app.assets.open("life-training-menu.json").use { it.readLifeJson() } }
    var screen by mutableStateOf(saved.get<String>("view")?.let(TrainingScreen::valueOf)
        ?: if (saved.get<String>("session") != null) TrainingScreen.Fact else if (saved.get<String>("plan") != null) TrainingScreen.Plan else TrainingScreen.Home)
        private set
    var id by mutableStateOf((saved.get<String>("selected") ?: saved.get<String>("session") ?: saved.get<String>("plan"))?.takeIf(String::isNotEmpty))
        private set
    var date by mutableStateOf(LocalDate.parse(saved.get<String>("day") ?: LocalDate.now().toString()))
        private set
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var plan by mutableStateOf<TrainingPlan?>(null)
        private set
    var fact by mutableStateOf<JSONObject?>(null)
        private set
    var draft by mutableStateOf<JSONObject?>(null)
        private set
    var recent by mutableStateOf<String?>(null)
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var opened by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var observing: Job? = null
    private var loading: Job? = null
    private var verification: Job? = null
    private var loadedSlot: String? = null
    private val slot get() = screen.name + "/" + (id ?: "new")
    fun navigate(to: TrainingScreen, target: String? = null) {
        if (busy) return
        if (screen != to || id != target) {
            loading?.cancel()
            resetLoadedEditor()
            plan = null
            fact = null
        }
        screen = to
        id = target
        saved["view"] = to.name
        // Explicit null is significant for a free session opened after viewing a plan.
        saved["selected"] = target ?: ""
        reload()
    }
    private fun resetLoadedEditor() {
        observing?.cancel()
        verification?.cancel()
        loadedSlot = null
        ready = false
        draft = null
        receipt = null
        opened = null
    }

    fun selectTrainingDate(value: LocalDate) { date = value; saved["day"] = value.toString() }
    fun reload() {
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                val current = withContext(Dispatchers.IO) { store.active() }
                if (current == null || current.accountId != saved.get<String>("owner") || current.subjectId != saved.get<String>("subject") ||
                    current.generation != saved.get<Long>("generation")) {
                    resetLoadedEditor()
                    owner = null; plan = null; fact = null; recent = null
                    error("生活账号已切换，请从当前账号重新打开训练。")
                }
                owner = current
                if (receipt?.status != JournalStatus.COMMITTED) error = null
                when (screen) {
                    TrainingScreen.Plan -> plan = readTrainingPlan(app,current,requireNotNull(id))
                    TrainingScreen.Fact -> fact = readTrainingFact(app,current,requireNotNull(id))
                    TrainingScreen.Home -> recent = withContext(Dispatchers.IO) { drafts.recent(current) }
                    TrainingScreen.PlanEditor, TrainingScreen.Session -> {
                        val editorSlot = slot
                        if (loadedSlot == editorSlot && ready && draft != null && observing?.isActive == true) return@launch
                        ready = false
                        val restored = withContext(Dispatchers.IO) { drafts.read(current, editorSlot) }
                        if (restored != null) {
                            draft = restored
                        } else {
                            val selected = id?.let { readTrainingPlan(app,current,it) }
                            val value = if (screen == TrainingScreen.PlanEditor) trainingPlanDraft(selected,catalog)
                                else trainingSessionDraft(selected,catalog,date,ZoneId.systemDefault()).apply {
                                    selected?.menu?.let { put("menu",it) }
                                    selected?.let { put("planTitle",it.title) }
                                }
                            drafts.replace(current,editorSlot,null,value)
                            draft = value
                        }
                        loadedSlot = editorSlot
                        observe(current)
                        return@launch
                    }
                }
                ready = true
            } catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) { error = message(failed) }
        }
    }
    fun change(edit: (JSONObject) -> Unit) {
        if (loadedSlot != slot || !ready || busy || receipt != null || draft?.has("frozen") == true) return
        update(edit)
    }
    private fun update(edit: (JSONObject) -> Unit): Boolean {
        val before = draft ?: return false
        val current = owner ?: return false
        return try {
            val after = before.trainingCopy().also(edit)
            drafts.replace(current,slot,before,after)
            draft = after
            error = null
            true
        } catch (failed: Exception) { error = message(failed); false }
    }
    private fun observe(current: ProductSession) {
        observing?.cancel()
        receipt = null
        opened = null
        val command = requireNotNull(draft).getString("command")
        val editorSlot = loadedSlot
        observing = viewModelScope.launch {
            store.submission(current,command).catch { error = "无法读取本机训练回执。"; ready = false }.collect { next ->
                if (editorSlot != loadedSlot || editorSlot != slot || draft?.optString("command") != command) return@collect
                receipt = next
                ready = true
                if (next?.status == JournalStatus.COMMITTED) verify()
            }
        }
    }
    fun save() {
        val current = owner ?: return
        val value = draft ?: return
        if (loadedSlot != slot || !ready || busy || receipt != null) return
        val command = value.getString("command")
        val payload = try {
            val frozen = value.optJSONObject("frozen")
            if (frozen != null) JournalCommand(frozen.getString("capability"),frozen.getJSONObject("input"))
            else {
                val output = if (screen == TrainingScreen.PlanEditor) trainingPlanCommand(value,catalog) else trainingActualCommand(value)
                if (!update { it.put("frozen",output.envelope(command)) }) return
                output
            }
        } catch (failed: Exception) { error = message(failed); return }
        busy = true
        viewModelScope.launch {
            try { store.enqueue(current,command,payload); if (owner == current) observe(current) }
            catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) { error = message(failed) }
            finally { busy = false }
        }
    }
    fun retry() {
        val current = owner ?: return
        val command = receipt?.commandId ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { store.retry(current,command) } catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) { error = message(failed) } finally { busy = false }
        }
    }
    fun verify() {
        val current = owner ?: return
        val command = receipt?.commandId ?: return
        val isPlan = screen == TrainingScreen.PlanEditor
        if (verification?.isActive == true) return
        verification = viewModelScope.launch {
            try {
                error = null
                val resource = withContext(Dispatchers.IO) {
                    app.checkLifeAccount(current)
                    val row = requireNotNull(app.database.commands().command(command))
                    check(row.accountId == current.accountId && row.subjectId == current.subjectId && row.state == "committed")
                    val expectedCap = if (isPlan) "health.set_plan" else "health.record_workout"
                    val type = if (isPlan) "health_plan" else "health_workout_session"
                    val data = JSONObject(app.queue.receiptBody(row))
                    check(data.getString("command_id") == command && data.getString("capability") == expectedCap &&
                        row.capability == expectedCap && data.getString("status") == "committed")
                    data.getJSONArray("resources").mealRows().single { it.optString("type") == type }
                }
                val confirmed = resource.getString("id")
                if (isPlan) {
                    check(id == null || confirmed == id)
                    check(readTrainingPlan(app,current,confirmed).revision >= resource.getInt("revision"))
                } else {
                    val row = readTrainingFact(app,current,confirmed)
                    check(row.mealText("plan_id") == draft?.mealText("plan"))
                }
                opened = confirmed
            } catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) { error = message(failed) }
        }
    }
    fun accept() {
        val result = opened ?: return
        if (discard()) navigate(if (screen == TrainingScreen.PlanEditor) TrainingScreen.Plan else TrainingScreen.Fact,result)
    }
    fun discard(): Boolean {
        return try {
            check(loadedSlot == slot)
            drafts.replace(requireNotNull(owner),slot,requireNotNull(draft),null)
            resetLoadedEditor()
            true
        } catch (failed: Exception) { error = message(failed); false }
    }
    fun correct() {
        if (receipt?.let { it.conflict || it.canCorrect } != true) return
        if (screen == TrainingScreen.PlanEditor && receipt?.conflict == true && id != null) {
            if (discard()) reload()
        } else if (update { it.remove("frozen"); it.put("command",trainingCommandId()) }) owner?.let(::observe)
    }
    fun back(finish: () -> Unit) {
        if (busy) return
        when (screen) {
            TrainingScreen.Home -> finish()
            TrainingScreen.Session, TrainingScreen.PlanEditor -> if (id != null) navigate(TrainingScreen.Plan,id) else navigate(TrainingScreen.Home)
            TrainingScreen.Fact, TrainingScreen.Plan -> if (id == saved.get<String>("plan") || id == saved.get<String>("session")) finish() else navigate(TrainingScreen.Home)
        }
    }
    fun menu(): JSONObject {
        val data = draft ?: return catalog
        return trainingWithExtras(data.optJSONObject("menu") ?: data.optJSONObject("base")?.let(::TrainingPlan)?.menu ?: catalog,data)
    }
    suspend fun list(kind: String, cursor: String?) = trainingPage(app,requireNotNull(owner),kind,cursor)
    suspend fun history(): TrainingProgression = readTrainingHistory(app,requireNotNull(owner),requireNotNull(id))
    suspend fun prior(exercise: JSONObject, after: String?): List<JSONObject> {
        val account = requireNotNull(owner)
        val path = "/api/health/exercise-history?id=${android.net.Uri.encode(exercise.getString("id"))}" +
            "&unit=${android.net.Uri.encode(exercise.getString("unit"))}&equipment=${android.net.Uri.encode(exercise.getString("equipment"))}" +
            (after?.let { "&before_session_id=${android.net.Uri.encode(it)}" } ?: "")
        return readLifeApi(app,account,path) { it.readLifeJson().getJSONArray("sessions").mealRows() }
    }
    private fun message(failed: Exception) = when (failed) {
        is IllegalStateException, is IllegalArgumentException -> failed.message ?: "无法读取训练数据。"
        else -> "训练数据暂时无法读取，请重试。"
    }
}
