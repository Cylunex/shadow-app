package com.shadow.app.life

import android.content.Context
import com.shadow.app.TestLifeEncryptedPreferences
import com.shadow.app.TestLifeMasterKeys
import com.shadow.life.ShadowApp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeHomeCardsTest {
    @Test fun scaleDataStaysPrivateUntilPreferencesAndSubjectAreKnown() {
        val data = com.shadow.life.DeviceSyncStatus(scaleLastWeight = "62.3", scaleMeasurementSubject = "a")
        val shown = HomeHealthSettings(emptySet(), emptyMap())
        check(homeScaleCard(data, "a", null).metrics.isEmpty())
        check(homeScaleCard(data, "a", shown.copy(hidden = setOf("weight"))).metrics.isEmpty())
        check(homeScaleCard(data, "b", shown).metrics.isEmpty())
        check(homeScaleCard(data, "a", shown).metrics.isNotEmpty())
    }

    private val date=LocalDate.parse("2026-11-30")

    @Test
    @Config(application = ShadowApp::class, instrumentedPackages = ["androidx.security.crypto", "com.shadow.life"],
        shadows = [TestLifeMasterKeys::class, TestLifeEncryptedPreferences::class, JournalTestKeys::class])
    fun compactCardsPublishOnceAndSkipHiddenOrUnauthorizedDetails() {
        val app = RuntimeEnvironment.getApplication() as ShadowApp
        val paths = CopyOnWriteArrayList<String>()
        withLifeTestServer({ path ->
            paths.add(path.substringBefore('?'))
            when {
                path.startsWith("/api/today?") -> 200 to """{"date":"$date","domains":{"meals":{"count":1}}}"""
                path == "/api/health/daily/$date" -> 200 to """{"occurred_on":"$date",
                    "result":{"facts":[],"workouts":[],"activity":{"steps":300}}}"""
                else -> 404 to "{}"
            }
        }) { server ->
            val owner = testLifeSession(app, "home-cards").copy(apiBase = server)
            app.sessions.save(owner)
            val shown = setOf(HomeSection.Meals, HomeSection.Money, HomeSection.Activity)
            fun load(expanded: Set<HomeSection>) = runBlocking {
                val updates = mutableListOf<Map<HomeSection, HomeCard>>()
                paths.clear()
                loadHomeCards(app, owner, date, shown, expanded) { updates.add(it) }
                assertEquals(listOf("/api/health/daily/$date", "/api/today"), paths.sorted())
                assertEquals(2, updates.size)
                val cards = updates.flatMap { it.entries }.associate { it.toPair() }
                assertEquals("1 餐", cards.getValue(HomeSection.Meals).metrics.first().second)
                assertFalse(cards.getValue(HomeSection.Money).authorized)
                cards.getValue(HomeSection.Activity)
            }
            assertEquals("300 步", load(emptySet()).summary)
            val settings = HomeHealthPreferences(app, owner)
            settings.update("steps", settings.read(), false, null)
            val hidden = load(shown)
            assertTrue(hidden.metrics.isEmpty())
            assertTrue(hidden.history.isEmpty())
        }
    }

    @Test fun originalCurrenciesAndDueSourceAreIndependentOfDeniedDomains(){
        val data=JSONObject("""{"date":"2026-11-30","domains":{"money":{"entries":2,"totals":[{"currency":"USD","net_spending":"1.36","income":"0"},{"currency":"CNY","net_spending":"11.50","income":"4"}],"due_items":[{"id":"occurrence_bill_1","due_on":"2026-11-29","title":"月费","amount":"6.00","currency":"CNY"}]},"travel":{"visits":0,"current_trips":[{"id":"trip_original","title":"出差","starts_on":"2026-11-28","ends_on":"2026-11-30"}]},"library":{"captured":0}}}""")
        val cards=homeTodayCards(data,date)
        assertTrue(cards.getValue(HomeSection.Money).summary.contains("1.36 USD"))
        assertTrue(cards.getValue(HomeSection.Money).summary.contains("11.5 CNY"))
        assertEquals("/api/money/planning-records/recurring_occurrence/occurrence_bill_1",cards.getValue(HomeSection.Agenda).lines.single().target!!.path)
        assertEquals("trip_original",cards.getValue(HomeSection.Travel).lines.single().target!!.id)
        assertTrue(cards.getValue(HomeSection.Meals).summary.contains("未获"))
        assertTrue(cards.getValue(HomeSection.Library).summary.contains("0 项"))
        assertTrue(runCatching{homeTodayCards(data,date.plusDays(1))}.isFailure)
    }
    @Test fun agendaUsesEffectiveDateAndReportsFullCountBeforeLoadingMore(){
        val data=JSONObject("""{"date":"2026-11-30","domains":{"money":{"entries":2,"totals":[{"currency":"CNY","gross_expense":"100.00","refund":"20.00","net_spending":"80.00","income":"0"}],"due_count":25,"due_items":[{"id":"occurrence_bill_1","due_on":"2026-10-31","effective_due_on":"2026-11-30","title":"月费"}]}}}""")
        val cards=homeTodayCards(data,date)
        val agenda=cards.getValue(HomeSection.Agenda)
        assertEquals(25,agenda.dueCount)
        assertEquals("2026-11-30",agenda.lines.single().readings.toMap()["到期日"])
        assertEquals("20 CNY",cards.getValue(HomeSection.Money).metrics.toMap()["退款"])
        val rows=(1..25).map{HomeLine("账单",DayRecordTarget("finance","recurring_occurrence","occurrence_bill_$it",null))}
        assertEquals(rows,mergeDueLines(rows.take(20),rows.drop(20),agenda.dueCount))
        assertTrue(runCatching{mergeDueLines(rows.take(20),rows.takeLast(6),26)}.isFailure)
    }
    @Test fun actualSleepAndNapOpenTheirOwnIdWithZeroStepsKept(){
        val d=JSONObject("""{"occurred_on":"2026-11-30","result":{"facts":[{"kind":"measurement","id":"measure_fixture","key":"weight","value":"61.499999","unit":"kg"}],"activity":{"steps":0,"active_minutes":null},"workouts":[{"session_type":"strength_training","id":"workout_fixture","duration_minutes":20}],"sleep":{"id":"sleep_original","total_minutes":360,"total_day_minutes":400,"naps":[{"id":"sleep_fixture_nap","total_minutes":40}]}}}""")
        val cards=homeHealthCards(d,date)
        assertEquals("0 步",cards.getValue(HomeSection.Activity).summary)
        assertEquals(listOf("步数" to "0 步"), cards.getValue(HomeSection.Activity).metrics)
        assertEquals(listOf("实测读数" to "61.5 kg"), cards.getValue(HomeSection.Body).lines.single().readings)
        assertEquals("workout_fixture",cards.getValue(HomeSection.Activity).lines.single().target!!.id)
        assertEquals(listOf("sleep_original","sleep_fixture_nap"),cards.getValue(HomeSection.Sleep).lines.map{it.target!!.id})
        assertEquals("当天总睡眠 6小时40分 · 低于参考 · 18–60 岁成人睡眠参考", cards.getValue(HomeSection.Sleep).summary)
        assertEquals(listOf("主睡眠 6小时", "小睡 40分"), cards.getValue(HomeSection.Sleep).lines.map { it.text })
        assertEquals("/api/health/records/measure_fixture",cards.getValue(HomeSection.Body).lines.single().target!!.path)
        assertTrue(runCatching{homeHealthCards(d,date.minusDays(1))}.isFailure)
    }
    @Test fun handedOffCardOrderVisibilityAndDensityDoNotReplaceAnExistingLayout(){
        val ctx:Context=RuntimeEnvironment.getApplication()
        val login="synthetic-"+UUID.randomUUID()
        val mine=LifeHomeLayout(ctx,login,"owner-a")
        assertTrue(mine.applyLegacy("sleep,money,quick_capture,travel_map","sleep,quick_capture"))
        val tiles=mine.read()
        assertEquals(listOf(HomeSection.Sleep,HomeSection.Money,HomeSection.Entries,HomeSection.TravelMap),tiles.take(4).map{it.section})
        assertTrue(tiles[0].compact);assertFalse(tiles[2].compact)
        assertFalse(tiles.single{it.section==HomeSection.Scale}.visible)
        assertFalse(mine.applyLegacy("meals","meals"))
        val other=LifeHomeLayout(ctx,login,"owner-b")
        val defaults = other.read().filter(HomeTile::visible)
        assertEquals(
            listOf(HomeSection.Summary, HomeSection.Entries, HomeSection.Meals,
                HomeSection.Money, HomeSection.Health, HomeSection.Agenda),
            defaults.map(HomeTile::section),
        )
        assertEquals(listOf(HomeSection.Money, HomeSection.Health), defaults.filter(HomeTile::compact).map(HomeTile::section))
        assertTrue(mine.applyLegacy("meals","meals",replace=true))
        assertEquals(HomeTile(HomeSection.Meals,true,true),mine.read().first())
    }
}
