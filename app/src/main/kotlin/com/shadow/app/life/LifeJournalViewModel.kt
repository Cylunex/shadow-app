package com.shadow.app.life

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal class LifeJournalViewModel internal constructor(
    application: Application,
    private val store: LifeJournalStore,
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {
    constructor(application: Application, saved: SavedStateHandle) : this(application, AndroidLifeJournalStore(application), saved)

    private val mutable = MutableStateFlow(LifeJournalState(
        date = saved.get<String>("life-day")?.let(LocalDate::parse) ?: LocalDate.now(),
        verifyingOwner = true,
    ))
    val state = mutable.asStateFlow()
    private var session: ProductSession? = null
    private var loadJob: Job? = null
    private var statusJob: Job? = null
    private val awaitingCommit = mutableSetOf<String>()
    private data class DayKey(val date: LocalDate, val weightDays: Int, val zone: ZoneId = ZoneId.systemDefault())
    private data class DayEntries(val meals: List<JournalMeal>, val mealTime: Long?, val weights: List<JournalWeight>,
        val measurements: List<JournalWeight>, val weightTime: Long?, val truncated: Boolean, val otherUnits: Int)
    private val days = object : LinkedHashMap<DayKey, DayEntries>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DayKey, DayEntries>?) = size > 4
    }
    private val homeDayCards = LinkedHashMap<LocalDate, MutableMap<HomeSection, HomeCard>>(4, 0.75f, true)

    fun homeCards(date: LocalDate): MutableMap<HomeSection, HomeCard> = homeDayCards.getOrPut(date) {
        if (homeDayCards.size >= 4) homeDayCards.remove(homeDayCards.keys.first())
        androidx.compose.runtime.mutableStateMapOf()
    }

    fun onForeground() {
        mutable.update { it.copy(verifyingOwner = true) }
        refresh()
    }

    fun refresh() = load(reloadMeals = true)

    fun selectWeightDays(period: Int) = selectWeightRange(mutable.value.date, period)

    fun selectWeightRange(end: LocalDate, period: Int) {
        require(period in 1..com.shadow.app.MAX_TREND_DAYS)
        val current = mutable.value
        if (current.date != end) {
            changeDate(end, period)
            return
        }
        if (current.weightDays == period) return
        saved["weight-days"] = period
        val cached = days[DayKey(current.date, period)]
        mutable.update { it.copy(weightDays = period, weightError = null, weightsCachedAt = cached?.weightTime,
            weights = cached?.weights.orEmpty(), measurements = cached?.measurements.orEmpty(),
            weightsTruncated = cached?.truncated ?: false, weightOtherUnits = cached?.otherUnits ?: 0) }
        load(reloadMeals = current.loading || current.mealError != null)
    }

    private fun load(reloadMeals: Boolean) {
        loadJob?.cancel()
        mutable.update { it.copy(loading = true) }
        loadJob = viewModelScope.launch {
            val active = try {
                withContext(Dispatchers.IO) { store.active() }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                bind(null)
                mutable.update { it.copy(loading = false, storageError = "无法打开 Life 的本机账号资料，请重试。") }
                return@launch
            }
            val needsMeals = reloadMeals || active == null || !sameOwner(active)
            bind(active)
            if (active == null) {
                mutable.update { it.copy(loading = false, storageError = null) }
                return@launch
            }
            val date = mutable.value.date
            mutable.update { it.copy(verifyingOwner = false, storageError = null, mealError = null, weightError = null) }
            val period = mutable.value.weightDays
            val dayKey = DayKey(date, period)
            days.remove(dayKey)
            coroutineScope {
                if (needsMeals) launch {
                    try {
                        val entries = store.meals(active, date)
                        ensureActive()
                        mutable.update { it.copy(meals = entries.value, mealsCachedAt = entries.cachedAt) }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        ensureActive()
                        mutable.update { it.copy(meals = emptyList(), mealsCachedAt = null, mealError = readError(error)) }
                    }
                }
                launch {
                    try {
                        val result = store.weights(active, date, period)
                        ensureActive()
                        val history = result.value
                        mutable.update { it.copy(weightsCachedAt = result.cachedAt, weights = history.days, measurements = history.measurements, weightOtherUnits = history.otherUnits, weightsTruncated = history.truncated) }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        ensureActive()
                        mutable.update { it.copy(weightsCachedAt = null, weights = emptyList(), measurements = emptyList(), weightsTruncated = false, weightOtherUnits = 0, weightError = readError(error)) }
                    }
                }
            }
            val current = mutable.value
            if (current.date == date && sameOwner(active) && current.mealError == null && current.weightError == null) {
                days[dayKey] = DayEntries(current.meals, current.mealsCachedAt, current.weights, current.measurements,
                    current.weightsCachedAt, current.weightsTruncated, current.weightOtherUnits)
            }
            mutable.update { it.copy(loading = false) }
        }
    }

    fun selectDate(date: LocalDate) {
        if (date == mutable.value.date) return
        changeDate(date, com.shadow.app.shiftTrendDays(mutable.value.weightDays, mutable.value.date, date))
    }

    private fun changeDate(date: LocalDate, period: Int) {
        saved["weight-days"] = period
        saved["life-day"] = date.toString()
        val cached = days[DayKey(date, period)]
        mutable.update { it.copy(date = date, weightDays = period, mealsCachedAt = cached?.mealTime, meals = cached?.meals.orEmpty(),
            weightsCachedAt = cached?.weightTime, weights = cached?.weights.orEmpty(), measurements = cached?.measurements.orEmpty(),
            weightsTruncated = cached?.truncated ?: false, weightOtherUnits = cached?.otherUnits ?: 0, mealError = null, weightError = null, formError = null) }
        refresh()
    }

    fun saveMeal(mealType: String, foods: List<String>, note: String = "", draftId: String) =
        save(draftId) { JournalCommand.meal(mutable.value.date, ZoneId.systemDefault(), mealType, foods, note) }

    fun saveWeight(kilograms: String, draftId: String, note: String = "") =
        save(draftId) { JournalCommand.weight(mutable.value.date, ZoneId.systemDefault(), kilograms, note) }

    suspend fun previewMealPhoto(mealId: String, imageId: String, maxEdge: Int): Bitmap {
        val owner = checkNotNull(session)
        val current = mutable.value
        check(!current.verifyingOwner && current.mealsCachedAt == null && current.mealError == null && current.meals.any { meal ->
            meal.id == mealId && meal.photos.any { it.imageId == imageId }
        }) { "这张关联图片已不可用。" }
        return readMealPhoto(getApplication<ShadowApp>(), owner, imageId, maxEdge)
    }

    private fun save(draftId: String, build: () -> JournalCommand) {
        val owner = session ?: return
        if (mutable.value.saving) return
        val id: String
        val command: JournalCommand
        try {
            id = journalCommandId(draftId)
            command = build()
        } catch (error: IllegalArgumentException) {
            mutable.update { it.copy(formError = error.message ?: "请检查记录内容。") }
            return
        }
        mutable.update { it.copy(saving = true, formError = null) }
        awaitingCommit.add(id)
        viewModelScope.launch {
            try {
                store.enqueue(owner, id, command)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (sameOwner(owner)) {
                    awaitingCommit.remove(id)
                    mutable.update { it.copy(formError = "记录未能存入本机队列，请重试。") }
                }
            } finally {
                if (sameOwner(owner)) mutable.update { it.copy(saving = false) }
            }
        }
    }

    fun retrySync(commandId: String? = null) {
        val owner = session ?: return
        val id = commandId ?: mutable.value.submission?.commandId ?: return
        viewModelScope.launch {
            try {
                store.retry(owner, id)
                if (sameOwner(owner)) mutable.update { it.copy(formError = null) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (sameOwner(owner)) mutable.update { it.copy(formError = "暂时无法重试这条记录。") }
            }
        }
    }

    private fun sameOwner(owner: ProductSession) =
        session?.accountId == owner.accountId && session?.generation == owner.generation && session?.apiBase == owner.apiBase && session?.subjectId == owner.subjectId

    // Activity extras are available in SavedStateHandle before the first composition handles the link.
    private fun initialDay(active: ProductSession?): LocalDate {
        val current = mutable.value.date
        if (active == null || saved.contains("life-day")) return current
        val day = saved.get<String>(LifeWorkspaceActivity.DATE) ?: return current
        val account = saved.get<String>(LifeWorkspaceActivity.OWNER)
        val subject = saved.get<String>(LifeWorkspaceActivity.SUBJECT)
        if (account != null && account != active.accountId || subject != null && subject != active.subjectId) return current
        val requested = runCatching { LocalDate.parse(day) }.getOrNull() ?: return current
        saved["life-day"] = requested.toString()
        return requested
    }

    private fun bind(active: ProductSession?) {
        if (active != null && sameOwner(active) && statusJob?.isActive == true) return
        if (active == null || !sameOwner(active)) {
            if (session != null) saved.remove<Int>("weight-days")
            awaitingCommit.clear()
            days.clear()
            homeDayCards.clear()
        }
        session = active
        statusJob?.cancel()
        mutable.value = LifeJournalState(date = initialDay(active), accountId = active?.accountId,
            weightDays = saved.get<Int>("weight-days")?.takeIf { it in 1..com.shadow.app.MAX_TREND_DAYS } ?: DEFAULT_WEIGHT_DAYS,
            accountName = active?.displayName, subjectId = active?.subjectId, sessionGeneration = active?.generation)
        if (active == null) return
        statusJob = viewModelScope.launch {
            var previousCommitted: Set<String>? = null
            var previousPending = emptySet<String>()
            store.submissions(active).catch {
                mutable.update { row -> row.copy(storageError = "无法读取本机同步记录，请刷新重试。") }
            }.collect { updates ->
                if (!sameOwner(active)) return@collect
                val pending = updates.filter { it.status != JournalStatus.COMMITTED }.mapTo(mutableSetOf()) { it.commandId }
                val committed = updates.filter { it.status == JournalStatus.COMMITTED }.mapTo(mutableSetOf()) { it.commandId }
                // Older uploads can leave the queue without ever appearing in the ten recent successes.
                val departed = previousPending - pending
                val newCommit = previousCommitted?.let { old -> committed.any { it !in old } } == true
                val changed = awaitingCommit.removeAll(committed + departed) || departed.isNotEmpty() || newCommit
                previousPending = pending
                previousCommitted = committed
                mutable.update { it.copy(submissions = updates, journalRevision = it.journalRevision + if (changed) 1 else 0) }
                if (changed) {
                    days.clear()
                    refresh()
                }
            }
        }
    }

    private fun readError(error: Exception): String = when (error) {
        is java.io.IOException -> "暂时无法连接 Life，请检查网络后重试。"
        is IllegalStateException -> error.message ?: "暂时无法读取，请重试。"
        else -> "Life 返回的记录暂时无法读取。"
    }
}
