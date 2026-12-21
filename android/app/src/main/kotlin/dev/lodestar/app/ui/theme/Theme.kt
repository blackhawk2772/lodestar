package dev.lodestar.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    fun next(): ThemeMode = when (this) {
        SYSTEM -> LIGHT
        LIGHT -> DARK
        DARK -> SYSTEM
    }
}

private val LodestarLightColorScheme = lightColorScheme(
    primary = Color(0xFF0F6B5B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD2EEE7),
    onPrimaryContainer = Color(0xFF06382F),
    secondary = Color(0xFF2F5D7C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5E6F3),
    onSecondaryContainer = Color(0xFF103147),
    tertiary = Color(0xFFB4690E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE6C2),
    onTertiaryContainer = Color(0xFF472500),
    background = Color(0xFFF4F7F5),
    onBackground = Color(0xFF16201E),
    surface = Color(0xFFF4F7F5),
    onSurface = Color(0xFF16201E),
    surfaceVariant = Color(0xFFE3EBE7),
    onSurfaceVariant = Color(0xFF485955),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFECF1EE),
    surfaceContainerHigh = Color(0xFFE3EBE7),
    surfaceContainerHighest = Color(0xFFD9E3DE),
    outline = Color(0xFF70807B),
    outlineVariant = Color(0xFFC4D1CC),
    error = Color(0xFFC93B2B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE4E1),
    onErrorContainer = Color(0xFF5D120A),
)

private val LodestarDarkColorScheme = darkColorScheme(
    primary = Color(0xFF5BD2BA),
    onPrimary = Color(0xFF04382F),
    primaryContainer = Color(0xFF15473E),
    onPrimaryContainer = Color(0xFFC7F4E9),
    secondary = Color(0xFF8FC1E5),
    onSecondary = Color(0xFF0E3249),
    secondaryContainer = Color(0xFF1F4763),
    onSecondaryContainer = Color(0xFFD4E8F8),
    tertiary = Color(0xFFF0B35E),
    onTertiary = Color(0xFF432600),
    tertiaryContainer = Color(0xFF5A3709),
    onTertiaryContainer = Color(0xFFFFE0B2),
    background = Color(0xFF0E1413),
    onBackground = Color(0xFFE3ECE8),
    surface = Color(0xFF0E1413),
    onSurface = Color(0xFFE3ECE8),
    surfaceVariant = Color(0xFF212C29),
    onSurfaceVariant = Color(0xFFA0B3AD),
    surfaceContainerLowest = Color(0xFF0A0F0E),
    surfaceContainerLow = Color(0xFF141C1A),
    surfaceContainer = Color(0xFF192220),
    surfaceContainerHigh = Color(0xFF212C29),
    surfaceContainerHighest = Color(0xFF2A3734),
    outline = Color(0xFF6B7E78),
    outlineVariant = Color(0xFF33423E),
    error = Color(0xFFF27162),
    onError = Color(0xFF531009),
    errorContainer = Color(0xFF6B1E15),
    onErrorContainer = Color(0xFFFFDBD6),
)

private val LodestarTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.4.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.5.sp,
    ),
)

private val LodestarShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun shouldUseDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun LodestarTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) LodestarDarkColorScheme else LodestarLightColorScheme,
        typography = LodestarTypography,
        shapes = LodestarShapes,
        content = content,
    )
}
