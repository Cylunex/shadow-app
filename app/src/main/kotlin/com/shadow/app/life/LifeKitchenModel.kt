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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class ShoppingUpdate(
    val id: String, val draft: KitchenDraft, val receipt: JournalSubmission? = null,
    val error: String? = null, val running: Boolean = true,
)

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
    var loadingLots by mutableStateOf(false)
        private set
    var lotError by mutableStateOf<String?>(null)
        private set
    private var lotRequest: Job? = null
    private var stockOffset = 0
    var batchQuery by mutableStateOf(saved.get<String>("batchQuery").orEmpty())
        private set
    var batchState by mutableStateOf(saved.get<String>("batchState").orEmpty())
        private set
    private var lotGeneration = 0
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
    var cooking by mutableStateOf<JSONObject?>(null)
        private set
    var cookingError by mutableStateOf<String?>(null)
        private set
    var cookingTicket by mutableStateOf(saved.get<String>("cookingTicket"))
        private set
    var cookingStatus by mutableStateOf<String?>(null)
        private set
    private var cookingWatcher: Job? = null
    var recipeError by mutableStateOf<String?>(null)
        private set
    var planningError by mutableStateOf<String?>(null)
        private set
    private var ticket by mutableStateOf(saved.get<String>("command"))
    val hasSubmission get() = ticket != null
    val shoppingUpdates = mutableStateMapOf<String, ShoppingUpdate>().apply {
        JSONArray(saved.get<String>("shoppingUpdates") ?: "[]").mealRows().forEach { row ->
            val form = KitchenDraft.restore(row.getString("draft"))
            put(requireNotNull(form.itemId), ShoppingUpdate(row.getString("id"), form))
        }
    }
    private val shoppingJobs = mutableMapOf<String, Job>()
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

    fun filterLots(query: String, state: String) {
        batchQuery = query.take(200)
        batchState = state
        saved["batchQuery"] = batchQuery
        saved["batchState"] = state
        loadLots(reset = true)
    }

    fun moreLots() {
        if (stockTruncated && !loadingLots && tab == "lots") loadLots(reset = false)
    }

    private fun loadLots(reset: Boolean) {
        val session = owner ?: return
        val generation = ++lotGeneration
        lotRequest?.cancel()
        if (reset) {
            rows = rows + (KitchenKind.Lot to emptyList())
            stockTruncated = false
            stockOffset = 0
        }
        lotError = null
        loadingLots = true
        lotRequest = viewModelScope.launch {
            try {
                if (reset && batchQuery.isNotBlank()) kotlinx.coroutines.delay(220)
                loading?.join()
                if (generation != lotGeneration || owner != session) return@launch
                val offset = if (reset) 0 else stockOffset
                val response = fetch(session,stockBatchPath(day,zone,offset,batchQuery,batchState))
                if (generation != lotGeneration || owner != session) return@launch
                val page = response.kRows(KitchenKind.Lot.section)
                val more = response.getBoolean("stock_truncated")
                val existing = if (reset) emptyList() else rows[KitchenKind.Lot].orEmpty()
                val merged = (existing + page).distinctBy { it.getString("id") }
                check(merged.size == existing.size + page.size && (!more || page.isNotEmpty())) { "批次列表已变化，请重新读取库存。" }
                rows = rows + (KitchenKind.Lot to merged)
                stockOffset = offset + page.size
                stockTruncated = more
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { if (generation == lotGeneration) lotError = describe(failure) }
            finally { if (generation == lotGeneration) loadingLots = false }
        }
    }

    fun changeCooking(command: JournalCommand) {
        val session = owner ?: return
        if (cookingTicket != null || command.capability != "life.recipe_stock" || command.capability !in caps) return
        val id = journalCommandId(UUID.randomUUID().toString())
        saved["cookingTicket"] = id
        cookingTicket = id
        watchCooking(session, id, command)
    }

    private fun watchCooking(session: ProductSession, id: String, command: JournalCommand? = null) {
        cookingStatus = "正在同步库存…"
        cookingWatcher = viewModelScope.launch {
            try {
                if (command != null) store.enqueue(session,id,command)
                val result = store.submission(session,id).first { update ->
                    if (!owner.matchesInboxOwner(session) || cookingTicket != id) return@first true
                    cookingStatus = update?.message
                    update?.status != JournalStatus.QUEUED
                }
                if (!owner.matchesInboxOwner(session) || cookingTicket != id) return@launch
                cookingStatus = result?.message ?: "未查到本次操作，请核对库存。"
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { cookingStatus = describe(failure) }
            if (owner.matchesInboxOwner(session) && cookingTicket == id) {
                saved.remove<String>("cookingTicket")
                cookingTicket = null
                cooking = null
                foreground()
            }
        }
    }

    fun foreground() {
        lotGeneration++
        loading?.cancel()
        lotRequest?.cancel()
        lotError = null
        loadingLots = false
        recoveryPending = ticket != null && receipt == null
        loading = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { store.active() }
                if (session == null || session.accountId != saved.get<String>("owner") ||
                    session.subjectId != saved.get<String>("subject") || session.generation != saved.get<Long>("generation")) {
                    watcher?.cancel()
                    shoppingJobs.values.forEach { it.cancel() }
                    shoppingJobs.clear(); shoppingUpdates.clear(); persistShoppingUpdates()
                    cookingWatcher?.cancel(); cooking = null; cookingStatus = null
                    owner = null; rows = emptyMap(); caps = emptySet(); record = null; receipt = null
                    error("生活账号已切换，请重新打开厨房。")
                }
                if (busy || watcher?.isActive == true && ticket != null) return@launch
                if (ticket == null && draft == null) error = null
                recipeError = null
                planningError = null
                check(saved.get<String>("kind") == null || target != null) { "厨房记录链接无效。" }
                val catalog = fetch(session,"/api/capabilities")
                check(catalog.getString("subject_id") == session.subjectId) { "生活账号已变化。" }
                caps = catalog.kRows("capabilities").map { it.getString("name") }.toSet()
                val results = mutableMapOf<KitchenKind,List<JSONObject>>()
                // A planning-only account can still create a free-text meal plan and maintain its shopping list.
                val chosen = target
                val requestedDay = day
                var dayResult: JSONObject? = null
                cookingError = null
                if (chosen == null && KitchenKind.Plan.readCapability in caps) {
                    try {
                        val byDate = if (tab == "day") "&plan_date=$day" + (dayCursor?.let { "&after_plan_id=$it" } ?: "") else ""
                        val plans = fetch(session,kitchenListPath(KitchenKind.Plan,day,zone) + byDate + stockFilters(batchQuery,batchState))
                        dayFiltered = tab == "day" && plans.kText("plan_date") == day.toString()
                        nextDayCursor = if (dayFiltered) plans.kText("next_plan_id")?.takeIf(kitchenId::matches) else null
                        for (kind in listOf(KitchenKind.Plan,KitchenKind.List,KitchenKind.Lot)) results[kind] = plans.kRows(kind.section)
                        stockTruncated = plans.getBoolean("stock_truncated")
                        stockOffset = results[KitchenKind.Lot].orEmpty().size
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (failure: Exception) { planningError = describe(failure) }
                }
                if (chosen == null && tab == "day" && "life.kitchen_day" in caps) {
                    try {
                        dayResult = fetch(session,"/api/life/kitchen-day?on=$requestedDay").also {
                            check(it.getString("on") == requestedDay.toString()) { "备餐日期已变化" }
                        }
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (failure: Exception) { cookingError = describe(failure) }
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
                    replaceKitchenRecord(detail)
                }
                withContext(Dispatchers.IO) { life.checkLifeAccount(session) }
                rows = rows.filterKeys { it == KitchenKind.Recipe && recipeError != null ||
                    it != KitchenKind.Recipe && planningError != null } + results
                owner = session
                cooking = dayResult.takeIf { requestedDay == day }
                if (cookingWatcher?.isActive != true) cookingTicket?.let { watchCooking(session,it) }
                ticket?.let { observe(session,it) }
                for ((item, update) in shoppingUpdates.toMap()) {
                    if (shoppingJobs[item]?.isActive != true && update.error == null &&
                        update.receipt?.status != JournalStatus.FAILED) watchShopping(session, item, update)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                if (target != null && failure !is LifeConnectionUnavailable &&
                    (failure !is LifeHttpFailure || failure.status !in 500..599)) {
                    owner = null; record = null
                }
                error = describe(failure)
            }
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
    fun selectDay(value: LocalDate) { cooking = null; day = value; saved["day"] = value.toString(); dayHistory = emptyList(); dayCursor = null
        saved.remove<String>("dayCursor"); saved.remove<ArrayList<String>>("dayCursors"); foreground() }
    fun filterRecipes(value: String) { search = value.trim().take(200); saved["search"] = search; foreground() }

    private fun clearForm() {
        watcher?.cancel(); draft = null; ticket = null; receipt = null; recoveryPending = false
        saved.remove<String>("draft"); saved.remove<String>("command"); saved.remove<String>("initialDraft")
        error = null; busy = false
    }
    val draftChanged: Boolean
        get() = draft != null && saved.get<String>("draft") != saved.get<String>("initialDraft")

    fun backFromForm() { if (!busy) { clearForm(); foreground() } }
    fun begin(action: KitchenAction, item: JSONObject? = null, state: String? = null) {
        if (owner == null || busy || ticket != null || action.capability !in caps) return
        val current = record
        val fields = when (action) {
            KitchenAction.Plan -> mapOf("title" to "", "entryDate" to day.toString(),"meal" to "lunch","portions" to "1")
            KitchenAction.Build -> mapOf("title" to (requireNotNull(current).getString("title") + "采购").take(200))
            KitchenAction.Item -> mapOf("state" to requireNotNull(state))
            KitchenAction.Stock -> if (item != null) mapOf("title" to item.getString("name"), "unit" to item.kText("unit").orEmpty(),
                "qty" to if (current?.kText("shortfall_on") != null) item.kText("quantity").orEmpty() else "")
            else mapOf("title" to current?.kText("name").orEmpty(),"unit" to current?.kText("unit").orEmpty(),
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
        saved["initialDraft"] = next.saved()
        change(next)
        if (action == KitchenAction.Item) submit()
    }
    private fun persistShoppingUpdates() {
        saved["shoppingUpdates"] = JSONArray(shoppingUpdates.values.map {
            JSONObject().put("id", it.id).put("draft", it.draft.saved())
        }).toString()
    }

    private fun replaceKitchenRecord(latest: JSONObject) {
        val previous = record
        if (previous == null || previous.kText("id") != latest.kText("id") ||
            previous.getInt("revision") <= latest.getInt("revision")) record = latest
    }

    fun updateShopping(item: JSONObject, state: String) {
        val session = owner ?: return
        val list = record ?: return
        val itemId = item.getString("id")
        if (itemId in shoppingUpdates || ticket != null || state == item.getString("state") ||
            KitchenAction.Item.capability !in caps) return
        val form = KitchenDraft(KitchenAction.Item, mapOf("state" to state),
            baseId = list.getString("id"), revision = item.getInt("revision"), itemId = itemId)
        val update = ShoppingUpdate(journalCommandId(UUID.randomUUID().toString()), form)
        shoppingUpdates[itemId] = update
        persistShoppingUpdates()
        watchShopping(session, itemId, update, enqueue = true)
    }

    fun retryShopping(item: String) {
        val session = owner ?: return
        val update = shoppingUpdates[item] ?: return
        if (update.running) return
        if (update.receipt?.conflict == true || update.receipt?.canCorrect == true) {
            shoppingJobs.remove(item)?.cancel()
            shoppingUpdates.remove(item)
            persistShoppingUpdates()
            foreground()
        } else watchShopping(session, item, update, enqueue = update.receipt == null, retry = true)
    }

    private fun watchShopping(session: ProductSession, item: String, update: ShoppingUpdate,
        enqueue: Boolean = false, retry: Boolean = false) {
        shoppingJobs.remove(item)?.cancel()
        shoppingUpdates[item] = update.copy(error = null, running = true)
        shoppingJobs[item] = viewModelScope.launch {
            try {
                if (enqueue) store.enqueue(session, update.id, update.draft.command(record, zone))
                else if (retry && update.receipt?.status != JournalStatus.COMMITTED) store.retry(session, update.id)
                val confirmed = store.submission(session, update.id).first { receipt ->
                    if (!owner.matchesInboxOwner(session) || shoppingUpdates[item]?.id != update.id) return@first true
                    shoppingUpdates[item] = update.copy(receipt = receipt, running = false)
                    receipt == null || receipt.status != JournalStatus.QUEUED
                }
                if (shoppingUpdates[item]?.id != update.id || !owner.matchesInboxOwner(session)) return@launch
                if (confirmed == null) error("无法读取本机购物更改，请重试。")
                if (confirmed.status != JournalStatus.COMMITTED) return@launch
                shoppingUpdates[item] = update.copy(receipt = confirmed, running = true)
                val latest = committedKitchenRecord(session, update.id, update.draft).record
                if (!owner.matchesInboxOwner(session) || shoppingUpdates[item]?.id != update.id) return@launch
                replaceKitchenRecord(latest)
                status = "已保存到 Life"
                shoppingUpdates.remove(item)
                persistShoppingUpdates()
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                val active = shoppingUpdates[item]
                if (active?.id == update.id && owner.matchesInboxOwner(session)) {
                    shoppingUpdates[item] = active.copy(error = describe(failure), running = false)
                }
            }
        }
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
        val initial = draft ?: return
        if (busy || ticket != null || initial.action.capability !in caps) return
        if (initial.action == KitchenAction.Plan && (initial.value("entryTitle").isNotBlank() || initial.value("recipe").isNotBlank())) {
            addEntry()
            if (error != null) return
        }
        if (listOf("ingredient", "ingredientQty", "ingredientUnit").any { initial.value(it).isNotBlank() }) {
            addIngredient()
            if (error != null) return
        }
        val form = requireNotNull(draft)
        val command = try { form.command(record, zone) }
        catch (failure: Exception) { error = describe(failure); return }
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
    private data class KitchenCommit(val target: KitchenTarget, val record: JSONObject, val reused: Boolean)
    private suspend fun committedKitchenRecord(session: ProductSession, id: String, form: KitchenDraft): KitchenCommit {
        val (targetRevision,reused) = withContext(Dispatchers.IO) {
            life.checkLifeAccount(session)
            val pending = requireNotNull(life.database.commands().command(id))
            check(pending.accountId == session.accountId && pending.subjectId == session.subjectId && pending.state == "committed")
            val result = JSONObject(life.queue.receiptBody(pending))
            kitchenReceipt(form,id,result) to (form.action == KitchenAction.Stock && result.getJSONObject("actual_values").optBoolean("reused"))
        }
        val (next,rev) = targetRevision
        val latest = readTarget(session,next)
        check(latest.getInt("revision") >= rev) { "服务端已确认，正在等待最新版本。" }
        if (form.action == KitchenAction.Build) check(latest.getString("meal_plan_id") == form.baseId && latest.getInt("meal_plan_revision") == form.revision)
        if (form.action == KitchenAction.Item) {
            val actual = kitchenChild(latest,"shopping_item",requireNotNull(form.itemId))
            val version = actual.getInt("revision")
            check(version > requireNotNull(form.revision) && (version > form.revision + 1 || actual.getString("state") == form.value("state")))
        }
        return KitchenCommit(next, latest, reused)
    }

    private suspend fun readCommit(session: ProductSession, id: String) {
        val form = draft ?: return
        try {
            val (next, latest, reused) = committedKitchenRecord(session, id, form)
            if (session != owner || ticket != id) return
            if (form.action != KitchenAction.Item) {
                childKind = null; childId = null; saved.remove<String>("childKind"); saved.remove<String>("childId")
            }
            target = next; saved["kind"] = next.kind.wire; saved["id"] = next.id
            record = latest
            status = if (reused) "已有对应批次，未重复入库。" else "已保存到 Life"
            clearForm()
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
