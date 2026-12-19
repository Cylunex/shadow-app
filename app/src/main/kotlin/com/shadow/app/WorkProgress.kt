package com.shadow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shadow.bot.ActivityKind
import com.shadow.bot.Work
import com.shadow.bot.WorkActivity
import com.shadow.bot.WorkEvent
import com.shadow.bot.WorkTimeline
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Work.statusLabel(): String = when {
    state == "waiting" && outcomeStatus == "partial" -> "部分完成"
    state == "waiting" && outcomeStatus == "failed" -> "执行失败"
    state == "completed" && outcomeStatus == "empty" -> "已核实为空"
    state == "waiting" && inputQuestion.isNotBlank() -> "待补充"
    paused -> "已暂停"
    else -> workState(state)
}

internal fun Work.waitLabel(): String = when (waitingReason) {
    "workspace_changed" -> "工作区已变化，需要核对"
    "background_running" -> "后台作业结果待核对"
    "needs_input" -> if (inputQuestion.isBlank()) "等待你补充信息" else ""
    "work_result" -> "等待前置工作"
    "reconcile" -> "结果待核对"
    "timeout" -> "执行超时"
    "step_limit" -> "已达到步骤上限"
    "budget_exceeded" -> "等待额度恢复"
    "external_event" -> "等待外部更新"
    "artifact_incomplete" -> "成果待核对"
    "capability_missing" -> "缺少所需能力"
    "retry" -> "等待重试"
    "max-tokens" -> "已达到本轮输出上限"
    else -> waitingReason
}

private val ActivityKind.label get() = when (this) {
    ActivityKind.Jobs -> "后台作业"
    ActivityKind.Research -> "研究调用"
    ActivityKind.Compaction -> "上下文压缩"
}

internal fun List<WorkActivity>.activityText(): String = joinToString(" · ") { activity ->
    val counts = buildList {
        if (activity.running > 0) add("进行中 ${activity.running}")
        if (activity.completed > 0) add("完成 ${activity.completed}")
        if (activity.failed > 0) add("失败 ${activity.failed}")
        if (activity.interrupted > 0) add("中断 ${activity.interrupted}")
    }
    activity.kind.label + " " + counts.joinToString("，")
}

internal fun activeWorkSummary(works: List<Work>): String {
    val running = works.filter { !it.paused && (it.state == "running" || it.state == "queued") }
    val questions = works.count { it.state == "waiting" && it.inputQuestion.isNotBlank() }
    val waiting = works.size - running.size - questions
    val live = running.filter { it.state == "running" }.flatMap { it.nativeActivity }
    return buildList {
        if (running.isNotEmpty()) add("${running.size} 项执行或排队")
        for (kind in ActivityKind.entries) {
            val count = live.sumOf { if (it.kind == kind) it.running.toLong() else 0L }
            if (count > 0) add("${kind.label} $count")
        }
        if (questions > 0) add("$questions 项等你回答")
        if (waiting > 0) add("$waiting 项等待跟进")
    }.joinToString(" · ")
}

private val eventTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
private fun elapsedText(ms: Long): String = when {
    ms < 1000 -> "$ms 毫秒"
    ms < 60_000 -> "${ms / 1000}.${ms / 100 % 10} 秒"
    else -> "${ms / 60_000} 分 ${ms / 1000 % 60} 秒"
}

internal fun LazyListScope.executionTimeline(timeline: WorkTimeline, expanded: Boolean, toggle: () -> Unit) {
    if (timeline.events.isEmpty()) return
    item {
        AssistantGroupHeading("执行时间线 · ${timeline.events.size} 条记录", Mark.Assistant.ink, expanded, toggle)
        if (expanded && timeline.truncated) Text("仅显示近期记录", style = MaterialTheme.typography.bodySmall)
    }
    if (expanded) items(timeline.events.size) { index -> TimelineEntry(timeline.events[index]) }
}

@Composable private fun TimelineEntry(event: WorkEvent) {
    val color = when (event.kind) {
        "pause" -> ShadowTone.Gold.ink
        "completed", "delivery" -> ShadowTone.Green.ink
        else -> Mark.Assistant.ink
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.padding(top = 6.dp).size(8.dp).background(color, CircleShape))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(event.label, style = MaterialTheme.typography.titleSmall)
            val at = Instant.ofEpochMilli(event.at).atZone(ZoneId.systemDefault()).format(eventTime)
            Text(at, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val facts = listOfNotNull(event.revision?.let { "第 $it 版" }, event.durationMs?.let(::elapsedText),
                event.steps?.let { "$it 步" }, event.files?.let { "$it 个成果" })
            if (facts.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                facts.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (event.activity.isNotEmpty()) Text(event.activity.activityText(), style = MaterialTheme.typography.bodySmall)
        }
    }
}
