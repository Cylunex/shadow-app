package com.shadow.app.life

import com.shadow.app.ShadowTopAppBar

import com.shadow.app.ShadowEmptyState
import com.shadow.app.Mark

import com.shadow.app.ShadowFilterChip
import com.shadow.app.ShadowChipRow
import com.shadow.app.ShadowCard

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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

class LifeReviewActivity : ComponentActivity() {
    companion object {
        internal fun intent(context: Context, owner: ProductSession, section: LifeReviewSection = LifeReviewSection.Reviews,
                            id: String? = null, date: LocalDate? = null): Intent {
            require(id == null || section.card != null)
            return Intent(context,LifeReviewActivity::class.java).putExtra("section",section.name)
                .putExtra("record",id?.let(::reviewId)).putExtra("date",date?.toString())
                .putExtra("owner",owner.accountId).putExtra("subject",owner.subjectId).putExtra("generation",owner.generation)
        }
    }
    private val model by viewModels<LifeReviewModel>()
    override fun onResume() { super.onResume(); model.reload() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { BotTheme {
            WatchLifeBrowseOwner(application as ShadowApp, model::ownerChanged)
            val launchChild = rememberLifeChildLauncher(this@LifeReviewActivity)
            val back = com.shadow.app.rememberDraftBack(model.owner != null && model.draftChanged && model.receipt == null, model.edit != null && model.busy) {
                if (model.edit != null && model.owner != null) model.discard() else finish()
            }
            BackHandler(onBack=back)
            Scaffold(topBar={ ShadowTopAppBar(title={ Text(model.edit?.title ?: model.section.title) },navigationIcon={
                IconButton(onClick=back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }, actions = {
                if (model.edit == null && model.receipt == null) {
                    IconButton(onClick = model::reload, enabled = !model.busy) { Icon(Icons.Outlined.Refresh, "刷新记录") }
                }
            }) }) { padding ->
                val owner=model.owner
                key(model.section,model.id,model.edit,model.date,model.days,model.metric,model.cursor,model.domain,model.on) {
                    Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.error?.let {
                            JournalError(it, model::reload)
                            if (model.page != null && model.edit == null) DataCaption("刷新失败，显示上次读取的内容。")
                        }
                        if (owner != null && model.edit == null) ReviewNavigation(model)
                        if (owner != null && (model.page != null || model.edit != null || model.receipt != null)) {
                            val store=remember(owner) { LifeReviewStore(application as ShadowApp,owner) }
                            val receipt=model.receipt
                            when {
                                receipt != null -> {
                                    Text(when (receipt.status) {
                                        JournalStatus.COMMITTED -> "已保存到生活账号"
                                        JournalStatus.QUEUED -> "已存本机，等待同步"
                                        JournalStatus.FAILED -> if (receipt.conflict) "原记录已经更新" else "保存失败"
                                    }, style=MaterialTheme.typography.titleLarge)
                                    if (receipt.status==JournalStatus.COMMITTED) Button(onClick=model::openSaved) { Text("查看已保存的记录") }
                                    if (receipt.status==JournalStatus.FAILED) {
                                        Text(receipt.message)
                                        if (!receipt.canCorrect && !receipt.conflict) OutlinedButton(onClick=model::retry) { Text("重试同步") }
                                        else OutlinedButton(onClick=model::discard) { Text("重新读取并填写") }
                                    }
                                    if (receipt.status==JournalStatus.QUEUED) Text("同步完成后可以在这里查看原记录。")
                                }
                                model.edit != null && model.draft != null -> ReviewEditor(model,store)
                                model.page != null -> {
                                    val open: (LifeReviewSection,String?,LocalDate?) -> Unit = { section,id,on ->
                                        launchChild(intent(this@LifeReviewActivity,owner,section,id,on))
                                    }
                                    ReviewContent(model,requireNotNull(model.page),store,open,
                                        occurrence={ launchChild(LifeFinanceActivity.intent(this@LifeReviewActivity,owner,LifeFinanceSection.Occurrences,it.id,it.day)) },
                                        report={ id, rev, page -> launchChild(LifeReferenceActivity.forAccount(this@LifeReviewActivity,id,owner.accountId,owner.subjectId,rev.toLong(),page)) },
                                        similar={ name,unit -> launchChild(intent(this@LifeReviewActivity,owner,LifeReviewSection.Labs)
                                            .putExtra("metric",name).putExtra("unit",unit.orEmpty())) },
                                        meals={day -> launchChild(LifeWorkspaceActivity.mealsOn(this@LifeReviewActivity,day,owner))},
                                        project={ target -> launchChild(LifeDayDetailActivity.intent(this@LifeReviewActivity,owner,target)) })
                                    val card=model.section.card; val id=model.id
                                    if (card != null && id != null) LifeRecordDiscussion(this@LifeReviewActivity,owner,ResourceRef(card,id))
                                }
                            }
                        }
                    }
                }
            }
        } }
    }
}

@Composable private fun IntervalReminder(event: JSONObject, day: LocalDate) {
    if (event.optBoolean("archived")) return
    val n = event.reviewText("remind_after_days") ?: return
    val next = event.reviewText("next_due_on")
    if (next == null) DataCaption("首次记录后 $n 天提醒")
    else {
        val due = next <= day.toString()
        Text("间隔 $n 天 · $next" + (if (due) " 已到期" else ""),
            color = if (due) com.shadow.app.ShadowTone.Orange.ink else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable private fun SectionHeading(title:String) { Text(title,style=MaterialTheme.typography.titleLarge) }
@Composable internal fun ReviewRow(title: String, info: String, onClick: (() -> Unit)? = null) {
    ReviewCard(title, info, {}, onClick)
}

@Composable private fun ReviewCard(title: String, info: String, extra: @Composable () -> Unit, onClick: (() -> Unit)?) {
    ShadowCard(onClick = onClick, padding = 14.dp) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (info.isNotBlank()) DataCaption(info)
            }
            if (onClick != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.outline)
        }
        extra()
    }
}

@Composable private fun ReviewNavigation(model: LifeReviewModel) {
    val section = model.section
    if (model.id == null || section == LifeReviewSection.Intervals) {
        when (section) {
            LifeReviewSection.Reviews -> ReviewFilters(model.domain, model.on, model::filterReviews)
            LifeReviewSection.Labs -> model.metric?.let { SectionHeading("同项历次结果 · $it") }
            LifeReviewSection.Private -> PrivateHistoryMonth(model.date, LocalDate.now(model.zone), model::selectDay)
            LifeReviewSection.Episodes -> Unit
            else -> JournalDateSelector(model.date, model::selectDay, step = section == LifeReviewSection.Recovery)
        }
        if (section == LifeReviewSection.Weekly) {
            val start = reviewMonday(model.date)
            SectionHeading("$start 至 ${start.plusDays(6)}")
            Row {
                TextButton(onClick = { model.selectDay(start.minusWeeks(1)) }) { Text("上一周") }
                TextButton(onClick = { model.selectDay(start.plusWeeks(1)) }) { Text("下一周") }
            }
        } else if (section == LifeReviewSection.Wellness) {
            com.shadow.app.TrendRangePicker(model.date, model.days, onPick = model::window)
        }
    }
    if (model.page == null && model.paginated) TextButton(onClick = { model.paginate(null) }) { Text("回到第一页") }
}

@Composable private fun ReviewContent(model: LifeReviewModel, page: ReviewPage, store: LifeReviewStore,
    open:(LifeReviewSection,String?,LocalDate?)->Unit,occurrence:(AgendaBill)->Unit,report:(String,Int,Int)->Unit,similar:(String,String?)->Unit,meals:(LocalDate)->Unit,project:(DayRecordTarget)->Unit) {
    val section=model.section; val detail=model.id!=null
    val row=page.rows.firstOrNull()
    val create = when (section) {
        LifeReviewSection.Reviews -> ReviewEdit.Review to "生成一份复盘"
        LifeReviewSection.Intervals -> ReviewEdit.Event to "新增间隔事项"
        LifeReviewSection.Labs -> ReviewEdit.Lab to "从报告填写指标"
        LifeReviewSection.Episodes -> ReviewEdit.Episode to "记录一次不适"
        else -> null
    }
    val addAction: (@Composable () -> Unit)? = create?.let { (edit, label) -> {
        Button(onClick = { model.begin(edit) }) { Text(label) }
    } }
    if (!detail && page.rows.isNotEmpty()) addAction?.invoke()
    when (section) {
        LifeReviewSection.Reviews -> if (!detail) {
            LifeShortcutGroup("近期回顾", listOf(LifeShortcut(Mark.Health, "比较饮食、睡眠与训练") {
                open(LifeReviewSection.Wellness, null, model.date)
            }, LifeShortcut(Mark.Life, "查看每周行动") { open(LifeReviewSection.Weekly, null, model.date) }))
            for (r in page.rows) ReviewRow("${r.getString("from_on")} 至 ${r.getString("to_on")}",
                "${domainLabels(r)} · 第 ${r.getInt("revision")} 版 · ${r.getString("time_zone")}") { open(section,r.getString("id"),null) }
        } else row?.let { snapshot ->
            if (model.reused) DataCaption("已有相同日期、时区和领域的复盘，已打开原快照。")
            ReviewComparison(snapshot, model.zone.id,
                read = { period, version -> store.match(snapshot, period, version) },
                prepare = { model.begin(ReviewEdit.Review, it) }, open = project)
            OutlinedButton(onClick={model.begin(ReviewEdit.Review,snapshot)}) { Text("用最新记录重算") }
        }
        LifeReviewSection.Wellness -> {
            WellnessComparison(page.info.getJSONObject("current"),page.info.getJSONObject("previous"))
            WellnessDayEvidence(page.info,model.date,meals,project)
            limitations(page.info).forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
        }
        LifeReviewSection.Weekly -> {
            Text(row?.getString("statement") ?: "这一周还没有约定。")
            row?.let { Text(if (it.optString("state")=="archived") "已归档" else outcome(it.reviewText("goal_outcome"))) }
            if (row?.optString("state")!="archived") Button(onClick={model.begin(ReviewEdit.Week,row)}) { Text(if (row==null) "写下本周行动" else "更新行动与结果") }
            WeekAgenda(store,model.date,model.zone,project,occurrence)
        }
        LifeReviewSection.Intervals -> if (!detail) {
            for (r in page.rows) {
                val last=r.reviewRows("history").firstOrNull()
                ShadowCard(onClick = { open(section, r.getString("id"), model.date) }, padding = 0.dp) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.getString("name"), style = MaterialTheme.typography.titleMedium)
                        if (r.optBoolean("archived")) DataCaption("已归档")
                        if (last != null) {
                            Text("${last.getInt("days_ago")} 天", style = MaterialTheme.typography.headlineSmall)
                            DataCaption("距所选日 · 上次 ${last.getString("occurred_on")}")
                        } else DataCaption("还没有发生记录")
                        IntervalReminder(r,model.date)
                    }
                }
            }
        } else row?.let { event ->
            SectionHeading(event.getString("name"))
            IntervalReminder(event,model.date)
            event.optJSONObject("cadence_summary")?.let { summary ->
                DataCaption("累计 ${summary.getInt("count")} 次 · 分布在 ${summary.getInt("days")} 天")
                summary.reviewText("median")?.let { typical ->
                    Text("典型间隔 $typical 天（中位数）")
                    DataCaption("最短 ${summary.getInt("shortest")} 天 · 最长 ${summary.getInt("longest")} 天")
                }
            }
            if (!event.optBoolean("archived")) Button(onClick={model.begin(ReviewEdit.Occurrence,JSONObject().put("event_id",event.getString("id")))}) { Text("记一次") }
            OutlinedButton(onClick={model.begin(ReviewEdit.Event,event)}){ Text("编辑事项") }
            val history = event.reviewRows("history")
            val intervals = history.mapNotNull { it.reviewText("interval_days")?.toIntOrNull() }
            val longest = intervals.maxOrNull() ?: 0
            for (h in history) {
                ShadowCard(padding = 0.dp) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(h.getString("occurred_on"), style = MaterialTheme.typography.titleMedium)
                        h.reviewText("interval_days")?.toIntOrNull()?.let { days ->
                            DataCaption("距前次 $days 天")
                            if (longest > 0) ComparisonBar(days.toFloat() / longest)
                        }
                        h.reviewText("note")?.let { Text(it) }
                        h.reviewText("source_kind")?.let { DataCaption(if (it == "service_card_use") "来自服务卡使用记录" else "来自物品记录") }
                        TextButton(onClick={project(dayRecordForCard("interval_occurrence",h.getString("id"),event.getString("id")))}) { Text("打开发生记录") }
                        TextButton(onClick={model.begin(ReviewEdit.Occurrence,JSONObject(h.toString()).put("event_id",event.getString("id")))}) { Text("编辑发生记录") }
                    }
                }
            }
            if (event.reviewRows("history").isEmpty()) Text("截至所选日，还没有发生记录。")
        }
        LifeReviewSection.Labs -> if (!detail) {
            page.rows.forEachIndexed { index, row ->
                LabReading(row, "${row.getString("tested_on")} · ${row.getString("report_title")}", index < page.rows.lastIndex) {
                    open(section, row.getString("id"), null)
                }
            }
        } else row?.let {
            SectionHeading(it.getString("raw_name")); LabHeadline(it, labValue(it))
            Text("检验日期 ${it.getString("tested_on")}"); it.reviewText("reference")?.let{ref->Text("原报告参考范围 $ref")}
            ReviewRow(it.getString("report_title"),"录入时为第 ${it.getInt("report_revision")} 版 · 第 ${it.getInt("page")} 页"){report(it.getString("report_id"),it.getInt("report_revision"),it.getInt("page"))}
            OutlinedButton(onClick={similar(it.getString("raw_name"),it.reviewText("unit"))}){Text("查看同指标、同单位的历史")}
            OutlinedButton(onClick={model.begin(ReviewEdit.Lab,it)}){Text("更正这项指标")}
        }
        LifeReviewSection.Episodes -> if (!detail) {
            for (r in page.rows) ReviewRow(r.getString("title"),"${r.getString("started_on")} 至 ${r.reviewText("ended_on") ?: "尚未结束"}") {open(section,r.getString("id"),null)}
        } else row?.let {
            SectionHeading(it.getString("title"))
            Text("${it.reviewText("started_at") ?: it.getString("started_on")} 至 ${it.reviewText("ended_at") ?: it.reviewText("ended_on") ?: "尚未结束"}")
            Text("记录时区 ${it.getString("time_zone")}")
            it.reviewText("note")?.let { note->Text(note) }
            for ((date, points) in it.reviewRows("points").sortedBy { p -> java.time.Instant.parse(p.getString("at")) }
                .groupBy { p -> pointTime(p,it.getString("time_zone")).substringBefore(" ") }) {
                Text(date, style=MaterialTheme.typography.titleMedium)
                for (point in points) ItineraryLine(pointTime(point,it.getString("time_zone")).substringAfter(" "),"进展",
                    point.reviewText("severity")?.let { score -> "程度 $score/10" } ?: "记录",point.reviewText("note"))
            }
            Button(onClick={model.begin(ReviewEdit.Episode,it)}) { Text("补充进展或结束时间") }
        }
        LifeReviewSection.Evening -> EveningReview(model,page,project)
        LifeReviewSection.Recovery -> {
            DataCaption("按起床日与时区 ${model.zone.id} 归档")
            val averages = morningAverages(page.rows, model.date)
            if (averages.isNotEmpty()) {
                Text("日均值 · 括号内为记录天数", style = MaterialTheme.typography.titleMedium)
                for (line in averages) Text(line, style = MaterialTheme.typography.bodyMedium)
            }
            var morningView by rememberSaveable(model.date) { mutableStateOf("all") }
            val missing = page.rows.filter { it.isNull("checkin") }
            val sleepOnly = missing.filterNot { it.isNull("sleep") }
            ShadowChipRow {
                for ((key,label) in linkedMapOf("all" to "全部 ${page.rows.size} 天","missing" to "未填晨评 ${missing.size} 天",
                    "sleep" to "已记睡眠未晨评 ${sleepOnly.size} 天")) {
                    ShadowFilterChip(morningView == key, { morningView = key }, { Text(label) })
                }
            }
            val shown = when (morningView) { "missing" -> missing; "sleep" -> sleepOnly; else -> page.rows }
            if (shown.isEmpty()) DataCaption("没有符合筛选的日期。")
            for (r in shown) {
                val c=r.optJSONObject("checkin")
                val info=listOfNotNull(durationLabel(r.optJSONObject("sleep")?.reviewText("minutes"))?.let { "睡眠 $it" },
                    c?.reviewText("energy_level")?.let {"精力 $it/10"},c?.reviewText("sleep_quality")?.let {"睡眠质量 $it/10"},c?.reviewText("notes"))
                ReviewCard(r.getString("wake_date"), info.joinToString(" · ").ifEmpty { "填写晨起感受" }, extra = {
                    r.optJSONObject("sleep")?.let { night ->
                        TextButton(onClick = { project(DayRecordTarget("health", "sleep_session", night.getString("id"), null)) }) {
                            Text("查看当晚睡眠阶段")
                        }
                    }
                }) { model.begin(ReviewEdit.Morning, r) }
            }
            LifeShortcutGroup("健康档案", listOf(
                LifeShortcut(Mark.Health, "晚间训练与次晨睡眠") { open(LifeReviewSection.Evening, null, model.date) },
                LifeShortcut(Mark.Library, "体检指标") { open(LifeReviewSection.Labs, null, model.date) },
                LifeShortcut(Mark.Health, "不适记录") { open(LifeReviewSection.Episodes, null, model.date) },
            ))
        }
        LifeReviewSection.Private -> PrivateHistoryCalendar(page,model.date,LocalDate.now(model.zone),project)
    }
    if (!detail && page.rows.isEmpty() && section !in listOf(LifeReviewSection.Wellness,LifeReviewSection.Weekly,LifeReviewSection.Private)) {
        val emptyTitle = when (section) {
            LifeReviewSection.Reviews -> if (model.domain != null || model.on != null) "没有符合条件的复盘。" else "还没有生活复盘。"
            LifeReviewSection.Intervals -> "还没有间隔事项。"
            LifeReviewSection.Labs -> "没有符合条件的体检指标。"
            LifeReviewSection.Episodes -> "还没有不适记录。"
            else -> "还没有记录。"
        }
        ShadowEmptyState(if (section == LifeReviewSection.Reviews) Mark.Life else Mark.Health, emptyTitle, addAction)
    }
    if (model.paginated) TextButton(onClick={model.paginate(null)}) { Text("回到第一页") }
    page.next?.let { next -> OutlinedButton(onClick={model.paginate(next)}) { Text("查看下一页") } }
}
