package com.shadow.app.life

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

internal class VoidModel(application:Application,private val saved:SavedStateHandle):AndroidViewModel(application){
    private val app=application as ShadowApp
    private val queue=AndroidLifeJournalStore(app)
    val kind=VoidKind.valueOf(requireNotNull(saved.get<String>("kind")))
    val requested=reviewId(requireNotNull(saved.get<String>("id")))
    private var command=saved.get<String>("cmd")?:newId()
    private fun newId()=journalCommandId(UUID.randomUUID().toString()).also{saved["cmd"]=it}
    var ready by mutableStateOf(false);private set
    var owner by mutableStateOf<ProductSession?>(null);private set
    var base by mutableStateOf<VoidSource?>(null);private set
    var meals by mutableStateOf<List<JournalMeal>>(emptyList());private set
    var receipt by mutableStateOf<JournalSubmission?>(null);private set
    var result by mutableStateOf(false);private set
    var error by mutableStateOf<String?>(null);private set
    var reason by mutableStateOf(saved.get<String>("reason").orEmpty());private set
    var retained by mutableStateOf(saved.get<String>("retained"));private set
    val frozen get()=saved.get<String>("payload")!=null
    private var task:Job?=null
    private var reading: Job? = null
    private var observer:Job?=null
    private var verification: Job? = null
    fun reason(v:String){if(!frozen){reason=v.take(500);saved["reason"]=reason}}
    fun keep(id:String){if(!frozen&&meals.any{it.id==id}){retained=id;saved["retained"]=id}}
    private suspend fun read(session:ProductSession):VoidSource{
        val path="/api/life/records/$requested"+(if(kind!=VoidKind.Purchase)"" else "?sections=${kind.section}")
        return readLifeApi(app,session,path){voidSource(kind,requested,it.readLifeJson())}
    }
    fun load() {
        reading?.cancel()
        reading = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { queue.active() }
                if (session == null || session.accountId != saved.get<String>("owner") ||
                    session.subjectId != saved.get<String>("subject") || session.generation != saved.get<Long>("generation")) {
                    clearRead()
                    error("账号已切换，请从当前账号打开原记录。")
                }
                if (task?.isActive == true) return@launch
                if (!frozen) {
                    val fresh = read(session)
                    val alternatives = if (fresh.payments && fresh.state == "active") readJournalMeals(fresh.day) { path ->
                        readLifeApi(app, session, path) { it.readLifeJson() }
                    }.filter { it.id != fresh.id } else emptyList()
                    if (saved.get<Int>("seenRevision")?.let { it != fresh.revision } == true) {
                        reason = ""; saved["reason"] = ""; retained = null; saved.remove<String>("retained")
                    }
                    saved["seenRevision"] = fresh.revision
                    base = fresh
                    meals = alternatives
                    error = null
                } else if (receipt?.status == JournalStatus.COMMITTED && !result && observer?.isActive == true) {
                    verifyCommitted(session)
                }
                owner = session
                if (observer?.isActive != true) observe(session)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                if (failure is LifeHttpFailure && failure.status in setOf(401, 403, 404, 410)) clearRead()
                error = failure.message ?: "无法读取原记录，请重试。"
                ready = true
            }
        }
    }

    fun ownerChanged() {
        reading?.cancel()
        clearRead()
        load()
    }

    private fun clearRead() {
        observer?.cancel()
        verification?.cancel()
        task?.cancel()
        owner = null
        base = null
        meals = emptyList()
        receipt = null
        result = false
        ready = false
    }
    private fun observe(session:ProductSession){observer?.cancel()
        observer=viewModelScope.launch{queue.submission(session,command).catch{error="回执暂时不可用。";ready=true}.collect{next->
            receipt=next;ready=true
            if (next?.status == JournalStatus.COMMITTED) verifyCommitted(session)
        }}
    }
    private fun verifyCommitted(session: ProductSession) {
        if (result || verification?.isActive == true) return
        verification = viewModelScope.launch { verify(session) }
    }

    private suspend fun verify(session:ProductSession){
        try{
            val input=JSONObject(requireNotNull(saved.get<String>("payload"))).getJSONObject("input")
            val id=input.getString(if(kind==VoidKind.Meal)"meal_id" else "record_id")
            val rev=withContext(Dispatchers.IO){
                app.checkLifeAccount(session)
                val row=requireNotNull(app.database.commands().command(command));check(row.accountId==session.accountId&&row.subjectId==session.subjectId&&row.capability==kind.capability&&row.state=="committed")
                voidReceipt(kind,command,id,input.getInt("expected_revision"),JSONObject(app.queue.receiptBody(row)))
            }
            val current=read(session);check(current.id==id && current.state=="voided" && current.revision>=rev){"作废已确认，等待原记录更新。"}
            result=true;error=null
        }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message}
    }
    fun submit(){
        val session = owner ?: return
        if (!ready || receipt != null || !frozen && base == null) return
        val cmd=try{saved.get<String>("payload")?.let{JournalCommand(kind.capability,JSONObject(it).getJSONObject("input"))}
            ?:voidCommand(kind,requireNotNull(base),reason,retained).also{saved["payload"]=it.envelope(command).toString()}}
            catch(e:Exception){error=e.message;return}
        reading?.cancel()
        ready=false;error=null;task=viewModelScope.launch{try{queue.enqueue(session,command,cmd);observe(session)}
            catch(c:CancellationException){throw c}catch(e:Exception){ready=true;error=e.message}}
    }
    fun retry(){val s=owner?:return;if(!ready)return;val status=receipt?:return load()
        if (status.conflict || status.canCorrect) {
            observer?.cancel()
            verification?.cancel()
            receipt = null
            result = false
            ready = false
            base = null
            meals = emptyList()
            error = null
            command = newId()
            saved.remove<String>("payload")
            saved.remove<Int>("seenRevision")
            reason = ""
            saved["reason"] = ""
            retained = null
            saved.remove<String>("retained")
            load()
            return
        }
        ready=false;task=viewModelScope.launch{try{queue.retry(s,command);observe(s)}catch(c:CancellationException){throw c}catch(e:Exception){error=e.message;ready=true}}
    }
}
class LifeRecordVoidActivity:ComponentActivity(){
    companion object{
        internal fun intent(context:Context,kind:VoidKind,id:String,account:String,subject:String,generation:Long)=Intent(context,LifeRecordVoidActivity::class.java)
            .putExtra("kind",kind.name).putExtra("id",reviewId(id)).putExtra("owner",account).putExtra("subject",subject).putExtra("generation",generation)
    }
    private val model by viewModels<VoidModel>()
    override fun onResume(){super.onResume();model.load()}
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{BotTheme{
          androidx.compose.runtime.LaunchedEffect(model.result) { if (model.result) setResult(RESULT_OK) }
          WatchLifeBrowseOwner(application as ShadowApp, model::ownerChanged)
          Surface(Modifier.fillMaxSize()){Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick=::finish){Text("返回原记录")}
            Text("作废${model.kind.title}",style=MaterialTheme.typography.headlineSmall)
            model.error?.let{JournalError(it,model::load)}
            if(!model.ready)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(model.owner!=null&&model.ready) {
                val r=model.receipt;val b=model.base
                when{
                    model.result->Text("已回读原记录，状态为已作废。")
                    r!=null->{Text(when(r.status){JournalStatus.COMMITTED->"服务已确认，正在核对原记录";JournalStatus.QUEUED->"已存本机，等待同步";JournalStatus.FAILED->r.message})
                        if(r.status==JournalStatus.FAILED)OutlinedButton(onClick=model::retry){Text(if(r.conflict||r.canCorrect)"重新核对原记录" else "重试同步")}}
                    model.frozen->Button(onClick=model::submit){Text("继续提交原作废请求")}
                    b!=null->{Text(b.title);Text("${b.day} · 原记录第 ${b.revision} 版")
                        if(b.state=="voided")Text("这条记录已作废。") else if (b.purchaseId!=null) {
                            Text("这笔金额随购买登记，作废需要从原购买记录操作。")
                            OutlinedButton(onClick={model.owner?.let { session -> startActivity(LifeDayDetailActivity.intent(this@LifeRecordVoidActivity,
                                session,DayRecordTarget("money","purchase",b.id,null))) };finish()}){Text("打开原购买记录")}
                        } else{
                            Text(when(model.kind){VoidKind.Meal->"作废后这餐将移出日常饮食统计。";VoidKind.Purchase->"作废后这笔购买及随购买登记的金额将移出统计。";VoidKind.Money->"作废后这笔金额将移出账本汇总。"})
                            if(b.payments){Text("选择同日已保留实际付款的餐次");for(meal in model.meals)ShadowFilterChip(selected=model.retained==meal.id,onClick={model.keep(meal.id)},label={Text((mealLabels[meal.mealType]?:"餐食")+" · "+meal.foods.take(4).joinToString("、"){it.name})})
                                if(model.meals.isEmpty())Text("同日没有可保留的其他餐次。")}
                            ShadowTextField(model.reason,model::reason,Modifier.fillMaxWidth(),label={Text("作废原因")})
                            Button(onClick=model::submit,enabled=model.reason.isNotBlank()&&(!b.payments||model.retained!=null)){Text("确认作废这条${model.kind.title}")}
                        }}
                }
            }
        }}}}
    }
}
