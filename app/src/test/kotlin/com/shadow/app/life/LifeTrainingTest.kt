package com.shadow.app.life

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34],application = ShadowApp::class,instrumentedPackages = ["androidx.security.crypto","com.shadow.life"],
    shadows = [TestLifeMasterKeys::class,TestLifeEncryptedPreferences::class,JournalTestKeys::class])
class LifeTrainingTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val catalog get() = app.assets.open("life-training-menu.json").use { it.readLifeJson() }
    private val zone = ZoneId.of("Asia/Tokyo")
    private val date = LocalDate.parse("2026-11-23")
    private fun plan(detail: Any, schedule: Any = JSONObject().put("days",JSONArray(listOf(1,4))).put("reminder","stub")) =
        TrainingPlan(JSONObject().put("id","health_plan_training").put("kind","workout_plan").put("title","训练计划")
            .put("state","active").put("revision",4).put("workout_plan",JSONObject().put("schedule",schedule).put("detail",detail)))

    @Test fun planEditsRetainOldJsonAndExistingScheduleAndStrengthWorkoutsUseOnlyConfirmedSets() {
        val menu = catalog
        assertEquals(40,trainingMenuExercises(menu).size)
        val legacy = plan(JSONArray().put("旧计划"))
        val changed = trainingPlanCommand(trainingPlanDraft(legacy,menu).put("title","新名称"),menu)
        assertEquals(4,changed.input.getInt("expected_revision"))
        assertEquals(legacy.schedule.toString(),changed.input.getJSONObject("schedule").toString())
        assertEquals("旧计划",changed.input.getJSONArray("detail").getString(0))
        val current = plan(JSONObject().put("note","保留").put("workout_menu",menu.trainingCopy().put("preferred_exercises",JSONArray(listOf("floor_press","plank")))))
        val edit = trainingPlanDraft(current,menu).put("daysChanged",true).put("weekdays",JSONArray(listOf(1,3)))
        val update = trainingPlanCommand(edit,menu)
        assertEquals("保留",update.input.getJSONObject("detail").getString("note"))
        assertEquals("stub",update.input.getJSONObject("schedule").getString("reminder"))
        val actual = trainingSessionDraft(current,menu,date,zone)
        assertThrows(IllegalArgumentException::class.java) { trainingActualCommand(actual) }
        val rows = actual.getJSONArray("rows").mealRows()
        rows[0].getJSONArray("sets").getJSONObject(0).put("done",true).put("value","8").put("load","2.50")
        rows[0].getJSONArray("sets").put(JSONObject().put("done",false).put("value","12"))
        rows[1].getJSONArray("sets").getJSONObject(0).put("done",true).put("value","30")
        val fact = trainingActualCommand(actual)
        val exercises = fact.input.getJSONObject("detail").getJSONObject("strength_session").getJSONArray("exercises").mealRows()
        assertEquals(1,exercises.first().getJSONArray("sets").length())
        assertEquals(8,exercises.first().getJSONArray("sets").getJSONObject(0).getInt("reps"))
        assertEquals("2.50",exercises.first().getJSONArray("sets").getJSONObject(0).getString("load_kg"))
        assertEquals(30,exercises.last().getJSONArray("sets").getJSONObject(0).getInt("seconds"))
        assertEquals(current.id,fact.input.getString("plan_id"))
        assertEquals(zone.id,fact.input.getString("time_zone"));assertFalse(fact.input.has("started_at"));assertFalse(fact.input.has("duration_minutes"))
    }
    @Test fun customExerciseNeedsItsRealSourceAndFutureTrainingCannotFalsifyBodyweightLoad() {
        assertThrows(IllegalArgumentException::class.java) { trainingCustom("动作","legs",false,false,"easy","提示","注意","http://example.com") }
        val custom = trainingCustom("自定练习","legs",false,true,"easy","提示","注意","https://example.com/lesson")
        val draft = trainingPlanDraft(null,catalog).put("title","自定义").put("menuChanged",true)
            .put("extra",JSONArray().put(custom)).put("preferred",JSONArray().put(custom.getString("id")))
        val saved = trainingPlanCommand(draft,catalog).input.getJSONObject("detail").getJSONObject("workout_menu")
        assertEquals(custom.getString("id"),trainingMenuExercises(saved).last().getString("id"))
        assertThrows(IllegalArgumentException::class.java) { trainingSet(custom,JSONObject().put("value","8").put("load","2")) }
    }
    @Test fun encryptedActiveDraftsAreOwnerScopedAndCompetingPagesCannotOverwriteEachOther() {
        val first = testLifeSession(app,"training-owner-a")
        val storage = TrainingDraftStore(app)
        val original = trainingSessionDraft(null,catalog,date,zone)
        storage.replace(first,"Session/new",null,original)
        assertEquals("Session/new",storage.recent(first))
        assertEquals(date.toString(),storage.read(first,"Session/new")!!.getString("date"))
        val stale = original.trainingCopy()
        storage.replace(first,"Session/new",original,original.trainingCopy().put("note","只留在我的草稿"))
        assertThrows(IllegalStateException::class.java) { storage.replace(first,"Session/new",stale,stale.trainingCopy().put("note","过期页面")) }
        assertFalse(app.getSharedPreferences("shadow_training_drafts",0).all.values.any { it.toString().contains("只留在我的草稿") })
        val second = testLifeSession(app,"training-owner-b")
        assertNull(storage.read(second,"Session/new"));assertNull(storage.recent(second))
        assertThrows(IllegalStateException::class.java) { storage.read(first,"Session/new") }
    }
    private fun waitText(value: String) {
        val end = System.nanoTime() + 8_000_000_000
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        } while (System.nanoTime() < end)
        fail("找不到 $value " + compose.onRoot().printToString())
    }
    @Test fun movingBetweenSessionAndPlanEditorsKeepsEachDraftInItsSlot() {
        val owner = testLifeSession(app, "training-navigation-owner")
        val storage = TrainingDraftStore(app)
        storage.replace(owner, "Session/new", null, trainingSessionDraft(null, catalog, date, zone))
        storage.replace(owner, "PlanEditor/new", null, trainingPlanDraft(null, catalog).put("title", "专属训练计划"))

        ActivityScenario.launch<LifeTrainingActivity>(LifeTrainingActivity.intent(app, owner)).use {
            waitText("自由训练")
            compose.onNodeWithText("自由训练").performClick()
            waitText("2026-11-23 · Asia/Tokyo")
            compose.onNodeWithContentDescription("返回").performClick()

            waitText("新建计划")
            compose.onNodeWithText("新建计划").performClick()
            waitText("专属训练计划")
            compose.onNodeWithText("2026-11-23 · Asia/Tokyo").assertDoesNotExist()
            compose.onNodeWithContentDescription("返回").performClick()

            waitText("自由训练")
            compose.onNodeWithText("自由训练").performClick()
            waitText("2026-11-23 · Asia/Tokyo")
            compose.onNodeWithText("专属训练计划").assertDoesNotExist()
        }
    }

    @Test fun revokedPlanDoesNotKeepThePreviousTitleOrEditor() {
        val code = java.util.concurrent.atomic.AtomicInteger(200)
        val record = plan("原计划备注").source.put("title", "力量计划")
        withLifeTestServer({ path ->
            when {
                path.startsWith("/api/health?") -> code.get() to JSONObject().put("items", JSONArray().put(record)).toString()
                path.startsWith("/api/health/workout-progression") ->
                    200 to """{"plans":[{"id":"health_plan_training","evidence":[]}]}"""
                else -> 404 to "{}"
            }
        }) { server ->
            val owner = testLifeSession(app, "training-plan-owner").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeTrainingActivity.intent(app, owner, planId = "health_plan_training")
            ActivityScenario.launch<LifeTrainingActivity>(intent).use { scene ->
                waitText("力量计划")
                compose.onNodeWithText("编辑计划").assertHasClickAction()
                scene.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                code.set(403)
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitText("当前生活账号无权查看这条记录。")
                compose.onNodeWithText("力量计划").assertDoesNotExist()
                compose.onNodeWithText("编辑计划").assertDoesNotExist()
                code.set(200)
                compose.onNodeWithText("重新读取").performClick()
                waitText("力量计划")
            }
        }
    }

    @Test fun interruptedWorkoutReadKeepsAReadOnlyCopyUntilTheRecordIsWithdrawn() {
        val code = java.util.concurrent.atomic.AtomicInteger(200)
        withLifeTestServer({ path ->
            if (path.startsWith("/api/health/records/")) code.get() to """
                {"kind":"workout_session","fact":{"id":"workout_fixture","session_type":"strength_training",
                 "occurred_on":"2026-11-23","plan_id":"health_plan_training","detail":{"note":"上次训练备注"}}}
            """ else 404 to "{}"
        }) { server ->
            val owner = testLifeSession(app, "training-fact-owner").copy(apiBase = server)
            app.sessions.save(owner)
            val intent = LifeTrainingActivity.intent(app, owner, sessionId = "workout_fixture")
            ActivityScenario.launch<LifeTrainingActivity>(intent).use { scene ->
                waitText("上次训练备注")
                scene.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                code.set(503)
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitText("刷新失败，显示上次读取的训练内容。")
                compose.onNodeWithText("上次训练备注").assertExists()
                compose.onNodeWithText("打开关联计划").assertDoesNotExist()
                code.set(404)
                compose.onNodeWithText("重新读取").performClick()
                waitText("这条生活记录已不存在。")
                compose.onNodeWithText("上次训练备注").assertDoesNotExist()
            }
        }
    }

    @Test fun removingASetCanBeUndoneAfterRotationButNotOverANewerEdit() {
        val owner = testLifeSession(app, "training-undo")
        val draft = trainingSessionDraft(null, catalog, date, zone)
        val exercise = trainingMenuExercises(catalog).first { it.getString("id") == "floor_press" }
        val row = trainingExerciseDraft(exercise)
        val sets = row.getJSONArray("sets")
        sets.getJSONObject(0).put("done", true).put("value", "12").put("load", "5")
        sets.put(JSONObject().put("done", false).put("value", "9").put("load", "4"))
        draft.getJSONArray("rows").put(row)
        TrainingDraftStore(app).replace(owner, "Session/new", null, draft)
        fun show(label: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
            return compose.onNodeWithText(label)
        }
        val undo = "撤销上次动作或组次调整"
        ActivityScenario.launch<LifeTrainingActivity>(LifeTrainingActivity.intent(app, owner)).use { scene ->
            waitText("继续上次训练")
            compose.onNodeWithText("继续上次训练").performClick()
            waitText("2026-11-23 · Asia/Tokyo")
            show("移除此组").performClick()
            compose.onNodeWithText("9").assertDoesNotExist()
            scene.recreate()
            show(undo).performClick()
            show("9").assertExists()
            compose.onNodeWithText("4").assertExists()
            show("移除此组").performClick()
            show("12").performTextReplacement("10")
            show("10").assertExists()
            compose.onNodeWithText(undo).assertDoesNotExist()
        }
    }

    @Test fun reopeningAnOfflineSessionResumesItsDateAndQueuesExactlyTheCheckedSetsOnce() {
        val owner = testLifeSession(app,"training-ui-owner")
        val storage = TrainingDraftStore(app)
        val draft = trainingSessionDraft(null,catalog,date,zone)
        val exercise = trainingMenuExercises(catalog).first { it.getString("id") == "floor_press" }
        val row = trainingExerciseDraft(exercise)
        row.getJSONArray("sets").getJSONObject(0).put("done",true).put("value","12").put("load","5")
        row.getJSONArray("sets").put(JSONObject().put("done",false).put("value","6"))
        draft.getJSONArray("rows").put(row)
        storage.replace(owner,"Session/new",null,draft)
        ActivityScenario.launch<LifeTrainingActivity>(LifeTrainingActivity.intent(app,owner)).use { scenario ->
            waitText("继续上次训练")
            compose.onNodeWithText("继续上次训练").performClick()
            waitText("2026-11-23 · Asia/Tokyo")
            scenario.recreate()
            waitText("2026-11-23 · Asia/Tokyo")
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存已完成组"))
            compose.onNodeWithText("保存已完成组").performClick()
            waitText("按原记录重试")
            val queued = runBlocking { app.database.commands().command(draft.getString("command"))!! }
            val input = JSONObject(app.queue.commandBody(queued)).getJSONObject("input")
            assertEquals(date.toString(),input.getString("occurred_on"))
            assertEquals(1,input.getJSONObject("detail").getJSONObject("strength_session").getJSONArray("exercises")
                .getJSONObject(0).getJSONArray("sets").length())
            scenario.recreate();waitText("按原记录重试")
            testLifeSession(app,"new-training-owner")
            scenario.recreate();waitText("生活账号已切换，请从当前账号重新打开训练。")
            compose.onNodeWithText("按原记录重试").assertDoesNotExist()
        }
    }
}
