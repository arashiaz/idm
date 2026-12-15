package ir.idm.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import ir.idm.app.R

/**
 * Vazirmatn (SIL OFL, see assets/licenses/OFL-Vazirmatn.txt).
 *
 * Persian text rendered in Roboto/Noto Naskh looks borrowed; Vazirmatn was drawn for
 * Persian, so digits, dots and the RTL baseline stop looking off. Three weights only:
 * regular, medium (labels, buttons) and bold (titles) - ~370KB in total.
 */
val Vazirmatn = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
)

private fun TextStyle.vazir() = copy(fontFamily = Vazirmatn)

/** Material 3 defaults with the family swapped; sizes and tracking stay as designed. */
val IdmTypography: Typography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.vazir(),
        displayMedium = t.displayMedium.vazir(),
        displaySmall = t.displaySmall.vazir(),
        headlineLarge = t.headlineLarge.vazir(),
        headlineMedium = t.headlineMedium.vazir(),
        headlineSmall = t.headlineSmall.vazir(),
        titleLarge = t.titleLarge.vazir(),
        titleMedium = t.titleMedium.vazir(),
        titleSmall = t.titleSmall.vazir(),
        bodyLarge = t.bodyLarge.vazir(),
        bodyMedium = t.bodyMedium.vazir(),
        bodySmall = t.bodySmall.vazir(),
        labelLarge = t.labelLarge.vazir(),
        labelMedium = t.labelMedium.vazir(),
        labelSmall = t.labelSmall.vazir(),
    )
}
