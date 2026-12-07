package com.shadow.app.life

import org.json.JSONArray
import org.json.JSONObject

internal fun assistantId(value: String) = value.also { require(it.matches(Regex("[a-z][a-z0-9_]{7,127}"))) { "助手记录的编号无效。" } }
internal val assistantSections = linkedMapOf("threads" to "会话","tasks" to "任务","intentions" to "目标与偏好","learning" to "经验")
internal val assistantScopes = linkedMapOf("global" to "所有场景","daily" to "日常","planning" to "规划","spending" to "消费","health" to "健康","travel" to "旅行","library" to "资料")
internal val assistantLabels = mapOf("running" to "进行中","awaiting_input" to "等待补充","completed" to "已完成","interrupted" to "已中断","failed" to "失败",
    "active" to "生效中","archived" to "已归档","open" to "待处理","waiting" to "待补材料","cancelled" to "已取消","preference" to "偏好","goal" to "目标",
    "constraint" to "约束","dietary" to "饮食","time_budget" to "时间预算","travel" to "旅行","budget" to "预算","other" to "其他","observation" to "观察",
    "workflow_experience" to "工作经验","observed" to "已观察","succeeded" to "成功","not_done" to "未完成")
internal fun assistantKind(section: String) = when(section) {
    "tasks" -> "agent_task"; "intentions" -> "agent_intention"; "learning" -> "agent_learning"; else -> error("未知的助手资料。")
}
internal fun assistantCapability(section: String) = when(section) {
    "tasks" -> "agent.save_task"; "intentions" -> "agent.set_intention"; "learning" -> "agent.save_learning"; else -> error("未知的助手资料。")
}
internal data class AssistantOperation(val id: String,val command: String,val capability: String,val resources: List<Triple<String,String,Int>>,val actual: JSONObject) {
    fun matches(other: AssistantOperation) = id == other.id && command == other.command && capability == other.capability && resources == other.resources
    fun targets(): List<DayRecordTarget> = resources.mapNotNull { (type,id,_) ->
        val (kind,parent) = when(type) {
            "health_measurement" -> "measurement" to null; "health_workout_session" -> "workout_session" to null
            "life_project" -> "project" to null; "action_item" -> "action_completion" to actual.importText("project_id")
            "owned_item_event" -> "owned_item_event" to actual.importText("item_id")
            "money_import_batch" -> "import_batch" to null; "money_import_file" -> "import_file" to null
            "money_import_candidate" -> "import_candidate" to actual.importText("batch_id")
            "reservation","trip_segment" -> type to actual.importText("trip_id")
            "visit" -> "visit" to actual.importText("trip_id")
            "meal_plan_entry" -> type to actual.importText("meal_plan_id")
            "shopping_list_item" -> "shopping_item" to actual.importText("shopping_list_id")
            "meal","purchase","money_entry","library_item","food_stock_lot","recipe","meal_plan","shopping_list","trip","place","owned_item","return_case",
            "activity_capture","health_episode","interval_event","lab_result" -> type to null
            else -> return@mapNotNull null
        }
        runCatching { dayRecordForCard(kind,id,parent) }.getOrNull()
    }.distinct()
    companion object {
        fun read(raw: JSONObject): AssistantOperation {
            require(raw.getString("protocol")=="shadow.execution-result" && raw.getString("status")=="committed")
            val resources=raw.children("resources").map { Triple(it.getString("type"),assistantId(it.getString("id")),it.getInt("revision").also { rev -> require(rev>=1) }) }
            require(resources.isNotEmpty())
            return AssistantOperation(assistantId(raw.getString("execution_id")),raw.getString("command_id"),raw.getString("capability"),resources,raw.getJSONObject("actual_values"))
        }
    }
}
internal fun assistantInstant(value: String) = runCatching {
    java.time.OffsetDateTime.parse(value.replace(' ', 'T')).toInstant()
}.getOrNull()

internal fun assistantStreamRetryDelay(failures: Int): Long =
    (2_000L shl (failures - 1).coerceIn(0, 4)).coerceAtMost(30_000L)

internal data class AssistantRun(val id: String,val thread: String,val status: String,val sequence: Int = 0,val answer: String = "",val prompt: String = "",
    val operations: List<AssistantOperation> = emptyList(),val more: Boolean = false,val synced: Boolean = false) {
    fun page(raw: JSONObject, subject: String): AssistantRun {
        val r=raw.getJSONObject("run")
        require(r.getString("id")==id && r.getString("thread_id")==thread) { "运行与会话不一致。" }
        var cursor=sequence;val text=StringBuilder(answer);var ask=prompt
        val results=operations.toMutableList()
        raw.children("events").forEach { item ->
            val e=item.getJSONObject("payload")
            require(item.getInt("sequence")==cursor+1 && e.getString("run_id")==id) { "运行事件不连续，请重新读取。" }
            cursor++
            when(e.getString("type")) {
                "message.delta" -> text.append(e.getString("text"))
                "run.state" -> e.importText("prompt")?.let { ask=it }
                "operation.committed" -> if(e.optString("authority")=="executor" && e.optString("subject_id")==subject) {
                    val op=AssistantOperation.read(e.getJSONObject("result"))
                    if(op.id==e.optString("execution_id") && op.command==e.optString("command_id") && op.capability==e.optString("capability") &&
                        results.none { it.id==op.id }) results.add(op)
                }
            }
        }
        val high=r.getInt("last_sequence");val more=raw.getBoolean("has_more")
        require(cursor==raw.getInt("next_after") && cursor<=high && more==(cursor<high) && (!more || cursor>sequence))
        return copy(status=r.getString("status"),sequence=cursor,answer=text.toString(),prompt=ask,operations=results,more=more,synced=true)
    }
}
internal fun assistantForm(section: String, row: JSONObject?, key: String): JSONObject {
    val value=JSONObject().put("scope","global").put(if(section=="tasks") "task_key" else "key",key)
    when(section) {
        "tasks" -> value.put("state","open").put("missing",JSONArray()).put("object_refs",JSONArray()).put("operation_ids",JSONArray())
        "intentions" -> value.put("kind","preference").put("category","other").put("state","active").put("assertion","explicit")
        "learning" -> value.put("kind","observation").put("state","active").put("outcome","observed").put("object_refs",JSONArray()).put("operation_ids",JSONArray())
    }
    val fields = when(section) {
        "tasks" -> "task_key title scope state current_step next_step missing object_refs operation_ids"
        "intentions" -> "key scope kind category statement assertion goal_outcome minutes amount currency valid_from valid_to_exclusive project_ref state"
        else -> "key scope kind statement object_refs operation_ids environment workflow_revision outcome limitations valid_to_exclusive state"
    }
    if(row!=null) {
        value.put("id",assistantId(row.getString("id"))).put("expected_revision",row.getInt("revision"))
        fields.split(' ').forEach { if(!row.isNull(it)) value.put(it,row.get(it)) }
    }
    return value
}
internal fun assistantCommand(section: String,form: JSONObject,lease: JSONObject? = null): JournalCommand {
    val f=JSONObject(form.toString())
    fun must(k: String,n: Int) { require((f.importText(k)?.trim()?.length ?: 0) in 1..n) { "请补全必填内容，文字长度需符合限制。" } }
    if(f.has("id")) { assistantId(f.getString("id"));require(f.getInt("expected_revision")>0);must("reason",500) }
    require(f.getString("scope") in assistantScopes)
    when(section) {
        "tasks" -> {
            must("title",300); must("task_key",200)
            if(f.getString("state")=="completed") require(f.optString("next_step").isBlank() && f.getJSONArray("missing").length()==0) { "完成任务前请清空下一步和缺少的材料。" }
            if(lease?.optBoolean("active")==true) f.put("lease_token",requireNotNull(lease.importText("token")) { "该任务正由其他助手处理，待租约到期后可接手。" })
        }
        "intentions" -> {
            must("key",100);must("statement",2000)
            if(f.has("minutes")) f.put("minutes",f.getString("minutes").toIntOrNull()?.takeIf { it in 1..1440 } ?: error("时间预算应为 1 至 1440 分钟。"))
            if(f.getString("category")=="time_budget") require(f.has("minutes")) { "请填写时间预算。" }
            require(f.has("amount")==f.has("currency") && (f.getString("category")!="budget" || f.has("amount"))) { "预算金额与币种必须一起填写。" }
            if(f.has("amount")) require(f.getString("amount").matches(Regex("(0|[1-9][0-9]{0,17})(\\.[0-9]{1,6})?")) && f.getString("currency").matches(Regex("[A-Z]{3}"))) { "请核对预算金额和三字母币种。" }
            require(f.importText("goal_outcome")==null || f.getString("kind")=="goal") { "只有目标可以填写完成结果。" }
        }
        "learning" -> {
            must("key",200);must("statement",2000);must("environment",200);must("workflow_revision",200);must("limitations",1000)
            val ops=f.getJSONArray("operation_ids").length()
            require(ops>0 || f.getJSONArray("object_refs").length()>0) { "请选取来源记录或已提交的执行回执作为依据。" }
            require(f.getString("kind")!="observation" || f.getString("outcome")=="observed") { "观察记录的结果应设为已观察。" }
            require(f.getString("outcome")!="succeeded" || ops>0) { "成功经验需要至少一份执行回执。" }
        }
    }
    listOf("valid_from","valid_to_exclusive").forEach { k -> f.importText(k)?.let { require(runCatching { java.time.LocalDate.parse(it) }.isSuccess) { "请核对生效日期。" } } }
    require(f.importText("valid_from")==null || f.importText("valid_to_exclusive")==null || f.getString("valid_from")<f.getString("valid_to_exclusive")) { "结束日期必须晚于开始日期。" }
    return JournalCommand(assistantCapability(section),f)
}
