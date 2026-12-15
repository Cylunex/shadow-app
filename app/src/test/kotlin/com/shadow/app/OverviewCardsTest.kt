package com.shadow.app

import android.app.Application
import com.shadow.app.Indicator.*
import com.shadow.app.life.HealthStatus
import com.shadow.app.life.HomeCard
import com.shadow.app.life.HomeSection
import com.shadow.app.life.homeTodayCards
import com.shadow.bot.BotState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OverviewCardsTest {
    @Test fun spendingPrefersYuanAndPreservesOtherCurrencies() {
        val card = HomeCard("", metrics = listOf("净支出" to "0 AUD", "净支出" to "500 CNY"))
        val spending = lifeReading(Spending, card)
        assertEquals("500", spending.value)
        assertEquals("CNY", spending.unit)
        assertEquals("0 AUD", spending.note)
        assertEquals("AUD", lifeReading(Spending, card.copy(metrics = card.metrics.take(1))).unit)
    }

    @Test fun assistantRequiresALiveConnectionWithoutSyncErrors() {
        val bot = BotState(connected = true)
        assertTrue(ScreenState(bot).assistantOnline)
        assertFalse(ScreenState(bot, connecting = true).assistantOnline)
        assertFalse(ScreenState().assistantOnline)
        assertFalse(ScreenState(bot.copy(needsLogin = true)).assistantOnline)
        assertFalse(ScreenState(bot.copy(offline = true)).assistantOnline)
        assertFalse(ScreenState(bot.copy(syncIssue = "暂不可用")).assistantOnline)
    }

    @Test fun cancelledSummaryCannotOverwriteNewerDataOrErrors() = runBlocking {
        for (lateFailure in listOf(false, true)) {
            val summary = RecentReading<String>()
            val pending = CompletableDeferred<Unit>()
            summary.load(this) {
                withContext(NonCancellable) { pending.await() }
                if (lateFailure) error("old failure")
                "old"
            }
            yield()
            summary.invalidate()
            summary.load(this) { "current" }
            yield()
            assertEquals("current", summary.value)
            pending.complete(Unit)
            yield()
            assertEquals("current", summary.value)
            assertNull(summary.failure)
        }
    }

    @Test fun revokedOverviewDataCannotReturnDuringRetryButTemporaryFailuresKeepIt() = runBlocking {
        for (status in listOf(401, 403, 503)) {
            val reading = RecentReading<String>()
            reading.load(this) { "prior" }
            yield()
            reading.invalidate()
            reading.load(this) { throw com.shadow.app.life.LifeHttpFailure(status, "failure") }
            yield()
            val retained = if (status == 503) "prior" else null
            assertEquals(retained, reading.value)
            val response = CompletableDeferred<String>()
            reading.load(this) { response.await() }
            yield()
            assertNull(reading.failure)
            assertEquals(retained, reading.value)
            response.complete("latest")
            yield()
            assertEquals("latest", reading.value)
        }
    }

    @Test fun migrationPreservesTheOrderOfExistingCardsWhileOptingInToTheScale() {
        assertEquals(listOf(Scale, Steps, Spending, Portfolio), indicatorOrder(null))
        val old = "Workload,Portfolio,Steps,Steps"
        assertEquals(listOf(Scale, Portfolio, Steps, Spending), indicatorOrder(null, old))
        assertEquals(listOf(Week, Sleep), indicatorOrder("Week,Workload,Sleep,Sleep", old))
        assertTrue(indicatorOrder("", old).isEmpty())
    }

    @Test fun pairingPreservesVisibleOrderAroundTheFullWidthScale() {
        val order = listOf(Meals, Scale, Steps, Sleep, Spending)
        assertEquals(listOf(listOf(Meals), listOf(Scale), listOf(Steps, Sleep), listOf(Spending)), indicatorRows(order))
        assertTrue(indicatorRows(emptyList()).isEmpty())
        assertEquals(listOf(listOf(Week), listOf(Portfolio), listOf(Sleep)),
            indicatorRows(listOf(Week, Portfolio, Sleep)))
    }

    @Test fun healthStatusFollowsTheSelectedMetricAndHiddenReadingsStayHidden() {
        val activity = HomeCard("", metrics = listOf("活跃" to "28 分钟", "步数 · 已达目标" to "8100 步"),
            stepGoal = 8000.0, healthStatuses = listOf(HealthStatus.NotMet, HealthStatus.Met))
        val steps = lifeReading(Steps, activity)
        assertEquals(HealthStatus.Met, steps.health)
        assertEquals(1f, steps.goalProgress)
        val sleep = HomeCard("", metrics = listOf("总睡眠（含小睡）" to "6 小时"), healthStatuses = listOf(HealthStatus.Insufficient))
        assertEquals(HealthStatus.Insufficient, lifeReading(Sleep, sleep).health)
        val hidden = lifeReading(Sleep, HomeCard("已在健康设置中隐藏睡眠时长。"))
        assertTrue(hidden.value.isEmpty() && hidden.note.contains("隐藏"))
        assertNull(hidden.health)
        assertTrue(lifeReading(Steps, activity.copy(authorized = false)).value.isEmpty())
    }

    @Test fun mealsKeepPartialEnergyDisclosureAndDoNotInventMissingCalories() {
        val day = LocalDate.of(2026, 12, 12)
        val data = JSONObject("""{"date":"$day","domains":{"meals":{"count":2,
            "nutrition":{"energy_kcal":"612.5","known_energy_items":1,"total_items":3}}}}""")
        fun meals() = lifeReading(Meals, homeTodayCards(data, day).getValue(HomeSection.Meals))
        assertEquals("612.5", meals().value)
        assertTrue(meals().note.contains("部分缺失"))
        data.getJSONObject("domains").getJSONObject("meals").remove("nutrition")
        assertEquals("2 餐", meals().value)
        assertTrue(meals().unit.isEmpty())
    }

    @Test fun weeklyProgressCountsOnlyActionableItemsAndRejectsPartialOrMismatchedWeeks() {
        val day = LocalDate.of(2026, 12, 12)
        val zone = ZoneId.of("Asia/Shanghai")
        val data = JSONObject("""{"from_on":"2026-12-07","to_on_exclusive":"2026-12-14","time_zone":"Asia/Shanghai",
            "truncated":false,"items":[{"state":"pending"},{"state":"completed"},{"state":"cancelled"},
            {"state":"reminded"},{"state":"handled"},{"state":"not_applicable"}]}""")
        val week = weeklyReading(data, day, zone)
        assertEquals("2 / 4", week.value)
        assertEquals(.5f, week.goalProgress)
        assertTrue(weeklyReading(data.put("truncated", true), day, zone).value.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { weeklyReading(data, day.plusWeeks(1), zone) }
        assertThrows(IllegalArgumentException::class.java) { weeklyReading(data, day, ZoneId.of("UTC")) }
    }
}
