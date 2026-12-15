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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ir.idm.app.R
import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.Schedule
import ir.idm.app.data.UiPrefs

/**
 * The knobs live in a sheet, not on the main screen: downloading is the job, tuning is the
 * exception. Grouped in four sections, each of which earns its place.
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
    onSchedule: (Schedule) -> Unit,
    onSortByType: (Boolean) -> Unit,
    onFolders: (String, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingFolders by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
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

            SectionHeader(stringResource(R.string.section_download))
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
            SwitchRow(
                label = stringResource(R.string.setting_wifi_only),
                checked = settings.wifiOnly,
                onChange = onWifiOnly,
            )
            SwitchRow(
                label = stringResource(R.string.setting_notify),
                checked = settings.notifyOnFinish,
                onChange = onNotify,
            )

            HorizontalDivider(modifier = Modifier.padding(top = 12.dp))
            SectionHeader(stringResource(R.string.section_schedule))
            SwitchRow(
                label = stringResource(R.string.schedule_enabled),
                checked = settings.schedule.enabled,
                onChange = { onSchedule(settings.schedule.copy(enabled = it)) },
            )
            if (settings.schedule.enabled) {
                TimeRow(
                    label = stringResource(R.string.schedule_from),
                    minute = settings.schedule.startMinute,
                    onChange = { onSchedule(settings.schedule.copy(startMinute = it)) },
                )
                TimeRow(
                    label = stringResource(R.string.schedule_to),
                    minute = settings.schedule.endMinute,
                    onChange = { onSchedule(settings.schedule.copy(endMinute = it)) },
                )
                Text(
                    stringResource(R.string.schedule_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(top = 12.dp))
            SectionHeader(stringResource(R.string.section_folders))
            SwitchRow(
                label = stringResource(R.string.folders_sort),
                checked = settings.sortByType,
                onChange = onSortByType,
            )
            if (settings.sortByType) {
                Text(
                    stringResource(R.string.folder_video_hint, settings.videoFolder),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(R.string.folder_music_hint, settings.musicFolder),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(R.string.folder_files_hint, settings.filesFolder),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { editingFolders = true }) {
                    Text(stringResource(R.string.folders_edit))
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 12.dp))
            SectionHeader(stringResource(R.string.section_look))
            ChoiceRow(
                label = stringResource(R.string.setting_theme),
                options = listOf(
                    stringResource(R.string.theme_system) to UiPrefs.THEME_SYSTEM,
                    stringResource(R.string.theme_light) to UiPrefs.THEME_LIGHT,
                    stringResource(R.string.theme_dark) to UiPrefs.THEME_DARK,
                ),
                selected = theme,
                onSelect = onTheme,
            )
            ChoiceRow(
                label = stringResource(R.string.setting_language),
                options = listOf(
                    stringResource(R.string.language_system) to UiPrefs.SYSTEM,
                    "English" to UiPrefs.ENGLISH,
                    "فارسی" to UiPrefs.PERSIAN,
                ),
                selected = language,
                onSelect = onLanguage,
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (editingFolders) {
        FolderDialog(
            settings = settings,
            onSave = { video, music, files ->
                onFolders(video, music, files)
                editingFolders = false
            },
            onDismiss = { editingFolders = false },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
    )
}

/** Label on one side, a big −/+ pair on the other: readable with a thumb. */
@Composable
private fun StepperRow(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = onMinus, modifier = Modifier.size(36.dp)) {
            Text("−", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = ltr(value),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(112.dp),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.width(4.dp))
        FilledTonalIconButton(onClick = onPlus, modifier = Modifier.size(36.dp)) {
            Text("+", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Same stepper, in half hours, for the schedule. */
@Composable
private fun TimeRow(label: String, minute: Int, onChange: (Int) -> Unit) {
    StepperRow(
        label = label,
        value = formatMinute(minute),
        onMinus = { onChange((minute - 30 + 1440) % 1440) },
        onPlus = { onChange((minute + 30) % 1440) },
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Three-way choices (theme, language) as bold-when-selected text buttons. */
@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEach { (text, value) ->
                TextButton(onClick = { if (value != selected) onSelect(value) }) {
                    Text(
                        text,
                        fontWeight = if (value == selected) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderDialog(
    settings: DownloadSettings,
    onSave: (String, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var video by remember { mutableStateOf(settings.videoFolder) }
    var music by remember { mutableStateOf(settings.musicFolder) }
    var files by remember { mutableStateOf(settings.filesFolder) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_dialog_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = video,
                    onValueChange = { video = it },
                    label = { Text(stringResource(R.string.folder_video)) },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = music,
                    onValueChange = { music = it },
                    label = { Text(stringResource(R.string.folder_music)) },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = files,
                    onValueChange = { files = it },
                    label = { Text(stringResource(R.string.folder_files)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(video, music, files) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}
