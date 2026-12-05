package com.shadow.app

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.shadow.app.life.*
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal enum class Indicator(val label: String, val mark: Mark) {
    Steps("今日步数", Mark.Health), Spending("今日净支出", Mark.Money), Portfolio("股票组合市值", Mark.Investment)
}

internal data class Reading(
    val value: String = "", val unit: String = "", val note: String = "", val cachedAt: Long? = null,
    val failed: Boolean = false, val goalProgress: Float? = null,
)

internal fun indicatorOrder(saved: String?): List<Indicator> {
    val known = saved.orEmpty().split(",").mapNotNull { key -> Indicator.entries.find { it.name == key } }
    return (known + Indicator.entries).distinct()
}

internal fun lifeReading(kind: Indicator, card: HomeCard): Reading {
    val values = card.metrics.filter { (name, _) ->
        if (kind == Indicator.Steps) name.substringBefore(" · ") == "步数" else name == "净支出"
    }
    val first = values.firstOrNull()?.second
    val number = first?.substringBefore(' ')?.toBigDecimalOrNull()
    if (number == null) return Reading(note = when {
        card.error || !card.authorized -> card.summary
        kind == Indicator.Steps -> "当天暂无可显示的步数"
        else -> "当天暂无收支记录"
    }, cachedAt = card.cachedAt, failed = card.error)
    val unit = first.substringAfter(' ', "")
    val goal = card.stepGoal.takeIf { kind == Indicator.Steps }
    val extra = if (goal != null) "每日目标 " + goal.toBigDecimal().investmentText() + " 步"
        else values.drop(1).joinToString(" · ") { (_, amount) -> amount }
    return Reading(number.investmentText(), unit,
        note = extra, cachedAt = card.cachedAt, goalProgress = goal?.let { (number.toDouble() / it).coerceIn(0.0, 1.0).toFloat() })
}

internal data class OverviewOwner(val revision: Int, val result: Result<ProductSession?>)
internal data class OverviewReadings(val values: Map<Indicator, Reading>, val refreshing: Boolean)

@Composable internal fun activeOverviewOwner(app: ShadowApp?, resumed: Boolean, retry: Int): State<OverviewOwner?> {
    var revision by remember(app) { mutableIntStateOf(0) }
    if (app != null) WatchLifeBrowseOwner(app) { revision++ }
    return key(app, revision) {
        produceState<OverviewOwner?>(null, resumed, retry) {
            if (resumed) value = OverviewOwner(retry, withContext(Dispatchers.IO) { runCatching { app?.sessions?.active() } })
        }
    }
}

@Composable internal fun overviewReadings(
    app: ShadowApp?, ownerResult: OverviewOwner?, day: LocalDate, resumed: Boolean, retry: Int,
): OverviewReadings {
    val owner = ownerResult?.result?.getOrNull()
    val lifeIdentity = owner?.let { listOf(it.accountId, it.subjectId, it.generation, it.apiBase) }
    val life = remember(lifeIdentity, day) { mutableStateMapOf<Indicator, Reading>() }
    var lifeRevision by remember(lifeIdentity, day) { mutableIntStateOf(-1) }
    val ownerChecked = ownerResult?.revision == retry
    LaunchedEffect(owner, day, app, resumed, retry, ownerChecked) {
        if (resumed && ownerChecked && app != null && owner != null) {
            loadHomeCards(app, owner, day, setOf(HomeSection.Activity, HomeSection.Money), emptySet()) { cards ->
                cards[HomeSection.Activity]?.let { life[Indicator.Steps] = lifeReading(Indicator.Steps, it) }
                cards[HomeSection.Money]?.let { life[Indicator.Spending] = lifeReading(Indicator.Spending, it) }
            }
            lifeRevision = retry
        }
    }
    val context = LocalContext.current
    val identity by FoliantClient.identityChanges.collectAsState()
    val investment by key(identity) {
        produceState<Pair<Int, Reading>?>(null, resumed, retry) {
            if (!resumed) return@produceState
            val reading = if (!FoliantClient.configured) Reading(note = "暂无估值") else try {
                val grant = FoliantClient.activeGrant(context)
                if (grant == null) Reading(note = "登录后查看") else {
                    val valuation = FoliantClient.read(context, "portfolio", grant.generation).optJSONObject("valuation")
                    val amount = valuation?.folioNumber("total_mv")
                    if (amount == null) Reading(note = "暂无估值快照") else Reading(amount.moneyText(), "元",
                        shortDay(valuation.folioText("snap_date"))?.let { "估值截至 $it" } ?: "估值日期未提供")
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { Reading(note = domainReadError(error), failed = true) }
            value = retry to reading
        }
    }
    val readings = buildMap {
        putAll(life)
        investment?.let { put(Indicator.Portfolio, it.second) }
    }
    val refreshing = !ownerChecked || investment?.first != retry || owner != null && lifeRevision != retry
    return OverviewReadings(readings, refreshing)
}
