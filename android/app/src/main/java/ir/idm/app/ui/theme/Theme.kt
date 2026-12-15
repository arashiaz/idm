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

/** Indigo/violet: the app's identity, and readable on a phone in daylight. */
private val LightColors = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF7C3AED),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDE9FE),
    onSecondaryContainer = Color(0xFF2E1065),
    tertiary = Color(0xFF0F766E),
    surface = Color(0xFFFCFCFE),
    onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE8E7F0),
    onSurfaceVariant = Color(0xFF474553),
    surfaceContainerLow = Color(0xFFF6F5FA),
    outline = Color(0xFF78767F),
    outlineVariant = Color(0xFFC9C7D2),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB9B4FF),
    onPrimary = Color(0xFF1E1B4B),
    primaryContainer = Color(0xFF312E81),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFFCDBDFF),
    onSecondary = Color(0xFF2E1065),
    secondaryContainer = Color(0xFF4C1D95),
    onSecondaryContainer = Color(0xFFEDE9FE),
    tertiary = Color(0xFF5EEAD4),
    surface = Color(0xFF111116),
    onSurface = Color(0xFFEDEAF4),
    surfaceVariant = Color(0xFF2A2833),
    onSurfaceVariant = Color(0xFFC9C5D3),
    surfaceContainerLow = Color(0xFF1A1920),
    outline = Color(0xFF938F9C),
    outlineVariant = Color(0xFF474553),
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
    neutralContainer = Color(0xFFEDE9FE),
    onNeutralContainer = Color(0xFF4C1D95),
)

private val DarkStatus = StatusColors(
    success = Color(0xFF86EFAC),
    successContainer = Color(0xFF14532D),
    onSuccessContainer = Color(0xFFDCFCE7),
    neutralContainer = Color(0xFF312E81),
    onNeutralContainer = Color(0xFFEDE9FE),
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
