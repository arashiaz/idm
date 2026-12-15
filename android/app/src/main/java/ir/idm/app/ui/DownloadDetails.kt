package ir.idm.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import ir.idm.app.R
import ir.idm.app.data.ChunkEntity
import ir.idm.app.data.DownloadEntity
import ir.idm.core.DownloadState

/**
 * Everything this app knows about one download: ADM's "properties" dialog, without the
 * dialog. Useful exactly when something went wrong and the card is too small to say why.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadDetails(
    download: DownloadEntity,
    segments: List<ChunkEntity>,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = download.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, stringResource(R.string.action_close))
                }
            }
            Spacer(Modifier.height(8.dp))

            DetailRow(stringResource(R.string.detail_state), stringResource(statusRes(download.state)))
            DetailRow(
                stringResource(R.string.detail_size),
                buildString {
                    append(formatMegabytes(download.downloadedBytes))
                    download.totalBytes?.let { append(" / " + formatMegabytes(it)) }
                },
            )
            if (download.averageBps > 0) {
                DetailRow(
                    stringResource(R.string.detail_speed),
                    "%.2f MB/s".format(download.averageBps / 1e6),
                )
            }
            if (download.elapsedMillis > 0) {
                DetailRow(stringResource(R.string.detail_time), formatDuration(download.elapsedMillis))
            }
            if (download.peakConnections > 0) {
                DetailRow(
                    stringResource(R.string.detail_parts),
                    "${download.peakConnections}" +
                        if (segments.isNotEmpty()) " / ${segments.size}" else "",
                )
            }
            if (download.requests > 0) {
                DetailRow(stringResource(R.string.detail_requests), "${download.requests}")
            }
            if (download.mirrorsUsed > 0) {
                DetailRow(stringResource(R.string.detail_sources), "${download.mirrorsUsed + 1}")
            }
            download.sha256?.let { DetailRow("sha256", it) }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Text(
                text = download.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(download.url)) }) {
                    Text(stringResource(R.string.action_copy_link))
                }
            }
            download.error?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (download.state == DownloadState.RUNNING.name) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.detail_live, formatMegabytes(download.downloadedBytes)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(text = ltr(value), style = MaterialTheme.typography.bodySmall)
    }
}
