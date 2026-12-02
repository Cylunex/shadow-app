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
    Steps("今日步数", Mark.Health), Spending("今日净支出", Mark.Money), Portfolio("股票组合市值", Mark.Investment), Workload("进行中的事项", Mark.Assistant)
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
    return Reading(if (kind == Indicator.Steps) number.investmentText() else number.moneyText(), unit,
        note = extra, cachedAt = card.cachedAt, goalProgress = goal?.let { (number.toDouble() / it).coerceIn(0.0, 1.0).toFloat() })
}

@Composable internal fun activeOverviewOwner(app: ShadowApp?, resumed: Boolean, retry: Int): State<Result<ProductSession?>?> {
    var revision by remember(app) { mutableIntStateOf(0) }
    if (app != null) WatchLifeBrowseOwner(app) { revision++ }
    return key(app, resumed, revision, retry) {
        produceState<Result<ProductSession?>?>(null) {
            if (resumed) value = withContext(Dispatchers.IO) { runCatching { app?.sessions?.active() } }
        }
    }
}

@Composable internal fun overviewReadings(
    app: ShadowApp?, ownerResult: Result<ProductSession?>?, day: LocalDate, resumed: Boolean, retry: Int,
): Map<Indicator, Reading> {
    val owner = ownerResult?.getOrNull()
    val life = remember(owner, resumed, day, retry) { mutableStateMapOf<Indicator, Reading>() }
    LaunchedEffect(life, app, owner) {
        if (resumed && app != null && owner != null) {
            loadHomeCards(app, owner, day, setOf(HomeSection.Activity, HomeSection.Money), emptySet()) { cards ->
                cards[HomeSection.Activity]?.let { life[Indicator.Steps] = lifeReading(Indicator.Steps, it) }
                cards[HomeSection.Money]?.let { life[Indicator.Spending] = lifeReading(Indicator.Spending, it) }
            }
        }
    }
    val context = LocalContext.current
    val identity by FoliantClient.identityChanges.collectAsState()
    val investment by key(identity, resumed, retry) {
        produceState<Reading?>(null) {
            if (!resumed) return@produceState
            value = if (!FoliantClient.configured) Reading(note = "从投资入口查看可用账本") else try {
                val grant = withContext(Dispatchers.IO) { FoliantClient.activeGrant(SecureStateStore(context)) }
                if (grant == null) Reading(note = "授权投资账本后可查看估值") else {
                    val valuation = FoliantClient.read(context, "portfolio", grant.generation).optJSONObject("valuation")
                    val amount = valuation?.folioNumber("total_mv")
                    if (amount == null) Reading(note = "暂无估值快照") else Reading(amount.moneyText(), "元",
                        shortDay(valuation.folioText("snap_date"))?.let { "估值截至 $it" } ?: "估值日期未提供")
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { Reading(note = domainReadError(error), failed = true) }
        }
    }
    return buildMap {
        if (owner == null && ownerResult != null) {
            val missing = if (ownerResult.isFailure) Reading(note = "暂时无法读取生活账号", failed = true)
                else Reading(note = "连接生活账号后可查看")
            put(Indicator.Steps, missing)
            put(Indicator.Spending, missing)
        } else putAll(life)
        investment?.let { put(Indicator.Portfolio, it) }
    }
}
