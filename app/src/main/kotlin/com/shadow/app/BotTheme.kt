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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.LocalContentColor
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
    background = Color.White, onBackground = Color(0xFF101010),
    surface = Color.White, onSurface = Color(0xFF101010),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF5F5F5), surfaceContainerHigh = Color(0xFFEFEFEF),
    surfaceContainerHighest = Color(0xFFE9E9E9), surfaceVariant = Color(0xFFEFEFEF),
    onSurfaceVariant = Color(0xFF565656), outline = Color(0xFF737373),
    outlineVariant = Color(0xFFDEDEDE), surfaceDim = Color(0xFFDEDEDE),
    surfaceBright = Color.White, surfaceTint = Color.Transparent,
    primary = ShadowTone.Blue.inkFor(false), onPrimary = Color.White,
    primaryContainer = Color(0xFFE7EFFF), onPrimaryContainer = Color(0xFF0A36BD),
    secondary = ShadowTone.Purple.inkFor(false), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF1E8FF), onSecondaryContainer = Color(0xFF5316B8),
    tertiary = ShadowTone.Orange.inkFor(false), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEBDD), onTertiaryContainer = Color(0xFF983600),
    error = ShadowTone.Red.inkFor(false), onError = Color.White,
    errorContainer = Color(0xFFFFE6EA), onErrorContainer = Color(0xFFA00027),
    inverseSurface = Color(0xFF111111), inverseOnSurface = Color.White,
    inversePrimary = ShadowTone.Blue.inkFor(true),
)

private val dark = darkColorScheme(
    background = Color(0xFF050505), onBackground = Color.White,
    surface = Color(0xFF111111), onSurface = Color.White,
    surfaceContainerLowest = Color(0xFF050505), surfaceContainerLow = Color(0xFF171717),
    surfaceContainer = Color(0xFF1C1C1C), surfaceContainerHigh = Color(0xFF242424),
    surfaceContainerHighest = Color(0xFF2C2C2C), surfaceVariant = Color(0xFF242424),
    onSurfaceVariant = Color(0xFFBDBDBD), outline = Color(0xFF949494),
    outlineVariant = Color(0xFF373737), surfaceDim = Color(0xFF050505),
    surfaceBright = Color(0xFF373737), surfaceTint = Color.Transparent,
    primary = ShadowTone.Blue.inkFor(true), onPrimary = Color.Black,
    primaryContainer = Color(0xFF102651), onPrimaryContainer = Color(0xFFB9D1FF),
    secondary = ShadowTone.Purple.inkFor(true), onSecondary = Color.Black,
    secondaryContainer = Color(0xFF331457), onSecondaryContainer = Color(0xFFE5C7FF),
    tertiary = ShadowTone.Orange.inkFor(true), onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF492000), onTertiaryContainer = Color(0xFFFFCCA4),
    error = ShadowTone.Red.inkFor(true), onError = Color.Black,
    errorContainer = Color(0xFF51091B), onErrorContainer = Color(0xFFFFC7D3),
    inverseSurface = Color.White, inverseOnSurface = Color(0xFF101010),
    inversePrimary = ShadowTone.Blue.inkFor(false),
)

private val typography=Typography(
  displaySmall=TextStyle(fontSize=38.sp,lineHeight=44.sp,fontWeight=FontWeight.Bold,
      letterSpacing=(-.6).sp,fontFeatureSettings="tnum"),
  headlineLarge=TextStyle(fontSize=30.sp,lineHeight=38.sp,fontWeight=FontWeight.SemiBold),
  headlineMedium=TextStyle(fontSize=24.sp,lineHeight=32.sp,fontWeight=FontWeight.SemiBold),
  headlineSmall=TextStyle(fontSize=22.sp,lineHeight=30.sp,fontWeight=FontWeight.SemiBold),
  titleSmall=TextStyle(fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium),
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
    val colors = if (useDark) dark else light
    val window = LocalActivity.current?.window
    SideEffect {
        if (window != null) WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !useDark
            isAppearanceLightNavigationBars = !useDark
        }
    }
    CompositionLocalProvider(LocalAppearance provides mode, LocalTonalElevationEnabled provides false,
        LocalContentColor provides colors.onBackground) {
        MaterialTheme(
            colorScheme = colors,
            typography = typography,
            shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp),
                large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)),
        ) {
            Box(Modifier.fillMaxSize().background(colors.background)) { content() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AppearanceSettings() {
    val context = LocalContext.current
    val selected = LocalAppearance.current
    Text("页面外观", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
    Box(Modifier.size(size).background(mark.accent, RoundedCornerShape(size * .34f)), contentAlignment = Alignment.Center) {
        Text(initial, maxLines = 1, color = mark.onAccent, fontWeight = FontWeight.SemiBold,
            style = if (size > 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall)
    }
}
