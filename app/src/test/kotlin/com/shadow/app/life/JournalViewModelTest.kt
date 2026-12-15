package com.shadow.app.life

import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JournalViewModelTest {
    @Test fun firstReadUsesTheRequestedDayOnlyForTheIntendedOwnerAndKeepsRestoredSelection() {
        val requested = LocalDate.now().minusDays(15)
        val restored = requested.plusDays(1)
        val app = RuntimeEnvironment.getApplication()
        fun firstRead(owner: ProductSession, restoredDay: LocalDate? = null): List<LocalDate> {
            val intent = LifeWorkspaceActivity.mealsOn(app, requested, owner)
            val extras = requireNotNull(intent.extras)
            val args = SavedStateHandle(extras.keySet().associateWith { extras.getString(it) })
            if (restoredDay != null) args["life-day"] = restoredDay.toString()
            val store = DirectCommitStore()
            val vm = LifeJournalViewModel(app, store, args)
            try {
                vm.onForeground()
                until { !vm.state.value.loading }
                return store.requestedDays
            } finally {
                vm.viewModelScope.cancel()
            }
        }
        val owner = DirectCommitStore().owner
        assertEquals(listOf(requested, requested), firstRead(owner))
        assertEquals(listOf(restored, restored), firstRead(owner, restored))
        assertFalse(requested in firstRead(owner.copy(accountId = "other")))
        assertFalse(requested in firstRead(owner.copy(subjectId = "other")))
    }

    @Test fun rereadsDateAfterFastCommitAndClearsPreviousOwnerBeforeLoadingNewAccount() {
        val day = LocalDate.parse("2026-01-27")
        val store = DirectCommitStore()
        val vm = LifeJournalViewModel(RuntimeEnvironment.getApplication(), store, SavedStateHandle(mapOf("life-day" to day.toString())))
        try {
            store.ownerRead = CountDownLatch(1)
            vm.onForeground()
            try { assertTrue(vm.state.value.verifyingOwner) } finally { store.ownerRead.countDown() }
            until { !vm.state.value.loading }
            assertEquals(day, vm.state.value.date)
            assertEquals("first", vm.state.value.accountId)
            vm.saveWeight("65", UUID.randomUUID().toString())
            until { !vm.state.value.loading && vm.state.value.weights.isNotEmpty() }
            assertEquals(65.0, vm.state.value.weights.single().kilograms, 0.0)
            assertEquals(JournalStatus.COMMITTED, vm.state.value.submission?.status)
            // Observe the pre-load state deterministically, even when the fake read completes inline.
            store.ownerRead = CountDownLatch(1)
            vm.selectDate(day.minusDays(1))
            try { assertTrue(vm.state.value.weights.isEmpty()) } finally { store.ownerRead.countDown() }
            until { !vm.state.value.loading }
            assertEquals(day.minusDays(1), vm.state.value.weights.single().date)
            store.ownerRead = CountDownLatch(1)
            vm.selectDate(day)
            try { assertEquals(day, vm.state.value.weights.single().date) } finally { store.ownerRead.countDown() }
            until { !vm.state.value.loading }
            store.owner = store.owner.copy(accountId = "second", subjectId = "other", generation = 2)
            store.ownerRead = CountDownLatch(1)
            vm.onForeground()
            try { assertTrue(vm.state.value.verifyingOwner) } finally { store.ownerRead.countDown() }
            until { vm.state.value.accountId == "second" && !vm.state.value.loading }
            assertTrue(vm.state.value.weights.isEmpty())
            assertTrue(vm.state.value.submissions.isEmpty())
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun weightPeriodFollowsDateAndRefreshWithoutReusingAnotherWindow() {
        val day = LocalDate.parse("2026-01-27")
        val store = DirectCommitStore()
        val saved = SavedStateHandle(mapOf("life-day" to day.toString()))
        val vm = LifeJournalViewModel(RuntimeEnvironment.getApplication(), store, saved)
        try {
            vm.refresh()
            until { !vm.state.value.loading }
            vm.selectWeightDays(90)
            until { !vm.state.value.loading }
            assertEquals(listOf(day, day, day), store.requestedDays)
            vm.selectDate(day.minusDays(1))
            until { !vm.state.value.loading }
            vm.selectWeightDays(7)
            until { !vm.state.value.loading }
            vm.selectDate(day)
            until { !vm.state.value.loading }
            vm.refresh()
            until { !vm.state.value.loading }
            assertEquals(listOf(30, 90, 90, 7, 7, 7), store.periods)
            assertEquals(7, saved.get<Int>("weight-days"))
            val end = day.minusYears(2)
            val reads = store.periods.size
            vm.selectWeightRange(end, 43)
            until { !vm.state.value.loading }
            assertEquals(listOf(43), store.periods.drop(reads))
            assertEquals(end.toString(), saved.get<String>("life-day"))
            assertEquals(43, saved.get<Int>("weight-days"))
            assertEquals(listOf(end, end), store.requestedDays.takeLast(2))
            store.owner = store.owner.copy(accountId = "another", generation = 2)
            vm.onForeground()
            until { !vm.state.value.loading }
            assertEquals(30, vm.state.value.weightDays)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private fun until(ready: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!ready() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue("Journal did not finish updating", ready())
    }

    private class DirectCommitStore : LifeJournalStore {
        @Volatile var owner = ProductSession("first", "self", "https://life.example.com", "{}")
        private val receipts = MutableStateFlow<List<JournalSubmission>>(emptyList())
        @Volatile var ownerRead = CountDownLatch(0)
        override fun active(): ProductSession {
            check(ownerRead.await(5, TimeUnit.SECONDS))
            return owner
        }
        val requestedDays = mutableListOf<LocalDate>()
        val periods = mutableListOf<Int>()
        override suspend fun meals(session: ProductSession, date: LocalDate): LifeBrowseSnapshot<List<JournalMeal>> {
            requestedDays.add(date)
            return LifeBrowseSnapshot(emptyList())
        }
        override suspend fun weights(session: ProductSession, date: LocalDate, period: Int): LifeBrowseSnapshot<WeightHistory> {
            requestedDays.add(date)
            periods.add(period)
            val points = if (session.accountId == "first" && receipts.value.isNotEmpty())
                listOf(JournalWeight("sample_01", date, 65.0)) else emptyList()
            return LifeBrowseSnapshot(WeightHistory(points, points, false, 0))
        }
        override suspend fun enqueue(session: ProductSession, id: String, command: JournalCommand) {
            receipts.value = listOf(JournalSubmission(id, JournalStatus.COMMITTED, "已保存"))
        }
        override fun submissions(session: ProductSession) = if (session.accountId == "first") receipts else MutableStateFlow(emptyList())
        override suspend fun retry(session: ProductSession, id: String) = Unit
    }
}
