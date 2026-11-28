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
import java.util.UUID

internal class LifeMoneyCorrectionModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private val requested = saved.get<String>("record").orEmpty()
    private var command = saved.get<String>("command") ?: newCommand()
    private var session: ProductSession? = null
    private var operation: Job? = null
    private var observation: Job? = null
    var original by mutableStateOf<MoneyCorrectionRecord?>(null)
        private set
    var fields by mutableStateOf<Map<String,String>>(emptyMap())
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var latest by mutableStateOf<MoneyCorrectionRecord?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var reloaded by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    private fun newCommand() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }

    private suspend fun read(owner: ProductSession): JSONObject {
        val path = requireNotNull(DayRecordTarget("money","money_entry",requested,null).path) { "账目链接无效。" }
        return readLifeApi(life, owner, path) { input ->
            val response = input.readLifeJson()
            // The complete response can include unrelated travel and refund titles. Keep only the edit facts.
            val base = JSONObject()
            for (key in listOf("kind","state","record_id","revision","money_entry")) if (response.has(key)) base.put(key,response.get(key))
            val related = response.optJSONArray("related_records")
            val links = org.json.JSONArray()
            if (related != null) for (i in 0 until related.length()) {
                val row = related.getJSONObject(i)
                if (row.optString("domain") == "money" && row.optString("kind") == "money_entry") {
                    links.put(JSONObject().put("domain","money").put("kind","money_entry"))
                    break
                }
            }
            base.put("related_records",links)
        }
    }

    fun foreground() {
        operation?.cancel()
        observation?.cancel()
        session = null
        original = null
        latest = null
        receipt = null
        fields = emptyMap()
        ready = false
        error = null
        reloaded = null
        busy = true
        operation = viewModelScope.launch {
            try {
                val owner = withContext(Dispatchers.IO) { store.active() }
                check(owner != null && owner.accountId == saved.get<String>("owner") && owner.subjectId == saved.get<String>("subject") &&
                    owner.generation == saved.get<Long>("generation")) { "生活账号已切换，请从当前账本重新打开。" }
                session = owner
                val existing = saved.get<String>("base")
                val json = if (existing == null) read(owner) else JSONObject(existing)
                val record = MoneyCorrectionRecord.read(json, requested)
                val stored = saved.get<Bundle>("fields")
                fields = if (stored == null) record.fields else record.fields + stored.keySet().associateWith { stored.getString(it).orEmpty() }
                saved["base"] = json.toString()
                original = record
                observe(owner)
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { error = describe(e) }
            finally { busy = false }
        }
    }

    private fun describe(e: Exception): String = when(e) {
        is IllegalArgumentException, is IllegalStateException -> e.message ?: "暂时无法核对账目。"
        else -> "暂时无法读取完整账目，请重试。"
    }

    private fun observe(owner: ProductSession) {
        observation?.cancel()
        val id = command
        receipt = null
        ready = false
        observation = viewModelScope.launch {
            store.submission(owner,id).catch {
                ready = false
                original = null
                latest = null
                error = "无法核对当前账号与本机提交状态，请重新读取。"
            }.collect { row ->
                if (session == owner && command == id) {
                    receipt = row
                    ready = true
                    if (row?.status == JournalStatus.COMMITTED && latest == null) verify(owner, id)
                }
            }
        }
    }

    private suspend fun verify(owner: ProductSession, id: String) {
        val base = original ?: return
        try {
            val version = withContext(Dispatchers.IO) {
                life.checkLifeAccount(owner)
                val row = requireNotNull(life.database.commands().command(id))
                check(row.accountId == owner.accountId && row.subjectId == owner.subjectId && row.capability == MONEY_CORRECTION && row.state == "committed")
                base.confirmedRevision(JSONObject(life.queue.receiptBody(row)),id)
            }
            val result = MoneyCorrectionRecord.read(read(owner),requested)
            check(result.recordId == base.recordId && result.entryId == base.entryId && result.revision >= version.first &&
                result.entryRevision >= version.second) { "服务端已确认，最新的账目版本暂未可见。" }
            if (session == owner && command == id) { latest = result; error = null }
        } catch (cancel: CancellationException) { throw cancel }
        catch (e: Exception) { if (session == owner && command == id) error = describe(e) }
    }

    private fun operate(action: suspend (ProductSession) -> Unit) {
        val owner = session ?: return
        if (busy || !ready) return
        busy = true
        error = null
        operation = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { life.checkLifeAccount(owner) }
                action(owner)
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (session == owner) {
                    if (!withContext(Dispatchers.IO) { runCatching { life.checkLifeAccount(owner) }.isSuccess }) {
                        session = null; original = null; latest = null; fields = emptyMap(); receipt = null; ready = false
                    }
                    error = describe(e)
                }
            } finally { busy = false }
        }
    }

    fun field(key: String, value: String) {
        if (!ready || busy || receipt != null || key !in fields) return
        fields = fields + (key to value)
        if (key == "date") fields = fields + ("move_time" to "")
        saved["fields"] = Bundle().apply { for ((name, text) in fields) putString(name, text) }
        error = null
    }

    fun save() {
        val base = original ?: return
        if (receipt != null) return
        operate { owner ->
            val change = base.correct(fields)
            store.enqueue(owner,command,change)
            observe(owner)
        }
    }

    fun retry() {
        val status = receipt ?: return foreground()
        operate { owner ->
            if (status.status == JournalStatus.COMMITTED) verify(owner,command)
            else store.retry(owner,command)
        }
    }

    fun revise() {
        val status = receipt ?: return
        if (!status.canCorrect && !status.conflict) return
        operate { owner ->
            if (status.conflict) {
                val json = read(owner)
                val current = MoneyCorrectionRecord.read(json,requested)
                val before = requireNotNull(original)
                check(current.recordId == before.recordId && current.entryId == before.entryId)
                saved["base"] = json.toString()
                original = current
                fields = current.fields
                saved.remove<Bundle>("fields")
                reloaded = if (before.revision != current.revision)
                    "已载入第 ${current.revision} 版，请按最新交易信息填写。" else
                    "账目版本没有变化。请核对退款余额、关联分摊、汇率及银行结算日期后再填写。"
            }
            command = newCommand()
            observe(owner)
        }
    }
}
