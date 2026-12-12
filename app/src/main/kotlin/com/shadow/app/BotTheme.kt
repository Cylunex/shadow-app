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

internal val darkCanvas = Color(0xFF090A0C)
internal val darkPanel = Color(0xFF17181C)
internal val darkRaised = Color(0xFF202126)
internal val darkText = Color(0xFFF5F6F8)
internal val darkCaption = Color(0xFFB7BAC3)
internal val heroSurface: Color
    @Composable get() = if (shadowDark) darkRaised else Color(0xFF101114)

private val dark = darkColorScheme(
    background = darkCanvas, onBackground = darkText,
    surface = darkPanel, onSurface = darkText,
    surfaceContainerLowest = darkCanvas, surfaceContainerLow = Color(0xFF1D1E23),
    surfaceContainer = darkRaised, surfaceContainerHigh = Color(0xFF27292F),
    surfaceContainerHighest = Color(0xFF30323A), surfaceVariant = Color(0xFF27292F),
    onSurfaceVariant = darkCaption, outline = Color(0xFF9196A3),
    outlineVariant = Color(0xFF303239), surfaceDim = darkCanvas,
    surfaceBright = Color(0xFF393C45), surfaceTint = Color.Transparent,
    primary = ShadowTone.Blue.inkFor(true), onPrimary = darkCanvas,
    primaryContainer = ShadowTone.Blue.darkContainer, onPrimaryContainer = Color(0xFFC5D8FF),
    secondary = ShadowTone.Purple.inkFor(true), onSecondary = darkCanvas,
    secondaryContainer = ShadowTone.Purple.darkContainer, onSecondaryContainer = Color(0xFFE5CFFF),
    tertiary = ShadowTone.Orange.inkFor(true), onTertiary = darkCanvas,
    tertiaryContainer = ShadowTone.Orange.darkContainer, onTertiaryContainer = Color(0xFFFFCEAE),
    error = ShadowTone.Red.inkFor(true), onError = darkCanvas,
    errorContainer = ShadowTone.Red.darkContainer, onErrorContainer = Color(0xFFFFC7D3),
    inverseSurface = darkText, inverseOnSurface = darkCanvas,
    inversePrimary = ShadowTone.Blue.inkFor(false),
)

internal val outgoingBubble: Color
    @Composable get() = if (shadowDark) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.inverseSurface
internal val outgoingText: Color
    @Composable get() = if (shadowDark) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.inverseOnSurface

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
private val LocalAppearance = compositionLocalOf { Appearance.Dark }

internal fun appearancePreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("shadow_appearance", Context.MODE_PRIVATE)

internal fun appearance(context: Context): Appearance {
    val saved = appearancePreferences(context).getString(modeKey, null)
    return Appearance.entries.firstOrNull { it.name == saved } ?: Appearance.Dark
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
        for ((mode, label) in listOf(Appearance.Dark to "深色", Appearance.Light to "浅色", Appearance.System to "跟随系统")) {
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
    Box(Modifier.size(size).background(mark.tileColor, RoundedCornerShape(size * .34f)), contentAlignment = Alignment.Center) {
        Text(initial, maxLines = 1, color = mark.tileInk, fontWeight = FontWeight.SemiBold,
            style = if (size > 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall)
    }
}
