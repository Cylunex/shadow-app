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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private var persistedDraft: JSONObject? = null
    private var persistedSource: JSONObject? = null
    private var draftSave: Job? = null
    private var undoRows by mutableStateOf<JSONArray?>(null)
    val canUndoRows get() = undoRows != null && ready && !busy && receipt == null && draft?.has("frozen") == false

    // One reversible change, invalidated by any subsequent edit so newer sets cannot be overwritten.
    fun changeRows(edit: (JSONObject) -> Unit) {
        val before = draft ?: return
        change(edit)
        if (before !== draft) undoRows = before.getJSONArray("rows")
    }

    fun undoRowChange() {
        val previous = undoRows ?: return
        if (canUndoRows) change { it.put("rows", previous) }
    }
    private val draftWrite = Mutex()
    private val slot get() = screen.name + "/" + (id ?: "new")
    fun navigate(to: TrainingScreen, target: String? = null) {
        if (busy) return
        if (loadedSlot != null && draft !== persistedSource) {
            finishEditing { navigate(to, target) }
            return
        }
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
        undoRows = null
        observing?.cancel()
        verification?.cancel()
        draftSave?.cancel()
        loadedSlot = null
        persistedDraft = null
        persistedSource = null
        ready = false
        draft = null
        receipt = null
        opened = null
    }

    fun selectTrainingDate(value: LocalDate) { date = value; saved["day"] = value.toString() }
    private val detail get() = screen == TrainingScreen.Plan || screen == TrainingScreen.Fact
    val staleDetail get() = detail && ready && error != null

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
                if ((!detail || !ready) && receipt?.status != JournalStatus.COMMITTED) error = null
                when (screen) {
                    TrainingScreen.Plan -> plan = readTrainingPlan(app,current,requireNotNull(id))
                    TrainingScreen.Fact -> fact = readTrainingFact(app,current,requireNotNull(id))
                    TrainingScreen.Home -> recent = withContext(Dispatchers.IO) { drafts.recent(current) }
                    TrainingScreen.PlanEditor, TrainingScreen.Session -> {
                        val editorSlot = slot
                        if (loadedSlot == editorSlot && draft != null) {
                            if (!busy && observing?.isActive != true) observe(current)
                            return@launch
                        }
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
                            withContext(Dispatchers.IO) { drafts.replace(current,editorSlot,null,value) }
                            draft = value
                        }
                        loadedSlot = editorSlot
                        persistedDraft = draft
                        persistedSource = draft
                        observe(current)
                        return@launch
                    }
                }
                if (detail) error = null
                ready = true
            } catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) {
                if (!isActive) return@launch
                if (detail && !failed.isTemporaryLifeReadFailure()) {
                    plan = null
                    fact = null
                    ready = false
                }
                error = message(failed)
            }
        }
    }
    fun change(edit: (JSONObject) -> Unit) {
        if (loadedSlot != slot || !ready || busy || receipt != null || draft?.has("frozen") == true) return
        try {
            draft = draft?.trainingCopy()?.also(edit)
            undoRows = null
        } catch (failed: Exception) {
            error = message(failed)
            return
        }
        error = null
        draftSave?.cancel()
        draftSave = viewModelScope.launch {
            delay(350)
            flushDraft()
        }
    }
    private suspend fun writeDraft(current: ProductSession, editorSlot: String, replaceEditor: Boolean = false,
        value: () -> JSONObject?) {
        draftWrite.withLock {
            check(owner == current && loadedSlot == editorSlot)
            val source = value()
            if (source === persistedSource) return
            val previous = persistedDraft
            val snapshot = source?.trainingCopy()
            // Once the disk write starts, record its resulting version even if a new edit cancels the debounce.
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { drafts.replace(current, editorSlot, previous, snapshot) }
                if (owner == current && loadedSlot == editorSlot && persistedDraft === previous) {
                    persistedDraft = snapshot
                    persistedSource = source
                    if (replaceEditor) draft = source
                }
            }
        }
    }

    private suspend fun flushDraft(): Boolean {
        val editorSlot = loadedSlot ?: return true
        val current = owner ?: return false
        return try {
            writeDraft(current, editorSlot) { draft }
            true
        } catch (cancel: CancellationException) { throw cancel }
        catch (failed: Exception) { error = message(failed); false }
    }

    fun pause() {
        if (loadedSlot != null && draft !== persistedSource) {
            draftSave?.cancel()
            draftSave = app.launchLocalWrite { flushDraft() }
        }
    }

    private fun finishEditing(leave: () -> Unit) {
        draftSave?.cancel()
        busy = true
        viewModelScope.launch {
            val saved = try { flushDraft() } finally { busy = false }
            if (saved) leave()
        }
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
                if (screen == TrainingScreen.PlanEditor) trainingPlanCommand(value,catalog) else trainingActualCommand(value)
            }
        } catch (failed: Exception) { error = message(failed); return }
        val editorSlot = slot
        val frozen = if (value.has("frozen")) value else value.trainingCopy().put("frozen", payload.envelope(command))
        draftSave?.cancel()
        busy = true
        viewModelScope.launch {
            try {
                writeDraft(current, editorSlot, replaceEditor = true) { frozen }
                if (owner != current || loadedSlot != editorSlot) return@launch
                store.enqueue(current,command,payload)
                if (owner == current && loadedSlot == editorSlot) observe(current)
            }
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
        val target = if (screen == TrainingScreen.PlanEditor) TrainingScreen.Plan else TrainingScreen.Fact
        discard { navigate(target, result) }
    }
    fun discard(done: () -> Unit = {}) {
        val current = owner ?: return
        val editorSlot = loadedSlot ?: return
        if (busy || editorSlot != slot) return
        draftSave?.cancel()
        busy = true
        viewModelScope.launch {
            try {
                try { writeDraft(current, editorSlot, replaceEditor = true) { null } }
                catch (_: TrainingDraftConflict) { /* A newer draft belongs to the other editor. */ }
                if (owner != current || loadedSlot != editorSlot) return@launch
                resetLoadedEditor()
            } catch (cancel: CancellationException) { throw cancel }
            catch (failed: Exception) { error = message(failed); return@launch }
            finally { busy = false }
            done()
        }
    }
    fun correct() {
        if (busy || receipt?.let { it.conflict || it.canCorrect } != true) return
        if (screen == TrainingScreen.PlanEditor && receipt?.conflict == true && id != null) {
            discard(::reload)
        } else {
            val current = owner ?: return
            val editorSlot = loadedSlot ?: return
            val next = draft?.trainingCopy()?.apply { remove("frozen"); put("command", trainingCommandId()) } ?: return
            busy = true
            viewModelScope.launch {
                try {
                    writeDraft(current, editorSlot, replaceEditor = true) { next }
                    if (owner == current && loadedSlot == editorSlot) {
                        observe(current)
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (failed: Exception) { error = message(failed) }
                finally { busy = false }
            }
        }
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
