package com.shadow.app.life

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
            val launchChild = rememberLifeChildLauncher(this@LifeReviewActivity)
            val back = { if (model.edit != null && model.owner != null && !model.busy) model.discard() else finish() }
            BackHandler(onBack=back)
            Scaffold(topBar={ TopAppBar(title={ Text(model.edit?.title ?: model.section.title) },navigationIcon={
                IconButton(onClick=back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                val owner=model.owner
                key(model.section,model.id,model.edit,model.date,model.days,model.metric) {
                    Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (model.error != null) JournalError(requireNotNull(model.error),model::reload)
                        if (owner != null && !model.busy) {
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
                                        occurrence={ launchChild(LifeFinanceActivity.intent(this@LifeReviewActivity,owner,LifeFinanceSection.Occurrences,it,model.date)) },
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

@Composable private fun SectionHeading(title:String) { Text(title,style=MaterialTheme.typography.titleLarge) }
@Composable internal fun ReviewRow(title:String, info:String, onClick:(()->Unit)?=null) {
    val content: @Composable ()->Unit = {
        Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(title,style=MaterialTheme.typography.titleMedium)
            if (info.isNotBlank()) Text(info,style=MaterialTheme.typography.bodyMedium)
        }
    }
    if (onClick==null) OutlinedCard(content={ content() }) else OutlinedCard(onClick=onClick,content={ content() })
}

@Composable private fun ReviewContent(model: LifeReviewModel, page: ReviewPage, store: LifeReviewStore,
    open:(LifeReviewSection,String?,LocalDate?)->Unit,occurrence:(String)->Unit,report:(String,Int,Int)->Unit,similar:(String,String?)->Unit,meals:(LocalDate)->Unit,project:(DayRecordTarget)->Unit) {
    val section=model.section; val detail=model.id!=null
    val row=page.rows.firstOrNull()
    if (!detail && section in listOf(LifeReviewSection.Weekly,LifeReviewSection.Private,LifeReviewSection.Recovery,LifeReviewSection.Wellness,LifeReviewSection.Evening) || section==LifeReviewSection.Intervals)
        JournalDateSelector(model.date,model::selectDay,step=section==LifeReviewSection.Recovery)
    when (section) {
        LifeReviewSection.Reviews -> if (!detail) {
            Button(onClick={model.begin(ReviewEdit.Review)}){Text("生成一份复盘")}
            OutlinedButton(onClick={open(LifeReviewSection.Wellness,null,model.date)}) { Text("比较饮食、睡眠与训练") }
            OutlinedButton(onClick={open(LifeReviewSection.Weekly,null,model.date)}) { Text("查看每周行动") }
            for (r in page.rows) ReviewRow("${r.getString("from_on")} 至 ${r.getString("to_on")}",domainLabels(r)) {open(section,r.getString("id"),null)}
            if (page.rows.size==50) Text("当前显示最近 50 份复盘。")
        } else row?.let {
            SectionHeading("${it.getString("from_on")} 至 ${it.getString("to_on")}")
            Text(domainLabels(it)+" · "+it.getString("time_zone"))
            ReviewFacts(it)
            ReviewEvidence(it,project)
            OutlinedButton(onClick={model.begin(ReviewEdit.Review,it)}) { Text("用最新记录重算") }
        }
        LifeReviewSection.Wellness -> {
            Row { for (n in listOf(7,30,90)) TextButton(enabled=n!=model.days,onClick={model.window(n)}) { Text("$n 天") } }
            for ((key,title) in listOf("current" to "本期","previous" to "前一期")) {
                val period=page.info.getJSONObject(key)
                SectionHeading("$title · ${period.getString("from")} 至 ${period.getString("to")}")
                for (line in wellnessLines(period)) Text(line)
            }
            WellnessDayEvidence(page.info,model.date,meals,project)
            limitations(page.info).forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
        }
        LifeReviewSection.Weekly -> {
            val start=reviewMonday(model.date)
            SectionHeading("$start 至 ${start.plusDays(6)}")
            Row { TextButton(onClick={model.selectDay(start.minusWeeks(1))}) { Text("上一周") }; TextButton(onClick={model.selectDay(start.plusWeeks(1))}) { Text("下一周") } }
            Text(row?.getString("statement") ?: "这一周还没有约定。")
            row?.let { Text(if (it.optString("state")=="archived") "已归档" else outcome(it.reviewText("goal_outcome"))) }
            if (row?.optString("state")!="archived") Button(onClick={model.begin(ReviewEdit.Week,row)}) { Text(if (row==null) "写下本周行动" else "更新行动与结果") }
            WeekAgenda(store,model.date,model.zone,project,occurrence)
        }
        LifeReviewSection.Intervals -> if (!detail) {
            Button(onClick={model.begin(ReviewEdit.Event)}) { Text("新增间隔事项") }
            for (r in page.rows) {
                val last=r.reviewRows("history").firstOrNull()
                ReviewRow(r.getString("name"),if (r.optBoolean("archived")) "已归档" else last?.let { "上次 ${it.getString("occurred_on")} · 距所选日 ${it.getInt("days_ago")} 天" } ?: "还没有发生记录") { open(section,r.getString("id"),model.date) }
            }
        } else row?.let { event ->
            SectionHeading(event.getString("name"))
            if (!event.optBoolean("archived")) Button(onClick={model.begin(ReviewEdit.Occurrence,JSONObject().put("event_id",event.getString("id")))}) { Text("记一次") }
            OutlinedButton(onClick={model.begin(ReviewEdit.Event,event)}){ Text("编辑事项") }
            for (h in event.reviewRows("history")) {
                TextButton(onClick={project(dayRecordForCard("interval_occurrence",h.getString("id"),event.getString("id")))}) { Text("打开发生记录") }
                val info=listOfNotNull(h.reviewText("interval_days")?.let{"距前次 $it 天"},h.reviewText("note"),
                    h.reviewText("source_kind")?.let { if(it=="service_card_use") "来自服务卡使用记录" else "来自物品记录" }).joinToString(" · ")
                ReviewRow(h.getString("occurred_on"),info) {
                    model.begin(ReviewEdit.Occurrence,JSONObject(h.toString()).put("event_id",event.getString("id")))
                }
            }
            if (event.reviewRows("history").isEmpty()) Text("截至所选日，还没有发生记录。")
        }
        LifeReviewSection.Labs -> if (!detail) {
            model.metric?.let { SectionHeading("同项历次结果 · $it") }
            Button(onClick={model.begin(ReviewEdit.Lab)}) { Text("从报告填写指标") }
            for (r in page.rows) ReviewRow("${r.getString("raw_name")} · ${labValue(r)}","${r.getString("tested_on")} · ${r.getString("report_title")}") { open(section,r.getString("id"),null) }
        } else row?.let {
            SectionHeading(it.getString("raw_name")); Text(labValue(it),style=MaterialTheme.typography.headlineMedium)
            Text("检验日期 ${it.getString("tested_on")}"); it.reviewText("reference")?.let{ref->Text("原报告参考范围 $ref")}
            ReviewRow(it.getString("report_title"),"录入时为第 ${it.getInt("report_revision")} 版 · 第 ${it.getInt("page")} 页"){report(it.getString("report_id"),it.getInt("report_revision"),it.getInt("page"))}
            OutlinedButton(onClick={similar(it.getString("raw_name"),it.reviewText("unit"))}){Text("查看同指标、同单位的历史")}
            OutlinedButton(onClick={model.begin(ReviewEdit.Lab,it)}){Text("更正这项指标")}
        }
        LifeReviewSection.Episodes -> if (!detail) {
            Button(onClick={model.begin(ReviewEdit.Episode)}) { Text("记录一次不适") }
            for (r in page.rows) ReviewRow(r.getString("title"),"${r.getString("started_on")} 至 ${r.reviewText("ended_on") ?: "尚未结束"}") {open(section,r.getString("id"),null)}
        } else row?.let {
            SectionHeading(it.getString("title"))
            Text("${it.reviewText("started_at") ?: it.getString("started_on")} 至 ${it.reviewText("ended_at") ?: it.reviewText("ended_on") ?: "尚未结束"}")
            Text("记录时区 ${it.getString("time_zone")}")
            it.reviewText("note")?.let { note->Text(note) }
            for (p in it.reviewRows("points")) ReviewRow(pointTime(p,it.getString("time_zone")),pointSummary(p))
            Button(onClick={model.begin(ReviewEdit.Episode,it)}) { Text("补充进展或结束时间") }
        }
        LifeReviewSection.Evening -> EveningReview(model,page,project)
        LifeReviewSection.Recovery -> {
            OutlinedButton(onClick={open(LifeReviewSection.Evening,null,model.date)}){Text("晚间训练与次晨睡眠")}
            Text("按起床日与时区 ${model.zone.id} 归档")
            for (r in page.rows) {
                val c=r.optJSONObject("checkin")
                val info=listOfNotNull(r.optJSONObject("sleep")?.let { "睡眠 ${it.getInt("minutes")} 分钟" },
                    c?.reviewText("energy_level")?.let {"精力 $it/10"},c?.reviewText("sleep_quality")?.let {"睡眠质量 $it/10"},c?.reviewText("notes"))
                ReviewRow(r.getString("wake_date"),info.joinToString(" · ").ifEmpty{"填写晨起感受"}) { model.begin(ReviewEdit.Morning,r) }
                r.optJSONObject("sleep")?.let{night->TextButton(onClick={project(DayRecordTarget("health","sleep_session",night.getString("id"),null))}){Text("查看当晚睡眠阶段")}}
            }
        }
        LifeReviewSection.Private -> {
            SectionHeading("${model.date.year} 年 ${model.date.monthValue} 月")
            Row {TextButton(onClick={model.selectDay(model.date.minusMonths(1))}){Text("上个月")};TextButton(onClick={model.selectDay(model.date.plusMonths(1))}){Text("下个月")} }
            Text("有记录 ${page.info.getInt("recorded_days")} 天 · 共 ${page.info.getInt("total_count")} 次")
            page.info.reviewText("latest_on")?.let { Text("本月最近一次 $it") }
            for (r in page.rows) ReviewRow(r.getString("occurred_on"),listOfNotNull(if (r.getBoolean("explicit_denial")) "本人明确记录无" else "${r.getInt("done_count")} 次",
                r.reviewText("duration_minutes")?.let {"$it 分钟"},r.reviewText("note")).joinToString(" · "))
            if(page.info.optBoolean("truncated"))Text("当月明细仅显示最近 1000 条，合计覆盖整月。")
            Text("来源为已同步的私密历史。没有记录的日期保留为空。",style=MaterialTheme.typography.bodySmall)
        }
    }
    if (!detail && page.rows.isEmpty() && section !in listOf(LifeReviewSection.Wellness,LifeReviewSection.Weekly,LifeReviewSection.Private))
        Text("还没有记录。")
    if (model.paginated) TextButton(onClick={model.paginate(null)}) { Text("回到第一页") }
    page.next?.let { next -> OutlinedButton(onClick={model.paginate(next)}) { Text("查看下一页") } }
}
