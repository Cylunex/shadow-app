package com.shadow.app.life

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowTopAppBar
import com.shadow.app.rememberDraftBack
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

private const val SAVE_TEMPLATE = "life.save_meal_template"

internal data class MealTemplate(val id: String, val revision: Int, val name: String, val foods: List<JSONObject>) {
    companion object {
        fun read(data: JSONObject): MealTemplate = MealTemplate(
            mealIdValue(data.getString("id")), data.getInt("revision").also { check(it > 0) },
            data.getString("name"), data.getJSONArray("items").mealRows(),
        )
    }
}

internal fun saveMealTemplate(name: String, foods: List<JSONObject>, base: MealTemplate?): JournalCommand {
    val title = name.trim()
    require(title.length in 1..200) { "请填写模板名称，最多 200 字。" }
    require(foods.size in 1..100) { "模板须包含 1 到 100 项菜品。" }
    val input = JSONObject().put("name", title).put("items", JSONArray(foods.map(::mealFoodInput)))
    if (base != null) input.put("template_id", base.id).put("expected_revision", base.revision)
    return JournalCommand(SAVE_TEMPLATE, input)
}

class LifeMealTemplatesActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, date: LocalDate, sourceMealId: String? = null) =
            Intent(context, LifeMealTemplatesActivity::class.java).putExtra("owner", owner.accountId)
                .putExtra("subject", owner.subjectId).putExtra("generation", owner.generation)
                .putExtra("date", date.toString()).putExtra("sourceMeal", sourceMealId?.let(::mealIdValue))
    }

    private val draft by viewModels<JournalCommandDraft>()
    private var refresh by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); refresh++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as ShadowApp
        val store = AndroidLifeJournalStore(app)
        val date = LocalDate.parse(intent.getStringExtra("date"))
        val source = intent.getStringExtra("sourceMeal")
        setContent { BotTheme {
            val open = rememberLifeChildLauncher(this)
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var error by remember { mutableStateOf<String?>(null) }
            WatchLifeBrowseOwner(app) { owner = null; refresh++ }
            LaunchedEffect(refresh) {
                try {
                    val session = withContext(Dispatchers.IO) { store.active() }
                    check(session != null && session.accountId == intent.getStringExtra("owner") &&
                        session.subjectId == intent.getStringExtra("subject") && session.generation == intent.getLongExtra("generation", -1)) {
                        "生活账号已切换，请从当前账号重新打开。"
                    }
                    owner = session
                    error = null
                } catch (cancel: CancellationException) { throw cancel }
                catch (failure: Exception) { owner = null; error = failure.message ?: "暂时无法读取生活账号。" }
            }
            val session = owner
            if (session == null) {
                Scaffold(topBar = { MealTemplateBar(::finish) }) { padding ->
                    Box(Modifier.padding(padding)) {
                        error?.let { JournalError(it) { refresh++ } } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            } else MealTemplates(app, session, store, draft, source, refresh, ::finish) {
                open(LifeDailyEntryActivity.templateIntent(this, session, it, date))
            }
        } }
    }
}

private suspend fun readMealTemplates(app: ShadowApp, owner: ProductSession): List<MealTemplate> =
    readLifeApi(app, owner, "/api/life/meal-templates") { input ->
        input.readLifeJson().getJSONArray("items").mealRows().map(MealTemplate::read)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun MealTemplateBar(back: () -> Unit) = ShadowTopAppBar(title = { Text("餐食模板") }, navigationIcon = {
    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
})

@Composable private fun MealTemplates(app: ShadowApp, owner: ProductSession, store: AndroidLifeJournalStore, draft: JournalCommandDraft,
    source: String?, refresh: Int, exit: () -> Unit, apply: (MealTemplate) -> Unit) {
    var templates by remember { mutableStateOf<List<MealTemplate>?>(null) }
    var sourceFoods by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var sourceEditor by rememberSaveable { mutableStateOf(source != null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var editRevision by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    var initialName by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var verify by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val editing = sourceEditor || editId != null
    val receipt = draft.receipt?.takeIf { editing && it.commandId == draft.draftId }
    val previous = templates.orEmpty().firstOrNull { it.id == editId && it.revision == editRevision }
    val foods = if (sourceEditor) sourceFoods else previous?.foods.orEmpty()
    fun closeEditor() { sourceEditor = false; editId = null; error = null }
    LaunchedEffect(refresh, reload) {
        error = null
        try {
            templates = readMealTemplates(app, owner)
            if (source != null && sourceEditor) sourceFoods = readLifeApi(app, owner, "/api/life/records/$source") { input ->
                MealDetails.read(source, input.readLifeJson()).items.map { JSONObject(it.input) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { error = failure.message ?: "暂时无法读取餐食模板。" }
    }
    LaunchedEffect(editing, draft.draftId) { if (editing) draft.observe(owner, store) }
    LaunchedEffect(receipt, verify) {
        if (receipt?.status != JournalStatus.COMMITTED) return@LaunchedEffect
        try {
            val result = store.committedReceipt(owner, receipt.commandId, SAVE_TEMPLATE)
            val item = result.getJSONArray("resources").mealRows().single { it.getString("type") == "meal_template" }
            val refreshed = readMealTemplates(app, owner)
            check(refreshed.any { it.id == item.getString("id") && it.revision >= item.getInt("revision") }) { "已提交，最新模板暂未读到。" }
            templates = refreshed
            closeEditor()
            notice = "餐食模板已保存。"
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { error = failure.message ?: "暂时无法核对模板回执。" }
    }
    val back = rememberDraftBack(editing && receipt == null && name != initialName, busy) {
        if (editing && !sourceEditor && receipt == null) closeEditor() else exit()
    }
    BackHandler(onBack = back)
    Scaffold(topBar = { MealTemplateBar(back) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (error != null) item { JournalError(requireNotNull(error)) { if (receipt?.status == JournalStatus.COMMITTED) verify++ else reload++ } }
            notice?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
            when {
                templates == null -> if (error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                !editing -> {
                    if (templates.isNullOrEmpty()) item { Text("打开已记录的一餐，即可将其中的菜品存为模板。") }
                    items(templates.orEmpty(), key = MealTemplate::id) { template ->
                        ShadowCard(padding = 16.dp) {
                            Text(template.name, style = MaterialTheme.typography.titleLarge)
                            Text(template.foods.joinToString("、") { it.getString("name") })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { apply(template) }) { Text("按模板记一餐") }
                                TextButton(onClick = {
                                    draft.draftId = journalCommandId(UUID.randomUUID().toString())
                                    editId = template.id; editRevision = template.revision
                                    initialName = template.name; name = template.name; notice = null
                                    draft.observe(owner, store)
                                }) { Text("改名") }
                            }
                        }
                    }
                }
                receipt != null -> item {
                    Text(receipt.message)
                    when {
                        receipt.status == JournalStatus.COMMITTED -> TextButton(onClick = { verify++ }) { Text("重新核对已保存模板") }
                        receipt.conflict -> TextButton(onClick = { closeEditor(); reload++ }) { Text("读取当前模板") }
                        receipt.canCorrect -> TextButton(onClick = { draft.draftId = journalCommandId(UUID.randomUUID().toString()) }) { Text("继续编辑") }
                        else -> TextButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                try { store.retry(owner, receipt.commandId) }
                                catch (cancel: CancellationException) { throw cancel }
                                catch (failure: Exception) { error = failure.message ?: "暂时无法同步。" }
                                finally { busy = false }
                            }
                        }) { Text("按原记录重试") }
                    }
                }
                draft.checking -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                draft.observationError -> item { JournalError("无法读取本机提交记录。") { draft.observe(owner, store, force = true) } }
                else -> {
                    val editable = !busy && foods.isNotEmpty()
                    if (sourceEditor && foods.isEmpty() && error == null) item { Text("此餐需要有菜品才能保存为模板。") }
                    if (!sourceEditor && previous == null) item { JournalError("模板已更新，请打开最新版本。") { closeEditor(); reload++ } }
                    item { ShadowTextField(name, { name = it.take(200) }, Modifier.fillMaxWidth(), enabled = editable, singleLine = true,
                        label = { Text("模板名称") }) }
                    items(foods) { MealFoodRow(it.mealFoodForDisplay()) }
                    item { Button(enabled = editable && name.isNotBlank() && (sourceEditor || name.trim() != initialName), onClick = {
                        val request = try { saveMealTemplate(name, foods, previous) }
                        catch (failure: Exception) { error = failure.message; return@Button }
                        busy = true; error = null
                        scope.launch {
                            try { store.enqueue(owner, draft.draftId, request) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (failure: Exception) { error = failure.message ?: "无法保存到本机队列。" }
                            finally { busy = false }
                        }
                    }) { Text("保存模板") } }
                }
            }
        }
    }
}
