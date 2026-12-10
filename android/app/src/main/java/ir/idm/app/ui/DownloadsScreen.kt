package ir.idm.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ir.idm.app.data.DownloadEntity
import ir.idm.core.DownloadState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(viewModel: DownloadsViewModel = viewModel()) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    var url by rememberSaveable { mutableStateOf("") }

    Scaffold(
        topBar = { TopAppBar(title = { Text("IDM") }) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { viewModel.enqueue(url) },
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text("Download") }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(downloads, key = { it.id }) { download ->
                    DownloadCard(
                        download = download,
                        onOpen = { viewModel.open(download) },
                        onCancel = { viewModel.cancel(download.id) },
                        onRemove = { viewModel.remove(download.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    download: DownloadEntity,
    onOpen: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val total = download.totalBytes
    val fraction = remember(download.downloadedBytes, total) {
        if (total != null && total > 0) (download.downloadedBytes.toFloat() / total).coerceIn(0f, 1f) else null
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(download.fileName, style = MaterialTheme.typography.titleMedium)
            Text(
                ltr(
                    buildString {
                        append(download.state.lowercase())
                        append("  ")
                        append("%.1f MB".format(download.downloadedBytes / 1e6))
                        if (total != null) append(" / %.1f MB".format(total / 1e6))
                        if (download.connections > 0) append("  ·  ${download.connections} conns")
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (download.averageBps > 0) {
                Text(
                    ltr(
                        buildString {
                            append("%.2f MB/s".format(download.averageBps / 1e6))
                            if (download.peakConnections > 0) {
                                append("  ·  peak ${download.peakConnections} conns")
                            }
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            download.fallbackReason?.let {
                Text(ltr("note: $it"), style = MaterialTheme.typography.bodySmall)
            }
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            download.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                if (download.uri != null && download.state == DownloadState.COMPLETED.name) {
                    TextButton(onClick = onOpen) { Text("Open") }
                }
                if (download.state == DownloadState.RUNNING.name || download.state == DownloadState.QUEUED.name) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                } else {
                    TextButton(onClick = onRemove) { Text("Remove") }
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
