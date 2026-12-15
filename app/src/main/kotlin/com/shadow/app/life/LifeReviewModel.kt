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
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal class LifeReviewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val life = app as ShadowApp
    private val queue = AndroidLifeJournalStore(app)
    val section = LifeReviewSection.valueOf(requireNotNull(saved.get<String>("section")))
    var id by mutableStateOf(saved.get<String>("record"))
        private set
    val zone = ZoneId.of(saved.get<String>("zone") ?: ZoneId.systemDefault().id).also { saved["zone"]=it.id }
    var date by mutableStateOf(LocalDate.parse(saved.get<String>("date") ?: LocalDate.now(zone).toString()))
        private set
    var days by mutableIntStateOf(saved.get<Int>("days") ?: 7)
        private set
    var owner by mutableStateOf<ProductSession?>(null)
        private set
    var page by mutableStateOf<ReviewPage?>(null)
        private set
    var edit by mutableStateOf(saved.get<String>("edit")?.let(ReviewEdit::valueOf))
        private set
    var draft by mutableStateOf(saved.get<String>("draft")?.let(::JSONObject))
        private set
    var receipt by mutableStateOf<JournalSubmission?>(null)
        private set
    var busy by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val frozen get() = saved.get<String>("envelope") != null
    val metric get() = saved.get<String>("metric")
    private var work: Job? = null
    private var observation: Job? = null
    private val command get() = requireNotNull(saved.get<String>("command"))
    var cursor by mutableStateOf(saved.get<String>("cursor"))
        private set
    var domain by mutableStateOf(saved.get<String>("domain"))
        private set
    var on by mutableStateOf(saved.get<String>("on"))
        private set
    var reused by mutableStateOf(false)
        private set

    fun filterReviews(key: String?, day: String?) {
        if (edit != null || key == domain && day == on) return
        domain = key
        on = day
        saved["domain"] = key
        saved["on"] = day
        paginate(null)
    }

    val draftChanged get() = draft?.let { it.toString() != saved.get<String>("initialDraft") } == true

    fun ownerChanged() {
        owner = null
        page = null
        receipt = null
        observation?.cancel()
        work?.cancel()
        reload()
    }

    fun reload() {
        if (edit != null && work?.isActive == true) return
        work?.cancel()
        error = null; busy = true
        work = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { queue.active() }
                val valid = session != null && session.accountId == saved.get<String>("owner") &&
                    session.subjectId == saved.get<String>("subject") && session.generation == saved.get<Long>("generation")
                if (!valid) {
                    observation?.cancel(); owner = null; page = null; receipt = null
                    error("生活账号已切换，请从当前账号重新打开。")
                }
                checkNotNull(session)
                owner = session
                if (edit != null && observation?.isActive != true) observe(session)
                else if (edit != null) busy = false else {
                    page = archivePage(session); busy = false
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (!isActive) return@launch
                if (!e.isTemporaryLifeReadFailure()) {
                    page = null
                    // A missing week has no editable record, but adjacent weeks remain accessible.
                    if (section != LifeReviewSection.Weekly || (e as? LifeHttpFailure)?.status != 404) owner = null
                    receipt = null
                    observation?.cancel()
                }
                fail(e)
            }
        }
    }
    private suspend fun archivePage(session: ProductSession) = LifeReviewStore(life,session).page(section,date,zone,cursor,id,days,metric,saved.get<String>("unit"),domain,on)
    private fun fail(e: Exception) { error = e.localizedMessage ?: "操作未完成，请重试。"; busy = false }
    fun selectDay(day: LocalDate) {
        if (edit != null || date == day) return
        if (section == LifeReviewSection.Wellness) return window(day, com.shadow.app.shiftTrendDays(days, date, day))
        date = day
        saved["date"] = day.toString()
        paginate(null)
    }
    fun window(day: LocalDate, n: Int) {
        if (edit != null || (n == days && day == date)) return
        date = day
        saved["date"] = day.toString()
        days = n
        saved["days"] = n
        paginate(null)
    }
    fun paginate(next: String?) {
        if (edit != null) return
        // Rows (including editable IDs and revisions) belong only to the previous query.
        page = null
        cursor=next; saved["cursor"]=next; reload()
    }
    val paginated get() = cursor != null

    fun begin(mode: ReviewEdit, base: JSONObject? = null) {
        if (busy || edit != null || owner == null || page == null) return
        reused = false
        edit = mode; saved["edit"]=mode.name
        val value = reviewDraft(mode,base,date,zone)
        draft = value; saved["draft"]=value.toString(); saved["initialDraft"] = draft.toString()
        saved["command"] = journalCommandId(UUID.randomUUID().toString())
        observe(requireNotNull(owner))
    }
    fun change(block: (JSONObject) -> Unit) {
        if (busy || receipt != null || frozen) return
        runCatching {
            val after = JSONObject(requireNotNull(draft).toString()).also(block)
            draft = after; saved["draft"]=after.toString(); error = null
        }.onFailure { error = it.localizedMessage }
    }
    private fun observe(session: ProductSession) {
        observation?.cancel(); busy=true
        observation = viewModelScope.launch {
            queue.submission(session,command).catch { fail(IllegalStateException("读取本机回执失败，请重新打开。")) }.collect {
                receipt=it; busy=false
            }
        }
    }
    fun save() {
        val mode=edit ?: return
        val current=owner ?: return
        if (busy || receipt != null) return
        val payload=try {
            val original=saved.get<String>("envelope")?.let(::JSONObject)
            if (original != null) JournalCommand(mode.capability,original.getJSONObject("input")) else
                reviewCommand(mode,requireNotNull(draft))
        } catch (e: Exception) { fail(e); return }
        busy=true; error=null
        work=viewModelScope.launch {
            try {
                if (!frozen && mode == ReviewEdit.Review && !payload.input.has("review_id")) {
                    val existing = try {
                        LifeReviewStore(life,current).match(payload.input, ReviewPeriod(payload.input))
                    } catch (e: Exception) {
                        if (!e.isTemporaryLifeReadFailure()) throw e
                        null // Keep the existing offline queue path when the lookup is unavailable.
                    }
                    if (existing != null) {
                        id = reviewId(existing.getString("id"))
                        saved["record"] = id
                        cursor = null
                        saved.remove<String>("cursor")
                        reused = true
                        showConfirmed(ReviewPage(listOf(existing)))
                        return@launch
                    }
                }
                if (!frozen) saved["envelope"] = payload.envelope(command).toString()
                queue.enqueue(current,command,payload)
                observe(current)
            }
            catch (cancel: CancellationException) { throw cancel } catch (e: Exception) { fail(e) }
        }
    }
    fun retry() {
        val session=owner ?: return
        if (busy) return
        busy=true
        work=viewModelScope.launch { try { queue.retry(session,command); observe(session) }
            catch (cancel: CancellationException) { throw cancel } catch (e: Exception) { fail(e) } }
    }
    private fun resetEditor() {
        observation?.cancel()
        edit=null; draft=null; receipt=null
        listOf("draft","initialDraft","envelope","command","edit").forEach { saved.remove<String>(it) }
    }
    private fun showConfirmed(result: ReviewPage) {
        resetEditor()
        page = result
        error = null
        busy = false
    }
    fun discard() {
        resetEditor()
        reload()
    }
    fun openSaved() {
        val session=owner ?: return
        val mode=edit ?: return
        if (busy || receipt?.status != JournalStatus.COMMITTED) return
        busy=true; error=null
        work=viewModelScope.launch {
            try {
                val input=JSONObject(requireNotNull(saved.get<String>("envelope"))).getJSONObject("input")
                val commit=withContext(Dispatchers.IO) {
                    life.checkLifeAccount(session)
                    val row=requireNotNull(life.database.commands().command(command))
                    check(row.state=="committed" && row.accountId==session.accountId && row.subjectId==session.subjectId && row.capability==mode.capability)
                    reviewCommit(mode,command,input,JSONObject(life.queue.receiptBody(row)))
                }
                val store=LifeReviewStore(life,session)
                val newDate=when(mode) {
                    ReviewEdit.Rest -> LocalDate.parse(input.getString("occurred_on"))
                    ReviewEdit.Week -> LocalDate.parse(input.getString("valid_from"))
                    ReviewEdit.Morning -> LocalDate.parse(input.getString("wake_date"))
                    ReviewEdit.Occurrence -> input.reviewText("occurred_on")?.let { maxOf(date,LocalDate.parse(it)) } ?: date
                    else -> date
                }
                val newId=when(mode) { ReviewEdit.Morning,ReviewEdit.Week,ReviewEdit.Rest -> null; ReviewEdit.Occurrence -> commit.parent; else -> commit.id }
                var position: String? = null
                val visited=mutableSetOf<String>()
                var checked: ReviewPage
                while (true) {
                    checked=store.page(section,newDate,zone,position,newId,days)
                    if(mode==ReviewEdit.Rest){
                        check(checked.rows.any{it.getString("date")==newDate.toString() && it.optInt("rest_revision")>=commit.revision}) { "休息标记已保存，暂未读到对应修订。" }
                        break
                    }
                    val candidates=when(mode) {
                        ReviewEdit.Occurrence -> checked.rows.single().reviewRows("history")
                        ReviewEdit.Morning -> checked.rows.filter { it.getString("wake_date")==newDate.toString() }.mapNotNull { it.optJSONObject("checkin") }
                        else -> checked.rows
                    }
                    if (candidates.any { it.getString("id")==commit.id && it.getInt("revision")>=commit.revision }) break
                    position=checked.next
                    check(mode==ReviewEdit.Occurrence && position!=null && visited.add(position)) { "记录已保存，暂未读到对应修订，可重试回读。" }
                }
                life.checkLifeAccount(session)
                id=newId; saved["record"]=newId
                date=newDate; saved["date"]=newDate.toString()
                cursor=position; saved["cursor"]=position
                showConfirmed(checked)
            } catch (cancel: CancellationException) { throw cancel } catch (e: Exception) { fail(e) }
        }
    }
}
