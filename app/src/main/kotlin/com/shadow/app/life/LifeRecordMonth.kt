package com.shadow.app.life

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadow.app.ShadowCard
import com.shadow.app.ShadowTone
import java.time.LocalDate
import kotlin.math.sqrt

@Composable internal fun RecordMonth(date: LocalDate, counts: Map<LocalDate, Int>, select: (LocalDate) -> Unit) {
    val first = date.withDayOfMonth(1)
    val today = LocalDate.now()
    val start = first.dayOfWeek.value - 1
    val peak = counts.values.maxOrNull() ?: 1
    val tone = ShadowTone.Cyan
    ShadowCard(padding = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ select(date.minusMonths(1)) }, enabled = date.year > 1 || date.monthValue > 1) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "上个月")
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${date.year} 年 ${date.monthValue} 月", style = MaterialTheme.typography.titleMedium)
                DataCaption("${counts.size} 天有记录 · 共 ${counts.values.sumOf { it.toLong() }} 条")
            }
            IconButton({ select(date.plusMonths(1)) }, enabled = date.year < 9999 || date.monthValue < 12) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "下个月")
            }
        }
        val scale = LocalDensity.current.fontScale
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(maxWidth, 238.dp * scale)
            Column(Modifier.horizontalScroll(rememberScrollState()).width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    for (day in "一二三四五六日") Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { DataCaption(day.toString()) }
                }
                repeat((start + date.lengthOfMonth() + 6) / 7) { week ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(7) { index ->
                            val number = week * 7 + index - start + 1
                            if (number !in 1..date.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                                val day = date.withDayOfMonth(number)
                                val count = counts[day] ?: 0
                                val selected = day == date
                                val fill = when {
                                    selected -> tone.accent
                                    count > 0 -> lerp(MaterialTheme.colorScheme.surface, tone.ink, .07f + .16f * sqrt(count.toFloat() / peak))
                                    else -> Color.Transparent
                                }
                                Surface(selected = selected, onClick = { select(day) }, shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).semantics {
                                        contentDescription = "$day，$count 条记录"
                                        if (day == today) stateDescription = "今天"
                                    },
                                    border = if (day == today && !selected) BorderStroke(1.dp, tone.ink) else null,
                                    color = fill, contentColor = if (selected) tone.onAccent else MaterialTheme.colorScheme.onSurface) {
                                    Column(Modifier.heightIn(min = 46.dp).padding(vertical = 3.dp),
                                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(number.toString(), style = MaterialTheme.typography.labelLarge)
                                        Text(when { count == 0 -> " "; count > 99 -> "99+"; else -> count.toString() },
                                            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                                            color = if (selected) tone.onAccent else tone.ink)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
