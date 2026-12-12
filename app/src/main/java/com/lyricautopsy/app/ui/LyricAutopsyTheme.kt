package com.lyricautopsy.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val StudyDarkColors = darkColorScheme(
    primary = Color(0xFFD4FB63),
    onPrimary = Color(0xFF182008),
    primaryContainer = Color(0xFF39491E),
    onPrimaryContainer = Color(0xFFEBFFC0),
    secondary = Color(0xFFBCCB98),
    onSecondary = Color(0xFF252A24),
    secondaryContainer = Color(0xFF39452B),
    onSecondaryContainer = Color(0xFFD8E7B3),
    tertiary = Color(0xFFA6D0C3),
    onTertiary = Color(0xFF15372E),
    background = Color(0xFF181B18),
    onBackground = Color(0xFFF6F3E8),
    surface = Color(0xFF181B18),
    onSurface = Color(0xFFF6F3E8),
    surfaceDim = Color(0xFF111411),
    surfaceBright = Color(0xFF373D35),
    surfaceContainerLowest = Color(0xFF111411),
    surfaceContainerLow = Color(0xFF1D221D),
    surfaceContainer = Color(0xFF252A24),
    surfaceContainerHigh = Color(0xFF2F352E),
    surfaceContainerHighest = Color(0xFF3A4038),
    surfaceVariant = Color(0xFF252A24),
    onSurfaceVariant = Color(0xFFC1C7B7),
    surfaceTint = Color(0xFFD4FB63),
    inverseSurface = Color(0xFFF6F3E8),
    inverseOnSurface = Color(0xFF252A24),
    inversePrimary = Color(0xFF426317),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF5A6456),
    outlineVariant = Color(0xFF3F473C),
    scrim = Color(0xFF000000),
)

private val StudyLightColors = lightColorScheme(
    primary = Color(0xFF426317),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4FB63),
    onPrimaryContainer = Color(0xFF182008),
    secondary = Color(0xFF536348),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDEE9D1),
    onSecondaryContainer = Color(0xFF202A1B),
    tertiary = Color(0xFF35665B),
    onTertiary = Color.White,
    background = Color(0xFFFCFBF3),
    onBackground = Color(0xFF21271E),
    surface = Color(0xFFFCFBF3),
    onSurface = Color(0xFF21271E),
    surfaceDim = Color(0xFFDDDED4),
    surfaceBright = Color(0xFFFCFBF3),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F5EC),
    surfaceContainer = Color(0xFFEEEFE3),
    surfaceContainerHigh = Color(0xFFE8E9DD),
    surfaceContainerHighest = Color(0xFFE2E3D7),
    surfaceVariant = Color(0xFFEEEFE3),
    onSurfaceVariant = Color(0xFF50594A),
    surfaceTint = Color(0xFF426317),
    inverseSurface = Color(0xFF30362B),
    inverseOnSurface = Color(0xFFF1F1E8),
    inversePrimary = Color(0xFFD4FB63),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF7A8474),
    outlineVariant = Color(0xFFC8CCBE),
    scrim = Color(0xFF000000),
)

/** Shared spacing values for study and editing surfaces. */
data class AppSpacing(
    val xSmall: Dp = 4.dp,
    val small: Dp = 8.dp,
    val medium: Dp = 12.dp,
    val large: Dp = 16.dp,
    val xLarge: Dp = 24.dp,
    val xxLarge: Dp = 32.dp,
)

val LocalAppSpacing = staticCompositionLocalOf { AppSpacing() }

private val AppTypography = Typography(
    displayLarge = TextStyle(fontSize = 57.sp, lineHeight = 64.sp, fontWeight = FontWeight.Normal),
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
)

/** A static brand theme that always follows the device's day/night setting. */
@Composable
fun LyricAutopsyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) StudyDarkColors else StudyLightColors
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !dark
            insets.isAppearanceLightNavigationBars = !dark
            window.statusBarColor = colors.background.toArgb()
            window.navigationBarColor = colors.background.toArgb()
        }
    }
    CompositionLocalProvider(LocalAppSpacing provides AppSpacing()) {
        MaterialTheme(
            colorScheme = colors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
