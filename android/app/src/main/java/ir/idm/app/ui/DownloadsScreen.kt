package ir.idm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.app.Activity
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.draw.clip
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ir.idm.app.R
import ir.idm.app.data.ChunkEntity
import ir.idm.app.data.DownloadEntity
import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.LocaleStore
import ir.idm.app.data.UrlExtractor
import ir.idm.core.DownloadState
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel = viewModel(),
    initialUrl: String? = null,
    onUrlConsumed: () -> Unit = {},
) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val chunksByDownload by viewModel.chunks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val logLines by viewModel.logLines.collectAsStateWithLifecycle()
    // TextFieldValue, not String: a long URL otherwise scrolls to its tail and the field
    // shows only "…arsroid.com).xapk". Keeping the selection at 0 shows the host instead.
    var urlField by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    val url = urlField.text
    var tab by rememberSaveable { mutableStateOf(0) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val language = remember(context) { LocaleStore.tag(context) }

    // A link shared from the browser starts downloading without any typing.
    LaunchedEffect(initialUrl) {
        val incoming = initialUrl ?: return@LaunchedEffect
        urlField = TextFieldValue(incoming, selection = TextRange(0))
        viewModel.enqueue(incoming)
        tab = 0
        onUrlConsumed()
    }

    // Cancelled rows are stopped, not broken: they stay here with Resume/Remove, because the
    // user explicitly complained about a cancelled download being counted under "Failed".
    val active = downloads.filter {
        it.state == DownloadState.QUEUED.name ||
            it.state == DownloadState.RUNNING.name ||
            it.state == DownloadState.PAUSED.name ||
            it.state == DownloadState.CANCELLED.name
    }
    val completed = downloads.filter { it.state == DownloadState.COMPLETED.name }
    val broken = downloads.filter { it.state == DownloadState.FAILED.name }
    val visible = when (tab) {
        0 -> active
        1 -> completed
        else -> broken
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("IDM") },
                actions = {
                    TextButton(onClick = { showLog = true }) { Text(stringResource(R.string.action_log)) }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = urlField,
                    onValueChange = { urlField = it },
                    label = { Text(stringResource(R.string.hint_url)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        UrlExtractor.firstUrl(clipboard.getText()?.text)?.let {
                            urlField = TextFieldValue(it, selection = TextRange(0))
                        }
                    },
                    modifier = Modifier.padding(start = 4.dp),
                ) { Text(stringResource(R.string.action_paste)) }
                Button(
                    onClick = {
                        viewModel.enqueue(url)
                        tab = 0
                    },
                    modifier = Modifier.padding(start = 4.dp),
                ) { Text(stringResource(R.string.action_download)) }
            }

            SettingsPanel(
                settings = settings,
                onConnections = viewModel::setMaxConnections,
                onWifiOnly = viewModel::setWifiOnly,
                onSpeedLimit = viewModel::setSpeedLimitKBps,
                onParallelDownloads = viewModel::setMaxConcurrentDownloads,
                language = language,
                onLanguage = { tag ->
                    LocaleStore.setTag(context, tag)
                    // Recreate so every resource lookup picks up the new locale.
                    (context as? Activity)?.recreate()
                },
            )

            TabRow(selectedTabIndex = tab, modifier = Modifier.padding(top = 12.dp)) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.tab_active, active.size)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.tab_done, completed.size)) })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(stringResource(R.string.tab_failed, broken.size)) })
            }
            if (tab == 1 && completed.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = viewModel::removeFinished) { Text(stringResource(R.string.action_clear_finished)) }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { download ->
                    DownloadCard(
                        download = download,
                        segments = chunksByDownload[download.id].orEmpty(),
                        onOpen = { viewModel.open(download) },
                        onPause = { viewModel.pause(download.id) },
                        onResume = { viewModel.resume(download) },
                        onCancel = { viewModel.cancel(download.id) },
                        onRemove = { viewModel.remove(download.id) },
                    )
                }
            }
        }
    }

    if (showLog) {
        DiagnosticsDialog(lines = logLines, onDismiss = { showLog = false })
    }
}

/** Everything the engine and the service decided, readable - and copyable - without adb. */
@Composable
private fun DiagnosticsDialog(lines: List<String>, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val language = remember(context) { LocaleStore.tag(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diagnostics_title, lines.size)) },
        text = {
            if (lines.isEmpty()) {
                Text(stringResource(R.string.diagnostics_empty))
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(lines.size) { index ->
                        Text(
                            text = lines[lines.size - 1 - index],
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(lines.joinToString("\n")))
                    onDismiss()
                },
            ) { Text(stringResource(R.string.action_copy)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun DownloadCard(
    download: DownloadEntity,
    segments: List<ChunkEntity>,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val total = download.totalBytes
    val running = download.state == DownloadState.RUNNING.name
    // A one-second tick keeps the stopwatch moving while bytes are flowing.
    var tick by remember(download.id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, download.runningSince) {
        while (running) {
            tick = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedMillis = download.elapsedMillis +
        if (running) (download.runningSince?.let { (tick - it).coerceAtLeast(0L) } ?: 0L) else 0L
    val speedBps = if (running) download.liveBps else download.averageBps
    val etaMillis = if (running && speedBps > 0 && total != null && total > download.downloadedBytes) {
        (((total - download.downloadedBytes) / speedBps) * 1000).toLong()
    } else {
        null
    }
    val fraction = remember(download.downloadedBytes, total) {
        if (total != null && total > 0) (download.downloadedBytes.toFloat() / total).coerceIn(0f, 1f) else null
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            val statusText = stringResource(statusRes(download.state))
            val etaLabel = stringResource(R.string.card_eta, formatDuration(etaMillis ?: 0L))
            val conns = if (running) download.connections else download.peakConnections
            val connsLabel = stringResource(
                if (running) R.string.card_conns else R.string.card_peak_conns,
                conns,
            )
            val requestsLabel = stringResource(R.string.card_requests, download.requests)
            val sourcesLabel = stringResource(R.string.card_sources, download.mirrorsUsed + 1)
            val note = download.fallbackReason
            val noteLabel = stringResource(R.string.card_note, note.orEmpty())

            Text(download.fileName, style = MaterialTheme.typography.titleMedium)
            Text(
                ltr(
                    buildString {
                        append(statusText)
                        append("  ")
                        append("%.1f MB".format(download.downloadedBytes / 1e6))
                        if (total != null) append(" / %.1f MB".format(total / 1e6))
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (elapsedMillis > 0 || speedBps > 0) {
                val parts = buildList {
                    if (elapsedMillis > 0) add("\u23F1 " + formatDuration(elapsedMillis))
                    if (speedBps > 0) add("%.2f MB/s".format(speedBps / 1e6))
                    if (etaMillis != null && etaMillis > 0) add(etaLabel)
                    if (conns > 0) add(connsLabel)
                }
                Text(ltr(parts.joinToString("  ·  ")), style = MaterialTheme.typography.bodySmall)
            }
            download.sha256?.let { hash ->
                Text(ltr("sha256 " + hash.take(16) + "…  ✓"), style = MaterialTheme.typography.bodySmall)
            }
            if (download.requests > 0) {
                Text(ltr(requestsLabel), style = MaterialTheme.typography.bodySmall)
            }
            if (download.mirrorsUsed > 0) {
                Text(ltr(sourcesLabel), style = MaterialTheme.typography.bodySmall)
            }
            if (note != null) {
                Text(ltr(noteLabel), style = MaterialTheme.typography.bodySmall)
            }
            if (segments.size > 1) {
                // One bar per live chunk: this is the parallel split made visible.
                SegmentedProgressBar(
                    segments = segments,
                    total = total,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            } else if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            download.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                when (download.state) {
                    DownloadState.RUNNING.name -> {
                        TextButton(onClick = onPause) { Text(stringResource(R.string.action_pause)) }
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                    }
                    DownloadState.QUEUED.name -> {
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                    }
                    DownloadState.PAUSED.name -> {
                        TextButton(onClick = onResume) { Text(stringResource(R.string.action_resume)) }
                        TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove)) }
                    }
                    else -> {
                        if (download.uri != null && download.state == DownloadState.COMPLETED.name) {
                            TextButton(onClick = onOpen) { Text(stringResource(R.string.action_open)) }
                        }
                        TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove)) }
                    }
                }
            }
        }
    }
}

/**
 * Keeps a Latin/digit run in reading order inside an RTL paragraph.
 * Without the isolate, "3.30 MB/s · peak 4 conns" renders as
 * "MB/s · peak 4 conns 3.30" because the bidi algorithm reorders the units.
 */
private fun ltr(text: String): String = "\u2066" + text + "\u2069"

/** `00:07` under an hour (same shape as ADM's stopwatch), `1:02:03` above it. */
private fun formatDuration(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val rest = seconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, rest)
    } else {
        "%02d:%02d".format(minutes, rest)
    }
}

/**
 * ADM draws one green block per connection; we do the same. Width is the chunk's byte
 * span, fill is that chunk's progress, so a stalled piece is visible at a glance.
 */
@Composable
private fun SegmentedProgressBar(
    segments: List<ChunkEntity>,
    total: Long?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.height(8.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        segments.forEach { segment ->
            val upper = segment.end ?: total ?: segment.start
            val span = (upper - segment.start).coerceAtLeast(1L)
            val done = (segment.progress.coerceIn(0L, span)).toFloat() / span.toFloat()
            Box(
                modifier = Modifier
                    .weight(span.toFloat())
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(done)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

/**
 * The knobs that change download behaviour. Deliberately inline and boring: no settings
 * screen, no navigation, just the three values that matter before you press Download.
 */
@Composable
private fun SettingsPanel(
    settings: DownloadSettings,
    onConnections: (Int) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onSpeedLimit: (Int) -> Unit,
    onParallelDownloads: (Int) -> Unit,
    language: String,
    onLanguage: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.setting_connections),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(
                    onClick = {
                        onConnections((settings.maxConnections - 1).coerceAtLeast(DownloadSettings.MIN_CONNECTIONS))
                    },
                ) { Text("−") }
                Text(ltr("${settings.maxConnections}"))
                TextButton(
                    onClick = {
                        onConnections((settings.maxConnections + 1).coerceAtMost(DownloadSettings.MAX_CONNECTIONS))
                    },
                ) { Text("+") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.setting_parallel),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(
                    onClick = {
                        onParallelDownloads(
                            (settings.maxConcurrentDownloads - 1).coerceAtLeast(DownloadSettings.MIN_CONCURRENT),
                        )
                    },
                ) { Text("−") }
                Text(ltr("${settings.maxConcurrentDownloads}"))
                TextButton(
                    onClick = {
                        onParallelDownloads(
                            (settings.maxConcurrentDownloads + 1).coerceAtMost(DownloadSettings.MAX_CONCURRENT),
                        )
                    },
                ) { Text("+") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.setting_wifi_only),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(checked = settings.wifiOnly, onCheckedChange = onWifiOnly)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.setting_speed_limit),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(
                    onClick = {
                        onSpeedLimit((settings.speedLimitKBps - DownloadSettings.SPEED_STEP_KBPS).coerceAtLeast(0))
                    },
                ) { Text("−") }
                Text(
                    ltr(
                        if (settings.speedLimitKBps == 0) {
                            stringResource(R.string.speed_off)
                        } else {
                            stringResource(R.string.speed_value, settings.speedLimitKBps)
                        },
                    ),
                )
                TextButton(
                    onClick = {
                        onSpeedLimit(
                            (settings.speedLimitKBps + DownloadSettings.SPEED_STEP_KBPS)
                                .coerceAtMost(DownloadSettings.MAX_SPEED_LIMIT_KBPS),
                        )
                    },
                ) { Text("+") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.setting_language),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LanguageButton(stringResource(R.string.language_system), language.isEmpty(), LocaleStore.SYSTEM, onLanguage)
                LanguageButton("English", language == LocaleStore.ENGLISH, LocaleStore.ENGLISH, onLanguage)
                LanguageButton("فارسی", language == LocaleStore.PERSIAN, LocaleStore.PERSIAN, onLanguage)
            }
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

/** The word a user sees for a state, in their language. */
@StringRes
private fun statusRes(state: String): Int = when (state) {
    DownloadState.QUEUED.name -> R.string.status_queued
    DownloadState.RUNNING.name -> R.string.status_running
    DownloadState.PAUSED.name -> R.string.status_paused
    DownloadState.COMPLETED.name -> R.string.status_completed
    DownloadState.FAILED.name -> R.string.status_failed
    else -> R.string.status_cancelled
}
