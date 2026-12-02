package com.shadow.app.life

import com.shadow.app.ShadowTextField
import com.shadow.app.ShadowFilterChip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shadow.bot.ResourceRef
import com.shadow.app.BotTheme
import com.shadow.life.ProductSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

class LifePersonalActivity : ComponentActivity() {
    companion object {
        internal fun clip(context:Context, session:ProductSession, recordingId:String, startMs:Int, endMs:Int, title:String):Intent {
            require(Regex("[a-z][a-z0-9_]{7,127}").matches(recordingId) && startMs>=0 && endMs>startMs)
            return intent(context,session,LocalDate.now()).putExtra("segment",recordingId).putExtra("clipStart",startMs)
                .putExtra("clipEnd",endMs).putExtra("clipTitle",title.take(200))
        }
        internal fun record(context:Context, session:ProductSession, kind:String, id:String):Intent {
            requireNotNull(PersonalSource.find(kind)).path(id)
            return intent(context,session,LocalDate.now()).putExtra("source",kind).putExtra("sourceId",id)
        }
        internal fun intent(context: Context, session: ProductSession, day: LocalDate) =
            Intent(context,LifePersonalActivity::class.java).putExtra("owner",session.accountId).putExtra("subject",session.subjectId)
                .putExtra("generation",session.generation).putExtra("day",day.toString())
    }
    private val model by viewModels<LifePersonalModel>()
    override fun onResume() { super.onResume(); model.checkOwner() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE); enableEdgeToEdge()
        setContent { BotTheme {
            val group = model.group
            val step = model.action
            val owner = model.owner
            val launch = rememberLifeChildLauncher(this)
            val scope = rememberCoroutineScope()
            fun back() = when {
                owner == null || model.viewingSource -> finish()
                step != null -> model.openAction(-1)
                group != null -> model.openGroup(-1)
                else -> finish()
            }
            BackHandler { back() }
            Scaffold(topBar = { TopAppBar(title = { Text(if (model.viewingSource) model.sourceRecord?.let(::personalRowTitle) ?: "原记录" else step?.title ?: group?.title ?: "个人记录") },navigationIcon = {
                IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack,"返回") }
            }) }) { padding ->
                key(group?.title,step?.title) {
                    LazyColumn(Modifier.padding(padding).fillMaxSize(),contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            owner == null -> item { Text(model.error ?: "正在读取生活账号…") }
                            model.viewingSource -> item {
                                val row = model.sourceRecord
                                when {
                                    model.error != null -> JournalError(requireNotNull(model.error),model::checkOwner)
                                    row == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                    else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        PersonalRecordFacts(row)
                                        if (model.source == PersonalSource.Clip) LifeClipPlayback(application as com.shadow.life.ShadowApp,owner,row)
                                        TextButton(onClick = model::useSource) { Text("使用这条记录") }
                                        LifeRecordDiscussion(this@LifePersonalActivity,owner,ResourceRef("life.${requireNotNull(model.source).kind}",requireNotNull(model.sourceId)))
                                    }
                                }
                            }
                            group == null -> itemsIndexed(model.groups) { index,item ->
                                ListItem(headlineContent = { Text(item.title) },
                                    supportingContent = { Text(item.actions.take(3).joinToString(" · ") { it.title }) },
                                    modifier = Modifier.clickable { model.openGroup(index) })
                            }
                            step == null -> {
                                if (model.pickedTitle.isNotEmpty()) item { Text("已选 · ${model.pickedTitle}") }
                                itemsIndexed(group.actions) { index,item ->
                                    ListItem(headlineContent = { Text(item.title) },modifier = Modifier.clickable { model.openAction(index) })
                                }
                            }
                            else -> {
                                val frozen = model.busy || model.receiptId != null
                                items(step.fields) { field ->
                                    PersonalInput(field,model.values[field.key].orEmpty(),!frozen) { model.edit(field.key,it) }
                                }
                                if (model.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                model.error?.let { item { Text(it,color = MaterialTheme.colorScheme.error) } }
                                if (model.receiptId == null) item {
                                    Button(enabled = !model.busy,onClick = { model.run() }) { Text(if (step.path == null) "保存" else "查询") }
                                } else item {
                                    Text(model.receipt?.message ?: "正在读取提交回执…")
                                    if (model.receipt?.status == JournalStatus.COMMITTED) TextButton(onClick = {
                                        scope.launch {
                                            try {
                                                val target = model.committed()
                                                if (target != null) launch(LifeDayDetailActivity.intent(this@LifePersonalActivity,owner,target))
                                                else model.openAction(-1)
                                            } catch (cancel: CancellationException) { throw cancel }
                                            catch (e:Exception) { model.error = e.message }
                                        }
                                    }) { Text("查看已保存的记录") }
                                    TextButton(onClick = { model.openAction(-1) }) { Text("返回${group.title}") }
                                }
                                if (model.queried && model.rows.isEmpty()) item { Text("当前条件下没有记录。") }
                                items(model.rows) { row ->
                                    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(personalRowTitle(row),style = MaterialTheme.typography.titleMedium)
                                        PersonalRecordFacts(row)
                                        val target = step.target(row,model.values)
                                        if (target != null) {
                                            TextButton(onClick = { launch(LifeDayDetailActivity.intent(this@LifePersonalActivity,owner,target)) }) { Text("打开原记录") }
                                            target.cardRef()?.let { LifeRecordDiscussion(this@LifePersonalActivity,owner,it) }
                                        }
                                        val editable = step.capability != "life.offline_day" || row.optBoolean("editable")
                                        if (step.pick.isNotEmpty() && editable) TextButton(onClick = { model.pick(row) }) {
                                            Text(step.edit?.let { cap -> group.actions.find { it.capability == cap && it.path == null }?.title } ?: "选用这条记录")
                                        }
                                        if (step.capability == "health.lab_results") Row {
                                            TextButton(onClick = { model.choose("left_id",row.getString("id")) }) { Text("选为第一项") }
                                            TextButton(onClick = { model.choose("right_id",row.getString("id")) }) { Text("选为第二项") }
                                        }
                                    } }
                                }
                                if (model.next.isNotEmpty()) item { OutlinedButton(enabled = !model.busy,onClick = { model.run(true) }) { Text("下一页") } }
                            }
                        }
                    }
                }
            }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PersonalInput(field: PersonalField, value: String, enabled:Boolean, change:(String)->Unit) {
    val choices = if (field.type == "bool") mapOf("true" to "是","false" to "否") else field.choices
    if (choices.isNotEmpty()) {
        Text(field.title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { (key,title) -> ShadowFilterChip(enabled = enabled,selected = value == key,onClick = { change(key) },label = { Text(title) }) }
        }
        return
    }
    val hint = when (field.type) {
        "id" -> "可从上一页查询并选用记录"
        "date" -> "年-月-日"
        "instant" -> "例如 2026-11-30T08:00，可带时差"
        "refs" -> "每行填写来源类型与编号，以空格分开"
        "points" -> "每行填写时刻、程度或备注，以空格分开"
        "allocations" -> "每行填写退款编号和分配金额"
        "evidence" -> "填写实际出处，或选用原餐食和照片的编号"
        else -> null
    }
    val keyboard = when (field.type) {
        "int" -> KeyboardType.Number
        "decimal","seconds" -> KeyboardType.Decimal
        else -> KeyboardType.Text
    }
    ShadowTextField(value,change,enabled = enabled,modifier = Modifier.fillMaxWidth(),label = { Text(field.title) },
        supportingText = hint?.let { { Text(it) } }, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        singleLine = field.type !in setOf("points","refs","allocations","long"))
}

private val recordLabels = mapOf(
    "date" to "日期","occurred_on" to "发生日期","local_day" to "当地日期","tested_on" to "检查日期","time_zone" to "时区",
    "started_at" to "开始","ended_at" to "结束","started_on" to "开始日期","ended_on" to "结束日期","query" to "筛选条件",
    "route" to "路线","session_type" to "运动类型","distance_km" to "距离（公里）","duration_seconds" to "时长（秒）",
    "start_ms" to "起点（毫秒）","end_ms" to "终点（毫秒）","quote" to "摘录","text" to "正文","body" to "小记",
    "raw_name" to "原始名称","raw_amount" to "原额","amount" to "金额","currency" to "币种","remaining" to "待退款",
    "merchant" to "商户","unit_price" to "单价","base_unit" to "单位","paid_amount" to "实付","line_amount" to "商品金额",
    "report_title" to "报告","page" to "页码","value" to "结果","unit" to "单位","reference" to "参考范围",
    "station_from" to "出发站","station_to" to "到达站","origin" to "出发地","destination" to "目的地",
    "service_number" to "班次","confirmation_code" to "确认码","printed_fare" to "票面价格","starts_at" to "出发时间",
    "wake_date" to "起床日","sleep_minutes" to "次晨睡眠（分钟）","duration_minutes" to "用时（分钟）",
    "minutes_per_km" to "配速（分钟/公里）","heart_rate_avg" to "平均心率（次/分）","rpe" to "主观运动强度",
    "source_name" to "来源","external_id" to "外部编号","revision" to "修订","note" to "备注"
)
@Composable private fun PersonalRecordFacts(row: JSONObject) {
    val metrics = mutableListOf<Pair<String,String>>()
    val details = mutableListOf<Pair<String,String>>()
    val measured = setOf("value", "raw_amount", "amount", "remaining", "paid_amount", "line_amount", "unit_price", "distance_km", "duration_seconds",
        "duration_minutes", "heart_rate_avg", "minutes_per_km", "sleep_minutes", "rpe", "printed_fare", "origin", "destination")
    for ((key, label) in recordLabels) {
        val value = row.opt(key)
        if (value !is Number && (value !is String || value.isBlank())) continue
        if (key in measured) {
            val unit = when (key) {
                "value" -> row.reviewText("unit")
                "amount", "remaining", "paid_amount", "line_amount" -> row.reviewText("currency")
                else -> null
            }
            metrics += label to listOfNotNull(value.toString(), unit).joinToString(" ")
        } else details += label to value.toString()
    }
    row.optJSONArray("path")?.takeIf { it.length()>0 }?.let { path ->
        details += "位置" to List(path.length(), path::getString).joinToString(" › ")
    }
    row.reviewText("duration_basis")?.let { basis -> details += "用时口径" to (mapOf("elapsed" to "经过时间", "moving" to "移动时间", "unknown" to "未知")[basis] ?: basis) }
    row.reviewText("relation")?.let { relation -> details += "关联情况" to (mapOf("linked" to "已关联", "suspected_duplicate" to "疑似重复", "order_conflict" to "订单冲突")[relation] ?: relation) }
    row.reviewText("group")?.let { group -> details += "记录分组" to (mapOf("evening" to "晚间训练", "rest" to "休息日", "other" to "其他", "unknown" to "未知")[group] ?: group) }
    row.optJSONArray("workouts")?.let { metrics += "当天训练" to "${it.length()} 次" }
    row.reviewText("serving_amount")?.let { amount -> metrics += "每份" to listOfNotNull(amount, row.reviewText("serving_unit")).joinToString(" ") }
    row.reviewRows("matched").forEach { match -> match.reviewText("title")?.let { details += "对应预订" to it } }
    LifeMetricGrid(metrics)
    details.forEach { (label, value) -> LabelValue(label, value) }
}
