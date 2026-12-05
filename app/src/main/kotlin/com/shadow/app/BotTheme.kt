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
    background = Color(0xFFF7F6F2), onBackground = Color(0xFF1C1B18),
    surface = Color.White, onSurface = Color(0xFF1C1B18),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF9F8F5),
    surfaceContainer = Color(0xFFF2F0EB), surfaceContainerHigh = Color(0xFFEEECE7),
    surfaceContainerHighest = Color(0xFFE7E4DE), surfaceVariant = Color(0xFFEEECE7),
    onSurfaceVariant = Color(0xFF6E6A63), outline = Color(0xFF777269),
    outlineVariant = Color(0xFFE7E4DE), surfaceDim = Color(0xFFDFDCD5),
    surfaceBright = Color.White, surfaceTint = Color.Transparent,
    primary = Color(0xFF24524C), onPrimary = Color.White,
    primaryContainer = Color(0xFFE7F0EE), onPrimaryContainer = Color(0xFF244F4A),
    secondary = Color(0xFF555D57), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEEBE3), onSecondaryContainer = Color(0xFF46483F),
    tertiary = Color(0xFF855B30), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF5EBDD), onTertiaryContainer = Color(0xFF64431F),
    error = Color(0xFFB4232F), onError = Color.White,
    errorContainer = Color(0xFFFFE9E8), onErrorContainer = Color(0xFF8E2029),
    inverseSurface = Color(0xFF2C2B27), inverseOnSurface = Color(0xFFF7F6F2),
    inversePrimary = Color(0xFF7EC5B7),
)

private val dark = darkColorScheme(
    background = Color(0xFF111110), onBackground = Color(0xFFECEAE5),
    surface = Color(0xFF1A1917), onSurface = Color(0xFFECEAE5),
    surfaceContainerLowest = Color(0xFF111110), surfaceContainerLow = Color(0xFF1E1D1B),
    surfaceContainer = Color(0xFF21201E), surfaceContainerHigh = Color(0xFF262523),
    surfaceContainerHighest = Color(0xFF302E2A), surfaceVariant = Color(0xFF262523),
    onSurfaceVariant = Color(0xFFA39F97), outline = Color(0xFF928D84),
    outlineVariant = Color(0xFF2F2E2B), surfaceDim = Color(0xFF111110),
    surfaceBright = Color(0xFF373530), surfaceTint = Color.Transparent,
    primary = Color(0xFF7EC5B7), onPrimary = Color(0xFF152D29),
    primaryContainer = Color(0xFF22332F), onPrimaryContainer = Color(0xFFB0D6CE),
    secondary = Color(0xFFBEBCB0), onSecondary = Color(0xFF2A2B25),
    secondaryContainer = Color(0xFF302D27), onSecondaryContainer = Color(0xFFDDD9CA),
    tertiary = Color(0xFFD9B282), onTertiary = Color(0xFF382510),
    tertiaryContainer = Color(0xFF3B2D20), onTertiaryContainer = Color(0xFFF0D2A9),
    error = Color(0xFFF28B8F), onError = Color(0xFF4D1118),
    errorContainer = Color(0xFF482528), onErrorContainer = Color(0xFFFFC5C6),
    inverseSurface = Color(0xFFECEAE5), inverseOnSurface = Color(0xFF1C1B18),
    inversePrimary = Color(0xFF24524C),
)

private val typography=Typography(
  displaySmall=TextStyle(fontSize=38.sp,lineHeight=44.sp,fontWeight=FontWeight.SemiBold,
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
    Box(Modifier.size(size).background(mark.wash, RoundedCornerShape(size * .34f)), contentAlignment = Alignment.Center) {
        Text(initial, maxLines = 1, color = mark.ink, fontWeight = FontWeight.SemiBold,
            style = if (size > 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall)
    }
}
