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
import org.json.JSONObject
import java.util.UUID

internal class ReservationModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ShadowApp
    private val store = AndroidLifeJournalStore(app)
    private val tripId = saved.get<String>("trip").orEmpty()
    private val initialId: String? = saved["reservation"]
    private var command = saved.get<String>("command") ?: nextId()
    private var loadJob: Job? = null
    private var statusJob: Job? = null
    private var verification: Job? = null
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var record by mutableStateOf<ReservationRecord?>(null)
        private set
    var draft by mutableStateOf(saved.get<String>("draft")?.let(::JSONObject))
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var verified by mutableStateOf(false)
        private set
    private fun nextId() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }
    private fun rememberDraft(value: JSONObject) { draft = value; saved["draft"] = value.toString(); error = null }
    fun change(key: String, value: Any) { draft?.let { rememberDraft(JSONObject(it.toString()).put(key,value)) } }
    private suspend fun read(account: ProductSession,id: String?): ReservationRecord {
        id?.let(::mealIdValue)
        return readLifeApi(app,account,"/api/travel/trips/${mealIdValue(tripId)}") { ReservationRecord.read(tripId,id,it.readLifeJson(),account.subjectId) }
    }

    fun resume() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val account = withContext(Dispatchers.IO) { store.active() }
                if (account == null || account.accountId != saved.get<String>("owner") || account.subjectId != saved.get<String>("subject") ||
                    account.generation != saved.get<Long>("generation")) {
                    statusJob?.cancel()
                    verification?.cancel()
                    owner = null; record = null; receipt = null; verified = false; ready = false
                    error("生活账号已切换，请从当前账号重新打开。")
                }
                owner = account
                val base = saved.get<String>("base")
                if (draft != null && base != null) {
                    if (record == null) record = ReservationRecord.restore(base)
                    if (receipt?.status == JournalStatus.COMMITTED) {
                        if (!verified && error == null) verifyCommitted()
                    } else if (statusJob?.isActive != true && !busy) observe(account)
                } else {
                    error = null
                    val data = read(account,initialId)
                    record = data
                    if (data.row == null && data.canEdit) edit(false) else ready = true
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = displayError(failure) }
        }
    }

    val draftChanged: Boolean
        get() = draft?.toString()?.let { it != (saved.get<String>("initialDraft") ?: record?.form()?.toString()) } == true

    fun closeEditor() {
        if (busy || receipt != null) return
        statusJob?.cancel()
        draft = null; ready = true; error = null
        saved.remove<String>("draft")
        saved.remove<String>("initialDraft")
        saved.remove<String>("base")
    }

    fun edit(cancelled: Boolean) {
        val account = owner ?: return
        val current = record ?: return
        if (!current.canEdit) return
        saved["base"] = current.json().toString()
        val value = current.form()
        saved["initialDraft"] = value.toString()
        if (cancelled) value.put("state","cancelled")
        rememberDraft(value)
        command = nextId()
        verified = false
        observe(account)
    }

    private fun observe(account: ProductSession) {
        statusJob?.cancel()
        ready = false
        receipt = null
        statusJob = viewModelScope.launch {
            store.submission(account,command).catch { ready = false; error = "无法读取本机同步记录。" }.collect { row ->
                receipt = row
                ready = true
                if (row?.status == JournalStatus.COMMITTED && !verified) verifyCommitted()
            }
        }
    }
    fun save() {
        val current = record ?: return
        val account = owner ?: return
        if (!ready || busy || receipt != null) return
        val payload = try {
            val candidate = requireNotNull(draft)
            val proposed = current.command(candidate)
            require(current.row == null || proposed.input.toString() != current.command(current.form()).input.toString()) { "预订内容没有变化。" }
            proposed
        } catch (invalid: Exception) { error = (invalid as? IllegalArgumentException)?.message ?: "请核对预订信息。"; return }
        busy = true
        error = null
        viewModelScope.launch {
            try { store.enqueue(account,command,payload); if (account == owner) observe(account) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = "未能存入本机，请重试。" }
            finally { busy = false }
        }
    }
    fun retry() {
        val account = owner ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { store.retry(account,command); error = null } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = "暂时无法重新同步。" } finally { busy = false }
        }
    }
    fun verifyCommitted() {
        val account = owner ?: return
        if (verification?.isActive == true) return
        val idempotencyKey = command
        verification = viewModelScope.launch {
            try {
                error = null
                val base = ReservationRecord.restore(requireNotNull(saved.get<String>("base")))
                val expectedCapability = if (base.row == null) "travel.add_reservation" else "travel.correct_reservation"
                val verifiedResource = withContext(Dispatchers.IO) {
                    app.checkLifeAccount(account)
                    val row = app.database.commands().command(idempotencyKey)
                    check(row != null && row.accountId == account.accountId && row.subjectId == account.subjectId &&
                        row.state == "committed" && row.capability == expectedCapability)
                    val data = JSONObject(app.queue.receiptBody(row))
                    check(data.getString("command_id") == idempotencyKey && data.getString("status") == "committed" &&
                        data.getString("capability") == expectedCapability)
                    val resource = data.getJSONArray("resources").mealRows().single { it.optString("type") == "reservation" }
                    val resourceId = resource.getString("id")
                    val resourceRevision = resource.getInt("revision")
                    check(data.getJSONObject("actual_values").getString("reservation_id") == resourceId && resourceRevision > 0)
                    resourceId to resourceRevision
                }
                val (id, revision) = verifiedResource
                check(base.row == null || (base.row.getString("id") == id && revision > base.row.getInt("revision")))
                val confirmed = read(account,id)
                check(confirmed.row != null && confirmed.row.getInt("revision") >= revision) { "最新预订版本暂未可见，请重新读取。" }
                if (owner.matchesInboxOwner(account) && command == idempotencyKey) {
                    record = confirmed
                    verified = true
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = displayError(failure) }
        }
    }
    fun reloadForEdit() {
        val account = owner ?: return
        val selected = record?.row?.getString("id") ?: initialId
        ready = false
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val latest = read(account,selected)
                record = latest
                ready = true
                if (latest.canEdit) {
                    edit(false)
                } else {
                    statusJob?.cancel()
                    saved.remove<String>("draft")
                    saved.remove<String>("initialDraft")
                    saved.remove<String>("base")
                    draft = null
                    receipt = null
                }
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { ready = true; error = displayError(failure) }
        }
    }
    private fun displayError(failure: Exception) = (failure as? IllegalStateException)?.message ?: "暂时无法读取预订。"
}
