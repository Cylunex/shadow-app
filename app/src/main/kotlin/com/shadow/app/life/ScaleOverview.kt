package com.shadow.app.life

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowPrint
import com.shadow.app.darkCaption
import com.shadow.app.darkText
import com.shadow.app.heroSurface
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal data class ScaleOverview(
    val settings: HomeHealthSettings?,
    val days: List<JournalWeight>,
    val offline: Boolean,
    val openHistory: () -> Unit,
)

// Keep the request outside the lazy row. Returning to the top must not refetch the whole month.
@Composable internal fun rememberScaleOverview(
    app: ShadowApp, owner: ProductSession, day: LocalDate, resumed: Boolean, retry: Int, openHistory: () -> Unit,
): ScaleOverview {
    val settings = rememberHealthSettings(DeviceOwner(owner.accountId, owner.generation, owner.subjectId), resumed)
    val visible = resumed && settings != null && "weight" !in settings.hidden
    val history by key(owner, day, visible) {
        produceState<LifeBrowseSnapshot<WeightHistory>?>(null, retry) {
            if (visible) value = try {
                AndroidLifeJournalStore(app).weights(owner, day).takeUnless { it.value.truncated }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A missing trend must never block weighing or the local device record.
                null
            }
        }
    }
    return ScaleOverview(settings, history?.value?.days.orEmpty(), history?.cachedAt != null, openHistory)
}

@Composable internal fun ScaleHistoryLink(overview: ScaleOverview, accent: Color, modifier: Modifier) {
    val days = overview.days
    val settings = overview.settings
    val largeText = LocalDensity.current.fontScale > 1.3f
    val chart = days.size >= 2 && !largeText
    val label = if (chart) "近 30 天" else "体重记录"
    Column(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button,
        onClickLabel = "查看体重趋势", onClick = overview.openHistory).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (chart) {
            val background = heroSurface
            val low = days.minOf { it.kilograms }
            val high = days.maxOf { it.kilograms }
            val span = (high - low).coerceAtLeast(1.0)
            val colors = days.map { settings?.status("weight", it.kilograms, "kg")?.tone?.inkFor(true) ?: accent }
            val last = days.last()
            val lastKg = last.kilograms.toString().healthNumberText("weight", settings, "kg")
            Canvas(Modifier.fillMaxWidth().height(62.dp).padding(5.dp).semantics {
                contentDescription = "近 30 天有 ${days.size} 天体重记录，最近 ${last.date} 为 $lastKg 千克"
            }) {
                val points = days.map { day ->
                    val x = ChronoUnit.DAYS.between(days.first().date, day.date).toFloat() /
                        ChronoUnit.DAYS.between(days.first().date, last.date).coerceAtLeast(1)
                    Offset(size.width * x, size.height * (.5f - ((day.kilograms - (low + high) / 2) / span).toFloat()))
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                for (i in 1..points.lastIndex) {
                    val gap = days[i].date != days[i - 1].date.plusDays(1)
                    drawLine(accent, points[i - 1], points[i], 2.dp.toPx(), StrokeCap.Round, pathEffect = if (gap) dash else null)
                }
                points.forEachIndexed { i, p ->
                    // In the small scale tile an outline at every daily reading can hide the entire line.
                    val left = points.getOrNull(i - 1)?.let { p.x - it.x } ?: size.width
                    val right = points.getOrNull(i + 1)?.let { it.x - p.x } ?: size.width
                    if (i != points.lastIndex && minOf(left, right) < 9.dp.toPx()) return@forEachIndexed
                    val radius = if (i == points.lastIndex) 4.dp else 2.5.dp
                    drawCircle(background, (radius + 1.dp).toPx(), p)
                    drawCircle(colors[i], radius.toPx(), p)
                }
            }
        } else if (!largeText) {
            ShadowPrint(9, accent, Modifier.size(78.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = if (largeText) 48.dp else 20.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = darkText)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = darkCaption)
        }
        if (chart) {
            Text((if (overview.offline) "离线 · " else "") + "${days.size} 天有记录",
                style = MaterialTheme.typography.labelSmall, color = darkCaption)
        }
    }
}
