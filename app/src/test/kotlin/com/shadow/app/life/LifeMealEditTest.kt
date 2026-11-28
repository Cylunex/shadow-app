package com.shadow.app.life

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
    shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
class LifeMealEditTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ShadowApp
    private val meal = MealSnapshot("meal_test_001", 6, LocalDate.parse("2026-07-02"), "2026-07-01T17:38:12.123Z",
        "Asia/Tokyo", "lunch", "原始备注")

    @Test fun sourceVersionAndTimingSurviveRestoreAndOnlyMealFieldsAreSent() {
        val restored = MealSnapshot.from(JSONObject(meal.json().toString()))
        val command = restored.correct("dinner", " ")
        assertEquals("life.correct_meal", command.capability)
        assertEquals(6, command.input.getInt("expected_revision"))
        assertEquals(meal.date.toString(), command.input.getString("occurred_on"))
        assertEquals(meal.occurredAt, command.input.getString("occurred_at"))
        assertEquals(meal.zone, command.input.getString("time_zone"))
        assertFalse(command.input.has("note"))
        assertFalse(command.input.has("items"))
        assertFalse(command.input.has("payments"))
        assertFalse(meal.copy(occurredAt = null).correct("lunch", "新备注").input.has("occurred_at"))
        assertThrows(IllegalArgumentException::class.java) { meal.correct("lunch", "原始备注") }
        val partial = meal.json().apply { remove("occurred_at") }
        assertThrows(IllegalArgumentException::class.java) { MealSnapshot.from(partial) }
    }

    @Test fun queueAndEnteredValuesSurviveRecreationAndConflictNeedsAFreshSnapshot() {
        val owner = testLifeSession(app, "edit-owner")
        val store = AndroidLifeJournalStore(app)
        runBlocking { store.submissions(owner).first() }
        val intent = LifeMealEditActivity.intent(app, owner.accountId, owner.subjectId, owner.generation, meal)
        ActivityScenario.launch<LifeMealEditActivity>(intent).use { scenario ->
            fun visible(label: String) = compose.waitUntil(5_000) {
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            visible("晚餐")
            compose.onNodeWithText("晚餐").performClick()
            compose.onNodeWithText("备注").performTextReplacement("新备注")
            scenario.recreate()
            visible("新备注")
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("保存更正"))
            compose.onNodeWithText("保存更正").performClick()
            visible("返回餐食")
            val submission = runBlocking { store.submissions(owner).first() }.single()
            val row = runBlocking { app.database.commands().command(submission.commandId)!! }
            val input = JSONObject(app.queue.commandBody(row)).getJSONObject("input")
            assertEquals("dinner", input.getString("meal_type"))
            assertEquals("新备注", input.getString("note"))
            runBlocking { app.database.commands().setCommandState(row.commandId, "blocked", "conflict") }
            scenario.recreate()
            visible("重新读取并编辑")
            compose.onNodeWithText("保存更正").assertDoesNotExist()
            assertEquals(row.commandId, runBlocking { store.submissions(owner).first() }.single().commandId)
        }
    }
}
