package com.shadow.app.life

import com.shadow.app.ShadowRefresh
import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowSearchBar
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowRow
import com.shadow.app.ShadowRowDivider

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

class LifeFinanceActivity:ComponentActivity(){
    companion object {
        internal fun intent(context:Context,owner:ProductSession,section:LifeFinanceSection=LifeFinanceSection.Overview,id:String?=null,date:LocalDate?=null):Intent{
            require(id==null||section.kind!=null||section==LifeFinanceSection.Prices)
            return Intent(context,LifeFinanceActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("section",section.name).putExtra("id",id?.let(::reviewId)).putExtra("date",date?.toString())
        }
    }
    private val model by viewModels<FinanceModel>()
    override fun onResume(){super.onResume();model.reload()}
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge();window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{BotTheme{
            WatchLifeBrowseOwner(application as ShadowApp) { model.reload() }
            val sync = rememberJournalChanges(application as ShadowApp, model.owner)
            LaunchedEffect(sync.revision) {
                if (sync.revision > 0 && model.edit == null && model.receipt == null) model.reload()
            }
            val launch=rememberLifeChildLauncher(this@LifeFinanceActivity)
            val pages = rememberSaveableStateHolder()
            val back = com.shadow.app.rememberDraftBack(model.owner != null && model.draftChanged && model.receipt == null, model.edit != null && model.busy) {
                if (model.owner != null && model.edit != null) model.discard() else finish()
            }
            BackHandler(onBack=back)
            val topBarScroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(Modifier.nestedScroll(topBarScroll.nestedScrollConnection), topBar = {
                ShadowTopAppBar(title = { Text(model.edit?.title ?: model.section.title) },
                    navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
                    actions = { if (model.edit == null && model.receipt == null) LifeShellNavigation(this@LifeFinanceActivity) },
                    scrollBehavior = topBarScroll)
            }) { pad ->
                val canRefresh = model.owner != null && model.edit == null && model.receipt == null
                ShadowRefresh(canRefresh && model.busy, model::reload, "刷新账本", Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad), enabled = canRefresh) {
                    if (model.busy && (!canRefresh || model.page == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
                    pages.SaveableStateProvider("${model.section}/${model.period}/${model.id}/${model.edit}") {
                      val scroll = rememberScrollState()
                      val records = rememberSaveableStateHolder()
                      val ledgerOverview = model.section == LifeFinanceSection.Overview && model.page != null && model.owner != null &&
                          model.edit == null && model.receipt == null
                      val content = Modifier.fillMaxSize().imePadding()
                      Column(if (ledgerOverview) content else content.verticalScroll(scroll).padding(20.dp),
                          verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (!ledgerOverview) model.error?.let { JournalError(it, model::reload) }
                        val current=model.owner
                        if (current != null && (model.page != null || model.edit != null || model.receipt != null)) {
                            val receipt=model.receipt
                            when{
                                receipt!=null->{
                                    Text(when(receipt.status){JournalStatus.COMMITTED->"已保存到生活账号";JournalStatus.QUEUED->"已存本机，等待同步";JournalStatus.FAILED->if(receipt.conflict)"原记录已更新" else "保存失败"},style=MaterialTheme.typography.titleLarge)
                                    if(receipt.status==JournalStatus.COMMITTED)Button(onClick=model::verify){Text("查看已保存的记录")}
                                    if(receipt.status==JournalStatus.FAILED){Text(receipt.message);if(receipt.conflict||receipt.canCorrect)
                                        OutlinedButton(onClick=model::discard){Text("重新读取并填写")} else OutlinedButton(onClick=model::retry){Text("重试同步")}}
                                }
                                model.edit!=null->FinanceEditor(model,remember(current){FinanceStore(application as ShadowApp,current)})
                                model.page!=null->records.SaveableStateProvider("records"){
                                    FinanceContent(model,requireNotNull(model.page),{ filter ->
                                        launch(LifeCollectionsActivity.ledgerIntent(this@LifeFinanceActivity, current, filter))
                                    },{section,id,parent->
                                        launch(intent(this@LifeFinanceActivity,current,section,id,model.period.atDay(1)).putExtra("parent",parent))
                                    },{ target->launch(LifeDayDetailActivity.intent(this@LifeFinanceActivity,current,target)) },
                                    addEntry = { launch(LifeMoneyEntryActivity.intent(this@LifeFinanceActivity, current)) },
                                    allEntries = { launch(LifeCollectionsActivity.intent(this@LifeFinanceActivity, current.accountId, current.subjectId, LifeCollection.Money)) },
                                    compare = { product ->
                                        launch(intent(this@LifeFinanceActivity, current, LifeFinanceSection.Prices)
                                            .putExtra("query", product).putExtra("exactProduct", true))
                                    })
                                    val kind=model.section.kind;val id=model.id
                                    if(kind!=null&&id!=null)LifeRecordDiscussion(this@LifeFinanceActivity,current,ResourceRef("life.$kind",id))
                                }
                            }
                        }
                      }
                    }
                }
            }
        }}
    }
}

private fun financeMode(section:LifeFinanceSection)=when(section) {
    LifeFinanceSection.Budgets->FinanceEdit.Budget;LifeFinanceSection.Recurring->FinanceEdit.Recurring
    LifeFinanceSection.Occurrences->FinanceEdit.Occurrence;LifeFinanceSection.Wishes->FinanceEdit.Wish;LifeFinanceSection.Cards->FinanceEdit.Card
    LifeFinanceSection.Consumables->FinanceEdit.Supply;LifeFinanceSection.Prices->FinanceEdit.Spec;else->null
}
internal val financeStates=mapOf("active" to "使用中","paused" to "已暂停","ended" to "已结束","pending" to "待处理","handled" to "已处理",
    "reminded" to "已提醒","dismissed" to "已跳过","snoozed" to "已延后","planned" to "计划购买","purchased" to "已购买","cancelled" to "已取消",
    "closed" to "已关闭","depleted" to "已用完","expired" to "已到期","completed" to "已用完","discarded" to "已弃用","replenished" to "已补货",
    "in_use" to "已开封","tracking_only" to "仅记录周期","needs_specification" to "缺少规格","monitoring" to "余量跟踪中","replenish_now" to "需要补货",
    "daily" to "每日","weekly" to "每周","monthly" to "每月","yearly" to "每年","interval" to "间隔天数","voided" to "已撤销")
internal fun financeLabel(value:String?)=financeStates[value]?:value.orEmpty()
internal fun moneyLine(row:JSONObject,key:String):String?=row.reviewText(key)?.let{listOfNotNull(it.decimalText(),row.reviewText("currency")).joinToString(" ")}
internal fun financeCaption(s:LifeFinanceSection,r:JSONObject):Pair<String,String>{
    val title=when(s){
        LifeFinanceSection.Budgets->r.reviewText("category")?:"总预算"
        LifeFinanceSection.Occurrences->"到期 ${r.getString("effective_due_on")}"
        LifeFinanceSection.Cards->r.getString("name");LifeFinanceSection.Consumables->r.getString("item_name")
        LifeFinanceSection.Prices->r.getString("product");else->r.getString("title")
    }
    val sub=when(s){
        LifeFinanceSection.Budgets -> r.getString("currency").let { code ->
            "已用 ${ledgerAmount(r.getString("spent"),code)} / ${ledgerAmount(r.getString("amount"),code)}"
        }
        LifeFinanceSection.Recurring->listOfNotNull(recurringCadence(r),"下次 ${r.getString("next_due_on")}",moneyLine(r,"amount"),financeLabel(r.reviewText("state"))).joinToString(" · ")
        LifeFinanceSection.Occurrences->"${financeLabel(r.reviewText("state"))} · 原定 ${r.getString("original_due_on")}"
        LifeFinanceSection.Wishes->listOfNotNull(financeLabel(r.reviewText("state")),moneyLine(r,"expected_amount"),r.reviewText("intended_on")).joinToString(" · ")
        LifeFinanceSection.Cards->"剩余 ${r.getInt("remaining_units")} / ${r.getInt("total_units")} ${r.getString("unit_label")} · ${financeLabel(r.reviewText("balance_status"))}"
        LifeFinanceSection.Consumables->listOfNotNull(r.reviewText("remaining_quantity")?.let{"记录余量 ${it.decimalText()} ${r.reviewText("quantity_label")?:r.reviewText("quantity_unit").orEmpty()}"},
            financeLabel(r.reviewText("balance_status")),r.reviewText("projected_depletion_on")?.let{"预计用尽 $it"}).joinToString(" · ")
        LifeFinanceSection.Prices->listOfNotNull(r.reviewText("merchant"),r.getString("occurred_on"),r.reviewText("unit_price")?.let{"${it.decimalText()} ${r.getString("currency")}/${r.getString("base_unit")}"}?:"尚不可比").joinToString(" · ")
        else->""
    }
    return title to sub
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FinanceContent(model:FinanceModel,p:FinancePage,ledger:(LedgerFilter)->Unit,open:(LifeFinanceSection,String?,String?)->Unit,source:(DayRecordTarget)->Unit,compare:(String)->Unit, addEntry:()->Unit, allEntries:()->Unit){
    val s=model.section;val id=model.id;val mode=financeMode(s)
    if(s==LifeFinanceSection.Foreign){ForeignRecords(model,p,{open(s,it,null)},source);return}
    if(s==LifeFinanceSection.Overview){
        LedgerOverview(p.body, model.period, model.ledgerCurrency, model::selectLedgerCurrency,
            model.ledgerDaily, model::selectLedgerDaily, ledger, tools = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FinanceMonthSwitcher(model)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = addEntry) { Text("记收支") }
                    TextButton(onClick = allEntries) { Text("全部流水") }
                }
                model.error?.let { JournalError(it, model::reload) }
            }
        }) {
            var expanded by rememberSaveable { mutableStateOf(false) }
            val main = listOf(LifeFinanceSection.Budgets to Mark.Money, LifeFinanceSection.Stats to Mark.Investment,
                LifeFinanceSection.Foreign to Mark.Exchange)
            ShadowCard(padding = 12.dp) {
                for ((tool, mark) in main) {
                    ShadowRow(mark, tool.title, open = { open(tool, null, null) })
                    ShadowRowDivider()
                }
                Box {
                    ShadowRow(Mark.More, "更多消费规划", open = { expanded = true })
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        for (tool in LifeFinanceSection.entries.filter { it != s && main.none { (page, _) -> page == it } })
                            DropdownMenuItem(text = { Text(tool.title) }, onClick = { expanded = false; open(tool, null, null) })
                    }
                }
            }
        }
        return
    }
    if (id == null && s !in listOf(LifeFinanceSection.Wishes, LifeFinanceSection.Cards, LifeFinanceSection.Prices, LifeFinanceSection.Consumables)) FinanceMonthSwitcher(model)
    if(s in listOf(LifeFinanceSection.Wishes,LifeFinanceSection.Cards,LifeFinanceSection.Prices,LifeFinanceSection.Stats,LifeFinanceSection.Consumables) && id==null){
        var filter by rememberSaveable(model.query){mutableStateOf(model.query)}
        val hint = when (s) {
            LifeFinanceSection.Wishes -> "搜索心愿"
            LifeFinanceSection.Prices -> "搜索商品或原单名称"
            LifeFinanceSection.Stats -> "按商户查看订单"
            LifeFinanceSection.Consumables -> "搜索耗材名称或备注"
            else -> "搜索次卡"
        }
        ShadowSearchBar(filter, { filter = it.take(200) }, hint, onSubmit = { model.search(filter) },
            onClear = { filter = ""; model.search("") })
    }
    if(s==LifeFinanceSection.Stats){
        FinanceStats(model,p,source){name->open(LifeFinanceSection.Prices,null,name)}
    }else if(id==null){
        val create = mode?.takeIf { it !in listOf(FinanceEdit.Occurrence, FinanceEdit.Spec) }
        val add: (@Composable () -> Unit)? = create?.let { edit -> {
            val label = when (edit) {
                FinanceEdit.Budget -> "新增预算"; FinanceEdit.Recurring -> "新增周期计划"
                FinanceEdit.Wish -> "新增心愿"; FinanceEdit.Card -> "新增次卡"; else -> "新增耗材"
            }
            Button(onClick = { model.start(edit) }) { Text(label) }
        } }
        if (s == LifeFinanceSection.Budgets) {
            if (p.rows.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LifeSectionTitle("月度预算", Modifier.weight(1f))
                add?.invoke()
            }
            DataCaption("按支出原额计算已用预算，退款不冲减。")
        } else if (p.rows.isNotEmpty()) add?.invoke()
        if (s == LifeFinanceSection.Wishes) {
            FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for ((state,label) in listOf("" to "全部状态","planned" to "想买","purchased" to "已购","cancelled" to "已放弃"))
                    com.shadow.app.ShadowFilterChip(model.wishState==state,{model.filterWishes(state=state)},{Text(label)})
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for ((scope,label) in listOf("all" to "全部日期","undated" to "未定日期","due" to "截至今天","month" to "本月"))
                    com.shadow.app.ShadowFilterChip(model.wishScope==scope,{model.filterWishes(scope=scope)},{Text(label)})
            }
            val totals=p.body.reviewRows("planned_totals").joinToString(" / "){moneyLine(it,"amount").orEmpty()}
            val unknown=p.body.optInt("unpriced")
            DataCaption(listOfNotNull("匹配 ${p.body.getInt("total")} 项",totals.takeIf { it.isNotEmpty() }?.let { "想买合计 $it" },
                if(unknown>0)"另有 $unknown 项未定价" else null).joinToString(" · "))
        }
        if (s == LifeFinanceSection.Consumables) {
            FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for(view in SupplyView.entries) com.shadow.app.ShadowFilterChip(model.supplyView==view,
                    {model.filterSupplies(view)}, {Text(view.label+if(view==SupplyView.Low)"（${p.body.optInt("replenish_count")}）" else "")})
            }
        }
        if (s == LifeFinanceSection.Cards) CardViewFilters(model.cardView, model::filterCards)
        if (s == LifeFinanceSection.Recurring) {
            RecurringSummary(p.body.reviewRows("recurring_summary"))
            val month = model.period
            RecurringSuggestions(month, { model.recurringSuggestions(month) }, source) {
                model.start(FinanceEdit.Recurring, suggestion = it)
            }
            OutlinedButton(onClick={open(LifeFinanceSection.Occurrences,null,null)}){Text("查看本月期次")}
        }
        if (s == LifeFinanceSection.Prices) {
            if (model.exactProduct) PurchaseComparisons(p.body, model.query, source)
            p.body.optJSONObject("coverage")?.let { PriceCoverage(it) }
        }
        if (s == LifeFinanceSection.Prices) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.shadow.app.ShadowFilterChip(!model.comparableOnly, { model.showComparable(false) }, { Text("全部") })
            com.shadow.app.ShadowFilterChip(model.comparableOnly, { model.showComparable(true) }, { Text("只看可比") })
        }
        FinanceRecordList(s,p,compare.takeUnless { model.exactProduct }) { open(s,it,null) }
        if (p.rows.isEmpty()) ShadowEmptyState(Mark.Money,
            if (s == LifeFinanceSection.Budgets) "本月还没有预算。" else "没有匹配的记录。", add)
        if(p.truncated)Text("本月列表达到服务数量上限。")
    }else{
        val row=p.rows.single()
        FinanceRecordValue(s,row,asOf=p.body.reviewText("as_of"),period=p.period)
        FinanceDetail(model,row,open,source)
        if (s == LifeFinanceSection.Prices) Button(onClick = { compare(row.getString("product")) }) { Text("比较同款") }
        if (s == LifeFinanceSection.Budgets) Button(onClick = {
            ledger(LedgerFilter(model.period, row.getString("currency"), row.reviewText("category"), expensesOnly = true))
        }) { Text("查看预算支出") }
        if(mode!=null && (mode != FinanceEdit.Budget || writableBudget(row)) && (mode != FinanceEdit.Recurring || row.reviewText("currency")=="CNY")) OutlinedButton(onClick={model.start(mode,row)}){Text(if(mode==FinanceEdit.Occurrence)"更新期次状态" else if(mode==FinanceEdit.Spec)"填写包装与计价规格" else "编辑资料")}
    }
    p.next?.let{OutlinedButton(onClick={model.more(it,p.nextDay)}){Text("下一页")}}
    if(model.previous)TextButton(onClick={model.more(null)}){Text("回到第一页")}
}

@Composable private fun FinanceMonthSwitcher(model: FinanceModel) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { model.month(model.period.minusMonths(1)) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "上月") }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                JournalDateSelector(model.period.atDay(1), { model.month(YearMonth.from(it)) }, step = false, monthOnly = true)
            }
            IconButton(onClick = { model.month(model.period.plusMonths(1)) }) { Icon(Icons.AutoMirrored.Outlined.ArrowForward, "下月") }
        }
    }
}
