package com.shadow.app.life

import com.shadow.app.ShadowEmptyState

import com.shadow.app.ShadowCard
import com.shadow.app.Mark

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowSearchBar
import com.shadow.app.ShadowTabs
import com.shadow.app.ShadowSplitRow
import com.shadow.app.ShadowTone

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import com.shadow.life.ProductSession
import org.json.JSONObject
import java.time.LocalDate

class LifeKitchenActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, kind: String? = null, id: String? = null, parentId: String? = null, day: java.time.LocalDate? = null): Intent {
            require((kind == null) == (id == null))
            val parentKind = kitchenParentKind(kind)
            require((parentId != null) == (parentKind != null))
            if (kind != null) {
                require(kitchenId.matches(requireNotNull(id)))
                KitchenTarget(parentKind ?: KitchenKind.entries.single { it.wire == kind },parentId ?: id)
            }
            return Intent(context,LifeKitchenActivity::class.java).putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId)
                .putExtra("generation",owner.generation).putExtra("kind",parentKind?.wire ?: kind).putExtra("id",parentId ?: id)
                .apply { day?.let { putExtra("day", it.toString()) } }
                .apply { if (parentId != null) putExtra("childKind",kind).putExtra("childId",id) }
        }
    }
    private val model by viewModels<LifeKitchenModel>()
    override fun onResume() { super.onResume(); model.foreground() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as com.shadow.life.ShadowApp) { model.foreground() }
            val children = rememberLifeChildLauncher(this)
            val owner = model.owner
            val target = model.target
            val back = com.shadow.app.rememberDraftBack(
                owner != null && model.draftChanged && model.receipt == null && !model.recoveryPending,
                model.busy,
            ) {
                if (model.draft != null && owner != null && model.receipt?.status != JournalStatus.QUEUED && !model.recoveryPending) model.backFromForm()
                else finish()
            }
            BackHandler(onBack = back)
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding().fillMaxSize()) {
                    val form = model.draft
                    val heading = if (target == null && form == null && (owner == null || model.tab in kitchenTabs(model.caps))) {
                        kitchenFeatureTabs[model.tab] ?: "厨房"
                    } else "厨房"
                    LifePageHeading(heading, back)
                    val inline = form?.action == KitchenAction.Item
                    when {
                        owner == null -> model.error?.let { KitchenProblem(it,model::foreground) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.recoveryPending && !inline -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.receipt != null && !inline -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val receipt = requireNotNull(model.receipt)
                            Text(receipt.message, style = MaterialTheme.typography.titleMedium)
                            model.error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
                            if (receipt.conflict || receipt.canCorrect) OutlinedButton(onClick = model::backFromForm) { Text("重新打开当前版本") }
                            else TextButton(onClick = model::retry, enabled = !model.busy) { Text(if (receipt.status == JournalStatus.COMMITTED) "回读当前记录" else "按原请求重试") }
                        }
                        form != null && !inline -> KitchenForm(model,form)
                        target != null && model.record != null -> {
                            val row = requireNotNull(model.record)
                            KitchenDetails(model,target,row,{ next -> children(intent(this@LifeKitchenActivity,owner,next.kind.wire,next.id,day=model.day)) },{ purchase ->
                                children(LifeDayDetailActivity.intent(this@LifeKitchenActivity, owner, DayRecordTarget("money","purchase",purchase,null)))
                            },{ sub,child,parent ->
                                children(intent(this@LifeKitchenActivity,owner,sub,child,parent,day=model.day))
                            },{
                                children(LifeDailyEntryActivity.recipeIntent(this@LifeKitchenActivity,owner,target.id,row.getInt("revision"),row.getString("title"),model.day))
                            }) { ref,label ->
                                LifeRecordDiscussion(this@LifeKitchenActivity, owner, ref, label)
                            }
                        }
                        else -> KitchenHome(model, { next -> children(intent(this@LifeKitchenActivity,owner,next.kind.wire,next.id,day=model.day)) },
                            { planId,entryId -> children(intent(this@LifeKitchenActivity,owner,"meal_plan_entry",entryId,planId,day=model.day)) })
                    }
                }
            }
        } }
    }
}

@Composable private fun KitchenProblem(message: String, retry: () -> Unit) {
    Box(Modifier.padding(horizontal = 16.dp)) { JournalError(message, retry) }
}
private fun JSONObject.qty(key: String = "quantity", unit: String = "unit") =
    listOfNotNull(kText(key)?.decimalText(),kText(unit)).joinToString(" ")

private fun kitchenTabs(caps: Set<String>) = buildMap {
    if (KitchenKind.Plan.readCapability in caps) {
        put("day", "按日"); put("plans", "餐单"); put("lists", "购物"); put("lots", "库存")
    }
    if (KitchenKind.Recipe.readCapability in caps) put("recipes", "食谱")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun KitchenHome(model: LifeKitchenModel, open: (KitchenTarget) -> Unit,
    openEntry: (planId: String, entryId: String) -> Unit) {
    val tabs = kitchenTabs(model.caps)
    val tab = model.tab.takeIf { it in tabs } ?: tabs.keys.firstOrNull()
    val kind = when (tab) { "recipes" -> KitchenKind.Recipe; "lots" -> KitchenKind.Lot; "lists" -> KitchenKind.List; else -> KitchenKind.Plan }
    val batchQuery = model.batchQuery
    val batchState = model.batchState
    val loaded = model.rows[kind].orEmpty()
    val records = if (kind != KitchenKind.Lot || batchQuery.isBlank()) loaded else loaded.filter {
        listSearchKey(it.getString("name")).contains(listSearchKey(batchQuery))
    }
    var pendingShopping by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable(model.search) { mutableStateOf(model.search) }
    val positions = tabs.keys.associateWith { page ->
        key(page) { androidx.compose.foundation.lazy.rememberLazyListState() }
    }
    val position = if (tab == null) androidx.compose.foundation.lazy.rememberLazyListState() else positions.getValue(tab)
    LazyColumn(state = position, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ShadowTabs(tabs, tab, model::selectTab) }
        when {
            tab == null -> item { Text("当前生活账号没有厨房读取权限。") }
            tab == "recipes" -> item {
                ShadowSearchBar(search, { search = it.take(200) }, "食谱名称", onSubmit = { model.filterRecipes(search) },
                    onClear = { search = ""; model.filterRecipes("") })
                Row {
                    if (KitchenAction.Recipe.capability in model.caps) TextButton(onClick = { model.begin(KitchenAction.Recipe) }) { Text("新建食谱") }
                }
            }
            else -> {
                if (kind == KitchenKind.Plan && KitchenAction.Plan.capability in model.caps) item {
                    OutlinedButton(onClick = { model.begin(KitchenAction.Plan) }) { Text("创建餐单") }
                }
                if (kind == KitchenKind.Lot) item {
                    ShadowSearchBar(batchQuery, { model.filterLots(it, batchState) }, "搜索全部食品库存")
                }
                if (tab == "lots" && KitchenAction.Stock.capability in model.caps) item {
                    OutlinedButton(onClick = { model.begin(KitchenAction.Stock) }) { Text("添加食材批次") }
                }
            }
        }
        val error = if (kind == KitchenKind.Recipe) model.recipeError else model.planningError
        if (error != null) item { KitchenProblem(error,model::foreground) }
        else if (tab == "day") {
            item { JournalDateSelector(model.day,model::selectDay) }
            model.cookingError?.let { message -> item { KitchenProblem(message,model::foreground) } }
            model.cookingStatus?.let { message -> item { Text(message) } }
            model.cooking?.let { page ->
                item { KitchenDaySummary(page) }
                val writable = "life.recipe_stock" in model.caps && model.cookingTicket == null
                items(page.kRows("meals"),key={ "cook:"+it.getString("entry_id") }) { meal ->
                    KitchenMealOption(meal,model.day,writable && !model.day.isAfter(java.time.LocalDate.now(model.zone)), model::changeCooking)
                }
                items(page.kRows("takes"),key={ "take:"+it.getString("take_id") }) { take ->
                    KitchenUndo(take,writable,model::changeCooking)
                }
            }
            val entries = records.flatMap { plan -> plan.kRows("entries").filter { it.getString("plan_date") == model.day.toString() }
                .map { plan to it } }.sortedBy { (_,entry) -> mealLabels.keys.indexOf(entry.getString("meal_type")) }
            if (entries.isEmpty()) item { ShadowEmptyState(Mark.Meal, "当前餐单中，这天没有安排餐次。") }
            for ((meal, dishes) in entries.groupBy { it.second.getString("meal_type") }) {
                item { Text(mealLabels[meal] ?: meal, style = MaterialTheme.typography.titleMedium) }
                items(dishes, key = { it.second.getString("id") }) { (plan,entry) ->
                    KitchenRecordButton(entry.getString("title"), "${entry.getString("servings").decimalText()} 份 · ${plan.getString("title")}") {
                        openEntry(plan.getString("id"),entry.getString("id"))
                    }
                }
            }
            if (model.dayFiltered && (model.hasPreviousDayPage || model.nextDayCursor != null)) item { Row {
                TextButton(onClick = { model.dayPage(false) },enabled = model.hasPreviousDayPage) { Text("上一页") }
                TextButton(onClick = { model.dayPage(true) },enabled = model.nextDayCursor != null) { Text("下一页") }
            } }
        } else if (tab != null) {
            if (records.isEmpty() && !(kind == KitchenKind.Lot && (model.loadingLots || model.lotError != null))) item { ShadowEmptyState(Mark.Meal, when {
                tab == "recipes" && model.search.isNotBlank() -> "没有匹配的食谱。"
                kind == KitchenKind.Lot && (batchQuery.isNotBlank() || batchState.isNotEmpty()) -> "当前筛选下没有库存批次。"
                else -> "暂无${kind.label}。"
            }) }
            val groups = records.groupBy { row -> when (kind) {
                KitchenKind.Lot -> if (row.kText("quantity")?.toBigDecimalOrNull()?.signum() == 0) "已用完" else row.kText("expires_on")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let {
                    when { it < model.day -> "已到期"; it <= model.day.plusDays(7) -> "七天内到期"; else -> "较晚到期" }
                } ?: "到期日未记录"
                KitchenKind.Recipe -> if (row.kText("state") == "archived") "已归档" else "可用食谱"
                else -> ""
            } }
            val order = if (kind == KitchenKind.Lot) listOf("已到期","七天内到期","较晚到期","到期日未记录","已用完") else listOf("可用食谱","已归档","")
            val lotGroups = mapOf("urgent" to setOf("已到期","七天内到期"), "soon" to setOf("七天内到期"),
                "past" to setOf("已到期"),"unknown" to setOf("到期日未记录"),"empty" to setOf("已用完"))
            if (kind == KitchenKind.Lot) item {
                Text("有效期 · ${model.day}", style = MaterialTheme.typography.titleMedium)
                val urgent = groups["已到期"].orEmpty().size + groups["七天内到期"].orEmpty().size
                val combined = if (batchState in setOf("","urgent") && !model.stockTruncated && !model.loadingLots)
                    "已到期和临期 · $urgent" else "已到期和临期"
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((state,label) in linkedMapOf("" to "全部批次","urgent" to combined,"soon" to "七天内到期","past" to "已到期",
                        "unknown" to "未记录日期","empty" to "已用完")) {
                        ShadowFilterChip(batchState == state, { if (batchState != state) model.filterLots(batchQuery,state) },
                            { Text(label, style = MaterialTheme.typography.labelSmall) })
                    }
                }
                if (model.loadingLots && !model.stockTruncated) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.lotError?.let { KitchenProblem(it,model::foreground) }
            }
            if (kind == KitchenKind.List && records.isNotEmpty()) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShadowFilterChip(!pendingShopping, { pendingShopping = false }, { Text("全部清单") })
                    ShadowFilterChip(pendingShopping, { pendingShopping = true }, { Text("有待买食材") })
                }
                if (pendingShopping && records.none { list -> list.kRows("items").any { it.kText("state") == "needed" } }) {
                    ShadowEmptyState(Mark.Meal, "已加载的购物清单中没有待买食材。")
                }
            }
            for (group in order) {
              if (kind == KitchenKind.Lot && lotGroups[batchState]?.contains(group) == false) continue
              val matches = groups[group] ?: continue
              if (group.isNotEmpty()) item { Text("$group · ${matches.size} 项",style = MaterialTheme.typography.labelLarge) }
              val ordered = when {
                  kind == KitchenKind.Lot -> matches.sortedBy { it.kText("expires_on") }
                  kind == KitchenKind.List && pendingShopping -> matches.filter { list -> list.kRows("items").any { it.kText("state") == "needed" } }
                  else -> matches
              }
              items(ordered,key = { it.getString("id") }) { row ->
                val inspect = { open(row.kTarget(kind)) }
                when (kind) {
                    KitchenKind.List -> ShoppingProgress(row, inspect)
                    KitchenKind.Plan -> {
                        val entries = row.kRows("entries")
                        ShadowCard(onClick = inspect, padding = 14.dp) {
                            DataCaption("${row.getString("starts_on")} 至 ${row.getString("ends_on")}")
                            Text(row.getString("title"), style = MaterialTheme.typography.titleLarge)
                            Text("${entries.size} 餐", style = MaterialTheme.typography.titleSmall, color = Mark.Meal.ink)
                            for (entry in entries.sortedBy { it.kText("plan_date") }.take(3)) {
                                val meal = entry.kText("meal_type")?.let { mealLabels[it] }
                                Text(listOfNotNull(meal, entry.kText("title")).joinToString(" · "))
                            }
                        }
                    }
                    KitchenKind.Lot -> {
                        val expiry = row.kText("expires_on")?.let(LocalDate::parse)
                        val days = expiry?.toEpochDay()?.minus(model.day.toEpochDay())
                        val whenDue = when {
                            group == "已用完" -> null
                            days == null -> "到期日未记录"
                            days < 0 -> "已过期 ${-days} 天"
                            days == 0L -> "今天到期"
                            days <= 7 -> "$days 天后到期"
                            else -> null
                        }
                        val urgent = group != "已用完" && days != null && days <= 7
                        ShadowCard(onClick = inspect, padding = 14.dp) {
                            ShadowSplitRow(leading = {
                                Text(row.getString("name"), style = MaterialTheme.typography.titleMedium)
                                val detail = expiry?.let {
                                    if (it.year == model.day.year) "${it.monthValue}月${it.dayOfMonth}日到期" else "$it 到期"
                                } ?: whenDue.takeUnless { urgent }
                                if (detail != null) DataCaption(detail)
                            }, trailing = {
                                Text(row.qty(), color = Mark.Meal.ink, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                                if (urgent && whenDue != null) {
                                    val tone = if (days < 0) ShadowTone.Red else ShadowTone.Gold
                                    Surface(shape = MaterialTheme.shapes.small, color = tone.accent, contentColor = tone.onAccent) {
                                        Text(whenDue, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            })
                        }
                    }
                    KitchenKind.Recipe -> {
                        val ingredients = row.optJSONArray("items")?.mealRows()
                        val names = ingredients.orEmpty().mapNotNull { ingredient -> ingredient.kText("name")
                            ?: ingredient.optJSONObject("snapshot")?.kText("name") }
                        val summary = listOfNotNull(ingredients?.let { "${it.size} 项食材" }, names.take(4).joinToString("、").ifBlank { null }).joinToString(" · ")
                        ValueEntry(row.getString("title"), "${row.getString("servings").decimalText()} 份", summary, mark = Mark.Meal, open = inspect)
                    }
                }
              }
            }
        }
        if (error == null && kind == KitchenKind.Lot && model.stockTruncated) item {
            OutlinedButton(enabled = !model.loadingLots, onClick = model::moreLots) {
                Text(if (model.loadingLots) "正在读取批次…" else "加载更多库存")
            }
        }
        if (error == null && (kind == KitchenKind.Plan && records.size == 50 && !(tab == "day" && model.dayFiltered) ||
                kind == KitchenKind.List && (records.size == 100 || model.rows[KitchenKind.Plan]?.size == 50) || kind == KitchenKind.Recipe && records.size == 100))
            item { Text(if (kind == KitchenKind.Recipe) "当前最多展示 100 个匹配食谱，可搜索具体名称。" else "当前显示服务返回的最近记录。",style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable private fun ShoppingProgress(row: JSONObject, open: (() -> Unit)? = null) {
    val items = row.kRows("items")
    val counts = items.groupingBy { it.getString("state") }.eachCount()
    val needed = counts["needed"] ?: 0
    val bought = counts["bought"] ?: 0
    val skipped = counts["skipped"] ?: 0
    val note = row.kText("required_on")?.let { "按 $it 有效库存核对" }
        ?: row.kText("shortfall_on")?.let { "$it 缺货清单" }
    ValueEntry(if (open == null) "购物进度" else row.getString("title"), "待买 $needed 项",
        listOfNotNull("已买 $bought 项 · 跳过 $skipped 项",note).joinToString(" · "),
        valueFraction(bought.toBigDecimal(), (bought + needed).toBigDecimal()), mark = Mark.Meal, open = open)
}

@Composable private fun KitchenRecordButton(title: String, detail: String, open: () -> Unit) {
    ShadowCard(padding = 12.dp) {
        com.shadow.app.ShadowRow(Mark.Meal, title, note = detail, titleMaxLines = 3, open = open)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun KitchenDetails(model: LifeKitchenModel,target: KitchenTarget,row: JSONObject,
    open: (KitchenTarget)->Unit, purchase: (String)->Unit, openChild: (String,String,String)->Unit, logMeal: ()->Unit,
    discuss: @Composable (ResourceRef,String)->Unit) {
    var shopSearch by rememberSaveable(target.id) { mutableStateOf("") }
    var gapsOnly by rememberSaveable(target.id) { mutableStateOf(false) }
    val sub = model.childKind
    val selected = sub?.let { kitchenChild(row,it,requireNotNull(model.childId)) }
    LazyColumn(contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("${target.kind.label} · 修订 ${row.getInt("revision")}",style = MaterialTheme.typography.labelLarge) }
        val heading = selected?.kText(if (sub == "shopping_item") "name" else "title") ?: row.getString(if (target.kind == KitchenKind.Lot) "name" else "title")
        item { Text(heading,style = MaterialTheme.typography.headlineMedium) }
        if (selected == null) item { discuss(ResourceRef("life.${target.kind.wire}",target.id),"问助手") }
        else item { TextButton(onClick = { open(target) }) { Text("打开${target.kind.label} · ${row.getString("title")}") } }
        model.status?.let { item { Text(it,style = MaterialTheme.typography.bodySmall) } }
        when (target.kind) {
            KitchenKind.Plan -> {
                item { Text("${row.getString("starts_on")} 至 ${row.getString("ends_on")} · ${kitchenStates[row.getString("state")] ?: row.getString("state")}") }
                if (selected == null && KitchenAction.Build.capability in model.caps) item {
                    Button(onClick = { model.begin(KitchenAction.Build) }) { Text("生成购物清单") }
                }
                for ((date,entries) in (selected?.let(::listOf) ?: row.kRows("entries")).groupBy { it.getString("plan_date") }.toSortedMap()) {
                    item { Text(date,style = MaterialTheme.typography.titleMedium) }
                    items(entries,key = { it.getString("id") }) { entry ->
                        Column {
                            Text("${mealLabels[entry.getString("meal_type")]} · ${entry.getString("title")} · ${entry.getString("servings").decimalText()} 份")
                            discuss(ResourceRef("life.meal_plan_entry",entry.getString("id"),parentId = target.id),"讨论这餐")
                            val recipe = entry.kText("recipe_id")
                            val snapshot = entry.optJSONObject("recipe_snapshot")
                            val original = snapshot?.optJSONObject("recipe")
                            if (recipe != null && snapshot != null && original != null && original.kText("id") == recipe && original.getInt("revision") == entry.getInt("recipe_revision")) {
                                for (line in snapshot.kRows("items")) Text(listOf(line.getString("name"),line.qty("planned_quantity")).filter(String::isNotBlank).joinToString(" · "),style = MaterialTheme.typography.bodySmall)
                                if (KitchenKind.Recipe.readCapability in model.caps) TextButton(onClick = { open(KitchenTarget(KitchenKind.Recipe,recipe)) }) {
                                    Text("打开食谱 · 计划采用修订 ${entry.getInt("recipe_revision")}")
                                }
                            }
                        }
                    }
                }
            }
            KitchenKind.List -> {
                val plan = row.getString("meal_plan_id")
                item { TextButton(onClick = { open(KitchenTarget(KitchenKind.Plan,plan)) }) { Text("查看来源餐单 · 生成时修订 ${row.getInt("meal_plan_revision")}") } }
                if (selected == null) item { ShoppingProgress(row) }
                val allItems = selected?.let(::listOf) ?: row.kRows("items")
                val canFilter = selected == null && row.optString("state") != "cancelled"
                val query = listSearchKey(shopSearch)
                val shown = allItems.filter { line ->
                    !canFilter || line.optString("state") != "needed" ||
                        ((query.isEmpty() || query in listSearchKey(line.getString("name"))) && (!gapsOnly || shoppingNeed(row, line) != null))
                }
                val groups = shown.groupBy { it.getString("state") }
                val needed = allItems.filter { it.optString("state") == "needed" }
                if (canFilter && needed.isNotEmpty()) item("list-tools") {
                    Column {
                        if (needed.size > 1 || shopSearch.isNotEmpty()) OutlinedTextField(shopSearch, { shopSearch = it },
                            Modifier.fillMaxWidth(), singleLine = true, label = { Text("查找待买食材") })
                        if (gapsOnly || needed.any { shoppingNeed(row,it) == null }) {
                            ShadowFilterChip(gapsOnly, { gapsOnly = !gapsOnly }, { Text("隐藏库存充足项") })
                        }
                        if (groups["needed"].isNullOrEmpty()) DataCaption(if (query.isEmpty()) "当前待买项库存充足。" else "没有匹配的待买食材。")
                        CopyListButton("复制采购缺口", shown.mapNotNull { shoppingNeed(row,it) }, model.shoppingUpdates.isEmpty())
                    }
                }
                for (group in (shoppingStates.keys + groups.keys)) {
                  val lines = groups[group] ?: continue
                  if (selected == null) item { Text(shoppingStates[group] ?: group,style = MaterialTheme.typography.titleMedium) }
                  items(lines,key = { it.getString("id") }) { item ->
                    val id = item.getString("id")
                    val inline = model.draft?.takeIf { it.action == KitchenAction.Item && it.itemId == id }
                    val update = model.shoppingUpdates[id]
                    val receipt = update?.receipt ?: model.receipt.takeIf { inline != null }
                    val failure = update?.error ?: model.error.takeIf { inline != null }
                    val failed = receipt?.status == JournalStatus.FAILED || failure != null
                    val pending = update?.draft ?: inline
                    val state = pending?.value("state")?.takeIf { !failed } ?: item.getString("state")
                    Column {
                        Text(listOf(item.getString("name"),item.qty()).filter(String::isNotBlank).joinToString(" · "),style = MaterialTheme.typography.titleMedium)
                        if (state == "needed") shoppingStockLabel(row,item)?.let { label ->
                            val gap = item.optJSONObject("stock_check")?.kText("missing")?.toBigDecimalOrNull()
                            val color = when {
                                row.kText("required_on") == null || gap == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                gap.signum() == 0 -> ShadowTone.Green.ink
                                else -> ShadowTone.Orange.ink
                            }
                            Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
                        }
                        discuss(ResourceRef("life.shopping_item",item.getString("id"),parentId = target.id),"讨论这项")
                        val sources = item.optJSONArray("source_entry_ids")
                        if (sources != null) for (i in 0 until sources.length()) {
                            val source = sources.getString(i)
                            if (kitchenId.matches(source)) TextButton(onClick = { openChild("meal_plan_entry",source,plan) }) {
                                Text(if (sources.length() == 1) "查看来源餐次" else "查看来源餐次 ${i+1}")
                            }
                        }
                        val lot = item.kText("stock_lot_id")?.takeIf(kitchenId::matches)
                        if (lot != null) {
                            TextButton(onClick = { open(KitchenTarget(KitchenKind.Lot,lot)) }) { Text("已入库 · 查看批次") }
                        } else if (item.has("stock_lot_id") && state == "bought" && pending == null &&
                            row.kText("state") != "cancelled" && KitchenAction.Stock.capability in model.caps) {
                            OutlinedButton(onClick = { model.begin(KitchenAction.Stock,item) },
                                enabled = !model.busy && !model.hasSubmission) { Text("记录实际入库") }
                        }
                        if (!item.isNull("purchase_item_id")) Text("已关联购买明细，改为待买或跳过会解除该关联。",style = MaterialTheme.typography.bodySmall)
                        if (KitchenAction.Item.capability in model.caps && row.kText("state") != "cancelled") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for ((key,label) in shoppingStates)
                                ShadowFilterChip(selected = state == key, onClick = {
                                    model.updateShopping(item, key)
                                }, enabled = pending == null && !model.hasSubmission, label = { Text(label) }) }
                            if (pending != null) {
                                Text(failure ?: receipt?.message ?: "正在保存更改…", style = MaterialTheme.typography.bodySmall)
                                if (failed || receipt?.status == JournalStatus.QUEUED) {
                                    val retry = if (update != null) ({ model.retryShopping(id) })
                                        else if (receipt?.canCorrect == true || receipt?.conflict == true) model::backFromForm
                                        else if (!model.hasSubmission) model::submit else model::retry
                                    TextButton(onClick = retry, enabled = update?.running != true && !model.busy) {
                                        Text(if (receipt?.conflict == true || receipt?.canCorrect == true) "读取当前版本" else "按原请求重试")
                                    }
                                }
                            }
                        } else if (selected != null) Text(shoppingStates[state] ?: state)
                    }
                  }
                }
            }
            KitchenKind.Lot -> {
                item { Text("库存 ${row.qty()}",style = MaterialTheme.typography.titleLarge) }
                item { Text(row.kText("expires_on")?.let { "$it 到期" } ?: "到期日未记录") }
                row.kText("note")?.let { item { Text(it) } }
                row.kText("purchase_record_id")?.takeIf(kitchenId::matches)?.let { id -> item {
                    TextButton(onClick = { purchase(id) }) { Text("查看来源购买记录") }
                } }
                if (KitchenAction.Stock.capability in model.caps) item { OutlinedButton(onClick = { model.begin(KitchenAction.Stock) }) { Text("更新库存") } }
                if ("life.stock_recipes" in model.caps) item { KitchenStockRecipes(model,target,row.getInt("revision"),open) }
            }
            KitchenKind.Recipe -> {
                item { Text("${row.getString("servings").decimalText()} 份" + if (row.kText("state") == "archived") " · 已归档" else "") }
                if (row.kText("state") == "active" && "life.record_meal_from_recipe" in model.caps) item {
                    Button(onClick = logMeal) { Text("按这份食谱记一餐") }
                }
                if (row.kText("state") == "active" && KitchenAction.Plan.capability in model.caps) item {
                    Button(onClick = { model.begin(KitchenAction.Plan) }) { Text("用这份食谱排餐") }
                }
                if (KitchenAction.Recipe.capability in model.caps) item { TextButton(onClick = { model.begin(KitchenAction.Recipe) }) { Text("修订食谱") } }
                item { RecipeCooking(row) }

            }
        }
    }
}
