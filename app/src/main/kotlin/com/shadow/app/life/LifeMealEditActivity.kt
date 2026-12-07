package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

class LifeMealEditActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, account: String, subject: String, generation: Long, meal: MealSnapshot) =
            Intent(context, LifeMealEditActivity::class.java).putExtra("owner", account).putExtra("subject", subject)
                .putExtra("generation", generation).putExtra("meal", meal.json().toString())
    }
    private val model by viewModels<MealEditModel>()

    override fun onResume() { super.onResume(); model.checkOwner() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as ShadowApp) { model.checkOwner() }
            val back = com.shadow.app.rememberDraftBack(model.visible && model.draftChanged && model.receipt == null, model.busy, ::finish)
            androidx.activity.compose.BackHandler(onBack = back)
            Scaffold(topBar = { ShadowTopAppBar(title = { Text("更正餐食") }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            }) }) { padding -> Box(Modifier.padding(padding).consumeWindowInsets(padding)) { MealEditForm(model, ::finish) } }
        } }
    }
}

internal class MealEditModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private var owner: ProductSession? = null
    private var observation: Job? = null
    private var reading: Job? = null
    private var checking: Job? = null
    private var draft = saved.get<String>("command") ?: newDraft()
    var original by mutableStateOf(saved.get<String>("meal")?.let { runCatching { MealSnapshot.from(JSONObject(it)) }.getOrNull() })
        private set
    var type by mutableStateOf(saved.get<String>("type") ?: original?.type.orEmpty())
        private set
    var note by mutableStateOf(saved.get<String>("note") ?: original?.note.orEmpty())
        private set
    var visible by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var latest by mutableStateOf<MealSnapshot?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val draftChanged get() = original?.let { type != it.type || note != it.note } == true

    private fun newDraft() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }
    fun changeType(value: String) { type = value; saved["type"] = value }
    fun changeNote(value: String) { note = value; saved["note"] = value }

    fun checkOwner() {
        error = null
        checking?.cancel()
        checking = viewModelScope.launch {
            try {
                check(original != null) { "餐食链接无效。" }
                val session = withContext(Dispatchers.IO) { store.active() }
                if (session == null || session.accountId != saved.get<String>("owner") ||
                    session.subjectId != saved.get<String>("subject") || session.generation != saved.get<Long>("generation")) {
                    observation?.cancel(); reading?.cancel()
                    visible = false; ready = false; owner = null; latest = null; receipt = null
                    error("生活账号已切换，请从当前账号重新打开。")
                }
                owner = session
                visible = true
                if (observation?.isActive != true) observe(session)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = message(failure) }
        }
    }

    private fun observe(session: ProductSession) {
        observation?.cancel()
        ready = false
        receipt = null
        observation = viewModelScope.launch {
            store.submission(session, draft).catch {
                ready = false
                error = "无法读取本机同步记录，请重新读取。"
            }.collect { row ->
                receipt = row
                ready = true
                if (row?.status == JournalStatus.COMMITTED && latest == null) readLatest(reopen = false)
            }
        }
    }

    fun save() {
        val before = original ?: return
        val session = owner ?: return
        if (!ready || busy || receipt != null) return
        val command = try { before.correct(type, note) } catch (invalid: IllegalArgumentException) {
            error = invalid.message
            return
        }
        busy = true
        error = null
        viewModelScope.launch {
            try {
                store.enqueue(session, draft, command)
                // Observe the exact durable row even if it was already inserted before recreation.
                if (session == owner) observe(session)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { if (session == owner) error = "未能保存到本机，请重试。" }
            finally { busy = false }
        }
    }

    fun retry() {
        val session = owner ?: return
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try { store.retry(session, draft) } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (session == owner) error = "暂时无法重新同步，请重试。" }
            finally { busy = false }
        }
    }

    fun readLatest(reopen: Boolean) {
        val session = owner ?: return
        val base = original ?: return
        reading?.cancel()
        error = null
        reading = viewModelScope.launch {
            try {
                val value = readLifeApi(life, session, "/api/life/records/${base.id}?sections=meal") { input ->
                    val json = input.readLifeJson()
                    check(json.getString("state") == "active") { "该餐食已无法更正。" }
                    MealSnapshot.from(json, "meal_id").also { check(it.id == base.id) }
                }
                if (reopen) {
                    // Retain edits, while adopting any newer values for fields the user never changed.
                    if (type == base.type) changeType(value.type)
                    if (note.trim() == base.note.orEmpty()) changeNote(value.note.orEmpty())
                    original = value
                    saved["meal"] = value.json().toString()
                    draft = newDraft()
                    latest = null
                    observe(session)
                } else {
                    check(value.revision > base.revision) { "更正已获确认，最新版本暂未可见，请重新读取。" }
                    latest = value
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { if (session == owner) error = message(failure) }
        }
    }

    private fun message(failure: Exception) = (failure as? IllegalStateException)?.message ?: "暂时无法读取餐食。"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MealEditForm(model: MealEditModel, finish: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val original = model.original
        val receipt = model.receipt
        val latest = model.latest
        if (!model.visible || !model.ready || original == null) {
            item {
                val error = model.error
                if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else JournalError(error, model::checkOwner)
            }
        } else {
            item {
                Text("原记录 · 版本 ${original.revision}", style = MaterialTheme.typography.titleMedium)
                Text("${original.date} · ${mealLabels[original.type] ?: original.type}")
                Text(original.note ?: "未填写备注")
            }
            if (receipt == null) {
                item {
                    Text("餐别", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((code, label) in mealLabels) ShadowFilterChip(selected = code == model.type,
                            onClick = { model.changeType(code) }, enabled = !model.busy, label = { Text(label) })
                    }
                }
                item { ShadowTextField(model.note, model::changeNote, Modifier.fillMaxWidth(), enabled = !model.busy,
                    label = { Text("备注") }, minLines = 2) }
                item { Button(onClick = model::save, enabled = !model.busy &&
                    (model.type != original.type || model.note.trim() != original.note.orEmpty())) { Text("保存更正") } }
            } else {
                item {
                    Text("本次更正", style = MaterialTheme.typography.titleMedium)
                    Text(mealLabels[model.type] ?: model.type)
                    Text(model.note.trim().ifEmpty { "未填写备注" })
                    Text(receipt.message)
                }
                if (latest != null) item {
                    Text("当前记录 · 版本 ${latest.revision}", style = MaterialTheme.typography.titleMedium)
                    Text("${latest.date} · ${mealLabels[latest.type] ?: latest.type}")
                    Text(latest.note ?: "未填写备注")
                }
                item {
                    when {
                        receipt.conflict || receipt.canCorrect ->
                            OutlinedButton(onClick = { model.readLatest(reopen = true) }) { Text("重新读取并编辑") }
                        receipt.status == JournalStatus.COMMITTED && latest == null ->
                            TextButton(onClick = { model.readLatest(reopen = false) }) { Text("读取当前记录") }
                        receipt.status != JournalStatus.COMMITTED ->
                            TextButton(enabled = !model.busy, onClick = model::retry) { Text("按原记录重试") }
                    }
                    Button(onClick = finish) { Text("返回餐食") }
                }
            }
            model.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        }
    }
}
