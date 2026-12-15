package com.shadow.app

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.shadow.app.life.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal enum class Indicator(val label: String, val mark: Mark, val section: HomeSection? = null) {
    Scale("称重", Mark.Scale),
    Steps("今日步数", Mark.Health, HomeSection.Activity),
    Spending("今日净支出", Mark.Money, HomeSection.Money),
    Portfolio("投资资产", Mark.Investment),
    Sleep("今日睡眠", Mark.Sleep, HomeSection.Sleep),
    Meals("今日饮食", Mark.Meal, HomeSection.Meals),
    Week("本周日程", Mark.Calendar),
}

internal data class Reading(
    val value: String = "", val unit: String = "", val note: String = "", val cachedAt: Long? = null,
    val failed: Boolean = false, val goalProgress: Float? = null, val label: String? = null,
    val health: HealthStatus? = null,
    val assets: CombinedAssetSummary? = null,
)

internal suspend fun investmentReading(read: FoliantRead, views: Set<String>? = null): Reading {
    val reader = FoliantBrowseReader(views, read)
    suspend fun combined(): Reading? {
        val summary = try { reader.read(COMBINED_ASSET_PATH, "").combinedAssetSummary() }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: com.shadow.bot.ApiFailure) { if (error.status == 401) throw error else null }
        catch (_: Exception) { null }
        return summary?.let {
            Reading(it.value?.investmentAmount().orEmpty(), "元", it.note, label = it.label, assets = it)
        }
    }
    val advertised = views?.contains(COMBINED_ASSET_VIEW) == true
    if (advertised) combined()?.let { return it }
    val portfolio = reader.read("portfolio", "")
    if (!advertised && reader.features?.contains(COMBINED_ASSET_VIEW) == true) combined()?.let { return it }
    val valuation = portfolio.stockValuation()
    return Reading(valuation.marketValue?.investmentAmount().orEmpty(), "元",
        if (valuation.marketValue == null) "暂无估值" else listOfNotNull(
            valuation.dailyPnl?.let { "${valuation.dailyLabel} ${it.signedInvestmentAmount()} 元" },
            valuation.marketNotes.joinToString(" · ").takeIf(String::isNotBlank),
        ).joinToString(" · "), label = "股票 · ${valuation.marketLabel}")
}

internal fun indicatorOrder(visible: String?, legacy: String? = null): List<Indicator> {
    fun parse(raw: String) = raw.split(',').mapNotNull { key -> Indicator.entries.find { it.name == key } }.distinct()
    if (visible == "") return emptyList()
    if (visible != null) {
        val selected = parse(visible)
        if (selected.isNotEmpty()) return selected
    }
    val previous = listOf(Indicator.Steps, Indicator.Spending, Indicator.Portfolio)
    return (listOf(Indicator.Scale) + parse(legacy.orEmpty()).filter { it in previous } + previous).distinct()
}

// Live scale controls and the three asset classes each need a full row.
internal fun indicatorRows(order: List<Indicator>): List<List<Indicator>> = buildList {
    var single: Indicator? = null
    for (card in order) {
        when {
            card == Indicator.Scale || card == Indicator.Portfolio -> {
                single?.let { add(listOf(it)) }
                add(listOf(card))
                single = null
            }
            single != null -> {
                add(listOf(single, card))
                single = null
            }
            else -> single = card
        }
    }
    single?.let { add(listOf(it)) }
}

internal fun weeklyReading(data: JSONObject, day: LocalDate, zone: ZoneId): Reading {
    val start = reviewMonday(day)
    require(data.getString("from_on") == start.toString() && data.getString("to_on_exclusive") == start.plusWeeks(1).toString())
    require(data.getString("time_zone") == zone.id)
    if (data.getBoolean("truncated")) return Reading(note = "日程较多，请查看本周明细")
    var pending = 0
    var done = 0
    for (row in data.getJSONArray("items").mealRows()) {
        when (row.getString("state")) {
            "open", "pending", "reminded", "snoozed" -> pending++
            "completed", "handled" -> done++
            "dismissed", "cancelled", "not_applicable" -> Unit
            else -> return Reading(note = "含未知状态，请查看本周明细")
        }
    }
    if (pending + done == 0) return Reading(note = "本周暂无待办或已办日程")
    return Reading("$done / ${pending + done}", note = if (pending > 0) "待办 $pending 项" else "本周已办完",
        goalProgress = done.toFloat() / (pending + done))
}

internal fun lifeReading(kind: Indicator, card: HomeCard): Reading {
    if (card.error || !card.authorized) return Reading(note = card.summary, cachedAt = card.cachedAt, failed = card.error)
    if (kind == Indicator.Sleep) {
        val duration = card.metrics.firstOrNull()?.second
        return Reading(duration.orEmpty(), note = if (duration == null) card.summary else "总睡眠（含小睡）",
            cachedAt = card.cachedAt, health = card.healthStatuses.firstOrNull())
    }
    if (kind == Indicator.Meals) {
        val meals = card.metrics.find { it.first == "当天餐食" }?.second
        val energy = card.metrics.find { it.second.endsWith(" kcal") }
        return if (energy == null) Reading(meals.orEmpty(), note = if (meals == null) card.summary else "暂无已知热量", cachedAt = card.cachedAt)
        else Reading(energy.second.removeSuffix(" kcal"), "千卡", listOfNotNull(meals, energy.first).joinToString(" · "), card.cachedAt)
    }
    require(kind == Indicator.Steps || kind == Indicator.Spending)
    val values = card.metrics.filter { (name, _) ->
        if (kind == Indicator.Steps) name.substringBefore(" · ") == "步数" else name == "净支出"
    }.sortedBy { if (kind == Indicator.Spending && it.second.endsWith(" CNY")) 0 else 1 }
    val first = values.firstOrNull()?.second
    val number = first?.substringBefore(' ')?.toBigDecimalOrNull()
    if (number == null) return Reading(note = when {
        kind == Indicator.Steps -> "当天暂无可显示的步数"
        else -> "当天暂无收支记录"
    }, cachedAt = card.cachedAt, failed = card.error)
    val unit = first.substringAfter(' ', "")
    val goal = card.stepGoal?.takeIf { kind == Indicator.Steps && it.isFinite() && it > 0 }
    val extra = when {
        goal != null -> "每日目标 " + goal.toBigDecimal().investmentText() + " 步"
        kind == Indicator.Spending && values.size == 1 ->
            card.metrics.firstOrNull { (key, amount) -> key == "收入" && amount.endsWith(" $unit") }
                ?.let { "今日收入 " + recordAmountText(it.second, null) }.orEmpty()
        else -> values.drop(1).joinToString(" · ") { (_, amount) -> amount }
    }
    return Reading(number.investmentText(), unit,
        note = extra, cachedAt = card.cachedAt, goalProgress = goal?.let { (number.toDouble() / it).coerceIn(0.0, 1.0).toFloat() },
        health = if (kind == Indicator.Steps) card.healthStatuses.getOrNull(card.metrics.indexOf(values.first())) else null)
}

internal data class OverviewOwner(val revision: Int, val result: Result<ProductSession?>)
internal data class OverviewReadings(val values: Map<Indicator, Reading>, val refreshing: Boolean)

@Composable internal fun activeOverviewOwner(app: ShadowApp?, resumed: Boolean, retry: Int): State<OverviewOwner?> {
    if (app == null) return rememberUpdatedState(OverviewOwner(retry, Result.success(null)))
    var revision by remember(app) { mutableIntStateOf(0) }
    WatchLifeBrowseOwner(app) { revision++ }
    return key(app, revision) {
        produceState<OverviewOwner?>(null, resumed, retry) {
            if (resumed) value = OverviewOwner(retry, withContext(Dispatchers.IO) { runCatching { app.sessions.active() } })
        }
    }
}

// Keep only the last verified Life session and local day while the app is open.
internal class OverviewMemory {
    var portfolio: Pair<Pair<InvestmentScope, LocalDate>, Reading>? = null
    private var identity: List<Any>? = null
    private var readings = mutableStateMapOf<Indicator, Reading>()

    fun clear() {
        portfolio = null
        identity = null
        readings = mutableStateMapOf()
    }

    fun forOwner(key: List<Any>): MutableMap<Indicator, Reading> {
        if (identity != key) {
            identity = key
            readings = mutableStateMapOf()
        }
        return readings
    }
}

@Composable internal fun overviewReadings(
    app: ShadowApp?, ownerResult: OverviewOwner?, day: LocalDate, resumed: Boolean, retry: Int,
    shown: Set<Indicator> = setOf(Indicator.Steps, Indicator.Spending, Indicator.Portfolio),
    memory: OverviewMemory? = null,
): OverviewReadings {
    val owner = ownerResult?.result?.getOrNull()
    val lifeIdentity = owner?.let { listOf(it.accountId, it.subjectId, it.generation, it.apiBase, day, ZoneId.systemDefault()) }
    val selectedLife = shown - Indicator.Portfolio - Indicator.Scale
    val life = remember(memory, lifeIdentity) {
        if (lifeIdentity != null && memory != null) memory.forOwner(lifeIdentity) else mutableStateMapOf()
    }
    var lifeRevision by remember(lifeIdentity, day, selectedLife) { mutableIntStateOf(-1) }
    val ownerChecked = ownerResult?.revision == retry
    LaunchedEffect(owner, day, app, resumed, retry, ownerChecked, selectedLife) {
        if (resumed && ownerChecked && app != null && owner != null) {
            val week = if (Indicator.Week in selectedLife) launch {
                val zone = ZoneId.systemDefault()
                life[Indicator.Week] = try {
                    weeklyReading(LifeReviewStore(app, owner).agenda(day, zone), day, zone)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { Reading(note = "本周日程读取失败", failed = true) }
            } else null
            val sections = selectedLife.mapNotNull(Indicator::section).toSet()
            loadHomeCards(app, owner, day, sections, emptySet()) { cards ->
                for (kind in selectedLife) {
                    kind.section?.let { section -> cards[section]?.let { life[kind] = lifeReading(kind, it) } }
                }
            }
            week?.join()
            lifeRevision = retry
        }
    }
    val context = LocalContext.current
    val identity by FoliantClient.identityChanges.collectAsState()
    val ledgerRevision by FoliantClient.ledgerRevision.collectAsState()
    val showPortfolio = Indicator.Portfolio in shown
    val investment by key(identity, showPortfolio, day, ledgerRevision) {
        produceState<Pair<Int, Reading>?>(null, resumed, retry, ledgerRevision) {
            if (!resumed || !showPortfolio) return@produceState
            val reading = if (!FoliantClient.configured) Reading(note = "暂无估值") else try {
                val grant = FoliantClient.activeGrant(context)
                if (grant == null) {
                    memory?.portfolio = null
                    Reading(note = "登录后查看")
                } else {
                    val scope = InvestmentScope(grant, ledgerRevision) to day
                    memory?.portfolio?.takeIf { it.first == scope }?.let { value = -1 to it.second }
                    investmentReading(read = { path, query ->
                        FoliantClient.read(context, path, grant.generation, query)
                    }, views = grant.mobileViews).also { memory?.portfolio = scope to it }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                memory?.portfolio = null
                val note = if (error is com.shadow.bot.ApiFailure && error.status in setOf(401, 403))
                    domainReadError(error) else "投资数据暂时未更新，请重试。"
                Reading(note = note, failed = true)
            }
            value = retry to reading
        }
    }
    val readings = buildMap {
        putAll(life.filterKeys { it in selectedLife })
        investment?.let { put(Indicator.Portfolio, it.second) }
    }
    val refreshing = !ownerChecked || (showPortfolio && investment?.first != retry) || (owner != null && lifeRevision != retry)
    return OverviewReadings(readings, refreshing)
}
