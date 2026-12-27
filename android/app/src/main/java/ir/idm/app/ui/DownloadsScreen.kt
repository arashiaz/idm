package ir.idm.app.ui

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
 * The list is the app. Everything else - settings, folders, schedule, diagnostics - lives in
 * the drawer or in a sheet, and a new download arrives through the floating button.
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
    val messageRes by viewModel.messageRes.collectAsStateWithLifecycle()

    var urlField by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    var tab by rememberSaveable { mutableStateOf(TAB_RUNNING) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var detailsFor by rememberSaveable { mutableStateOf<Long?>(null) }
    var clipboardUrl by remember { mutableStateOf<String?>(null) }
    var dismissedSuggestion by rememberSaveable { mutableStateOf<String?>(null) }

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val language = remember(context) { UiPrefs.language(context) }
    val themeMode = remember(context) { UiPrefs.theme(context) }
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val topBarScroll = androidx.compose.material3.TopAppBarDefaults.enterAlwaysScrollBehavior()
    val enqueuedMessage = stringResource(R.string.enqueued)

    // Anything the system refused to do (an APK without the install gate, a file with no
    // handler) is said here instead of failing silently.
    LaunchedEffect(messageRes) {
        val res = messageRes ?: return@LaunchedEffect
        snackbar.showSnackbar(
            message = context.getString(res),
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        viewModel.consumeMessage()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val currentDownloads by rememberUpdatedState(downloads)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val candidate = UrlExtractor.firstUrl(clipboard.getText()?.text)
                clipboardUrl = candidate?.takeIf { url -> currentDownloads.none { it.url == url } }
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
    val runningNow = downloads.filter { it.state == DownloadState.RUNNING.name }

    fun submit() {
        val url = urlField.text.trim()
        if (url.isEmpty()) return
        viewModel.enqueue(url)
        urlField = TextFieldValue("")
        tab = TAB_RUNNING
        showAdd = false
        scope.launch { snackbar.showSnackbar(enqueuedMessage) }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppDrawer(
                onDownloads = { scope.launch { drawerState.close() }; tab = TAB_RUNNING },
                onCompleted = { scope.launch { drawerState.close() }; tab = TAB_DONE },
                onFailed = { scope.launch { drawerState.close() }; tab = TAB_FAILED },
                onSettings = { scope.launch { drawerState.close() }; showSettings = true },
                onLog = { scope.launch { drawerState.close() }; showLog = true },
                onAbout = { scope.launch { drawerState.close() }; showAbout = true },
            )
        },
    ) {
        Scaffold(
            modifier = Modifier.nestedScroll(topBarScroll.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.nav_open))
                        }
                    },
                    title = {
                        Column {
                            Text("IDM", style = MaterialTheme.typography.titleLarge)
                            AnimatedVisibility(visible = runningNow.isNotEmpty()) {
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
                    scrollBehavior = topBarScroll,
                    actions = {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = stringResource(R.string.cd_settings),
                            )
                        }
                    },
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { showAdd = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.fab_new)) },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                TabRow(
                    selectedTabIndex = tab,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = {},
                ) {
                    Tab(
                        selected = tab == TAB_RUNNING,
                        onClick = { tab = TAB_RUNNING },
                        text = { Text(stringResource(R.string.tab_active, active.size)) },
                    )
                    Tab(
                        selected = tab == TAB_DONE,
                        onClick = { tab = TAB_DONE },
                        text = { Text(stringResource(R.string.tab_done, completed.size)) },
                    )
                    Tab(
                        selected = tab == TAB_FAILED,
                        onClick = { tab = TAB_FAILED },
                        text = { Text(stringResource(R.string.tab_failed, failed.size)) },
                    )
                }

                val suggestion = clipboardUrl?.takeIf { it != dismissedSuggestion }
                AnimatedVisibility(visible = suggestion != null && tab == TAB_RUNNING) {
                    if (suggestion != null) {
                        SuggestionCard(
                            url = suggestion,
                            onDownload = {
                                viewModel.enqueue(suggestion)
                                clipboardUrl = null
                                scope.launch { snackbar.showSnackbar(enqueuedMessage) }
                            },
                            onDismiss = { dismissedSuggestion = suggestion },
                        )
                    }
                }

                AnimatedVisibility(visible = settings.schedule.enabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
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

                AnimatedVisibility(visible = tab == TAB_RUNNING && active.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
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

                AnimatedVisibility(visible = tab == TAB_DONE && completed.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = viewModel::removeFinished) {
                            Text(stringResource(R.string.action_clear_finished))
                        }
                    }
                }

                if (visible.isEmpty()) {
                    EmptyState(onNewDownload = { showAdd = true })
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 96.dp),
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
                                modifier = Modifier.animateItem().animateContentSize(),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddDownloadSheet(
            value = urlField,
            onValueChange = { urlField = it },
            onSubmit = ::submit,
            onDismiss = { showAdd = false },
        )
    }

    if (showLog) {
        DiagnosticsDialog(lines = logLines, onDismiss = { showLog = false })
    }

    if (showAbout) {
        AboutDialog(
            versionName = versionName,
            maxConnections = settings.maxConnections,
            onDismiss = { showAbout = false },
        )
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

/** A link sitting in the clipboard, one tap from downloading. */
@Composable
private fun SuggestionCard(url: String, onDownload: () -> Unit, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.clipboard_hint),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = ltr(url),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onDownload) {
            Text(stringResource(R.string.clipboard_download))
        }
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.action_close))
        }
    }
}

@Composable
private fun EmptyState(onNewDownload: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_download),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(38.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        androidx.compose.material3.OutlinedButton(
            onClick = onNewDownload,
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.fab_new))
        }
    }
}
