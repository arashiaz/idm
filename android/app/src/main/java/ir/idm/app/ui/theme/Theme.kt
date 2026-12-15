package ir.idm.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import ir.idm.app.data.UiPrefs
import androidx.compose.ui.graphics.Color

/** Ice blue: sky over snow. Cool, calm, and readable in daylight. */
private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = Color(0xFF0891B2),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF164E63),
    tertiary = Color(0xFF0369A1),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLow = Color(0xFFEEF4F9),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF082F49),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF67E8F9),
    onSecondary = Color(0xFF083344),
    secondaryContainer = Color(0xFF155E75),
    onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = Color(0xFF38BDF8),
    surface = Color(0xFF0B1220),
    onSurface = Color(0xFFE6EEF7),
    surfaceVariant = Color(0xFF1E2A3A),
    onSurfaceVariant = Color(0xFFB6C2D2),
    surfaceContainerLow = Color(0xFF111C2B),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF334155),
    error = Color(0xFFF2B8B5),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

/**
 * Success has no Material 3 role, and "completed" needs one: a finished download is the
 * one good news the screen ever shows.
 */
data class StatusColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val neutralContainer: Color,
    val onNeutralContainer: Color,
)

private val LightStatus = StatusColors(
    success = Color(0xFF15803D),
    successContainer = Color(0xFFDCFCE7),
    onSuccessContainer = Color(0xFF14532D),
    neutralContainer = Color(0xFFCFFAFE),
    onNeutralContainer = Color(0xFF164E63),
)

private val DarkStatus = StatusColors(
    success = Color(0xFF86EFAC),
    successContainer = Color(0xFF14532D),
    onSuccessContainer = Color(0xFFDCFCE7),
    neutralContainer = Color(0xFF155E75),
    onNeutralContainer = Color(0xFFCFFAFE),
)

val LocalStatusColors = staticCompositionLocalOf { LightStatus }

/** [themeMode] is one of [UiPrefs.THEME_SYSTEM], [UiPrefs.THEME_LIGHT], [UiPrefs.THEME_DARK]. */
@Composable
fun IdmTheme(
    themeMode: String = UiPrefs.THEME_SYSTEM,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        UiPrefs.THEME_DARK -> true
        UiPrefs.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    CompositionLocalProvider(LocalStatusColors provides if (darkTheme) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = IdmTypography,
            content = content,
        )
    }
}
