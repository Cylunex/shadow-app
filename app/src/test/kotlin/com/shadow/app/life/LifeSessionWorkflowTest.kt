package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.shadow.app.BotTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class, qualifiers="w320dp-h720dp-mdpi")
class LifeSessionWorkflowTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val day=LocalDate.parse("2024-02-29")

    @Test fun workoutDisplaysOnlyAvailableSeriesAndConvertsMetersPerSecondInTheRecordingZone() {
        val row=JSONObject().put("time_zone","Asia/Shanghai")
            .put("exercise_samples",JSONArray("""[{"at":"2024-02-29T00:00:00Z","speed_mps":2.5,"heart_rate":90},
                {"at":"broken","speed_mps":100},{"at":"2024-02-29T00:02:00Z","heart_rate":110}]"""))
        val recording=workoutRecording(row)
        assertEquals(2,recording.samples.size)
        compose.setContent { BotTheme { WorkoutRecordingChart(recording) } }
        compose.onNodeWithText("轨迹").assertDoesNotExist()
        compose.onNodeWithText("速度").performClick()
        compose.onNodeWithText("08:00:00 · 9 km/h").assertIsDisplayed()
    }

    @Test fun denseRecordingStepsThroughEachOriginalSample() {
        val samples = JSONArray((0..179).map { i ->
            JSONObject().put("at", java.time.Instant.ofEpochSecond(i.toLong()).toString()).put("heart_rate", 85 + i % 13)
        })
        val source = JSONObject().put("exercise_samples", samples)
        val fallback = workoutRecording(source)
        check(fallback.localZoneFallback && fallback.zone == java.time.ZoneId.systemDefault().id)
        val recording = workoutRecording(source.put("time_zone", "UTC"))
        compose.setContent { BotTheme { WorkoutRecordingChart(recording) } }
        compose.onNodeWithContentDescription("上一个采样点").assertIsNotEnabled()
        compose.onNodeWithContentDescription("下一个采样点").performClick()
        compose.onNodeWithText("00:00:01 · 86 次/分").assertIsDisplayed()
    }

    @Test fun sleepChartKeepsStageDurationsAndDropsInvalidIntervals() {
        val row=JSONObject().put("time_zone","Asia/Shanghai").put("provider_sleep_score",78)
            .put("stage_intervals",JSONArray("""[{"start":"2024-02-29T14:00:00Z","end":"2024-02-29T14:20:00Z","stage":"deep"},
                {"start":"2024-02-29T14:20:00Z","end":"2024-02-29T14:35:00Z","stage":"rem"},
                {"start":"invalid","end":"2024-02-29T14:25:00Z","stage":"deep"}]"""))
        val recording=sleepRecording(row)
        assertEquals(2,recording.intervals.size)
        compose.setContent { BotTheme { SleepRecordingChart(recording) } }
        compose.onNodeWithContentDescription("睡眠阶段时间图").assertIsDisplayed()
        compose.onNodeWithText("深睡  22:00:00–22:20:00").assertIsDisplayed()
    }

    @Test fun leapDayCalendarOpensTheSelectedFactAndDistinguishesAnExplicitZero() {
        fun entry(id:String,date:String,zero:Boolean)=JSONObject().put("id",id).put("occurred_on",date)
            .put("explicit_denial",zero).put("done_count",if(zero) 0 else 1)
        val info=JSONObject().put("total_count",1).put("recorded_days",1)
        val page=ReviewPage(listOf(entry("habit_feb29",day.toString(),true),entry("habit_feb28","2024-02-28",false)),info=info)
        var target:DayRecordTarget?=null
        compose.setContent { BotTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            PrivateHistoryMonth(day,day,{})
            PrivateHistoryCalendar(page,day,day) { target=it }
        } } }
        compose.onNodeWithContentDescription("2024-02-29，无").performScrollTo().performClick()
        compose.onNodeWithText("明确记录无").performScrollTo().performClick()
        assertEquals(DayRecordTarget("health","habit_log","habit_feb29",null),target)
        compose.onNodeWithText("下个月").assertIsNotEnabled()
    }

    @Test fun replacementMovesOnlyUnfinishedSetsAndKeepsResumableRestOutsideTheActualWorkout() {
        val first=JSONObject().put("id","pushups").put("unit","reps").put("equipment","bodyweight")
        val next=JSONObject().put("id","floor_press").put("unit","reps").put("equipment","dumbbell")
        val origin=trainingExerciseDraft(first)
        val set=origin.getJSONArray("sets").getJSONObject(0).put("done",true).put("value","8")
        origin.getJSONArray("sets").put(JSONObject().put("done",false).put("value","10"))
        val rows=alternativeExercise(JSONArray().put(origin).put(trainingExerciseDraft(next)),0,next)
        assertEquals(2,rows.length())
        assertEquals(set.toString(),rows.getJSONObject(0).getJSONArray("sets").getJSONObject(0).toString())
        assertEquals(2,rows.getJSONObject(1).getJSONArray("sets").length())
        assertFalse(rows.getJSONObject(1).getJSONArray("sets").getJSONObject(1).getBoolean("done"))
        assertThrows(IllegalArgumentException::class.java) { alternativeExercise(rows,0,first) }
    }

    @Test fun frequentAndSearchedFoodKeepIdentityPortionAndNutritionWithEditableDraft()=runBlocking {
        val page=mealFoodOptions("",day,"Asia/Shanghai",null) { path ->
            assertTrue(path.contains("on=2024-02-29"))
            JSONObject("""{"directory":{"dishes":[{"name":"面","merchant":"一店","food_id":null,"meals":2,"meal_id":"meal_0002"}]}}""")
        }
        assertNull(page.choices.single().id)
        val opts=mealFoodOptions("面",day,"Asia/Shanghai","food_before") { path ->
            assertTrue(path.contains("after=food_before"))
            JSONObject("""{"items":[{"id":"food_noodles","name":"一店 · 面","dish":"面","revision":3,
                "profile":{"portion":{"quantity":"1","unit":"份","grams":"150","basis":"档口份量","estimated":true,"nutrients":{"energy_kcal":"210","fiber_g":"0"}}}}],"next":null}""")
        }
        val row=opts.choices.single().snapshot!!
        val items=mergeMealFoods(JSONArray().put(JSONObject()),listOf(row))
        val food=mealFoodInput(items.getJSONObject(0))
        assertEquals(1,items.length())
        assertEquals("food_noodles",food.getString("food_ref_id"))
        assertEquals("210",food.getString("energy_kcal"))
        assertEquals("0",food.getString("fiber_g"))
        assertFalse(food.has("protein_g"))
        assertEquals("150",food.getString("amount_g"))
        assertTrue(food.getString("evidence_note").contains("第3版"))
        assertTrue(runCatching { mergeMealFoods(JSONArray(List(100){JSONObject().put("name","已有")}),listOf(row)) }.isFailure)
    }
}
