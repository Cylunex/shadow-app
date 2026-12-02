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
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal object LifeColors {
  val BackgroundDark=Color(0xFF101214)
  val SurfaceDark=Color(0xFF1B1D20)
  val RaisedDark=Color(0xFF272831)
  val InputDark=Color(0xFF1B1D20)
  val TextDark=Color(0xFFF2F1F6)
  val SecondaryDark=Color(0xFFC6C5CF)
  val MutedDark=Color(0xFFAAA9B5)
  val OutlineDark=Color(0xFF92919F)
  val AccentDark=Color(0xFFCDD0D1)
  val OnAccentDark=Color(0xFF282B2D)
  val AccentContainerDark=Color(0xFF333639)
  val InformationDark=Color(0xFF9FCFEA)
  val WarmDark=Color(0xFFE4BB91)
  val ReflectionDark=Color(0xFFE5E5E5)
  val ErrorDark=Color(0xFFFF9E9E)
  val BackgroundLight=Color(0xFFF7F7F5)
  val SurfaceLight=Color(0xFFFFFFFF)
  val RaisedLight=Color(0xFFEBEBF0)
  val InputLight=Color(0xFFF0F1F0)
  val TextLight=Color(0xFF20212A)
  val SecondaryLight=Color(0xFF535463)
  val MutedLight=Color(0xFF636573)
  val OutlineLight=Color(0xFF797B8B)
  val AccentLight=Color(0xFF46494C)
  val OnAccentLight=Color.White
  val AccentContainerLight=Color(0xFFE4E6E5)
  val InformationLight=Color(0xFF276583)
  val WarmLight=Color(0xFF9A521B)
  val ReflectionLight=Color(0xFF333333)
  val ErrorLight=Color(0xFFA63426)
}

private val dark = darkColorScheme(
  primary=LifeColors.AccentDark,
  onPrimary=LifeColors.OnAccentDark,
  primaryContainer=LifeColors.AccentContainerDark,
  onPrimaryContainer=LifeColors.TextDark,
  secondary=LifeColors.InformationDark,
  tertiary=LifeColors.ReflectionDark,
  background=LifeColors.BackgroundDark,
  onBackground=LifeColors.TextDark,
  surface=LifeColors.SurfaceDark,
  onSurface=LifeColors.TextDark,
  surfaceVariant=LifeColors.RaisedDark,
  onSurfaceVariant=LifeColors.SecondaryDark,
  outline=LifeColors.OutlineDark,
  error=LifeColors.ErrorDark,
  surfaceContainer=LifeColors.RaisedDark,
  errorContainer=Color(0xFF452B30),
  onErrorContainer=Color(0xFFFFDADD),
  secondaryContainer=Color(0xFF203F50),
  onSecondaryContainer=Color(0xFFD8EDF9),
  onSecondary=Color(0xFF103549),
  onTertiary=Color(0xFF1D1D1D),
  tertiaryContainer=Color(0xFF363636),
  onTertiaryContainer=LifeColors.TextDark,
  surfaceContainerLowest=Color(0xFF101214),
  surfaceContainerLow=Color(0xFF17181E),
  surfaceContainerHigh=Color(0xFF272831),
  surfaceContainerHighest=Color(0xFF32333D),
  surfaceDim=LifeColors.BackgroundDark,
  surfaceBright=LifeColors.RaisedDark,
  outlineVariant=Color(0xFF313337),
  surfaceTint=LifeColors.AccentDark
)
private val light = lightColorScheme(
  primary=LifeColors.AccentLight,
  onPrimary=LifeColors.OnAccentLight,
  primaryContainer=LifeColors.AccentContainerLight,
  onPrimaryContainer=LifeColors.TextLight,
  secondary=LifeColors.InformationLight,
  tertiary=LifeColors.ReflectionLight,
  background=LifeColors.BackgroundLight,
  onBackground=LifeColors.TextLight,
  surface=LifeColors.SurfaceLight,
  onSurface=LifeColors.TextLight,
  surfaceVariant=LifeColors.RaisedLight,
  onSurfaceVariant=LifeColors.SecondaryLight,
  outline=LifeColors.OutlineLight,
  error=LifeColors.ErrorLight,
  surfaceContainer=LifeColors.RaisedLight,
  errorContainer=Color(0xFFFBE9E8),
  onErrorContainer=Color(0xFF792D2C),
  secondaryContainer=Color(0xFFD8EDF9),
  onSecondaryContainer=Color(0xFF143A4F),
  onSecondary=Color.White,
  onTertiary=Color.White,
  tertiaryContainer=Color(0xFFECECEC),
  onTertiaryContainer=LifeColors.TextLight,
  surfaceContainerLowest=Color.White,
  surfaceContainerLow=Color(0xFFF0F1F0),
  surfaceContainerHigh=Color(0xFFEBEBF0),
  surfaceContainerHighest=Color(0xFFE4E4EB),
  surfaceDim=Color(0xFFDEDEE6),
  surfaceBright=Color.White,
  outlineVariant=Color(0xFFDCDCE3),
  surfaceTint=LifeColors.AccentLight
)
internal val LocalLosnaPalette = staticCompositionLocalOf { false }

internal fun Color.grayTone(): Color {
    val gray = red * .2126f + green * .7152f + blue * .0722f
    return Color(gray, gray, gray, alpha)
}

private fun ColorScheme.losnaPalette() = copy(
    primary = tertiary, onPrimary = onTertiary, primaryContainer = primaryContainer.grayTone(),
    onPrimaryContainer = onPrimaryContainer.grayTone(), inversePrimary = inversePrimary.grayTone(),
    secondary = secondary.grayTone(), onSecondary = onSecondary.grayTone(),
    secondaryContainer = secondaryContainer.grayTone(), onSecondaryContainer = onSecondaryContainer.grayTone(),
    onTertiaryContainer = onTertiaryContainer.grayTone(), background = background.grayTone(), onBackground = onBackground.grayTone(),
    surface = surface.grayTone(), onSurface = onSurface.grayTone(), surfaceVariant = surfaceVariant.grayTone(),
    onSurfaceVariant = onSurfaceVariant.grayTone(), surfaceTint = tertiary, inverseSurface = inverseSurface.grayTone(),
    inverseOnSurface = inverseOnSurface.grayTone(), error = error.grayTone(), onError = onError.grayTone(),
    errorContainer = errorContainer.grayTone(), onErrorContainer = onErrorContainer.grayTone(),
    outline = outline.grayTone(), outlineVariant = outlineVariant.grayTone(),
    surfaceDim = surfaceDim.grayTone(), surfaceBright = surfaceBright.grayTone(),
    surfaceContainer = surfaceContainer.grayTone(), surfaceContainerLowest = surfaceContainerLowest.grayTone(),
    surfaceContainerLow = surfaceContainerLow.grayTone(), surfaceContainerHigh = surfaceContainerHigh.grayTone(),
    surfaceContainerHighest = surfaceContainerHighest.grayTone(),
)

private val losnaLight = light.losnaPalette()
private val losnaDark = dark.losnaPalette()

@Composable internal fun LosnaTheme(active: Boolean = true, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val scheme = if (!active) base else if (base.surface.luminance() < .4f) losnaDark else losnaLight
    CompositionLocalProvider(LocalLosnaPalette provides active) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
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
    CompositionLocalProvider(LocalAppearance provides mode) {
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
            FilterChip(selected == mode, { appearancePreferences(context).edit { putString(modeKey, mode.name) } },
                label = { Text(label) })
        }
    }
}

@Composable internal fun BotAvatar(name: String, id: String, size: Dp = 48.dp) {
    val colors = MaterialTheme.colorScheme
    val tones = if (LocalLosnaPalette.current) {
        listOf(.08f, .12f, .16f, .20f).map { alpha ->
            colors.onSurface.copy(alpha = alpha).compositeOver(colors.surface) to colors.onSurface
        }
    } else listOf(colors.primaryContainer to colors.onPrimaryContainer,
        colors.secondaryContainer to colors.onSecondaryContainer, colors.tertiaryContainer to colors.onTertiaryContainer)
    val (background, foreground) = tones[Math.floorMod(id.hashCode(), tones.size)]
    Box(Modifier.size(size).background(background, RoundedCornerShape(size * .34f)), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), color = foreground, fontWeight = FontWeight.SemiBold,
            style = if (size > 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall)
    }
}
