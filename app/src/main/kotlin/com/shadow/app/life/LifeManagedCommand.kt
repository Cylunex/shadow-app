package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class ManagedEdit(val label: String, val capability: String) {
    Item("物品资料", "life.save_owned_item"),
    Event("记录物品事件", "life.record_owned_item_event"),
    Project("项目资料", "life.save_project"),
    Milestone("里程碑", "life.save_project"),
    Action("行动项", "life.save_action_item"),
}

internal val itemStates = mapOf("owned" to "持有", "gifted" to "已赠送", "returned" to "已退货", "disposed" to "已处置", "lost" to "已丢失")
internal val managedEvents = mapOf("maintenance" to "保养", "repair" to "维修", "return" to "退货", "gift" to "赠送",
    "lost" to "丢失", "restore" to "恢复持有", "dispose" to "处置", "note" to "备注")
internal val projectStates = mapOf("active" to "进行中", "paused" to "暂停", "completed" to "已完成", "cancelled" to "已取消")
internal val milestoneStates = mapOf("planned" to "已计划", "completed" to "已完成", "cancelled" to "已取消")
internal val actionStates = mapOf("open" to "待办", "completed" to "已完成", "cancelled" to "已取消")

internal fun JSONObject?.managedText(key: String) = if (this == null || isNull(key)) "" else getString(key)
internal fun JSONObject?.children(key: String): List<JSONObject> = this?.getJSONArray(key)?.let { array ->
    (0 until array.length()).map(array::getJSONObject)
}.orEmpty()

internal fun LifeCollection.managedPath(id: String): String {
    require(id.matches(Regex("[a-z][a-z0-9_]{7,127}"))) { "记录编号无效。" }
    return when (this) {
        LifeCollection.Items -> "/api/life/owned-items?id=$id&limit=1&time_zone=${android.net.Uri.encode(ZoneId.systemDefault().id)}"
        LifeCollection.Plans -> "/api/life/projects?id=$id&limit=1"
        else -> error("不支持此分类。")
    }
}

internal fun managedFields(mode: ManagedEdit, row: JSONObject?, child: JSONObject?, today: LocalDate): Map<String, String> {
    val source = if (mode in setOf(ManagedEdit.Milestone, ManagedEdit.Action)) child else row
    return when (mode) {
        ManagedEdit.Event -> mapOf("event_kind" to "note", "occurred_on" to today.toString())
        ManagedEdit.Item -> listOf("name","location","started_on","warranty_ends_on","return_by").associateWith(row::managedText) +
            ("acquisition_amount" to row?.optJSONObject("acquisition_cost").managedText("amount").let { if (it.isBlank()) "" else it.decimalText() }) +
            ("acquisition_currency" to (row?.optJSONObject("acquisition_cost")?.reviewText("currency")
                ?: row?.optJSONObject("purchase")?.optJSONObject("pricing")?.reviewText("currency") ?: "CNY")) +
            ("documents" to (row?.optJSONArray("documents")?.toString() ?: "[]")) +
            ("path" to row?.optJSONArray("location_path")?.let { arr -> (0 until arr.length()).joinToString("\n") { arr.getString(it) } }.orEmpty())
        ManagedEdit.Project -> listOf("title","goal","starts_on","ends_on").associateWith(row::managedText) +
            ("state" to (row?.getString("state") ?: "active"))
        ManagedEdit.Milestone, ManagedEdit.Action -> {
            val timed = source.managedText("scheduled_at")
            val time = if (timed.isEmpty()) "" else OffsetDateTime.parse(timed).atZoneSameInstant(ZoneId.of(source.managedText("scheduled_time_zone")))
                .format(DateTimeFormatter.ofPattern("HH:mm"))
            mapOf("title" to source.managedText("title"), "due_on" to source.managedText("due_on"), "time" to time,
                "state" to (source?.getString("state") ?: if (mode == ManagedEdit.Action) "open" else "planned"))
        }
    }
}

private fun date(value: String, label: String): String? {
    if (value.isBlank()) return null
    return try { LocalDate.parse(value.trim()).toString() } catch (_: java.time.DateTimeException) {
        throw IllegalArgumentException("请为$label 填写有效日期，格式为 YYYY-MM-DD。")
    }
}

internal fun managedCommand(
    mode: ManagedEdit, row: JSONObject?, child: JSONObject?, fields: Map<String,String>, zone: ZoneId,
): JournalCommand {
    fun field(key: String) = fields[key].orEmpty().trim()
    fun text(key: String, label: String, max: Int, required: Boolean = true): String {
        val value = field(key)
        require(!required || value.isNotEmpty()) { "请填写$label。" }
        require(value.length <= max) { "$label 最多 $max 个字符。" }
        return value
    }
    fun state(options: Map<String,String>) = field("state").also { require(it in options) { "请选择有效状态。" } }
    val input = JSONObject()
    val id = row?.getString("id")
    fun identity(key: String, record: JSONObject) {
        input.put(key, record.getString("id")).put("expected_revision", record.getInt("revision"))
    }
    when (mode) {
        ManagedEdit.Item -> {
            input.put("name", text("name","物品名称",200)).put("ownership_state", row?.getString("ownership_state") ?: "owned")
            input.put("started_on", date(field("started_on"),"购入或开始日期") ?: JSONObject.NULL)
            val amount = field("acquisition_amount")
            if (amount.isNotEmpty()) {
                val code = field("acquisition_currency").uppercase(java.util.Locale.ROOT)
                require(amount.matches(Regex("""(?:0|[1-9][0-9]{0,17})(?:\.[0-9]{1,6})?""")) && code.matches(Regex("[A-Z]{3}"))) {
                    "请填写非负的单件净成本（最多 6 位小数）和三位币种代码。"
                }
                input.put("acquisition_cost",JSONObject().put("amount",amount).put("currency",code))
            } else if ("acquisition_amount" in fields && row?.optJSONObject("acquisition_cost") != null) {
                input.put("acquisition_cost",JSONObject.NULL)
            }
            input.put("return_by", date(field("return_by"),"可退日期") ?: JSONObject.NULL)
            input.put("warranty_ends_on", date(field("warranty_ends_on"),"保修日期") ?: JSONObject.NULL)
            input.put("location", text("location","存放位置",200,false).ifEmpty { null } ?: JSONObject.NULL)
            val original = row?.optJSONArray("location_path")?.let { a -> (0 until a.length()).joinToString("\n") { a.getString(it) } }.orEmpty()
            if (field("path") != original) {
                val path = field("path").lines().map(String::trim).filter(String::isNotEmpty)
                require(path.size <= 5 && path.all { it.length <= 80 }) { "位置路径最多五层，每层最多 80 个字符。" }
                input.put("location_path", if (path.isEmpty()) JSONObject.NULL else JSONArray(path))
            }
            fields["documents"]?.let { documents ->
                val baseline = row?.optJSONArray("documents")?.toString() ?: "[]"
                if (documents != baseline) input.put("documents",itemDocumentPayload(documents))
            }
            if (row != null) { identity("owned_item_id", row); input.put("reason", "更新物品资料") }
        }
        ManagedEdit.Event -> {
            identity("owned_item_id", requireNotNull(row))
            val kind = field("event_kind")
            require(kind in managedEvents && (kind !in listOf("maintenance","repair") || row.getString("ownership_state") == "owned")) {
                "请选择当前持有状态支持的事件。"
            }
            if (kind in setOf("maintenance","repair") && field("cost_entry_id").isNotEmpty()) {
                input.put("cost_entry_id",reviewId(field("cost_entry_id")))
            }
            input.put("event_kind", kind).put("occurred_on", requireNotNull(date(field("occurred_on"),"发生日期")) { "请填写发生日期。" })
                .put("note", text("note","事件说明",2000))
        }
        ManagedEdit.Project, ManagedEdit.Milestone -> {
            val editing = mode == ManagedEdit.Project
            val title = if (editing) text("title","项目名称",200) else requireNotNull(row).getString("title")
            val goal = if (editing) text("goal","项目目标",2000) else requireNotNull(row).getString("goal")
            val from = if (editing) date(field("starts_on"),"开始日期") else row.managedText("starts_on").ifEmpty { null }
            val to = if (editing) date(field("ends_on"),"结束日期") else row.managedText("ends_on").ifEmpty { null }
            require(from == null || to == null || to >= from) { "结束日期不能早于开始日期。" }
            input.put("title", title).put("goal", goal).put("starts_on", from ?: JSONObject.NULL).put("ends_on", to ?: JSONObject.NULL)
                .put("state", if (editing) state(projectStates) else requireNotNull(row).getString("state"))
            if (row != null) {
                identity("project_id", row)
                input.put("preserve_links", true).put("reason", if (editing) "更新项目资料" else "更新项目里程碑")
            }
            val milestones = JSONArray()
            fun milestone(existing: JSONObject?) = JSONObject().apply {
                if (existing != null) put("id", existing.getString("id"))
                put("title", text("title","里程碑名称",200)).put("state", state(milestoneStates))
                    .put("due_on", date(field("due_on"),"里程碑日期") ?: JSONObject.NULL)
            }
            for (entry in row.children("milestones")) {
                if (!editing && child != null && child.getString("id") == entry.getString("id")) milestones.put(milestone(entry))
                else milestones.put(JSONObject().put("id",entry.getString("id")).put("title",entry.getString("title"))
                    .put("state",entry.getString("state")).put("due_on",entry.opt("due_on") ?: JSONObject.NULL))
            }
            if (!editing && child == null) milestones.put(milestone(null))
            require(milestones.length() <= 50) { "一个项目最多有 50 个里程碑。" }
            input.put("milestones", milestones)
        }
        ManagedEdit.Action -> {
            val due = date(field("due_on"),"截止日期")
            input.put("project_id", requireNotNull(id)).put("title", text("title","行动名称",200))
                .put("state",state(actionStates)).put("due_on",due ?: JSONObject.NULL)
            if (child != null) { identity("action_item_id", child); input.put("preserve_sources",true) }
            val time = field("time")
            val previous = managedFields(mode,row,child,LocalDate.now())
            if (time != previous["time"] || due.orEmpty() != previous["due_on"]) {
                if (time.isEmpty()) input.put("scheduled_at",JSONObject.NULL).put("scheduled_time_zone",JSONObject.NULL)
                else {
                    require(due != null) { "设置时间时也需要填写截止日期。" }
                    val clock = try { LocalTime.parse(time, DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(java.time.format.ResolverStyle.STRICT)) }
                    catch (_: java.time.DateTimeException) { throw IllegalArgumentException("请按 HH:mm 填写时间。") }
                    val tz = child.managedText("scheduled_time_zone").ifEmpty { zone.id }.let(ZoneId::of)
                    val original = child.managedText("scheduled_at").takeIf { it.isNotEmpty() && time == previous["time"] }
                    val preciseTime = original?.let { OffsetDateTime.parse(it).atZoneSameInstant(tz).toLocalTime() } ?: clock
                    val local = LocalDate.parse(due).atTime(preciseTime)
                    val offsets = tz.rules.getValidOffsets(local)
                    require(offsets.size == 1) { "此时间处于夏令时切换区间，请选一个明确的本地时间。" }
                    input.put("scheduled_at",local.toInstant(offsets.single()).toString()).put("scheduled_time_zone",tz.id)
                }
            }
        }
    }
    return JournalCommand(mode.capability, input)
}
