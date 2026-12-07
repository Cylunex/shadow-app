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
    var foreignFare by mutableStateOf(false)
        private set
    var canVoid by mutableStateOf(false)
        private set
    val voiding get() = draft?.has("voidReason") == true
    private fun nextId() = journalCommandId(UUID.randomUUID().toString()).also { saved["command"] = it }
    private fun rememberDraft(value: JSONObject) { draft = value; saved["draft"] = value.toString(); error = null }
    fun change(key: String, value: Any) { draft?.let { rememberDraft(JSONObject(it.toString()).put(key,value)) } }
    private suspend fun read(account: ProductSession,id: String?, absent: String? = null): ReservationRecord {
        id?.let(::mealIdValue)
        return readLifeApi(app,account,"/api/travel/trips/${mealIdValue(tripId)}") {
            val data = it.readLifeJson()
            if (absent != null) check(data.getJSONArray("reservations").mealRows().none { row -> row.getString("id") == absent }) {
                "旅程仍显示此预订，请重新读取。"
            }
            ReservationRecord.read(tripId,id,data,account.subjectId)
        }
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
                    owner = null; record = null; receipt = null; verified = false; ready = false; canVoid = false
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
                if (initialId == null) {
                    foreignFare = try {
                        readLifeApi(app, account, "/api/capabilities/travel.add_reservation") { reservationSupportsForeignFare(it.readLifeJson()) }
                    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
                }
                record?.let { checkVoidCapability(account, it) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = displayError(failure) }
        }
    }

    private suspend fun checkVoidCapability(account: ProductSession, reservation: ReservationRecord) {
        val supported = reservation.row != null && reservation.canEdit && try {
            readLifeApi(app, account, "/api/capabilities/$VOID_RESERVATION") {
                it.readLifeJson().optString("name") == VOID_RESERVATION
            }
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
        if (owner.matchesInboxOwner(account) && record === reservation) canVoid = supported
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

    fun edit(cancelled: Boolean, forVoid: Boolean = false) {
        val account = owner ?: return
        val current = record ?: return
        if (!current.canEdit || forVoid && (current.row == null || !canVoid)) return
        saved["base"] = current.json().toString()
        val value = if (forVoid) JSONObject().put("voidReason","") else current.form()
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
            if (voiding) current.voidCommand(candidate.getString("voidReason")) else {
                val proposed = current.command(candidate)
                require(current.row == null || proposed.input.toString() != current.command(current.form()).input.toString()) { "预订内容没有变化。" }
                proposed
            }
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
                val wasVoid = voiding
                val expectedCapability = when {
                    wasVoid -> VOID_RESERVATION
                    base.row == null -> "travel.add_reservation"
                    else -> "travel.correct_reservation"
                }
                val data = store.committedReceipt(account, idempotencyKey, expectedCapability)
                val resource = data.getJSONArray("resources").mealRows().single { it.optString("type") == "reservation" }
                val id = resource.getString("id")
                val revision = resource.getInt("revision")
                val actual = data.getJSONObject("actual_values")
                check(actual.getString("reservation_id") == id && revision > 0)
                check(base.row == null || (base.row.getString("id") == id && revision > base.row.getInt("revision")))
                val confirmed = if (wasVoid) {
                    check(actual.getString("state") == "voided" && actual.getInt("revision") == revision)
                    read(account, null, absent = id)
                } else read(account,id).also {
                    check(it.row != null && it.row.getInt("revision") >= revision) { "最新预订版本暂未可见，请重新读取。" }
                }
                if (owner.matchesInboxOwner(account) && command == idempotencyKey) {
                    if (!wasVoid) record = confirmed
                    verified = true
                    if (!wasVoid) checkVoidCapability(account, confirmed)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = displayError(failure) }
        }
    }
    fun reloadForEdit() {
        val account = owner ?: return
        val selected = record?.row?.getString("id") ?: initialId
        val forVoid = voiding
        ready = false
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val latest = read(account,selected)
                record = latest
                ready = true
                if (latest.canEdit) {
                    edit(false, forVoid = forVoid)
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
