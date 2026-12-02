package com.shadow.app.life

import com.shadow.app.Mark

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

class LifeDiningActivity : ComponentActivity() {
    companion object {
        internal fun intent(context:Context, owner:ProductSession, date:LocalDate=LocalDate.now(), foodId:String?=null,
            prefId:String?=null, page:String=if (foodId!=null) "dish" else if (prefId!=null) "pref" else "menu",
            merchant:String="", dish:String=""):Intent {
            val id = foodId ?: prefId
            id?.let { require(Regex("[a-z][a-z0-9_]{7,127}").matches(it)) }
            return Intent(context,LifeDiningActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("date",date.toString()).putExtra("page",page)
                .putExtra("id",id).putExtra("merchant",merchant).putExtra("dish",dish)
        }
    }
    private val draft by viewModels<JournalCommandDraft>()
    private var resumes by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumes++ }
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app = application as ShadowApp
        val store = AndroidLifeJournalStore(app)
        val page = intent.getStringExtra("page") ?: "menu"
        val id = intent.getStringExtra("id")
        setContent { BotTheme {
            val launch = rememberLifeChildLauncher(this)
            var owner by remember { mutableStateOf<ProductSession?>(null) }
            var day by rememberSaveable { mutableStateOf(intent.getStringExtra("date") ?: LocalDate.now().toString()) }
            var merchant by rememberSaveable { mutableStateOf(intent.getStringExtra("merchant").orEmpty()) }
            var query by rememberSaveable { mutableStateOf("") }
            var applied by rememberSaveable { mutableStateOf(query) }
            var refresh by rememberSaveable { mutableIntStateOf(0) }
            var data by remember { mutableStateOf<JSONObject?>(null) }
            var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
            var next by remember { mutableStateOf(emptyMap<String,String>()) }
            var epoch by remember { mutableIntStateOf(0) }
            var loading by remember { mutableStateOf(true) }
            var failure by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()
            val date = LocalDate.parse(day)
            suspend fun read(active:ProductSession,more:Boolean) {
                val requestEpoch=epoch
                val params = if (more) next else emptyMap()
                loading=true; failure=null
                try {
                    val body = diningPage(page,id,merchant,applied,date,params) { path -> readLifeApi(app,active,path) { it.readLifeJson() } }
                    if (requestEpoch!=epoch) return
                    val list = body.optJSONObject("statistics") ?: body
                    val continuation = when {
                        list.opt("next_offset") is Number -> mapOf("stats_offset" to list.getInt("next_offset").toString())
                        list.opt("next") is String -> mapOf("after" to list.getString("next"))
                        list.opt("next") is JSONObject -> list.getJSONObject("next").let { mapOf("before_id" to it.getString("before_id"),"before_at" to it.getString("before_at")) }
                        else -> emptyMap()
                    }
                    require(continuation.isEmpty() || continuation!=params) { "服务返回了重复的分页位置。" }
                    data=body; rows=(if(more) rows else emptyList())+list.diningRows("items"); next=continuation
                } catch(cancel:CancellationException){ throw cancel }
                catch(e:Exception){ if(requestEpoch==epoch) failure=e.message ?: "读取失败。" }
                finally { if(requestEpoch==epoch) loading=false }
            }
            LaunchedEffect(resumes,page,day,applied,merchant,refresh) {
                epoch++; owner = null; data=null; rows=emptyList(); next=emptyMap()
                val active = app.sessions.active()
                if (active == null || active.accountId!=intent.getStringExtra("owner") || active.subjectId!=intent.getStringExtra("subject") ||
                    active.generation!=intent.getLongExtra("generation",-1)) { failure="生活账号已切换，请返回重开。"; loading=false; return@LaunchedEffect }
                owner=active; draft.observe(active,store); read(active,false)
            }
            val active=owner
            fun open(view:String,food:String?=null,pref:String?=null,shop:String=merchant,name:String="") {
                if (active!=null) launch(intent(this,active,date,food,pref,view,shop,name))
            }
            val title=when(page) {
                "stats" -> "菜品统计"; "prefs" -> "饮食偏好"; "dish" -> rows.firstOrNull()?.diningText("dish") ?: "菜品"
                "pref" -> "菜品偏好"; "prefEdit" -> "编辑饮食偏好"; "edit" -> "编辑菜品档案"; else -> "食堂与门店"
            }
            Scaffold(topBar={ TopAppBar(title={Text(title)},navigationIcon={
                IconButton(onClick=::finish){ Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                val body=data
                val row=rows.firstOrNull()
                LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    failure?.let { item { JournalError(it) { refresh++ } } }
                    if(active == null) return@LazyColumn
                    if (page in setOf("menu","stats","prefs")) {
                        if (page!="prefs") item { JournalDateSelector(date,{ day=it.toString() }) }
                        item {
                            DiningBrowseForm(merchant,applied,showQuery=page!="prefs",enabled=!loading) { m,q -> merchant=m; query=q; applied=q; refresh++ }
                        }
                        if (page=="menu") item {
                            Row { TextButton(onClick={open("prefs")}) { Text("饮食偏好") }; TextButton(onClick={open("stats")}) { Text("菜品统计") } }
                            TextButton(onClick={open("edit",shop=body?.diningText("merchant").orEmpty().ifBlank { merchant })}) { Text("收录一道菜") }
                        }
                        if (page=="prefs") item { OutlinedButton(onClick={open("prefEdit")}) { Text("记一项偏好") } }
                        body?.optJSONObject("directory")?.let { directory ->
                            directory.diningRows("merchants").forEach { shop -> item {
                                TextButton(onClick={merchant=shop.getString("name")},enabled=!loading) { Text(shop.getString("name")+" · "+shop.getInt("menu_items")+" 道菜") }
                            } }
                            directory.diningRows("takeout").forEach { order -> item {
                                val key=order.opt("record_id") as? String
                                Text(order.diningText("merchant")+" · "+order.diningText("date"))
                                key?.let { TextButton(onClick={launch(LifeDayDetailActivity.intent(this@LifeDiningActivity,active,dayRecordForCard("purchase",it,null)))}) { Text("查看购买记录") } }
                            } }
                        }
                        body?.diningRows("stall_prices")?.forEach { price -> item {
                            val terms=price.getJSONObject("terms")
                            Text(price.getString("stall")+" · "+price.getString("price_name")+"　¥"+terms.getString("price_cny")+
                                (if (terms.getString("mode")=="by_weight") " / "+terms.getString("per_grams")+" 克" else " / 份")+"　主食 ¥"+terms.getString("staple_fee_cny"))
                        } }
                        body?.optJSONObject("statistics")?.let { stats -> item { ValuePanel("${stats.getString("from")} 至 ${stats.getString("to")}", "${stats.getInt("meals")} 餐", Mark.Meal) {
                            Text("共 ${stats.getInt("dishes")} 道菜", style = MaterialTheme.typography.titleMedium)
                        } } }
                        val groups = when (page) {
                            "prefs" -> rows.groupBy { it.getString("preference") }
                            "menu" -> rows.groupBy { it.optJSONObject("profile")?.diningText("stall").orEmpty() }
                            else -> mapOf("" to rows)
                        }
                        for ((preference, group) in groups) {
                         if (preference.isNotEmpty()) item { Text(diningPreferences[preference] ?: preference, style = MaterialTheme.typography.titleMedium) }
                         items(group) { record ->
                            OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                                when(page){
                                    "prefs" -> TextButton(onClick={open("pref",pref=record.getString("id"))}) { Text(record.getString("shop_name")+" · "+record.getString("dish_name")+" · "+diningPreferences[record.getString("preference")]) }
                                    "stats" -> {
                                        Text(record.getString("name"),style=MaterialTheme.typography.titleMedium)
                                        Text("吃过 ${record.getInt("meals")} 餐")
                                        ValueBar(valueFraction(record.getInt("meals").toBigDecimal(), body?.optJSONObject("statistics")?.optInt("meals")?.toBigDecimal()))
                                        val meal = record.getString("meal_id")
                                        TextButton(onClick={launch(LifeDayDetailActivity.intent(this@LifeDiningActivity,active,dayRecordForCard("meal",meal,null)))}) { Text("最近一次 · "+record.getString("last_eaten_on")) }
                                        (record.opt("food_id") as? String)?.let { TextButton(onClick={open("dish",food=it)}) { Text("菜品档案") } }
                                    }
                                    else -> TextButton(onClick={open("dish",food=record.getString("id"))}) { Text(record.getString("dish")) }
                                }
                            } }
                        }
                        }
                        if(body!=null && rows.isEmpty()) item { Text("当前条件下没有记录。") }
                        if(next.isNotEmpty()) item { OutlinedButton(onClick={scope.launch { read(active,true) }},enabled=!loading) { Text("下一页") } }
                    } else if(body!=null) when(page) {
                        "edit","prefEdit" -> item {
                            DiningEditor(page,row,body.diningText("merchant").ifBlank { merchant },intent.getStringExtra("dish").orEmpty(),date,draft,
                                { command -> store.enqueue(active,draft.draftId,command); draft.observe(active,store,true) },
                                { scope.launch { try { store.committedTarget(active,draft.draftId)?.let { launch(LifeDayDetailActivity.intent(this@LifeDiningActivity,active,it)) } }
                                    catch(cancel:CancellationException){throw cancel}catch(e:Exception){failure=e.message} } })
                        }
                        "dish" -> if(row!=null) item {
                            DiningDishDetail(body,row, { kind,source -> launch(LifeDayDetailActivity.intent(this@LifeDiningActivity,active,dayRecordForCard(kind,source,null))) })
                            val food=row.getString("id");val shop=body.getString("merchant")
                            Button(onClick={launch(LifeMealItemsActivity.intent(this@LifeDiningActivity,active.accountId,active.subjectId,active.generation,date)
                                .putStringArrayListExtra("names",arrayListOf(row.getString("dish"))).putExtra("initialFood",food).putExtra("initialFoodSnapshot",profileFood(row).toString()))}) { Text("记入一餐") }
                            TextButton(onClick={open("edit",food=food,shop=shop)}){ Text("编辑档案与档口价格") }
                            TextButton(onClick={open("prefEdit",shop=shop,name=row.getString("dish"))}) { Text("记录我的偏好") }
                            LifeRecordDiscussion(this@LifeDiningActivity,active,ResourceRef("life.merchant_dish",food))
                        }
                        "pref" -> if(row!=null) item {
                            Text(row.getString("shop_name")+" · "+row.getString("dish_name"),style=MaterialTheme.typography.titleLarge)
                            Text(diningPreferences[row.getString("preference")].orEmpty()); Text(row.diningText("note"))
                            TextButton(onClick={open("prefEdit",pref=row.getString("id"))}) { Text("编辑偏好") }
                            LifeRecordDiscussion(this@LifeDiningActivity,active,ResourceRef("life.dish_preference",row.getString("id")))
                        }
                    }
                }
            }
        } }
    }
}
