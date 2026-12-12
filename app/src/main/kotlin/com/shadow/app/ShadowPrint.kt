package com.shadow.app

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

private val printColors = linkedMapOf(
    "朱橙" to Color(0xFFFF672F), "银白" to Color(0xFFF2F2F0),
    "电蓝" to Color(0xFF5592FF), "青柠" to Color(0xFFC4F33D),
    "桃红" to Color(0xFFFF64A0), "明黄" to Color(0xFFFFCE32),
)

private val defaultPrintColors = listOf("朱橙", "青柠", "明黄", "电蓝", "朱橙", "电蓝", "明黄", "桃红", "青柠", "朱橙")

private fun printKey(index: Int) = if (index == 9) "accent" else "accent.$index"

@Composable private fun printChoice(index: Int): String? {
    val prefs = appearancePreferences(LocalContext.current)
    val name = printKey(index)
    fun selected() = prefs.getString(name, null)?.takeIf { it in printColors }
    var choice by remember(prefs, name) { mutableStateOf(selected()) }
    DisposableEffect(prefs, name) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == name || key == null) choice = selected()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        choice = selected()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return choice
}

@Composable internal fun shadowAccent(index: Int): Color {
    val global = printChoice(9)
    val override = if (index == 9) null else printChoice(index)
    return printColors.getValue(override ?: global ?: defaultPrintColors[index])
}

@Composable internal fun ModuleAccentSettings(index: Int) {
    val prefs = appearancePreferences(LocalContext.current)
    val choice = printChoice(index)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (index == 9) "全局强调色" else "当前模块强调色", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = { prefs.edit { remove(printKey(index)) } }, enabled = choice != null) {
            Text(if (index == 9) "恢复默认" else "跟随全局")
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        printColors.forEach { (label, color) ->
            Box(Modifier.weight(1f).height(48.dp).selectable(choice == label, role = Role.RadioButton) {
                prefs.edit { putString(printKey(index), label) }
            }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(32.dp).background(color, CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                    if (choice == label) Icon(Icons.Filled.Check, null, tint = Color.Black)
                }
            }
        }
    }
}

/** Vector motifs on a 200-unit square. Decorative only, independent of metric values. */
@Composable internal fun ShadowPrint(index: Int, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        scale(size.minDimension / 200f, pivot = Offset.Zero) {
            val mid = Offset(100f, 100f)
            when (index) {
                0 -> rotate(-22f, mid) {
                    repeat(9) { i ->
                        drawOval(color, Offset(22f, 18f + 13 * i), Size(156f, 58f), style = Stroke(5f))
                    }
                }
                1 -> repeat(5) { i ->
                    val margin = 13f + i * 16
                    drawArc(color, 135f, 278f - i * 26, false, Offset(margin, margin),
                        Size(200 - 2 * margin, 200 - 2 * margin), style = Stroke(11f, cap = StrokeCap.Round))
                }
                2 -> repeat(12) { i ->
                    rotate(i * 30f + 4, mid) {
                        drawArc(color, 0f, 26f, true, Offset(10f, 10f), Size(180f, 180f))
                        drawCircle(Color.Black, 5f, Offset(154f, 112f))
                    }
                }
                3 -> repeat(6) { i ->
                    val x = 10f + 30 * i
                    val y = 131f - 20 * i
                    drawPath(Path().apply {
                        moveTo(x, 184f); lineTo(x, y); lineTo(x + 24, y - 17); lineTo(x + 24, 167f); close()
                    }, color)
                }
                4 -> {
                    drawCircle(color, 37f, Offset(127f, 50f))
                    repeat(7) { i ->
                        val y = 57f + i * 12
                        drawPath(Path().apply {
                            moveTo(8f, y + 47); lineTo(66f, y); lineTo(129f, y + 47)
                            lineTo(164f, y + 25); lineTo(196f, y + 47)
                        }, color, style = Stroke(5f, join = StrokeJoin.Round))
                    }
                }
                5 -> repeat(9) { i ->
                    rotate(-42f + i * 7, Offset(102f, 155f)) {
                        drawRoundRect(color, Offset(57f, 25f), Size(90f, 137f), CornerRadius(6f), style = Stroke(3.5f))
                    }
                }
                6 -> repeat(36) { i ->
                    val x = i % 6
                    val y = i / 6
                    drawCircle(color, 3f + (x + y) % 6 * 2, Offset(25f + x * 30, 25f + y * 30))
                }
                7 -> listOf(24, 48, 98, 135, 89, 52, 112, 171, 137, 68, 42, 87, 52, 23).forEachIndexed { i, h ->
                    val x = 9f + 14 * i
                    drawLine(color, Offset(x, 100 - h / 2f), Offset(x, 100 + h / 2f), 9f, StrokeCap.Round)
                }
                8 -> repeat(16) { i ->
                    rotate(i * 22.5f, mid) { drawOval(color, Offset(82f, 11f), Size(36f, 83f), style = Stroke(4f)) }
                }
                else -> repeat(24) { i ->
                    rotate(i * 15f, mid) {
                        drawOval(color, Offset(46f, 9f), Size(108f, 122f), style = Stroke(2.3f))
                    }
                }
            }
        }
    }
}
