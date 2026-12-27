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
import java.util.UUID

internal class LifeAfterSaleModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val recordId: String? = saved["record"]
    val itemId: String? = saved["item"]
    val picker = saved.get<Boolean>("picker") == true
    private var caseId: String? = saved["case"]
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var detail by mutableStateOf<AfterSaleDetail?>(null)
        private set
    var product by mutableStateOf<AfterSaleItem?>(null)
        private set
    var cases by mutableStateOf(emptyList<AfterSaleCase>())
        private set
    var products by mutableStateOf(emptyList<AfterSaleItem>())
        private set
    var nextCases by mutableStateOf<Int?>(null)
        private set
    var nextProducts by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf(saved.get<String>("form")?.let(::JSONObject))
        private set
    private var command: String? = saved["command"]
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var verified by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var reading: Job? = null
    private var observation: Job? = null

    private suspend fun json(account: ProductSession, path: String) = readLifeApi(app,account,path) { it.readLifeJson() }
    private suspend fun readCase(account: ProductSession, id: String, before: Int? = null): AfterSaleDetail {
        val path = "/api/money/return-cases?case_id=${afterSaleId(id)}&limit=1" + (before?.let { "&history_before_revision=$it" } ?: "")
        return AfterSaleDetail.read(json(account,path),id,itemId,recordId,before)
    }
    private suspend fun readItem(account: ProductSession, id: String): AfterSaleItem {
        val rows = json(account,"/api/life/purchase-prices?item_id=${afterSaleId(id)}&limit=1").children("items")
        val found = rows.singleOrNull()?.let(AfterSaleItem::price)
        check(found != null && found.id == id && (recordId == null || found.record == recordId)) { "这条商品明细目前无法办理售后。" }
        return found
    }
    private suspend fun loadCases(account: ProductSession, offset: Int) {
        val path = "/api/money/return-cases?offset=$offset&limit=25" + (itemId?.let { "&purchase_item_id=${afterSaleId(it)}" } ?: "")
        val page = json(account,path)
        val rows = page.children("items").map(::AfterSaleCase)
        check(itemId == null || rows.all { it.product.id == itemId && it.product.record == product?.record })
        cases = ((if (offset == 0) emptyList() else cases) + rows).distinctBy { it.id }
        nextCases = if (page.isNull("next_offset")) null else page.getInt("next_offset").also { check(it > offset) }
    }
    private suspend fun loadProducts(account: ProductSession, cursor: String?) {
        val page = json(account,"/api/life/purchase-prices?limit=25"+cursor.orEmpty())
        val rows = page.children("items").map(AfterSaleItem::price)
        products = ((if (cursor == null) emptyList() else products) + rows).distinctBy { it.id }
        nextProducts = page.optJSONObject("next")?.let {
            "&before_on=${LocalDate.parse(it.getString("before_on"))}&before_id=${afterSaleId(it.getString("before_id"))}"
        }.also { check(it == null || it != cursor) }
    }

    fun resume() {
        reading?.cancel()
        observation?.cancel()
        owner = null; ready = false; error = null; receipt = null; busy = true
        detail = null; product = null; cases = emptyList(); products = emptyList(); nextCases = null; nextProducts = null
        reading = viewModelScope.launch {
            try {
                val account = withContext(Dispatchers.IO) { store.active() }
                check(account != null && account.accountId == saved.get<String>("owner") && account.subjectId == saved.get<String>("subject") &&
                    account.generation == saved.get<Long>("generation")) { "生活账号已切换，请从当前账号重新打开。" }
                owner = account
                val id = caseId
                when {
                    draft != null && command != null -> observe(account)
                    id != null -> { detail = readCase(account,id); product = detail?.case?.product; ready = true }
                    itemId != null -> { product = readItem(account,itemId); loadCases(account,0); ready = true }
                    recordId != null -> {
                        products = AfterSaleItem.purchase(json(account,"/api/life/records/${afterSaleId(recordId)}?sections=purchase"),recordId)
                        ready = true
                    }
                    picker -> { loadProducts(account,null); ready = true }
                    else -> { loadCases(account,0); ready = true }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = describe(failure) }
            finally { busy = false }
        }
    }
    private fun describe(e: Exception) = when (e) {
        is IllegalArgumentException, is IllegalStateException -> e.message ?: "无法核对售后来源。"
        else -> "读取或保存售后记录时出现问题，请重试。"
    }
    private fun doWork(work: suspend (ProductSession) -> Unit) {
        val account = owner ?: return
        if (busy) return
        busy = true; error = null
        reading = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { app.checkLifeAccount(account) }; work(account) }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (!withContext(Dispatchers.IO) { runCatching { app.checkLifeAccount(account) }.isSuccess }) owner = null
                error = describe(e)
            }
            finally { busy = false }
        }
    }
    fun more() = doWork { account ->
        val current = detail
        when {
            current?.before != null -> {
                val page = readCase(account,current.case.id,current.before)
                check(current.case.revision == page.case.revision) { "售后已更新，请重新读取后查看历史。" }
                detail = page.copy(history = (current.history + page.history).distinctBy { it.revision })
            }
            nextProducts != null -> loadProducts(account,nextProducts)
            nextCases != null -> loadCases(account,requireNotNull(nextCases))
        }
    }

    fun edit() {
        val account = owner ?: return
        val selected = product ?: return
        if (!ready || busy || draft != null) return
        saveForm(afterSaleDraft(selected, detail?.case), initial = true)
        makeCommand()
        verified = false
        observe(account)
    }
    private fun makeCommand() { command = journalCommandId(UUID.randomUUID().toString()); saved["command"] = command }
    private fun saveForm(value: JSONObject, initial: Boolean = false) {
        val serialized = value.toString()
        if (initial) saved["initialForm"] = serialized
        saved["form"] = serialized
        draft = value
        error = null
    }
    fun change(key: String, value: String) {
        if (!ready || busy || receipt != null) return
        val base = draft ?: return
        saveForm(JSONObject(base.toString()).put(key,value))
    }
    fun allocate(id: String, amount: String) {
        if (!ready || busy || receipt != null) return
        val base = draft ?: return
        if (detail?.case?.refunds?.none { it.id == id } != false) return
        val form = JSONObject(base.toString())
        form.getJSONObject("changes").put(id,amount)
        saveForm(form)
    }
    val draftChanged: Boolean
        get() {
            if (draft == null) return false
            val current = saved.get<String>("form") ?: return false
            val initial = saved.get<String>("initialForm")
            if (initial != null) return current != initial
            val selected = product ?: return true
            return current != afterSaleDraft(selected, detail?.case).toString()
        }

    fun cancelDraft() {
        observation?.cancel()
        draft = null; command = null
        saved.remove<String>("form"); saved.remove<String>("initialForm"); saved.remove<String>("command")
        resume()
    }
    private fun observe(account: ProductSession) {
        observation?.cancel()
        val id = requireNotNull(command)
        val form = requireNotNull(draft)
        ready = false; receipt = null
        observation = viewModelScope.launch {
            store.submission(account,id).catch { ready = false; error = "无法核对当前账号和本机提交状态。" }.collect { row ->
                if (account != owner || command != id) return@collect
                receipt = row
                try {
                    if (row?.status == JournalStatus.COMMITTED) verify(account,id,form)
                    else if (row == null && form.has("case")) {
                        val current = detail ?: readCase(account, form.getString("case"))
                        detail = current
                        product = current.case.product
                    } else if (row == null && product == null) product = readItem(account, form.getString("item"))
                    ready = true
                } catch (cancel: CancellationException) { throw cancel }
                catch (e: Exception) { ready = row != null; error = describe(e) }
            }
        }
    }
    fun save() {
        val form = draft ?: return
        val id = command ?: return
        if (!ready || receipt != null) return
        doWork { account ->
            val target = detail?.case?.product ?: product
            check(target != null && target.id == form.getString("item") && target.record == form.getString("record") &&
                target.currency == form.getString("currency")) { "商品来源已变化，请重新选择。" }
            store.enqueue(account,id,afterSaleCommand(form,detail?.case))
            observe(account)
        }
    }
    private suspend fun verify(account: ProductSession, id: String, form: JSONObject) {
        val (target,rev) = withContext(Dispatchers.IO) {
            app.checkLifeAccount(account)
            val row = requireNotNull(app.database.commands().command(id))
            check(row.accountId == account.accountId && row.subjectId == account.subjectId && row.capability == AFTER_SALE_SAVE && row.state == "committed")
            afterSaleAck(JSONObject(app.queue.receiptBody(row)),id,form)
        }
        val found = readCase(account,target)
        check(found.case.revision >= rev && found.case.product.id == form.getString("item") && found.case.product.record == form.getString("record")) {
            "服务端已确认，暂未读到对应的售后版本。"
        }
        if (owner != account || command != id) return
        caseId = target; saved["case"] = target; detail = found; product = found.case.product; verified = true
        command = null; draft = null; receipt = null; error = null
        saved.remove<String>("command"); saved.remove<String>("form"); saved.remove<String>("initialForm")
    }
    fun retry() {
        val row = receipt ?: return resume()
        doWork { account ->
            if (row.status == JournalStatus.COMMITTED) verify(account,row.commandId,requireNotNull(draft)) else store.retry(account,row.commandId)
        }
    }
    fun reloadDraft() {
        val failed = receipt
        val form = draft ?: return
        if (failed != null && !failed.canCorrect && !failed.conflict) return
        doWork { account ->
            if (form.has("case")) {
                val latest = readCase(account,form.getString("case"))
                detail = latest; product = latest.case.product
                saveForm(afterSaleDraft(latest.case.product, latest.case), initial = true)
            } else product = readItem(account,form.getString("item"))
            makeCommand()
            observe(account)
        }
    }
}
