package ir.idm.app.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ir.idm.app.R
import ir.idm.app.data.UiPrefs
import ir.idm.app.data.UrlExtractor
import ir.idm.core.DownloadState
import kotlinx.coroutines.launch

private const val TAB_RUNNING = 0
private const val TAB_DONE = 1
private const val TAB_FAILED = 2

/** Stopped-but-resumable, not broken: cancelled lives here too. */
private fun isActive(state: String): Boolean =
    state == DownloadState.QUEUED.name ||
        state == DownloadState.RUNNING.name ||
        state == DownloadState.PAUSED.name ||
        state == DownloadState.CANCELLED.name

/**
 * One screen, three zones: paste a link, pick a tab, read the list. Everything that tunes
 * behaviour lives in a sheet behind the gear, so the first thing you see is the job.
 */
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
    var tab by rememberSaveable { mutableStateOf(TAB_RUNNING) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var detailsFor by rememberSaveable { mutableStateOf<Long?>(null) }
    // A link copied in the browser is one tap from downloading, like ADM does it.
    var clipboardUrl by remember { mutableStateOf<String?>(null) }
    var dismissedSuggestion by rememberSaveable { mutableStateOf<String?>(null) }

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val language = remember(context) { UiPrefs.language(context) }
    val themeMode = remember(context) { UiPrefs.theme(context) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val enqueuedMessage = stringResource(R.string.enqueued)

    val lifecycleOwner = LocalLifecycleOwner.current
    val currentDownloads by rememberUpdatedState(downloads)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val candidate = UrlExtractor.firstUrl(clipboard.getText()?.text)
                clipboardUrl = candidate?.takeIf { url ->
                    currentDownloads.none { it.url == url }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // A link shared from the browser starts downloading without any typing.
    LaunchedEffect(initialUrl) {
        val incoming = initialUrl ?: return@LaunchedEffect
        viewModel.enqueue(incoming)
        tab = TAB_RUNNING
        onUrlConsumed()
    }

    val active = downloads.filter { isActive(it.state) }
    val completed = downloads.filter { it.state == DownloadState.COMPLETED.name }
    val failed = downloads.filter { it.state == DownloadState.FAILED.name }
    val visible = when (tab) {
        TAB_DONE -> completed
        TAB_FAILED -> failed
        else -> active
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("IDM", style = MaterialTheme.typography.titleLarge)
                        val runningNow = downloads.filter { it.state == DownloadState.RUNNING.name }
                        if (runningNow.isNotEmpty()) {
                            Text(
                                text = ltr(
                                    stringResource(
                                        R.string.live_speed,
                                        "%.2f".format(runningNow.sumOf { it.liveBps } / 1e6),
                                        runningNow.size,
                                    ),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showLog = true }) {
                        Icon(Icons.Default.List, contentDescription = stringResource(R.string.cd_log))
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.cd_settings),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            LinkInput(
                value = urlField,
                onValueChange = { urlField = it },
                onPaste = {
                    UrlExtractor.firstUrl(clipboard.getText()?.text)?.let {
                        urlField = TextFieldValue(it, selection = TextRange(0))
                    }
                },
                onDownload = {
                    val url = urlField.text.trim()
                    if (url.isNotEmpty()) {
                        viewModel.enqueue(url)
                        urlField = TextFieldValue("")
                        tab = TAB_RUNNING
                        scope.launch { snackbar.showSnackbar(enqueuedMessage) }
                    }
                },
            )

            val suggestion = clipboardUrl?.takeIf { it != dismissedSuggestion }
            if (suggestion != null) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(
                            stringResource(R.string.clipboard_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = ltr(suggestion),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(
                                onClick = {
                                    viewModel.enqueue(suggestion)
                                    clipboardUrl = null
                                    tab = TAB_RUNNING
                                },
                            ) { Text(stringResource(R.string.clipboard_download)) }
                            TextButton(onClick = { dismissedSuggestion = suggestion }) {
                                Text(stringResource(R.string.action_close))
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = tab == TAB_RUNNING,
                    onClick = { tab = TAB_RUNNING },
                    label = { Text(stringResource(R.string.tab_active, active.size)) },
                )
                FilterChip(
                    selected = tab == TAB_DONE,
                    onClick = { tab = TAB_DONE },
                    label = { Text(stringResource(R.string.tab_done, completed.size)) },
                )
                FilterChip(
                    selected = tab == TAB_FAILED,
                    onClick = { tab = TAB_FAILED },
                    label = { Text(stringResource(R.string.tab_failed, failed.size)) },
                )
            }

            if (settings.schedule.enabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.schedule_banner,
                            formatMinute(settings.schedule.startMinute),
                            formatMinute(settings.schedule.endMinute),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            if (tab == TAB_RUNNING && active.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = viewModel::pauseAll) {
                        Text(stringResource(R.string.pause_all))
                    }
                    TextButton(onClick = viewModel::resumeAll) {
                        Text(stringResource(R.string.resume_all))
                    }
                }
            }

            if (tab == TAB_DONE && completed.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = viewModel::removeFinished) {
                        Text(stringResource(R.string.action_clear_finished))
                    }
                }
            }

            if (visible.isEmpty()) {
                EmptyState()
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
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
                            onShare = { viewModel.share(download) },
                            onDetails = { detailsFor = download.id },
                        )
                    }
                }
            }
        }
    }

    if (showLog) {
        DiagnosticsDialog(lines = logLines, onDismiss = { showLog = false })
    }

    detailsFor?.let { id ->
        downloads.firstOrNull { it.id == id }?.let { download ->
            DownloadDetails(
                download = download,
                segments = chunksByDownload[id].orEmpty(),
                onDismiss = { detailsFor = null },
            )
        }
    }

    if (showSettings) {
        SettingsSheet(
            settings = settings,
            language = language,
            onLanguage = { tag ->
                UiPrefs.setLanguage(context, tag)
                // Recreate so every resource lookup picks up the new locale.
                (context as? Activity)?.recreate()
            },
            onConnections = viewModel::setMaxConnections,
            onWifiOnly = viewModel::setWifiOnly,
            onSpeedLimit = viewModel::setSpeedLimitKBps,
            onParallelDownloads = viewModel::setMaxConcurrentDownloads,
            onNotify = viewModel::setNotifyOnFinish,
            onSchedule = viewModel::setSchedule,
            onSortByType = viewModel::setSortByType,
            onFolders = viewModel::setFolders,
            theme = themeMode,
            onTheme = { mode ->
                UiPrefs.setTheme(context, mode)
                (context as? Activity)?.recreate()
            },
            onDismiss = { showSettings = false },
        )
    }
}

/** Paste a link and go: the one action that matters, full width, with the clipboard inside. */
@Composable
private fun LinkInput(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onPaste: () -> Unit,
    onDownload: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = { Text(stringResource(R.string.hint_url)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = onPaste) {
                        Icon(
                            painter = painterResource(R.drawable.ic_paste),
                            contentDescription = stringResource(R.string.cd_paste),
                        )
                    }
                },
            )
            Text(
                stringResource(R.string.caption_mirrors),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onDownload,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_download),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_download))
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_download),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.empty_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
