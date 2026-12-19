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
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

internal class FinanceModel(application:Application,private val saved:SavedStateHandle):AndroidViewModel(application){
    private val app=application as ShadowApp
    private val queue=AndroidLifeJournalStore(app)
    val section=LifeFinanceSection.valueOf(requireNotNull(saved.get<String>("section")))
    val zone=ZoneId.of(saved.get<String>("zone")?:ZoneId.systemDefault().id).also {saved["zone"]=it.id}
    var id by mutableStateOf(saved.get<String>("id"));private set
    var period by mutableStateOf(YearMonth.from(LocalDate.parse(saved.get<String>("date")?:LocalDate.now(zone).toString())));private set
    var owner by mutableStateOf<ProductSession?>(null);private set
    var busy by mutableStateOf(true);private set
    var error by mutableStateOf<String?>(null);private set
    var page by mutableStateOf<FinancePage?>(null);private set
    var receipt by mutableStateOf<JournalSubmission?>(null);private set
    var edit by mutableStateOf(saved.get<String>("edit")?.let(FinanceEdit::valueOf));private set
    var draft by mutableStateOf(saved.get<String>("draft")?.let(::JSONObject));private set
    var query by mutableStateOf((saved.get<String>("query")?:saved.get<String>("parent").takeIf{section==LifeFinanceSection.Prices}).orEmpty());private set
    var exactProduct by mutableStateOf(saved.get<Boolean>("exactProduct") ?: false)
        private set
    var category by mutableStateOf(saved.get<String>("category"));private set
    var stats by mutableStateOf(FinanceStatsOptions(saved.get<Int>("months")?:3,saved.get<String>("scene").orEmpty(),
        saved.get<String>("merchantRank")?:"orders",saved.get<String>("itemRank")?:"purchased_orders",
        saved.get<String>("statsCurrency") ?: "CNY"));private set
    fun stats(value:FinanceStatsOptions){
        if (stats == value) return
        stats=value;saved["months"]=value.months;saved["scene"]=value.scene;saved["merchantRank"]=value.merchants;saved["itemRank"]=value.items
        saved["statsCurrency"] = value.currency
        page = null
        more(null)
    }
    var ledgerCurrency by mutableStateOf(saved.get<String>("ledgerCurrency"))
        private set
    var ledgerDaily by mutableStateOf(saved.get<Boolean>("ledgerDaily") ?: false)
        private set
    fun selectLedgerCurrency(code: String) {
        ledgerCurrency = code
        saved["ledgerCurrency"] = code
    }
    fun selectLedgerDaily(value: Boolean) {
        ledgerDaily = value
        saved["ledgerDaily"] = value
    }

    var wishScope by mutableStateOf(saved.get<String>("wishScope") ?: "all")
        private set
    var wishState by mutableStateOf(saved.get<String>("wishState").orEmpty())
        private set
    fun filterWishes(scope:String=wishScope,state:String=wishState) {
        if(scope==wishScope && state==wishState)return
        wishScope=scope;wishState=state
        saved["wishScope"]=scope;saved["wishState"]=state
        page=null
        more(null)
    }

    var supplyView by mutableStateOf(SupplyView.valueOf(saved.get<String>("supplyView") ?: SupplyView.Open.name))
        private set
    fun filterSupplies(value: SupplyView) {
        if (supplyView == value) return
        supplyView = value
        saved["supplyView"] = value.name
        page = null
        more(null)
    }
    var cardView by mutableStateOf(CardView.valueOf(saved.get<String>("cardView") ?: CardView.All.name))
        private set
    fun filterCards(view: CardView) {
        if (cardView == view) return
        cardView = view
        saved["cardView"] = view.name
        page = null
        more(null)
    }

    var comparableOnly by mutableStateOf(saved.get<Boolean>("comparableOnly") ?: false)
        private set
    fun showComparable(only: Boolean) {
        if (comparableOnly == only) return
        comparableOnly = only
        saved["comparableOnly"] = only
        page = null
        more(null)
    }
    val locked get()=saved.get<String>("envelope")!=null
    val previous get()=saved.get<String>("cursor")!=null
    private val command get()=requireNotNull(saved.get<String>("command"))
    private var work: Job?=null
    private var observation:Job?=null
    private fun fail(e:Exception){error=e.message?:"请检查连接后重试。";busy=false}

    val draftChanged get() = draft?.let { it.toString() != saved.get<String>("initialDraft") } == true

    fun reload(){
        if (edit != null && work?.isActive == true) return
        work?.cancel();error=null;busy=true
        work=viewModelScope.launch { try {
            val session=withContext(Dispatchers.IO){queue.active()}
            val valid = session!=null&&session.accountId==saved.get<String>("owner")&&session.subjectId==saved.get<String>("subject")&&session.generation==saved.get<Long>("generation")
            if (!valid) {
                observation?.cancel(); owner = null; page = null; receipt = null
                error("生活账号已切换，请从当前账号重新打开账本。")
            }
            checkNotNull(session)
            owner=session
            if(edit!=null && observation?.isActive != true)observe(session)
            else if(edit!=null)busy=false else{
                val data=FinanceStore(app,session).read(section,period,zone,id,query,saved.get<String>("cursor"),saved.get<String>("before"),saved.get<String>("parent"),category,stats,comparableOnly,exactProduct,cardView,supplyView,wishScope,wishState)
                page=data
                if(id!=null)data.period?.let{period=it;saved["date"]=it.atDay(1).toString()}
                busy=false
            }
        } catch(c:CancellationException){throw c}catch(e:Exception){fail(e)} }
    }
    fun month(n:YearMonth) {
        if (period == n) return
        period = n
        saved["date"] = n.atDay(1).toString()
        page = null
        more(null)
    }
    fun search(text:String,newCategory:String?=category) {
        val term = text.trim()
        if (term != query || newCategory != category || exactProduct) page = null
        exactProduct = false
        saved["exactProduct"] = false
        query = term
        saved["query"] = query
        category = newCategory
        saved["category"] = category
        more(null)
    }
    fun more(cursor:String?,day:String?=null) {
        if (cursor != saved.get<String>("cursor") || day != saved.get<String>("before")) page = null
        saved["cursor"] = cursor
        saved["before"] = day
        reload()
    }
    suspend fun recurringSuggestions(month: YearMonth): JSONObject {
        check(section == LifeFinanceSection.Recurring && month == period)
        return FinanceStore(app,requireNotNull(owner)).recurringSuggestions(month)
    }
    fun start(mode:FinanceEdit,record:JSONObject?=null,use:JSONObject?=null,suggestion:JSONObject?=null,openToday:Boolean=false,markPurchased:Boolean=false){
        if(busy||edit!=null||owner==null)return
        if (mode == FinanceEdit.Budget && record != null && !writableBudget(record)) return
        val today=LocalDate.now(zone)
        val date=when(mode){
            FinanceEdit.Supply,FinanceEdit.Use -> LocalDate.now(record?.reviewText("time_zone")?.let(ZoneId::of) ?: zone)
            else -> if(YearMonth.from(today)==period)today else period.atDay(1)
        }
        val data=if(openToday){
            if(mode!=FinanceEdit.Supply || record==null)return
            supplyOpeningDraft(record) ?: return
        }else financeDraft(mode,period,date,zone,record,use)
        if (mode == FinanceEdit.Wish && markPurchased) data.put("state","purchased")
        if (mode == FinanceEdit.Recurring && record == null && suggestion != null) fillRecurringSuggestion(data,suggestion)
        if(mode==FinanceEdit.Occurrence)page?.body?.reviewRows("recurring_plans")?.firstOrNull {it.getString("id")==record?.getString("plan_id")}?.let{data.put("time_zone",it.getString("time_zone"))}
        edit=mode;saved["edit"]=mode.name;draft=data;saved["draft"]=data.toString(); saved["initialDraft"] = draft.toString();saved["command"]=journalCommandId(UUID.randomUUID().toString())
        if(openToday)save() else observe(requireNotNull(owner))
    }
    fun change(key:String,value:Any?){
        if(busy||locked||receipt!=null)return
        if (edit == FinanceEdit.Budget && key == "currency") return
        draft=JSONObject(requireNotNull(draft).toString()).apply {
            if (edit==FinanceEdit.Wish && key=="state" && value!="purchased") {
                remove("linked_record_id");remove("recordTitle")
            }
            if (edit == FinanceEdit.Spec && key == "price_basis" && value == "paid") put("discount","0")
            if (edit == FinanceEdit.Recurring && !has("id") && key in setOf("cadence","next_due_on") && value != opt(key)) {
                remove("anchor_on")
                if (key == "cadence" && value !in setOf("monthly","yearly")) remove("missing_date_policy")
            }
            if (edit==FinanceEdit.Supply && key=="usage_state" && value=="pending") {
                put("match_mode","none");remove("match_value");put("reminder_enabled",false)
            }
            if(value==null)remove(key) else put(key,value)
        }
        saved["draft"]=draft.toString();error=null
    }
    private fun observe(session:ProductSession){
        observation?.cancel();busy=true
        observation=viewModelScope.launch{queue.submission(session,command).catch{fail(IllegalStateException("暂时无法读取本机回执。"))}
            .collect { status ->
                receipt = status
                val data = draft
                if (status == null && edit == FinanceEdit.Budget && data != null && data.has("id") && data.isNull("currency")) {
                    // A pre-upgrade draft stored the amount and revision, but not the original currency.
                    try {
                        val record = FinanceStore(app, session).read(LifeFinanceSection.Budgets, period, zone, data.getString("id")).rows.single()
                        val restored = JSONObject(data.toString()).put("currency", record.getString("currency"))
                        draft = restored
                        saved["draft"] = restored.toString()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: Exception) {
                        fail(e)
                        return@collect
                    }
                }
                busy = false
            }}
    }
    fun save(){
        val current=owner?:return;val mode=edit?:return
        if(busy||receipt!=null)return
        if (mode == FinanceEdit.Budget && !writableBudget(requireNotNull(draft))) {
            error = "只能修改已确认以人民币计价的预算。"
            return
        }
        val payload=try{saved.get<String>("envelope")?.let{JournalCommand(mode.capability,JSONObject(it).getJSONObject("input"))}
            ?:financeCommand(mode,requireNotNull(draft)).also{saved["envelope"]=it.envelope(command).toString()}}
            catch(e:Exception){fail(e);return}
        busy=true;error=null
        work=viewModelScope.launch{try{queue.enqueue(current,command,payload);observe(current)}
            catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}}
    }
    fun discard(){observation?.cancel();listOf("edit","draft","command","envelope").forEach{saved.remove<String>(it)};edit=null;draft=null;receipt=null;reload()}
    fun retry(){val current=owner?:return;if(busy)return;busy=true
        work=viewModelScope.launch{try{queue.retry(current,command);observe(current)}catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}}}
    fun verify(){
        val current=owner?:return;val mode=edit?:return;if(busy||receipt?.status!=JournalStatus.COMMITTED)return
        busy=true;error=null
        work=viewModelScope.launch{try{
            val (target,revision)=withContext(Dispatchers.IO){
                app.checkLifeAccount(current)
                val row=requireNotNull(app.database.commands().command(command))
                check(row.accountId==current.accountId&&row.subjectId==current.subjectId&&row.state=="committed"&&row.capability==mode.capability)
                financeReceipt(mode,command,requireNotNull(draft),JSONObject(app.queue.receiptBody(row)))
            }
            val result=FinanceStore(app,current).read(section,period,zone,target)
            if(mode==FinanceEdit.Allocation||mode==FinanceEdit.Settlement) foreignReadback(mode,requireNotNull(draft),result.rows.single(),revision)
            else check(result.rows.single().getInt("revision")>=revision){"已保存，暂未读到对应修订。"}
            id=target;saved["id"]=target;saved.remove<String>("cursor");saved.remove<String>("before")
            page = result
            discard()
        }catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}}
    }
}
