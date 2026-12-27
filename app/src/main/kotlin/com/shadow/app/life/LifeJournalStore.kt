package com.shadow.app.life

import com.shadow.app.bestEffort
import android.app.Application
import androidx.room.withTransaction
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import com.shadow.life.SyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal interface LifeJournalStore {
    fun active(): ProductSession?
    suspend fun meals(session: ProductSession, date: LocalDate): LifeBrowseSnapshot<List<JournalMeal>>
    suspend fun weights(session: ProductSession, date: LocalDate, period: Int = DEFAULT_WEIGHT_DAYS): LifeBrowseSnapshot<WeightHistory>
    suspend fun enqueue(session: ProductSession, id: String, command: JournalCommand)
    fun submissions(session: ProductSession): Flow<List<JournalSubmission>>
    suspend fun retry(session: ProductSession, id: String)
}

internal class AndroidLifeJournalStore(private val application: Application) : LifeJournalStore {
    private val app get() = application as ShadowApp
    override fun active() = app.sessions.active()

    override suspend fun meals(session: ProductSession, date: LocalDate): LifeBrowseSnapshot<List<JournalMeal>> {
        var oldest: Long? = null
        val rows = readJournalMeals(date) { path ->
            val page = readLifeBrowseJson(app, session, path)
            page.cachedAt?.let { oldest = minOf(oldest ?: it, it) }
            page.value
        }
        return LifeBrowseSnapshot(rows, oldest)
    }

    override suspend fun weights(session: ProductSession, date: LocalDate, period: Int): LifeBrowseSnapshot<WeightHistory> {
        var cachedAt: Long? = null
        val history = readJournalWeights(date, period) { path ->
            val page = readLifeBrowseJson(app, session, path)
            page.cachedAt?.let { cachedAt = minOf(cachedAt ?: it, it) }
            page.value
        }
        return LifeBrowseSnapshot(history, cachedAt)
    }

    override suspend fun enqueue(session: ProductSession, id: String, command: JournalCommand) = withContext(Dispatchers.IO) {
        app.checkLifeAccount(session)
        val body = command.envelope(id).toString()
        val inserted = app.queue.enqueueCommand(session, id, command.capability, body)
        if (inserted == -1L) {
            val previous = app.database.commands().command(id)
            check(previous != null && previous.accountId == session.accountId && previous.subjectId == session.subjectId &&
                app.queue.commandBody(previous) == body) { "这份表单已经提交，请新建一条记录。" }
        }
        // The row is durable even if WorkManager is temporarily unavailable. A manual retry or
        // the runtime's startup recovery schedules this same id again.
        bestEffort("Schedule journal sync") { SyncScheduler.schedule(app, session.accountId) }
        Unit
    }

    override fun submissions(session: ProductSession): Flow<List<JournalSubmission>> =
        app.database.invalidationTracker.createFlow("pending_commands").map {
            val result = mutableListOf<JournalSubmission>()
            app.database.query(JOURNAL_STATUS_SQL, arrayOf(session.accountId, session.subjectId)).use { rows ->
                while (rows.moveToNext()) {
                    result += journalSubmission(rows.getString(0), rows.getString(1), rows.getString(2), rows.getLong(3), rows.getString(4))
                }
            }
            result
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    // The history list is bounded by creation time. A late commit can skip that list entirely.
    fun counts(owner: ProductSession): Flow<JournalCounts> =
        app.database.invalidationTracker.createFlow("pending_commands").map {
            app.database.query("""
                SELECT count(*), count(CASE WHEN state='committed' THEN 1 END),
                    count(CASE WHEN state IN ('pending','uploading','unknown') THEN 1 END)
                FROM pending_commands WHERE accountId=? AND subjectId=? AND commandId GLOB 'cmd_shadow_journal_*'
            """, arrayOf(owner.accountId, owner.subjectId)).use { rows ->
                check(rows.moveToFirst())
                JournalCounts(rows.getInt(1), rows.getInt(2), rows.getInt(0) - rows.getInt(1) - rows.getInt(2))
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun submission(session: ProductSession, id: String): Flow<JournalSubmission?> =
        LifeQueueReceipts.observe(setOf(id), app.database.invalidationTracker.createFlow("pending_commands")
            .onStart { emit(emptySet()) }
            .map {
                app.checkLifeAccount(session)
                app.database.query(
                    "SELECT commandId, capability, state, createdAt, failureReason FROM pending_commands " +
                        "WHERE commandId=? AND accountId=? AND subjectId=?",
                    arrayOf(id, session.accountId, session.subjectId),
                ).use { row ->
                    if (row.moveToFirst()) journalSubmission(row.getString(0), row.getString(1), row.getString(2), row.getLong(3), row.getString(4))
                    else null
                }
            }.distinctUntilChanged().flowOn(Dispatchers.IO))

    suspend fun rejectedMeasurement(owner: ProductSession, id: String): DayRecordTarget? = withContext(Dispatchers.IO) {
        app.checkLifeAccount(owner)
        val row = app.database.commands().command(id) ?: return@withContext null
        if (row.accountId != owner.accountId || row.subjectId != owner.subjectId || row.state != "blocked") return@withContext null
        val field = when (row.capability) {
            "health.correct_measurement" -> "measurement_id"
            "health.void_measurement" -> "record_id"
            else -> return@withContext null
        }
        val record = JSONObject(app.queue.commandBody(row)).getJSONObject("input").getString(field)
        app.checkLifeAccount(owner)
        DayRecordTarget("health", "measurement", record, null).takeIf { it.path != null }
    }

    suspend fun committedTarget(owner: ProductSession, id: String): DayRecordTarget? = withContext(Dispatchers.IO) {
        app.checkLifeAccount(owner)
        val row = app.database.commands().command(id) ?: return@withContext null
        if (row.state != "committed" || row.accountId != owner.accountId || row.subjectId != owner.subjectId) return@withContext null
        val receipt = JSONObject(app.queue.receiptBody(row))
        if (receipt.optString("protocol") != "shadow.execution-result" || receipt.optString("status") != "committed" ||
            receipt.optString("command_id") != id || receipt.has("capability") && receipt.optString("capability") != row.capability) return@withContext null
        val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
        val daily = DailyEntry.entries.find { it.capability == row.capability }
        val target = if (daily != null) daily.receiptTarget(receipt, id, input.optString("trip_id").takeIf(String::isNotBlank))
            else journalRecordFromReceipt(row.capability, receipt, input)
        app.checkLifeAccount(owner)
        target
    }

    suspend fun committedReceipt(owner: ProductSession, id: String, capability: String): JSONObject = withContext(Dispatchers.IO) {
        app.checkLifeAccount(owner)
        val row = app.database.commands().command(id)
        check(row != null && row.accountId == owner.accountId && row.subjectId == owner.subjectId &&
            row.state == "committed" && row.capability == capability) { "暂未读到已提交的回执。" }
        val receipt = JSONObject(app.queue.receiptBody(row))
        check(receipt.optString("protocol") == "shadow.execution-result" && receipt.optString("status") == "committed" &&
            receipt.optString("command_id") == id && receipt.optString("capability", capability) == capability) { "提交回执与原请求不符。" }
        app.checkLifeAccount(owner)
        receipt
    }

    override suspend fun retry(session: ProductSession, id: String) = withContext(Dispatchers.IO) {
        app.checkLifeAccount(session)
        val dao = app.database.commands()
        app.database.withTransaction {
            val row = dao.command(id)
            check(row != null && row.accountId == session.accountId && row.subjectId == session.subjectId &&
                (row.commandId.startsWith("cmd_shadow_journal_") || row.capability=="health.record_workout" && row.commandId.matches(Regex("cmd_android_training_[a-f0-9]{32}")))) { "找不到本账号的这次记录。" }
            if (row.state == "failed" || row.state == "blocked") {
                // Unknown asks the worker to reconcile the original receipt before replaying.
                dao.setCommandState(id, "unknown")
            }
        }
        SyncScheduler.schedule(app, session.accountId)
    }

    companion object {
        // Pending and failed submissions remain accessible. Only successful history is bounded.
        private const val JOURNAL_STATUS_SQL = """
            WITH journal AS (
                SELECT commandId, capability, state, createdAt, failureReason FROM pending_commands
                WHERE accountId = ? AND subjectId = ? AND commandId GLOB 'cmd_shadow_journal_*'
            )
            SELECT * FROM journal WHERE state != 'committed'
            UNION ALL SELECT * FROM (SELECT * FROM journal WHERE state = 'committed' ORDER BY createdAt DESC, commandId DESC LIMIT 10)
            ORDER BY createdAt DESC, commandId DESC
        """
    }
}

private fun journalRecordFromReceipt(capability: String, receipt: JSONObject, input: JSONObject): DayRecordTarget? {
    val (type, kind) = when (capability) {
        "health.correct_measurement" -> "health_measurement" to "measurement"
        "travel.correct_visit" -> "visit" to "visit"
        "money.record_entry", "money.record_foreign_entry", "money.correct_entry" -> "money_entry" to "money_entry"
        "life.record_meal", "life.record_meal_from_template", "life.correct_meal", "life.correct_intake", "life.remove_intake", "life.add_intake", "life.add_meal_payment",
        "life.link_meal_consumption", "life.attach_meal_source" -> "meal" to "meal"
        "life.save_owned_item" -> "owned_item" to "owned_item"
        "life.record_owned_item_event" -> "owned_item_event" to "owned_item_event"
        "life.generate_review" -> "life_review" to "review"
        "library.annotate" -> "library_annotation" to "library_annotation"
        "money.record_service_card_use" -> "service_card_use" to "service_card_use"
        "life.record_occurrence" -> "interval_occurrence" to "interval_occurrence"
        "life.save_interval_event" -> "interval_event" to "interval_event"
        "health.save_episode" -> "symptom_episode" to "health_episode"
        "health.save_lab_result" -> "lab_observation" to "lab_result"
        "library.save_filter" -> "library_saved_filter" to "saved_filter"
        "life.save_clip" -> "recording_clip" to "recording_clip"
        "life.save_offline_interval" -> "activity_capture" to "activity_capture"
        "life.save_container" -> "storage_container" to "container"
        "life.place_item" -> "owned_item" to "owned_item"
        "life.save_dish_preference" -> "dish_preference" to "dish_preference"
        "life.remember_merchant_dish" -> "food" to "merchant_dish"
        "money.import_file" -> "money_import_file" to "import_file"
        "money.stage_import" -> "money_import_batch" to "import_batch"
        "money.set_import_rule" -> "money_import_rule" to "money_import_rule"
        "life.save_meal_template" -> "meal_template" to "meal_template"
        "travel.save_place" -> "place" to "place"
        "travel.save_map" -> "travel_map" to "travel_map"
        "travel.set_day_plan" -> "trip_day_plan" to "day_plan"
        "travel.set_checklist" -> "trip_checklist" to "checklist"
        "travel.save_diary_entry" -> "trip_diary_entry" to "diary"
        "travel.import_track" -> "trip_track" to "track"
        "travel.start_run" -> "trip_run" to "run"
        "money.set_budget" -> "budget" to "budget"
        "money.set_recurring_plan" -> "recurring_plan" to "recurring_plan"
        "money.set_spending_intent" -> "spending_intent" to "spending_intent"
        "money.set_use_cycle" -> "use_cycle" to "use_cycle"
        "money.save_service_card" -> "service_card" to "service_card"
        "health.set_plan" -> if (input.optString("kind") == "workout") "health_plan" to "workout_plan" else return null
        "money.save_return_case" -> "return_case" to "return_case"
        "life.save_recipe" -> "recipe" to "recipe"
        "life.save_meal_plan" -> "meal_plan" to "meal_plan"
        "life.set_food_stock" -> "food_stock_lot" to "food_stock_lot"
        "life.build_shopping_list" -> "shopping_list" to "shopping_list"
        "life.update_shopping_item" -> "shopping_list_item" to "shopping_item"
        "life.save_project" -> "life_project" to "project"
        "life.save_action_item" -> "action_item" to "action_completion"
        "library.revise", "library.set_reading_state", "life.archive_activity" -> "library_item" to "library_item"
        "travel.add_reservation", "travel.correct_reservation" -> "reservation" to "reservation"
        else -> return null
    }
    val resources = receipt.optJSONArray("resources") ?: return null
    val values = receipt.optJSONObject("actual_values")
    fun original(key: String) = (values?.optString(key)?.takeIf(String::isNotBlank) ?: input.optString(key)).takeIf(String::isNotBlank)
    val id = (0 until resources.length()).mapNotNull(resources::optJSONObject)
        .singleOrNull { it.optString("type") == type }?.optString("id") ?: when (kind) {
            "library_item" -> original("item_id")
            "meal" -> original("meal_id")
            else -> null
        } ?: return null
    if (kind == "measurement" && input.optString("measurement_id") != id) return null
    if (kind == "visit") {
        if (input.optString("record_id") != id || values?.optString("visit_id") != id ||
            values.optBoolean("voided") || !values.has("trip_id")) return null
        val trip = if (values.isNull("trip_id")) null else values.optString("trip_id")
        return DayRecordTarget("travel", "visit", id, trip).takeIf { it.path != null }
    }
    if (kind == "money_import_rule") return DayRecordTarget("imports", kind, importId(id), null, merchant = original("match_value"))
    if (kind == "meal_template") return DayRecordTarget("meals", kind, mealIdValue(id), null)
    val parent = when (kind) {
        "library_annotation" -> original("item_id")
        "service_card_use" -> original("card_id")
        "interval_occurrence" -> original("event_id")
        "owned_item_event" -> original("owned_item_id")
        "action_completion" -> original("project_id")
        "shopping_item" -> original("shopping_list_id")
        "reservation", "day_plan", "checklist", "diary", "track", "run" -> original("trip_id")
        else -> null
    }
    return runCatching { dayRecordForCard(kind, id, parent) }.getOrNull()
}

private val submissionTime = DateTimeFormatter.ofPattern("MM-dd HH:mm")

internal fun journalSubmission(id: String, capability: String, state: String, created: Long, reason: String): JournalSubmission {
    val kind = when (capability) {
        "life.record_meal", "life.record_meal_from_template" -> "餐食"
        "life.save_meal_template" -> "餐食模板"
        "money.set_import_rule" -> "账单导入规则"
        "life.correct_meal" -> "餐食更正"
        "health.record_measurement" -> "健康测量"
        "health.correct_measurement" -> "更正健康测量"
        "health.void_measurement" -> "作废健康测量"
        "travel.correct_visit" -> "更正到访"
        "travel.void_visit" -> "作废到访"
        "money.record_entry", "money.record_foreign_entry" -> "收支"
        "library.capture", "life.archive_activity" -> "资料"
        "life.record_purchase" -> "购买"
        "money.record_refund" -> "退款"
        "health.record_workout" -> "训练"
        "travel.create_trip" -> "旅程"
        "travel.add_reservation", "travel.correct_reservation", "travel.void_reservation" -> "预订"
        "money.correct_entry" -> "收支更正"
        "library.revise" -> "资料修订"
        "library.annotate" -> "资料批注"
        "library.set_reading_state" -> "阅读位置"
        "travel.record_visit" -> "到访"
        "life.save_owned_item", "life.record_owned_item_event" -> "物品"
        "life.save_project", "life.save_action_item" -> "项目"
        "life.correct_intake", "life.remove_intake", "life.add_intake" -> "餐食内容"
        "life.add_meal_payment", "life.link_meal_consumption" -> "餐食付款"
        "life.attach_meal_source" -> "餐食来源"
        else -> "记录"
    }
    val status = when (state) {
        "committed" -> JournalStatus.COMMITTED
        "pending", "uploading", "unknown" -> JournalStatus.QUEUED
        else -> JournalStatus.FAILED
    }
    val detail = when (state) {
        "committed" -> "已保存到 Life"
        "pending" -> "已保存在本机，等待同步"
        "uploading", "unknown" -> "等待服务确认"
        else -> when (reason.substringBefore(':')) {
            "permission" -> "当前账号无写入权限"
            "conflict" -> "记录与服务端状态冲突"
            "key_unavailable" -> "本机密钥暂不可用"
            "unverified", "service_unavailable" -> "服务端结果尚未确认，可按原记录重试"
            "validation" -> journalValidationMessage(reason)
            "too_large" -> "服务拒绝了过大的记录，可缩短后提交"
            else -> "同步未完成，可重试"
        }
    }
    val at = Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).format(submissionTime)
    return JournalSubmission(id, status, "$at · $kind · $detail", state == "blocked" && reason.substringBefore(':') in setOf("validation", "too_large"),
        conflict = state == "blocked" && reason == "conflict",
        capability = capability)
}


private fun journalValidationMessage(reason: String): String {
    val parts = reason.split(':')
    val field = when (parts.getOrNull(1)) {
        "currency" -> "币种，已有售后或退款时需保留原币种"
        "amount", "line_amount", "source_scale" -> "金额及小数位数"
        "occurred_at", "occurred_on", "time_zone" -> "日期、时间和时区"
        "payment" -> "实付金额、币种及付款日期"
        "value" -> "测量值"
        "quantity", "unit", "amount_g" -> "份量、净重和单位"
        "energy_kcal" -> "能量"
        "name", "raw_name" -> "名称"
        "note" -> "备注长度"
        else -> return "服务拒绝了记录内容，可修改后提交"
    }
    val row = parts.getOrNull(2)?.toIntOrNull()?.takeIf { it in 0..999 }?.let { "第 ${it + 1} 项的" }.orEmpty()
    return "请检查$row$field"
}
