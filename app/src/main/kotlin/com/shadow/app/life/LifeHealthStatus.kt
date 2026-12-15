package com.shadow.app.life

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import com.shadow.app.shadowDark
import com.shadow.life.ShadowApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Assessments come from a matching reference or an explicit service result. */
internal enum class HealthStatus(val label: String, val tone: ShadowTone, val annotation: String = label) {
    Below("偏低", ShadowTone.Blue, "低于参考"),
    Insufficient("不足", ShadowTone.Blue, "低于参考"),
    Normal("正常", ShadowTone.Green, "在参考范围内"),
    Within("范围内", ShadowTone.Green, "在参考范围内"),
    Above("偏高", ShadowTone.Orange, "高于参考"),
    Excess("过多", ShadowTone.Orange, "高于参考"),
    NotMet("未达目标", ShadowTone.Blue),
    Met("已达目标", ShadowTone.Green),
    OverGoal("超出目标", ShadowTone.Orange, "高于参考"),
    BelowTarget("低于目标", ShadowTone.Blue),
    OnTarget("目标范围内", ShadowTone.Green),
    AboveTarget("高于目标", ShadowTone.Orange);

    val ink: Color @Composable get() = tone.ink
    val accent: Color @Composable get() = tone.accent
    val onAccent: Color @Composable get() = tone.onAccent
}

internal fun energyStatus(status: String): HealthStatus? = when (status) {
    "below" -> HealthStatus.BelowTarget
    "within" -> HealthStatus.OnTarget
    "above" -> HealthStatus.AboveTarget
    else -> null
}

@Composable internal fun HealthStatusTag(status: HealthStatus) {
    Surface(shape = CircleShape, color = if (shadowDark) status.tone.darkContainer else status.accent,
        contentColor = if (shadowDark) status.ink else status.onAccent) {
        Text(status.label, Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun HealthStatusLegend(statuses: List<HealthStatus?>) {
    val visible = remember(statuses) { statuses.filterNotNull().distinct().sorted() }
    if (visible.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            visible.forEach { HealthStatusTag(it) }
        }
    }
}

@Composable internal fun HealthReadingRow(title: String, caption: String, status: HealthStatus?, open: (() -> Unit)?) {
    ShadowCard(onClick = open, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = status?.ink ?: MaterialTheme.colorScheme.onSurface)
                if (caption.isNotBlank()) DataCaption(caption)
            }
            if (status != null) HealthStatusTag(status)
            if (open != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.outline)
        }
    }
}

/** Optional preferences must never delay the measurements or cross an account change. */
@Composable internal fun rememberHealthSettings(owner: DeviceOwner, revision: Any?): HomeHealthSettings? {
    val app = LocalContext.current.applicationContext as? ShadowApp ?: return null
    return key(owner) {
        produceState<HomeHealthSettings?>(null, revision) {
            value = try {
                withContext(Dispatchers.IO) {
                    val session = app.sessions.active()?.takeIf { it.accountId == owner.id &&
                        it.subjectId == owner.subject && it.generation == owner.generation } ?: return@withContext null
                    HomeHealthPreferences(app, session).read().also { app.checkLifeAccount(session) }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                value
            }
        }.value
    }
}
