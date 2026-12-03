package com.shadow.app

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import com.shadow.life.Appearance
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val light = lightColorScheme(
    background = Color(0xFFF5F6F8), onBackground = Color(0xFF111319),
    surface = Color.White, onSurface = Color(0xFF111319),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F5F8),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFF0F2F5),
    surfaceContainerHighest = Color(0xFFE7EAF0), surfaceVariant = Color(0xFFF0F2F5),
    onSurfaceVariant = Color(0xFF515967), outline = Color(0xFF717A88),
    outlineVariant = Color(0xFFD8DDE5), surfaceDim = Color(0xFFDFE2E8),
    surfaceBright = Color.White, surfaceTint = Color.Transparent,
    primary = Color(0xFF16191F), onPrimary = Color.White,
    primaryContainer = Color(0xFFEDEFF3), onPrimaryContainer = Color(0xFF191C22),
    secondary = Color(0xFF2458B0), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5EFFF), onSecondaryContainer = Color(0xFF184986),
    tertiary = Color(0xFF6935C7), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF0E9FF), onTertiaryContainer = Color(0xFF51269B),
    error = Color(0xFFAC2444), onError = Color.White,
    errorContainer = Color(0xFFFFE8ED), onErrorContainer = Color(0xFF8F1937),
    inverseSurface = Color(0xFF272B34), inverseOnSurface = Color(0xFFF7F8FB),
    inversePrimary = Color(0xFFE6E8EF),
)

private val dark = darkColorScheme(
    background = Color(0xFF0A0C11), onBackground = Color(0xFFF5F6FA),
    surface = Color(0xFF161920), onSurface = Color(0xFFF5F6FA),
    surfaceContainerLowest = Color(0xFF0A0C11), surfaceContainerLow = Color(0xFF1D212B),
    surfaceContainer = Color(0xFF161920), surfaceContainerHigh = Color(0xFF242934),
    surfaceContainerHighest = Color(0xFF2D3340), surfaceVariant = Color(0xFF242934),
    onSurfaceVariant = Color(0xFFBCC3D0), outline = Color(0xFF8993A3),
    outlineVariant = Color(0xFF343A47), surfaceDim = Color(0xFF101319),
    surfaceBright = Color(0xFF343A46), surfaceTint = Color.Transparent,
    primary = Color(0xFFF2F4F8), onPrimary = Color(0xFF12151B),
    primaryContainer = Color(0xFF292E39), onPrimaryContainer = Color(0xFFF1F3F9),
    secondary = Color(0xFF91BCFF), onSecondary = Color(0xFF102441),
    secondaryContainer = Color(0xFF182D4A), onSecondaryContainer = Color(0xFFAFD0FF),
    tertiary = Color(0xFFCAA9FF), onTertiary = Color(0xFF291248),
    tertiaryContainer = Color(0xFF352449), onTertiaryContainer = Color(0xFFE9D8FF),
    error = Color(0xFFFF98AE), onError = Color(0xFF4A0C20),
    errorContainer = Color(0xFF431D2B), onErrorContainer = Color(0xFFFFCFDC),
    inverseSurface = Color(0xFFE7EAF1), inverseOnSurface = Color(0xFF1A1D24),
    inversePrimary = Color(0xFF262B34),
)

// Keep the same surfaces, status and error roles as the rest of the workspace.
@Composable internal fun LosnaTheme(active: Boolean = true, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    // Keep workspace state in the same composition slot when a route changes its accent.
    val scheme = remember(base, active) {
        if (!active) base else base.copy(primary = base.tertiary, onPrimary = base.onTertiary,
            primaryContainer = base.tertiaryContainer, onPrimaryContainer = base.onTertiaryContainer)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private val typography=Typography(
  headlineLarge=TextStyle(fontSize=30.sp,lineHeight=38.sp,fontWeight=FontWeight.SemiBold),
  headlineMedium=TextStyle(fontSize=24.sp,lineHeight=32.sp,fontWeight=FontWeight.SemiBold),
  titleLarge=TextStyle(fontSize=18.sp,lineHeight=26.sp,fontWeight=FontWeight.SemiBold),
  titleMedium=TextStyle(fontSize=16.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium),
  bodySmall=TextStyle(fontSize=13.sp,lineHeight=19.sp),labelSmall=TextStyle(fontSize=12.sp,lineHeight=17.sp),
  bodyLarge=TextStyle(fontSize=16.sp,lineHeight=24.sp),bodyMedium=TextStyle(fontSize=14.sp,lineHeight=20.sp),labelLarge=TextStyle(fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium),labelMedium=TextStyle(fontSize=13.sp,lineHeight=18.sp)
)

private const val modeKey = "theme"
private val LocalAppearance = compositionLocalOf { Appearance.System }

internal fun appearancePreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("shadow_appearance", Context.MODE_PRIVATE)

@Suppress("DEPRECATION")
internal fun appearance(context: Context): Appearance {
    val prefs = appearancePreferences(context)
    val saved = prefs.getString(modeKey, null)
    if (saved != null) return Appearance.entries.firstOrNull { it.name == saved } ?: Appearance.System
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val initial = if (info.lastUpdateTime > info.firstInstallTime) Appearance.Dark else Appearance.System
    prefs.edit { putString(modeKey, initial.name) }
    return initial
}

internal fun android.app.Activity.applyShadowTheme() {
    val style = when (appearance(this)) {
        Appearance.Light -> R.style.Theme_Shadow_Light
        Appearance.Dark -> R.style.Theme_Shadow_Dark
        Appearance.System -> R.style.Theme_Shadow
    }
    setTheme(style)
}

@Composable internal fun BotTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    var mode by remember(context) { mutableStateOf(appearance(context)) }
    DisposableEffect(context) {
        val prefs = appearancePreferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == modeKey) mode = appearance(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        mode = appearance(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val useDark = mode == Appearance.Dark || mode == Appearance.System && isSystemInDarkTheme()
    val window = LocalActivity.current?.window
    SideEffect {
        if (window != null) WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !useDark
            isAppearanceLightNavigationBars = !useDark
        }
    }
    CompositionLocalProvider(LocalAppearance provides mode, LocalTonalElevationEnabled provides false) {
        MaterialTheme(
            colorScheme = if (useDark) dark else light,
            typography = typography,
            shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp),
                large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)),
            content = content
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AppearanceSettings() {
    val context = LocalContext.current
    val selected = LocalAppearance.current
    Text("页面外观", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mode, label) in listOf(Appearance.System to "跟随系统", Appearance.Light to "浅色", Appearance.Dark to "深色")) {
            ShadowFilterChip(selected == mode, { appearancePreferences(context).edit { putString(modeKey, mode.name) } },
                label = { Text(label) })
        }
    }
}

private val avatarMarks = listOf(Mark.Health, Mark.Meal, Mark.Assistant, Mark.Investment, Mark.Library)

@Composable internal fun BotAvatar(name: String, id: String, size: Dp = 48.dp) {
    val hash = id.hashCode()
    InitialAvatar(name, avatarMarks[Math.floorMod(hash xor (hash ushr 16), avatarMarks.size)], size)
}

@Composable internal fun ProfileAvatar(name: String?, size: Dp) {
    InitialAvatar(name.orEmpty().ifBlank { "我" }, Mark.Profile, size)
}

@Composable private fun InitialAvatar(name: String, mark: Mark, size: Dp) {
    val initial = remember(name) {
        val text = name.trim()
        if (text.isEmpty()) "" else {
            val breaks = android.icu.text.BreakIterator.getCharacterInstance()
            breaks.setText(text)
            text.substring(0, breaks.next()).uppercase()
        }
    }
    Box(Modifier.size(size).background(mark.wash, RoundedCornerShape(size * .34f)), contentAlignment = Alignment.Center) {
        Text(initial, maxLines = 1, color = mark.ink, fontWeight = FontWeight.SemiBold,
            style = if (size > 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall)
    }
}
