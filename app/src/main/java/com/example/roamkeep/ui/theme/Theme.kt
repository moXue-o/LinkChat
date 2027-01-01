package com.example.roamkeep.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.roamkeep.ui.util.findActivity

/*
 * LinkChat 浅蓝灰主题（2026 改版）。
 * 浅色：背景 #EDF3F8、表面 #FFFFFF、主色 #4E718B、容器 #D6E3EE、气泡 #A9C7DC。
 * 深色保留一套同色相的蓝灰方案，主题模式仍可在“跟随系统 / 浅色 / 深色”之间切换。
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF4E718B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E3EE),
    onPrimaryContainer = Color(0xFF173242),
    inversePrimary = Color(0xFFA9C7DC),
    secondary = Color(0xFF5E7E96),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E3EE),
    onSecondaryContainer = Color(0xFF173242),
    tertiary = Color(0xFF6B8AA3),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCE7F0),
    onTertiaryContainer = Color(0xFF173242),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFEDF3F8),
    onBackground = Color(0xFF1C2B37),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C2B37),
    inverseSurface = Color(0xFF2B3C48),
    inverseOnSurface = Color(0xFFEDF3F8),
    surfaceVariant = Color(0xFFDFEAF2),
    onSurfaceVariant = Color(0xFF546B7C),
    surfaceTint = Color(0xFF4E718B),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDCE7F0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7FAFC),
    surfaceContainer = Color(0xFFEDF3F8),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE4EDF4),
    outline = Color(0xFF8299AA),
    outlineVariant = Color(0xFFD5E1EA),
    scrim = Color.Black
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA9C7DC),
    onPrimary = Color(0xFF0B2839),
    primaryContainer = Color(0xFF2C4F66),
    onPrimaryContainer = Color(0xFFC9E4F4),
    inversePrimary = Color(0xFF4E718B),
    secondary = Color(0xFFB7C8D4),
    onSecondary = Color(0xFF1C2B37),
    secondaryContainer = Color(0xFF33485A),
    onSecondaryContainer = Color(0xFFDCE7EF),
    tertiary = Color(0xFFA9C7DC),
    onTertiary = Color(0xFF0B2839),
    tertiaryContainer = Color(0xFF33485A),
    onTertiaryContainer = Color(0xFFDCE7EF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E151B),
    onBackground = Color(0xFFDCE7EF),
    surface = Color(0xFF151F27),
    onSurface = Color(0xFFDCE7EF),
    inverseSurface = Color(0xFFDCE7EF),
    inverseOnSurface = Color(0xFF1C2B37),
    surfaceVariant = Color(0xFF202F3B),
    onSurfaceVariant = Color(0xFFB7C8D4),
    surfaceTint = Color(0xFFA9C7DC),
    surfaceBright = Color(0xFF243340),
    surfaceDim = Color(0xFF0E151B),
    surfaceContainerLowest = Color(0xFF10171D),
    surfaceContainerLow = Color(0xFF131B22),
    surfaceContainer = Color(0xFF19242D),
    surfaceContainerHigh = Color(0xFF1E2B36),
    surfaceContainerHighest = Color(0xFF243340),
    outline = Color(0xFF6F8697),
    outlineVariant = Color(0xFF33485A),
    scrim = Color.Black
)

/** 当前是否深色主题，供极少数需要按明暗取色的组件使用。 */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/**
 * 全局主题。
 * @param darkTheme 是否深色；跟随系统 / 浅色 / 深色由上层按 Core.themeMode 决定后传入
 * @param dynamicColor 是否启用系统动态取色（默认关闭，保持 Jetchat 官方色板）
 */
@Composable
fun JetchatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColors
        else -> LightColors
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // 状态栏透明，图标明暗跟随主题
            val window = view.context.findActivity()?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.Transparent.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalIsDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = JetchatTypography,
            shapes = JetchatShapes,
            content = content
        )
    }
}
