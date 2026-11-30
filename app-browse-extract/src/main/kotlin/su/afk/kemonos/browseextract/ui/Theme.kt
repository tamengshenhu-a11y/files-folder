package su.afk.kemonos.browseextract.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import su.afk.kemonos.browseextract.files.FormatFamily

/**
 * Mount-board grey, a white sheet, ink, and 藍 indigo for structure.
 * Two status colours carry meaning everywhere: amber = needs a password,
 * green = unpacked. Text colours are checked to reach 4.5:1 on their surface.
 */
private val Light = lightColorScheme(
    primary = Color(0xFF34489A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE2F7),
    onPrimaryContainer = Color(0xFF1A2A66),
    secondary = Color(0xFF4E5B73),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E5EE),
    onSecondaryContainer = Color(0xFF1D2430),
    tertiary = Color(0xFF2F7D5B),
    onTertiary = Color.White,
    background = Color(0xFFEEF0F3),
    onBackground = Color(0xFF1D2430),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1D2430),
    surfaceVariant = Color(0xFFE3E7EE),
    onSurfaceVariant = Color(0xFF5A6474),
    surfaceContainer = Color(0xFFF5F6F8),
    surfaceContainerHigh = Color(0xFFE9ECF1),
    surfaceContainerLow = Color(0xFFF8F9FB),
    outline = Color(0xFFB9C0CC),
    outlineVariant = Color(0xFFD9DDE4),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA9B8F2),
    onPrimary = Color(0xFF14235A),
    primaryContainer = Color(0xFF2B3B7A),
    onPrimaryContainer = Color(0xFFDCE2F7),
    secondary = Color(0xFFB4BED0),
    onSecondary = Color(0xFF1D2430),
    secondaryContainer = Color(0xFF323946),
    onSecondaryContainer = Color(0xFFE3E6EC),
    tertiary = Color(0xFF7FC9A5),
    onTertiary = Color(0xFF0E3A27),
    background = Color(0xFF15181D),
    onBackground = Color(0xFFE3E6EC),
    surface = Color(0xFF1C2027),
    onSurface = Color(0xFFE3E6EC),
    surfaceVariant = Color(0xFF282D36),
    onSurfaceVariant = Color(0xFFA4ACBA),
    surfaceContainer = Color(0xFF20242B),
    surfaceContainerHigh = Color(0xFF2A2F38),
    surfaceContainerLow = Color(0xFF191C22),
    outline = Color(0xFF4A5260),
    outlineVariant = Color(0xFF353B46),
    error = Color(0xFFF2B8B5),
)

@Immutable
data class StatusColors(
    val locked: Color,
    val done: Color,
    val muted: Color,
)

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(Color(0xFF94600F), Color(0xFF2F7D5B), Color(0xFF6B7180))
}

/** Format tile colours. White bold labels on each of them reach at least 4.5:1 (WCAG AA). */
fun formatColor(family: FormatFamily?): Color = when (family) {
    FormatFamily.IMAGE -> Color(0xFF2F6DB8)
    FormatFamily.GIF -> Color(0xFF1F7397)
    FormatFamily.VIDEO -> Color(0xFF7A4CC2)
    FormatFamily.AUDIO -> Color(0xFFB2457A)
    FormatFamily.ARCHIVE -> Color(0xFF8F5C0E)
    FormatFamily.ART_SOURCE -> Color(0xFF247F7C)
    FormatFamily.DOCUMENT -> Color(0xFFB4483F)
    FormatFamily.TEXT -> Color(0xFF5F687A)
    FormatFamily.OTHER, null -> Color(0xFF656B7B)
}

private val base = Typography()

/** One family (the system's Noto Sans JP); hierarchy from size and weight only. */
private val AppTypography = Typography(
    titleLarge = base.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = base.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
    labelLarge = base.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = base.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
    labelSmall = base.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

/** Sizes and dates line up in columns. */
val Numeric = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun AppTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val status = if (dark) {
        StatusColors(locked = Color(0xFFE2B254), done = Color(0xFF7FC9A5), muted = Color(0xFF8C93A3))
    } else {
        StatusColors(locked = Color(0xFF94600F), done = Color(0xFF2F7D5B), muted = Color(0xFF6B7180))
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalStatusColors provides status) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            typography = AppTypography,
            content = content,
        )
    }
}
