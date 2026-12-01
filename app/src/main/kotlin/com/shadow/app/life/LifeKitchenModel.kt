package com.shadow.app.life

import android.app.Application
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

internal class LifeKitchenModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val zone: ZoneId = ZoneId.systemDefault()
    var day by mutableStateOf(saved.get<String>("day")?.let(LocalDate::parse) ?: LocalDate.now(zone))
        private set
    var target by mutableStateOf(runCatching {
        val kind = KitchenKind.entries.singleOrNull { it.wire == saved.get<String>("kind") }
        kind?.let { KitchenTarget(it,requireNotNull(saved.get<String>("id"))) }
    }.getOrNull())
        private set
    var childKind by mutableStateOf(saved.get<String>("childKind"))
        private set
    var childId by mutableStateOf(saved.get<String>("childId"))
        private set
    private var dayCursor = saved.get<String>("dayCursor")
    private var dayHistory = saved.get<ArrayList<String>>("dayCursors")?.toList().orEmpty()
    var nextDayCursor by mutableStateOf<String?>(null)
        private set
    var dayFiltered by mutableStateOf(false)
        private set
    val hasPreviousDayPage get() = dayHistory.isNotEmpty()
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var caps by mutableStateOf(emptySet<String>())
        private set
    var rows by mutableStateOf(emptyMap<KitchenKind,List<JSONObject>>())
        private set
    var record by mutableStateOf<JSONObject?>(null)
        private set
    var stockTruncated by mutableStateOf(false)
        private set
    var tab by mutableStateOf(saved.get<String>("tab") ?: "day")
        private set
    var search by mutableStateOf(saved.get<String>("search").orEmpty())
        private set
    var draft by mutableStateOf(saved.get<String>("draft")?.let { runCatching { KitchenDraft.restore(it) }.getOrNull() })
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var recoveryPending by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var recipeError by mutableStateOf<String?>(null)
        private set
    var planningError by mutableStateOf<String?>(null)
        private set
    private var ticket = saved.get<String>("command")
    private var loading: Job? = null
    private var watcher: Job? = null

    private suspend fun fetch(owner: ProductSession,path: String) = readLifeApi(life,owner,path) { it.readLifeJson() }
    suspend fun stockRecipes(lot: KitchenTarget, revision: Int, date: LocalDate, offset: Int): KitchenStockPage {
        val session = requireNotNull(owner)
        check(target == lot && lot.kind == KitchenKind.Lot && "life.stock_recipes" in caps && offset >= 0)
        val result = fetch(session,"/api/life/stock-recipes?lot_id=${lot.id}&on=$date&limit=$kitchenStockPageSize&offset=$offset")
        return kitchenStockPage(result,lot,revision,offset)
    }

    private suspend fun readTarget(session: ProductSession, next: KitchenTarget): JSONObject {
        if ("life.kitchen_record" in caps) {
            val result = fetch(session,"/api/life/kitchen-records/${next.kind.wire}/${next.id}")
            check(result.getString("kind") == next.kind.wire) { "资料类型与请求不一致。" }
            return kitchenRow(next,result.getJSONObject("record"))
        }
        check(next.kind.readCapability in caps) { "当前账号无权读取该记录。" }
        val list = fetch(session,kitchenListPath(next.kind,day,zone)).kRows(next.kind.section)
        return kitchenRow(next,list.singleOrNull { it.getString("id") == next.id }
            ?: error("当前服务的最近列表没有这条记录，请从支持按编号读取的生活服务重新打开。"))
    }

    fun foreground() {
        loading?.cancel()
        watcher?.cancel()
        owner = null
        rows = emptyMap()
        caps = emptySet()
        record = null
        receipt = null
        recoveryPending = ticket != null
        error = null
        recipeError = null
        planningError = null
        loading = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { store.active() }
                check(session != null && session.accountId == saved.get<String>("owner") &&
                    session.subjectId == saved.get<String>("subject") && session.generation == saved.get<Long>("generation")) {
                    "生活账号已切换，请重新打开厨房。"
                }
                check(saved.get<String>("kind") == null || target != null) { "厨房记录链接无效。" }
                val catalog = fetch(session,"/api/capabilities")
                check(catalog.getString("subject_id") == session.subjectId) { "生活账号已变化。" }
                caps = catalog.kRows("capabilities").map { it.getString("name") }.toSet()
                val results = mutableMapOf<KitchenKind,List<JSONObject>>()
                // A planning-only account can still create a free-text meal plan and maintain its shopping list.
                val chosen = target
                if (chosen == null && KitchenKind.Plan.readCapability in caps) {
                    try {
                        val byDate = if (tab == "day") "&plan_date=$day" + (dayCursor?.let { "&after_plan_id=$it" } ?: "") else ""
                        val plans = fetch(session,kitchenListPath(KitchenKind.Plan,day,zone) + byDate)
                        dayFiltered = tab == "day" && plans.kText("plan_date") == day.toString()
                        nextDayCursor = if (dayFiltered) plans.kText("next_plan_id")?.takeIf(kitchenId::matches) else null
                        for (kind in listOf(KitchenKind.Plan,KitchenKind.List,KitchenKind.Lot)) results[kind] = plans.kRows(kind.section)
                        stockTruncated = plans.getBoolean("stock_truncated")
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (failure: Exception) { planningError = describe(failure) }
                }
                if (chosen == null && KitchenKind.Recipe.readCapability in caps) {
                    try { results[KitchenKind.Recipe] = fetch(session,kitchenListPath(KitchenKind.Recipe,day,zone,search)).kRows("recipes") }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (failure: Exception) { recipeError = describe(failure) }
                }
                if (chosen != null) {
                    val detail = readTarget(session,chosen)
                    val sub = childKind
                    val source = childId
                    if (sub != null || source != null) {
                        check(kitchenParentKind(sub) == chosen.kind && source != null && kitchenId.matches(source)) { "厨房条目链接无效。" }
                        kitchenChild(detail,requireNotNull(sub),source)
                    }
                    record = detail
                }
                withContext(Dispatchers.IO) { life.checkLifeAccount(session) }
                rows = results
                owner = session
                ticket?.let { observe(session,it) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = describe(failure) }
        }
    }

    fun selectTab(value: String) {
        val dayChanged = (tab == "day") != (value == "day")
        tab = value; saved["tab"] = value
        if (dayChanged) foreground()
    }
    fun dayPage(next: Boolean) {
        if (next) {
            val after = nextDayCursor ?: return
            dayHistory = dayHistory + dayCursor.orEmpty(); dayCursor = after
        } else {
            if (dayHistory.isEmpty()) return
            dayCursor = dayHistory.last().ifBlank { null }; dayHistory = dayHistory.dropLast(1)
        }
        saved["dayCursor"] = dayCursor; saved["dayCursors"] = ArrayList(dayHistory); foreground()
    }
    fun selectDay(value: LocalDate) { day = value; saved["day"] = value.toString(); dayHistory = emptyList(); dayCursor = null
        saved.remove<String>("dayCursor"); saved.remove<ArrayList<String>>("dayCursors"); foreground() }
    fun filterRecipes(value: String) { search = value.trim().take(200); saved["search"] = search; foreground() }

    private fun clearForm() {
        watcher?.cancel(); draft = null; ticket = null; receipt = null; recoveryPending = false
        saved.remove<String>("draft"); saved.remove<String>("command")
        error = null; busy = false
    }
    fun backFromForm() { if (!busy) { clearForm(); foreground() } }
    fun begin(action: KitchenAction, item: JSONObject? = null, state: String? = null) {
        if (owner == null || busy || action.capability !in caps) return
        val current = record
        val fields = when (action) {
            KitchenAction.Plan -> mapOf("title" to "", "entryDate" to day.toString(),"meal" to "lunch","portions" to "1")
            KitchenAction.Build -> mapOf("title" to (requireNotNull(current).getString("title") + "采购").take(200))
            KitchenAction.Item -> mapOf("state" to requireNotNull(state))
            KitchenAction.Stock -> mapOf("title" to current?.kText("name").orEmpty(),"unit" to current?.kText("unit").orEmpty(),
                "qty" to current?.kText("quantity").orEmpty(),"expires" to current?.kText("expires_on").orEmpty(),"note" to current?.kText("note").orEmpty())
            KitchenAction.Recipe -> mapOf("title" to current?.kText("title").orEmpty(),"servings" to (current?.kText("servings") ?: "1"),
                "instructions" to current?.kText("instructions").orEmpty(),"url" to current?.kText("source_url").orEmpty())
        }
        var next = KitchenDraft(action,fields,baseId = if (action == KitchenAction.Plan) null else current?.getString("id"),
            revision = if (action == KitchenAction.Plan) null else (item ?: current)?.getInt("revision"),itemId = item?.getString("id"))
        if (action == KitchenAction.Recipe) {
            val rows = current?.kRows("items").orEmpty().sortedBy { it.getInt("position") }
            next = next.field("ingredientMode","full").field("state",current?.kText("state") ?: "active")
                .copy(ingredients=rows.map { KitchenIngredient.from(it.getJSONObject("snapshot")) })
        }
        if (action == KitchenAction.Plan && target?.kind == KitchenKind.Recipe && current != null && current.kText("state") == "active")
            next = next.field("recipe",current.getString("id")).field("recipeRevision",current.getInt("revision").toString()).field("entryTitle",current.getString("title"))
        clearForm()
        change(next)
        if (action == KitchenAction.Item) submit()
    }
    fun change(value: KitchenDraft) {
        if (busy || ticket != null) return
        draft = value
        saved["draft"] = value.saved()
        error = null
    }
    fun addEntry() {
        val form = draft ?: return
        try {
            require(form.entries.size < 100) { "餐单最多 100 项。" }
            val entry = KitchenEntry(form.value("entryDate"),form.value("meal"),form.value("entryTitle"),form.value("portions"),
                form.value("recipe").ifBlank { null },form.value("recipeRevision").toIntOrNull())
            entry.json()
            change(form.copy(entries = form.entries + entry).field("entryTitle","").field("recipe","").field("recipeRevision",""))
        } catch (failure: Exception) { error = describe(failure) }
    }
    fun addIngredient() {
        val form = draft ?: return
        try {
            require(form.ingredients.size < (if (form.action == KitchenAction.Build) 50 else 100)) { "食材数量超过本次上限。" }
            val entry = KitchenIngredient(form.value("ingredient"),form.value("ingredientQty"),form.value("ingredientUnit"))
            entry.json()
            change(form.copy(ingredients = form.ingredients + entry).field("ingredient","").field("ingredientQty","").field("ingredientUnit",""))
        } catch (failure: Exception) { error = describe(failure) }
    }
    fun submit() {
        val session = owner ?: return
        val form = draft ?: return
        if (busy || ticket != null || form.action.capability !in caps) return
        val command = try {
            require(form.value("ingredient").isBlank() && form.value("ingredientQty").isBlank() && form.value("ingredientUnit").isBlank() &&
                (form.action != KitchenAction.Plan || form.value("entryTitle").isBlank())) { "请先加入正在填写的餐次或食材。" }
            form.command(record,zone)
        } catch (failure: Exception) { error = describe(failure); return }
        val id = journalCommandId(UUID.randomUUID().toString())
        ticket = id; saved["command"] = id; busy = true; recoveryPending = true; error = null
        viewModelScope.launch {
            try { store.enqueue(session,id,command) }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { if (owner == session) error = describe(failure) }
            finally {
                if (ticket == id) { busy = false; if (owner == session) observe(session,id) }
            }
        }
    }
    private fun observe(session: ProductSession, id: String) {
        watcher?.cancel()
        watcher = viewModelScope.launch {
            store.submission(session,id).catch { error = "无法读取本次请求的同步状态。" }.collect { result ->
                if (ticket != id || owner != session) return@collect
                recoveryPending = false
                receipt = result
                if (result == null && !busy) { ticket = null; saved.remove<String>("command") }
                if (result?.status == JournalStatus.COMMITTED) readCommit(session,id)
            }
        }
    }
    private suspend fun readCommit(session: ProductSession, id: String) {
        val form = draft ?: return
        try {
            val (next,rev) = withContext(Dispatchers.IO) {
                life.checkLifeAccount(session)
                val pending = requireNotNull(life.database.commands().command(id))
                check(pending.accountId == session.accountId && pending.subjectId == session.subjectId && pending.state == "committed")
                kitchenReceipt(form,id,JSONObject(life.queue.receiptBody(pending)))
            }
            val latest = readTarget(session,next)
            check(latest.getInt("revision") >= rev) { "服务端已确认，正在等待最新版本。" }
            if (form.action == KitchenAction.Build) check(latest.getString("meal_plan_id") == form.baseId && latest.getInt("meal_plan_revision") == form.revision)
            if (form.action == KitchenAction.Item) {
                val actual = kitchenChild(latest,"shopping_item",requireNotNull(form.itemId))
                val version = actual.getInt("revision")
                check(version > requireNotNull(form.revision) && (version > form.revision + 1 || actual.getString("state") == form.value("state")))
            }
            if (session != owner || ticket != id) return
            if (form.action != KitchenAction.Item) {
                childKind = null; childId = null; saved.remove<String>("childKind"); saved.remove<String>("childId")
            }
            target = next; saved["kind"] = next.kind.wire; saved["id"] = next.id
            record = latest; status = "已保存到 Life"; clearForm()
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { error = describe(failure) }
    }
    fun retry() {
        val id = ticket ?: return foreground()
        val session = owner ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { if (receipt?.status == JournalStatus.COMMITTED) readCommit(session,id) else store.retry(session,id) }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = describe(failure) }
            finally { busy = false }
        }
    }
    private fun describe(f: Exception) = when (f) {
        is java.time.DateTimeException -> "请填写有效日期，格式为 YYYY-MM-DD。"
        is IllegalStateException, is IllegalArgumentException -> f.message?.takeIf { it.any { c -> c.code > 127 } } ?: "数据无效，请重新打开。"
        else -> "厨房记录暂时不可用，请重新读取。"
    }
}
