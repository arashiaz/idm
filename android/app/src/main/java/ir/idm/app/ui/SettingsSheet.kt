package ir.idm.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.idm.app.R
import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.UiPrefs

/**
 * The knobs live in a sheet, not on the main screen: downloading is the job, tuning is
 * the exception. Every value is one tap away and the sheet remembers nothing itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: DownloadSettings,
    language: String,
    onLanguage: (String) -> Unit,
    theme: String,
    onTheme: (String) -> Unit,
    onConnections: (Int) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onSpeedLimit: (Int) -> Unit,
    onParallelDownloads: (Int) -> Unit,
    onNotify: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, stringResource(R.string.action_close))
                }
            }
            Spacer(Modifier.height(8.dp))

            StepperRow(
                label = stringResource(R.string.setting_connections),
                value = "${settings.maxConnections}",
                onMinus = {
                    onConnections(
                        (settings.maxConnections - 1).coerceAtLeast(DownloadSettings.MIN_CONNECTIONS),
                    )
                },
                onPlus = {
                    onConnections(
                        (settings.maxConnections + 1).coerceAtMost(DownloadSettings.MAX_CONNECTIONS),
                    )
                },
            )
            Text(
                stringResource(R.string.connections_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            StepperRow(
                label = stringResource(R.string.setting_parallel),
                value = "${settings.maxConcurrentDownloads}",
                onMinus = {
                    onParallelDownloads(
                        (settings.maxConcurrentDownloads - 1)
                            .coerceAtLeast(DownloadSettings.MIN_CONCURRENT),
                    )
                },
                onPlus = {
                    onParallelDownloads(
                        (settings.maxConcurrentDownloads + 1)
                            .coerceAtMost(DownloadSettings.MAX_CONCURRENT),
                    )
                },
            )

            StepperRow(
                label = stringResource(R.string.setting_speed_limit),
                value = if (settings.speedLimitKBps == 0) {
                    stringResource(R.string.speed_off)
                } else {
                    stringResource(R.string.speed_value, settings.speedLimitKBps)
                },
                onMinus = {
                    onSpeedLimit(
                        (settings.speedLimitKBps - DownloadSettings.SPEED_STEP_KBPS).coerceAtLeast(0),
                    )
                },
                onPlus = {
                    onSpeedLimit(
                        (settings.speedLimitKBps + DownloadSettings.SPEED_STEP_KBPS)
                            .coerceAtMost(DownloadSettings.MAX_SPEED_LIMIT_KBPS),
                    )
                },
            )

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.setting_wifi_only),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = settings.wifiOnly, onCheckedChange = onWifiOnly)
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.setting_notify),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = settings.notifyOnFinish, onCheckedChange = onNotify)
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.setting_theme),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    LanguageButton(
                        label = stringResource(R.string.theme_system),
                        selected = theme == UiPrefs.THEME_SYSTEM,
                        tag = UiPrefs.THEME_SYSTEM,
                        onLanguage = onTheme,
                    )
                    LanguageButton(
                        label = stringResource(R.string.theme_light),
                        selected = theme == UiPrefs.THEME_LIGHT,
                        tag = UiPrefs.THEME_LIGHT,
                        onLanguage = onTheme,
                    )
                    LanguageButton(
                        label = stringResource(R.string.theme_dark),
                        selected = theme == UiPrefs.THEME_DARK,
                        tag = UiPrefs.THEME_DARK,
                        onLanguage = onTheme,
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.setting_language),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    LanguageButton(
                        label = stringResource(R.string.language_system),
                        selected = language.isEmpty(),
                        tag = UiPrefs.SYSTEM,
                        onLanguage = onLanguage,
                    )
                    LanguageButton("English", language == UiPrefs.ENGLISH, UiPrefs.ENGLISH, onLanguage)
                    LanguageButton("فارسی", language == UiPrefs.PERSIAN, UiPrefs.PERSIAN, onLanguage)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Label on one side, a big −/+ pair on the other: readable with a thumb. */
@Composable
private fun StepperRow(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = onMinus, modifier = Modifier.size(36.dp)) {
            Text("−", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = ltr(value),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(96.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.width(4.dp))
        FilledTonalIconButton(onClick = onPlus, modifier = Modifier.size(36.dp)) {
            Text("+", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** One chip of the language switch: bold when it is the current choice. */
@Composable
private fun LanguageButton(label: String, selected: Boolean, tag: String, onLanguage: (String) -> Unit) {
    TextButton(onClick = { if (!selected) onLanguage(tag) }) {
        Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}
