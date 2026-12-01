package com.shadow.app.life

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class DietDiaryBase(val day:LocalDate,val zone:ZoneId,val state:String,val previousId:String?,val previousRevision:Int?) {
    companion object {
        fun read(day:LocalDate,zone:ZoneId,data:JSONObject):DietDiaryBase {
            require(data.getString("time_zone")==zone.id)
            val fact=data.reviewRows("diary").single {it.getString("date")==day.toString()}
            val previous=fact.optJSONObject("declaration")
            return DietDiaryBase(day,zone,fact.getString("state"),previous?.getString("id")?.let(::reviewId),
                previous?.getInt("revision")?.also{require(it>0)})
        }
    }
    fun token(owner:ProductSession):String {
        val key=JSONArray(listOf("diet-declaration",owner.apiBase,owner.accountId,owner.subjectId,day.toString(),zone.id,previousId,previousRevision)).toString()
        return journalCommandId(UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString())
    }
    fun committedRevision(token:String,envelope:JSONObject):Pair<String,Int>{
        check(envelope.getString("protocol")=="shadow.execution-result" && envelope.getString("command_id")==token &&
            envelope.getString("capability")=="agent.set_intention" && envelope.getString("status")=="committed")
        val actual=envelope.getJSONObject("actual_values")
        val id=reviewId(actual.getString("id"));val revision=actual.getInt("revision")
        val ref=envelope.reviewRows("resources").single{it.getString("type")=="agent_intention" && it.getString("id")==id}
        check((previousId==null || previousId==id) && revision>(previousRevision ?: 0) && ref.getInt("revision")==revision)
        return id to revision
    }
    fun command(complete:Boolean):JournalCommand {
        val input=JSONObject().put("scope","health").put("kind","preference").put("category","dietary").put("assertion","explicit")
            .put("key","wellness.diary.$day.${zone.id}").put("valid_from",day.toString()).put("valid_to_exclusive",day.plusDays(1).toString())
            .put("statement",if(complete)"当天进食已结束，饮食已基本记全" else "当天饮食还有漏记")
        previousId?.let { input.put("id",it).put("expected_revision",requireNotNull(previousRevision)).put("reason","本人更新当天饮食完整性") }
        return JournalCommand("agent.set_intention",input)
    }
}
@Composable internal fun DietDiaryActions(app:ShadowApp,owner:ProductSession,base:DietDiaryBase,refresh:()->Unit) {
    val store=remember(app){AndroidLifeJournalStore(app)}
    val token=base.token(owner)
    var ready by remember(token){mutableStateOf(false)}
    var receipt by remember(token){mutableStateOf<JournalSubmission?>(null)}
    var busy by remember(token){mutableStateOf(false)}
    var failure by remember(token){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(token){
        try{store.submission(owner,token).collect{r->receipt=r;ready=true}}
        catch(c:CancellationException){throw c}catch(e:Exception){failure=e.message ?: "无法读取本机回执。"}
    }
    fun write(block:suspend ()->Unit){
        if(busy)return
        busy=true;failure=null
        scope.launch{try{block()}catch(c:CancellationException){throw c}catch(e:Exception){failure=e.message ?: "未能保存。"}finally{busy=false}}
    }
    Text("当天饮食完整性 · "+when(base.state){"complete"->"已确认记全";"partial"->"确认有漏记";"recheck"->"餐次已变化，请重新核对";else->"尚未声明"})
    failure?.let{Text(it)}
    val r=receipt
    if(r==null){
        Row {
            for((value,label) in listOf(true to "已吃完并记全",false to "还有漏记")){
                val desired=if(value)"complete" else "partial"
                OutlinedButton(enabled=ready && !busy && base.state!=desired,onClick={write{store.enqueue(owner,token,base.command(value))}}){Text(label)}
            }
        }
    }else {
        Text(r.message)
        when(r.status) {
            JournalStatus.COMMITTED->TextButton(onClick={write {
                val actual=withContext(Dispatchers.IO){
                    app.checkLifeAccount(owner)
                    val row=requireNotNull(app.database.commands().command(token))
                    check(row.accountId==owner.accountId && row.subjectId==owner.subjectId && row.capability=="agent.set_intention" && row.state=="committed")
                    base.committedRevision(token,JSONObject(app.queue.receiptBody(row)))
                }
                val check=DietDiaryBase.read(base.day,base.zone,LifeInsightStore(app,owner).diet(base.day,1,base.zone))
                check(check.previousId==actual.first && (check.previousRevision ?: 0)>=actual.second){"暂未读取到这次声明，请稍后重试。"}
                refresh()
            }},enabled=!busy){Text("查看已保存的声明")}
            JournalStatus.FAILED->if(r.conflict || r.canCorrect)TextButton(onClick=refresh){Text("重新读取当天记录")}
                else TextButton(onClick={write{store.retry(owner,token)}},enabled=!busy){Text("按原命令重试")}
            JournalStatus.QUEUED->TextButton(onClick={write{store.retry(owner,token)}},enabled=!busy){Text("同步当天声明")}
        }
    }
}
