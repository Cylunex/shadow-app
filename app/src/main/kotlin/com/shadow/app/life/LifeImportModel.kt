package com.shadow.app.life

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class LifeImportModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    val batchId: String? = saved["batch"]
    val candidateId: String? = saved["candidate"]
    val fileId: String? = saved["file"]
    var owner by mutableStateOf<ProductSession?>(null); private set
    var batch by mutableStateOf<ImportBatch?>(null); private set
    var file by mutableStateOf<JSONObject?>(null); private set
    var history by mutableStateOf(emptyList<JSONObject>()); private set
    var cursor by mutableStateOf<String?>(null); private set
    var expenses by mutableStateOf(emptyList<CollectionRow>()); private set
    var expenseCursor by mutableStateOf<String?>(null); private set
    private var expenseQuery = ""
    var source by mutableStateOf(saved.get<String>("source")?.let(::JSONObject) ?: JSONObject()
        .put("zone",ZoneId.systemDefault().id).put("mode","review").put("format","csv")); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var local by mutableStateOf(emptyList<Pair<String,JournalSubmission>>()); private set
    var plans by mutableStateOf(saved.get<String>("plans")?.let(::JSONArray)?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()); private set
    var receipts by mutableStateOf(emptyMap<String,JournalSubmission?>()); private set
    var opened by mutableStateOf<ImportAck?>(null); private set
    var verified by mutableStateOf(false); private set
    private var task: Job? = null
    private var watching: Job? = null
    private var localWatching: Job? = null
    private val home get() = batchId == null && fileId == null
    private suspend fun get(o: ProductSession,path: String) = readLifeApi(app,o,path) { it.readLifeJson(10 * 1024 * 1024) }
    private suspend fun getBatch(o: ProductSession,id: String) = ImportBatch.read(get(o,"/api/money/imports/${importId(id)}"),id)
    private fun changePlans(updated: List<JSONObject>) {
        plans = updated; saved["plans"] = JSONArray(updated).toString()
    }
    private fun message(failure: Exception) = when (failure) {
        is IllegalArgumentException, is IllegalStateException -> failure.localizedMessage ?: "账单来源核对失败。"
        is SecurityException -> "文件读取权限已失效，请重新选择账单。"
        else -> "无法完成此次账单读取，请重试。"
    }
    private fun launch(o: ProductSession, work: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        task = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { app.checkLifeAccount(o) }; work() }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (!withContext(Dispatchers.IO) { runCatching { app.checkLifeAccount(o) }.isSuccess }) owner = null
                error = message(e)
            } finally { busy = false }
        }
    }
    fun resume() {
        task?.cancel(); watching?.cancel(); localWatching?.cancel()
        batch = null; file = null; history = emptyList(); cursor = null; expenses = emptyList(); expenseCursor = null
        owner = null; error = null; verified = false; opened = null; receipts = emptyMap(); local = emptyList(); busy = true
        task = viewModelScope.launch {
            try {
                val o = withContext(Dispatchers.IO) { store.active() }
                check(o != null && o.accountId == saved.get<String>("owner") && o.subjectId == saved.get<String>("subject") &&
                    o.generation == saved.get<Long>("generation")) { "生活账号已切换，请从当前账号重新打开。" }
                require((candidateId == null || batchId != null) && (fileId == null || batchId == null)) { "账单入口无效。" }
                owner = o
                if (plans.isNotEmpty()) observe(o)
                if (home) localWatching = viewModelScope.launch {
                    try {
                        app.database.invalidationTracker.createFlow("pending_commands").collect {
                            val pending = withContext(Dispatchers.IO) {
                                app.checkLifeAccount(o)
                                val sql = """SELECT commandId, capability, state, createdAt, failureReason FROM pending_commands
                                    WHERE accountId=? AND subjectId=? AND capability IN (?,?,?)
                                    ORDER BY CASE WHEN state='committed' THEN 1 ELSE 0 END, createdAt DESC LIMIT 100"""
                                app.database.query(sql,arrayOf(o.accountId,o.subjectId,IMPORT_STAGE,IMPORT_FILE,IMPORT_RESOLVE)).use { c ->
                                    buildList { while (c.moveToNext()) add(c.getString(1) to journalSubmission(c.getString(0),c.getString(1),c.getString(2),c.getLong(3),c.getString(4))) }
                                }
                            }
                            if (owner == o) local = pending
                        }
                    }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { if (owner == o) error = "暂时无法读取本机导入队列。" }
                }
                when {
                    fileId != null -> file = importFileStatus(get(o,"/api/money/import-files/${importId(fileId)}"),fileId)
                    batchId != null -> { val b = getBatch(o,batchId); candidateId?.let(b::exact); batch = b }
                    else -> loadHistory(o,null)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { error = message(e) }
            finally { busy = false }
        }
    }
    suspend fun loadMonth(account: ProductSession, month: java.time.YearMonth): com.shadow.life.MoneyImportMonthSummary {
        val data = get(account, "/api/money/import-month?period=$month")
        return importMonthSummary(data, month)
    }
    suspend fun matchedEntry(account: ProductSession, id: String): JSONObject {
        require(owner == account) { "生活账号已变化。" }
        val target = DayRecordTarget("money", "money_entry", importId(id), null)
        val record = get(account, requireNotNull(target.path))
        val entry = record.getJSONObject("money_entry")
        require(record.getString("record_id") == entry.getString("record_id") && id in setOf(entry.getString("id"), entry.getString("record_id"))) {
            "已有流水与所选记录不符。"
        }
        return JSONObject(entry.toString()).apply {
            for (key in listOf("occurred_on", "occurred_at", "time_zone")) {
                if (isNull(key)) record.importText(key)?.let { put(key, it) }
            }
        }
    }

    private suspend fun loadHistory(o: ProductSession, next: String?) {
        val data = get(o,"/api/money/imports?limit=25"+(next?.let { "&cursor=${Uri.encode(it)}" } ?: ""))
        val items = data.children("items")
        items.forEach { importId(it.getString("id")) }
        history = ((if(next==null) emptyList() else history)+items).distinctBy { it.getString("id") }
        cursor = data.importText("next_cursor").also { check(it == null || it != next) }
    }
    fun more() { val o = owner ?: return; val next = cursor ?: return; launch(o) { loadHistory(o,next) } }
    fun sourceField(key: String, value: String) {
        if (plans.isNotEmpty() || busy) return
        source = JSONObject(source.toString()).put(key,value)
        saved["source"] = source.toString(); error = null
    }
    fun picked(uri: Uri) {
        val o = owner ?: return
        if (plans.isNotEmpty()) return
        launch(o) {
            val name = withContext(Dispatchers.IO) { importFileName(app,uri) }
            source = JSONObject(source.toString()).put("uri",uri.toString()).put("name",name).apply {
                when (name.substringAfterLast('.').lowercase()) {
                    "csv" -> put("format","csv"); "json" -> put("format","json")
                    "md","markdown" -> put("format","markdown"); else -> put("mode","file")
                }
            }; saved["source"] = source.toString()
        }
    }
    fun searchExpenses(q: String, more: Boolean = false) {
        val o = owner ?: return
        val next = if (more && q == expenseQuery) expenseCursor ?: return else null
        launch(o) {
            val data = get(o,LifeCollection.Money.path(q.trim(),next,expensesOnly=true))
            val page = LifeCollection.Money.page(data,q)
            expenses = ((if(next == null) emptyList() else expenses) + page.rows.filter { it.target?.kind == "money_entry" }).distinctBy { it.id }
            expenseCursor = page.next.also { check(it == null || it != next) }; expenseQuery = q
        }
    }
    private fun newPlan(cap: String) = JSONObject().put("cap",cap).put("cmd",journalCommandId(UUID.randomUUID().toString()))
    private suspend fun submit(o: ProductSession, commands: List<Pair<JSONObject,JournalCommand>>) {
        check(plans.isEmpty())
        changePlans(commands.map { it.first })
        try { for ((p,c) in commands) store.enqueue(o,p.getString("cmd"),c) }
        finally { observe(o) }
    }
    fun submitSource(password: String) {
        val o = owner ?: return
        if (!home || plans.isNotEmpty()) return
        launch(o) {
            val s = source
            val uri = requireNotNull(s.importText("uri")) { "请选择账单文件。" }.toUri()
            val name = requireNotNull(s.importText("name"))
            val options = importSourceOptions(name,s.optString("platform"),s.optString("account"),s.getString("zone"))
            val isFile = s.getString("mode") == "file"
            val bytes = withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                require(importFileName(app,uri) == name) { "所选文件已变化，请重新选择。" }
                app.contentResolver.openInputStream(uri)?.use { importBytes(it,if(isFile) IMPORT_MAX_BYTES else 3_600_004) } ?: error("请重新选择可读取的文件。")
            }
            val plan = newPlan(if (isFile) IMPORT_FILE else IMPORT_STAGE)
            val cmd = if (isFile) {
                val hash = withContext(Dispatchers.Default) { importHash(bytes) }
                val member = s.optString("member").trim()
                require(password.length <= 200 && member.length <= 500) { "压缩包密码或成员路径过长。" }
                val version = uploadImportAsset(app,o,bytes,hash)
                plan.put("sha",hash)
                options.put("asset_version_id",version)
                if (password.isNotEmpty()) options.put("password",password)
                if (member.isNotEmpty()) options.put("member",member)
                JournalCommand(IMPORT_FILE,options)
            } else {
                val format = s.getString("format").also { require(it in listOf("csv","json","markdown")) }
                val content = withContext(Dispatchers.Default) { importTextContent(bytes) }
                val input = options.put("format",format).put("content",content)
                require(input.toString().toByteArray().size < 1_400_000) { "文本太大，无法存入手机核对队列。请拆成多个文件分批核对。" }
                JournalCommand(IMPORT_STAGE,input)
            }
            submit(o,listOf(plan to cmd))
        }
    }
    fun decide(rows: Map<String,Int>, decision: String, edits: JSONObject, original: String?, remember: Boolean, reason: String) {
        val o = owner ?: return
        val b = batch ?: return
        if (plans.isNotEmpty() || rows.isEmpty()) return
        launch(o) {
            val current = getBatch(o,b.id)
            val origin = if (decision == "confirm" && original != null) {
                val record = get(o,"/api/life/records/${importId(original)}?sections=money")
                val entry = record.getJSONObject("money_entry")
                require(record.getString("state") == "confirmed" && entry.getString("entry_type") == "expense" && entry.getString("currency") == "CNY" &&
                    entry.getString("record_id") == record.getString("record_id") && original in setOf(entry.getString("id"),entry.getString("record_id"))) { "原支出已变更，请重新选择。" }
                importId(entry.getString("id"))
            } else null
            val cmds = rows.map { (id,rev) ->
                val row = current.exact(id)
                require(rows.size == 1 || decision == "ignore" || row.bulkConfirmable) { "有疑问、重复或退款的候选需逐笔核对。" }
                val plan = newPlan(IMPORT_RESOLVE).put("row",id).put("batch",b.id).put("rev",rev).put("decision",decision)
                plan to importDecision(row,rev,decision,edits,origin,remember,reason)
            }
            batch = current
            submit(o,cmds)
        }
    }
    private fun observe(o: ProductSession) {
        watching?.cancel()
        val snapshot = plans
        verified = false; opened = null; receipts = emptyMap()
        watching = viewModelScope.launch {
            try {
                val tracker = app.database.invalidationTracker.createFlow("pending_commands")
                LifeQueueReceipts.observe(snapshot.mapTo(mutableSetOf()) { it.getString("cmd") }, tracker).collect {
                    val rows = withContext(Dispatchers.IO) {
                        app.checkLifeAccount(o)
                        snapshot.associate { p ->
                            val id = p.getString("cmd")
                            val row = app.database.commands().command(id)
                            val status = row?.let {
                                check(it.accountId == o.accountId && it.subjectId == o.subjectId && it.capability == p.getString("cap"))
                                journalSubmission(it.commandId,it.capability,it.state,it.createdAt,it.failureReason)
                            }
                            val ack = row?.takeIf { status?.status == JournalStatus.COMMITTED }?.let { importAck(JSONObject(app.queue.receiptBody(it)),id,p) }
                            id to (status to ack)
                        }
                    }
                    if (o != owner || plans != snapshot) return@collect
                    receipts = rows.mapValues { it.value.first }
                    if (rows.values.all { it.second != null } && !verified) {
                        val acks = rows.values.map { requireNotNull(it.second) }
                        val first = acks.first()
                        when (first.cap) {
                            IMPORT_FILE -> importFileStatus(get(o,"/api/money/import-files/${first.id}"),first.id,snapshot.single().importText("sha"))
                            IMPORT_STAGE -> getBatch(o,first.id)
                            IMPORT_RESOLVE -> {
                                val b = getBatch(o,requireNotNull(first.batch))
                                acks.forEach { a -> val item = b.exact(a.id); check(a.batch == b.id && item.revision >= a.revision && item.status == a.status) }
                                batch = b
                            }
                        }
                        if (o == owner && plans == snapshot) { opened = first; verified = true; error = null }
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { error = message(e) }
        }
    }
    fun retry() {
        val o = owner ?: return
        launch(o) {
            val ids = plans.map { it.getString("cmd") }
            ids.forEach { id -> if (receipts[id]?.status in setOf(JournalStatus.QUEUED,JournalStatus.FAILED)) store.retry(o,id) }
            observe(o)
        }
    }
    fun clearResult() {
        if (busy || receipts.size != plans.size || receipts.values.any { it != null && it.status != JournalStatus.COMMITTED && !it.canCorrect && !it.conflict }) return
        watching?.cancel(); changePlans(emptyList()); resume()
    }
    fun openLocal(id: String, open: (ImportAck) -> Unit) {
        val o = owner ?: return
        launch(o) {
            val a = withContext(Dispatchers.IO) {
                val row = requireNotNull(app.database.commands().command(id))
                require(row.accountId == o.accountId && row.subjectId == o.subjectId && row.state == "committed")
                val plan = JSONObject().put("cap",row.capability)
                val receipt = JSONObject(app.queue.receiptBody(row))
                if (row.capability == IMPORT_RESOLVE) {
                    val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
                    plan.put("row",input.getString("candidate_id")).put("rev",input.getInt("expected_revision")).put("decision",input.getString("decision"))
                        .put("batch",receipt.getJSONObject("actual_values").getString("batch_id"))
                }
                importAck(receipt,id,plan).also { app.checkLifeAccount(o) }
            }
            open(a)
        }
    }
    fun findCandidate(id: String, open: (String) -> Unit) {
        val o = owner ?: return
        val b = batch ?: return
        launch(o) {
            if (b.rows.any { it.id == id }) { open(b.id); return@launch }
            var next: String? = null
            val seen = mutableSetOf<String>()
            do {
                val page = get(o,"/api/money/imports?limit=100" + (next?.let { "&cursor=" + Uri.encode(it) } ?: ""))
                for (item in page.children("items")) {
                    val candidateBatch = importId(item.getString("id"))
                    if (candidateBatch != b.id && getBatch(o,candidateBatch).rows.any { it.id == id }) { open(candidateBatch); return@launch }
                }
                next = page.importText("next_cursor")
                check(next == null || seen.add(next))
            } while (next != null)
            error("在当前账号的批次中没有找到关联候选。")
        }
    }
    fun retryLocal(id: String) { val o = owner ?: return; launch(o) { store.retry(o,id) } }
}
